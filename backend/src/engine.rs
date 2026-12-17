use std::{
    panic::{self, AssertUnwindSafe},
    sync::Arc,
    thread,
};

use crate::{config::EngineConfig, messages::User, pipes::SimplePipe, proto::PipeLine};
use crate::errors::P2pError;
use arti_client::{
    TorClient,
    config::{TorClientConfig, TorClientConfigBuilder, onion_service::OnionServiceConfig},
};
use futures::{AsyncWriteExt, StreamExt};
use tokio::{
    io::AsyncReadExt,
    runtime::Builder,
    sync::{RwLock, mpsc, oneshot},
};
use tor_cell::relaycell::msg::Connected;
use tor_rtcompat::PreferredRuntime;

use crate::messages::Message;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TorStatus {
    NotConnected,
    Connecting,
    Connected,
    Disconnecting,
    Failed(Option<String>), // String stores the reason last time failed
}

#[derive(Debug)]
pub enum EngineActions {
    TorInit {
        reply: oneshot::Sender<Result<(), P2pError>>,
    },

    TorExit {
        reply: oneshot::Sender<Result<(), P2pError>>,
    },

    GetStatus {
        reply: oneshot::Sender<TorStatus>,
    },

    Shutdown,

    SendMessage {
        reply: oneshot::Sender<Result<(), P2pError>>,
        recipient: String,
        message: Message,
    },

    ListenForMessages {
        sender: mpsc::Sender<Result<Message, P2pError>>,
        onion_service_conf: OnionServiceConfig,
    },
}

pub struct Engine {
    cmd_tx: mpsc::Sender<EngineActions>,
    tor_status: Arc<RwLock<TorStatus>>,
}

impl Engine {
    pub fn new(config: EngineConfig) -> Result<Self, P2pError> {
        config.verify()?;

        let tor_config =
            TorClientConfigBuilder::from_directories(&config.state_dir, &config.cache_dir)
                .build()
                .map_err(|e| P2pError::TorInit(e.to_string()))?;

        let (cmd_tx, cmd_rx) = mpsc::channel::<EngineActions>(64);

        // Used to communicate runtime initialization.
        let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel::<Result<(), String>>(1);

        let tor_status = Arc::new(RwLock::new(TorStatus::NotConnected));

        let worker_status = Arc::clone(&tor_status);

        let threads = config.threads;

        let handle = thread::Builder::new()
            .name("p2p_main".into())
            .spawn(move || {
                let rt = match Builder::new_multi_thread()
                    .worker_threads(threads)
                    .thread_name("p2p_tokio")
                    .enable_all()
                    .build()
                {
                    Ok(rt) => rt,

                    Err(err) => {
                        let _ = ready_tx.send(Err(err.to_string()));
                        return;
                    }
                };

                // Runtime is ready.
                if ready_tx.send(Ok(())).is_err() {
                    return;
                }

                // Run the actor for the lifetime of the runtime.
                let result = panic::catch_unwind(AssertUnwindSafe(|| {
                    rt.block_on(Self::run_engine(cmd_rx, worker_status.clone(), tor_config));
                }));

                if result.is_err() {
                    let mut st = worker_status.blocking_write();
                    *st = TorStatus::Failed(Some("The worker thread paniced !!!".to_string()));
                }
            })
            .map_err(P2pError::Runtime)?;

        match ready_rx.recv() {
            Ok(Ok(())) => {}

            Ok(Err(err)) => {
                let _ = handle.join();
                return Err(P2pError::Runtime(std::io::Error::other(err)));
            }

            Err(_) => {
                let _ = handle.join();
                return Err(P2pError::Internal(
                    "Runtime thread terminated unexpectedly".into(),
                ));
            }
        }

        drop(handle);

        Ok(Self { cmd_tx, tor_status })
    }

    async fn run_engine(
        mut cmd_rx: mpsc::Receiver<EngineActions>,
        tor_status: Arc<RwLock<TorStatus>>,
        config: TorClientConfig,
    ) {
        let mut tc: Option<Arc<TorClient<PreferredRuntime>>> = None;
        let mut _pipeline = PipeLine::new();
        _pipeline.add(SimplePipe::new());
        let pipeline = Arc::new(_pipeline);
        loop {
            match cmd_rx.recv().await {
                Some(EngineActions::TorInit { reply }) => {
                    {
                        let mut ts = tor_status.write().await;
                        *ts = TorStatus::Connecting;
                    }
                    let _client = TorClient::create_bootstrapped(config.clone()).await;

                    match _client {
                        Ok(_tc) => {
                            tc = Some(_tc);
                        }
                        Err(er) => {
                            let _ = reply.send(Err(P2pError::TorInit(er.to_string())));
                            continue;
                        }
                    }
                }
                Some(EngineActions::TorExit { reply }) => {}
                Some(EngineActions::GetStatus { reply }) => {}
                Some(EngineActions::Shutdown) => {}
                Some(EngineActions::ListenForMessages {
                    sender,
                    onion_service_conf,
                }) => match &tc {
                    Some(val) => {
                        let tc = val.clone();
                        tokio::spawn(async move {
                            let res = match tc.launch_onion_service(onion_service_conf) {
                                Ok(Some(service)) => service,
                                Ok(None) => {
                                    let _ = sender
                                        .send(Err(P2pError::TorInit(
                                            "Service is Disabled in config".to_string(),
                                        )))
                                        .await;
                                    return;
                                }
                                Err(er) => {
                                    sender.send(Err(P2pError::TorInit(er.to_string())));
                                    return;
                                }
                            };

                            let (service, rend_stream) = res;

                            let mut stream = tor_hsservice::handle_rend_requests(rend_stream);

                            while let Some(val) = stream.next().await {
                                let sender_ = sender.clone();
                                tokio::spawn(async move {
                                    let val = val.accept(Connected::new_empty()).await;
                                    match val {
                                        Ok(mut ds) => {
                                            let mut buf: Vec<u8> = Vec::new();
                                            let _ = ds.read_to_end(&mut buf).await;
                                            let in_msg = Message::decode(&buf);

                                            let _ = sender_.send(in_msg).await;
                                        }
                                        Err(err) => {
                                            let _ = sender_
                                                .send(Err(P2pError::Network(err.to_string())))
                                                .await;
                                        }
                                    }
                                });
                            }
                        });
                    }
                    None => {
                        let _ = sender.send(Err(P2pError::TorNotConnected)).await;
                    }
                },
                Some(EngineActions::SendMessage { recipient, message, reply }) => match &tc {
                    Some(tc) => {
                        let tor_client = tc.clone();

                        match tc.connect(recipient).await {
                            Ok(mut stream) => {
                                
                                let msg = message.encode();

                                match msg {
                                    Ok(msg) => {
                                        let res = stream.write_all(&msg).await;

                                        if res.is_err() {
                                            reply.send(Err(P2pError::Internal("Message sending failed".into())));
                                        }

                                        
                                    },
                                    Err(e) => {
                                        reply.send(Err(e));
                                    }
                                };
                                
                                // TODO: Have to handle the responce
                                stream.flush().await.unwrap();
                            },
                            Err(e) => {
                                reply.send(Err(P2pError::Internal(e.to_string())));
                                return;
                            }
                        }

                    },

                    None => {
                        reply.send(Err(P2pError::TorNotConnected));
                    }
                },
                None => break,
            }
        }
    }
}

fn handle_incoming_msgs() -> () {}
