use std::{
    panic::{self, AssertUnwindSafe},
    sync::Arc,
    thread,
};

use crate::config::EngineConfig;
use crate::errors::P2pError;
use arti_client::{
    TorClient,
    config::{
        TorClientConfig, TorClientConfigBuilder,
        onion_service::{OnionServiceConfig, },
    },
};
use futures::{ StreamExt};
use tokio::{
    io::AsyncReadExt, runtime::Builder, sync::{RwLock, mpsc, oneshot}
};
use tor_cell::relaycell::msg::Connected;
use tor_rtcompat::PreferredRuntime;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TorStatus {
    NotConnected,
    Connecting,
    Connected,
    Disconnecting,
    Failed(Option<String>), // String stores the reason last time failed
}

#[derive(Debug, Clone)]
pub enum SendingUser {
    Anonymous,
    Known(String),
}

#[derive(Debug, Clone)]
pub struct IncomingMessage {
    pub sender: SendingUser,
    pub payload: Vec<u8>,
}

#[derive(Debug, Clone)]
pub enum OutgoingMessage {
    YourName(Option<String>),
    Payload(Vec<u8>),
}

#[derive(Debug)]
pub enum EngineActions {
    TorInit {
        reply: oneshot::Sender<Result<(), String>>,
    },

    TorExit {
        reply: oneshot::Sender<Result<(), String>>,
    },

    GetStatus {
        reply: oneshot::Sender<TorStatus>,
    },

    Shutdown,

    SendMessage {
        recipient: String,
        message: OutgoingMessage,
    },

    ListenForMessages {
        sender: mpsc::Sender<Result<IncomingMessage, P2pError>>,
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
                            reply.send(Err(er.to_string()));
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

                            let  (service, rend_stream) = res;

                            let mut stream = tor_hsservice::handle_rend_requests(rend_stream);

                            while let Some(val) = stream.next().await {
                                let val = val.accept(Connected::new_empty()).await;
                                
                                //WARN: when the connection is establihed: its not duplex, it just
                                //read, learn how to make this as web socekts
                                match val {
                                    Ok(mut ds) => {
                                        let mut buf : Vec<u8> = Vec::new();
                                        ds.read_to_end(&mut buf);
                                        //TODO: write a custome protocol, to paste msgs 
                                        todo!();
                                        
                                    },
                                    Err(err) => {
                                        let _ = sender.send(Err(P2pError::Network(err.to_string()))).await;
                                    }
                                }
                            }
                        });
                    }
                    None => {
                        sender.send(Err(P2pError::TorNotConnected));
                    }
                },
                Some(EngineActions::SendMessage { recipient, message }) => {}
                None => break,
            }
        }
    }
}

fn handle_incoming_msgs() -> () {}
