use std::{
    panic::{self, AssertUnwindSafe},
    sync::Arc,
    thread,
};

use crate::config::EngineConfig;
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
use tor_hsservice::StreamRequest;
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
        onion_service_conf: OnionServiceConfig,
    },

    NextMessage {
        reply: oneshot::Sender<Result<Message, P2pError>>,
    },
}

pub struct Engine {
    pub cmd_tx: mpsc::Sender<EngineActions>,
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

        let msg_buff = mpsc::channel::<Result<Message, P2pError>>(64);

        //i guess i need arc
        let (mut msg_sender, mut msg_receiver) = (None, None);

        while let Some(action) = cmd_rx.recv().await {
            match action {
                EngineActions::TorInit { reply } => {
                    handle_tor_init(&mut tc, &tor_status, &config, reply).await;
                }

                EngineActions::TorExit { reply } => {
                    handle_tor_exit(&mut tc, &tor_status, reply).await;
                }

                EngineActions::GetStatus { reply } => {
                    handle_get_status(&tor_status, reply).await;
                }

                EngineActions::ListenForMessages { onion_service_conf } => {
                    if msg_sender.is_some() {
                        continue;
                    }

                    let (sender, receiver) = mpsc::channel::<Result<Message, P2pError>>(64);

                    msg_sender = Some(sender.clone());
                    msg_receiver = Some(receiver);

                    handle_listen(&tc, sender, onion_service_conf).await;
                }

                EngineActions::SendMessage {
                    recipient,
                    message,
                    reply,
                } => {
                    handle_send_message(&tc, recipient, message, reply).await;
                }

                EngineActions::Shutdown => {
                    tc = None;
                    *tor_status.write().await = TorStatus::NotConnected;
                    // exits the runtime
                    break;
                }

                EngineActions::NextMessage { reply } => match msg_receiver.as_mut() {
                    Some(receiver) => {
                        if let Some(result) = receiver.recv().await {
                            let _ = reply.send(result);
                        }
                    }

                    None => {
                        let _ = reply.send(Err(P2pError::TorNotConnected));
                    }
                },
            }
        }
    }
}

async fn handle_tor_init(
    tc: &mut Option<Arc<TorClient<PreferredRuntime>>>,
    tor_status: &Arc<RwLock<TorStatus>>,
    config: &TorClientConfig,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    *tor_status.write().await = TorStatus::Connecting;

    let result = async {
        let client = TorClient::create_bootstrapped(config.clone())
            .await
            .map_err(|e| P2pError::TorInit(e.to_string()))?;

        *tc = Some(client);

        Ok(())
    }
    .await;

    match result {
        Ok(()) => {
            let _ = reply.send(Ok(()));
        }

        Err(err) => {
            *tor_status.write().await = TorStatus::NotConnected;
            let _ = reply.send(Err(err));
        }
    }
}

async fn handle_tor_exit(
    tc: &mut Option<Arc<TorClient<PreferredRuntime>>>,
    tor_status: &Arc<RwLock<TorStatus>>,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    *tc = None;

    *tor_status.write().await = TorStatus::NotConnected;

    let _ = reply.send(Ok(()));
}

async fn handle_get_status(tor_status: &Arc<RwLock<TorStatus>>, reply: oneshot::Sender<TorStatus>) {
    let status = tor_status.read().await.clone();

    let _ = reply.send(status);
}

async fn handle_listen(
    tc: &Option<Arc<TorClient<PreferredRuntime>>>,
    sender: mpsc::Sender<Result<Message, P2pError>>,
    onion_service_conf: OnionServiceConfig,
) {
    let Some(tc) = tc else {
        let _ = sender.send(Err(P2pError::TorNotConnected)).await;
        return;
    };

    let tc = tc.clone();

    tokio::spawn(async move {
        if let Err(err) = run_onion_listener(tc, onion_service_conf, sender.clone()).await {
            let _ = sender.send(Err(err)).await;
        }
    });
}

async fn run_onion_listener(
    tc: Arc<TorClient<PreferredRuntime>>,
    config: OnionServiceConfig,
    sender: mpsc::Sender<Result<Message, P2pError>>,
) -> Result<(), P2pError> {
    let (service, rend_stream) = tc
        .launch_onion_service(config)
        .map_err(|e| P2pError::TorInit(e.to_string()))?
        .ok_or_else(|| P2pError::TorInit("Onion service is disabled".into()))?;

    let mut stream = tor_hsservice::handle_rend_requests(rend_stream);

    while let Some(request) = stream.next().await {
        let sender = sender.clone();

        tokio::spawn(async move {
            let result = handle_incoming_connection(request).await;

            let _ = sender.send(result).await;
        });
    }

    drop(service);

    Ok(())
}

async fn handle_incoming_connection(request: StreamRequest) -> Result<Message, P2pError> {
    let mut stream = request
        .accept(Connected::new_empty())
        .await
        .map_err(|e| P2pError::Network(e.to_string()))?;

    let mut buf = Vec::new();

    stream
        .read_to_end(&mut buf)
        .await
        .map_err(|e| P2pError::Network(e.to_string()))?;

    Message::decode(&buf)
}

async fn handle_send_message(
    tc: &Option<Arc<TorClient<PreferredRuntime>>>,
    recipient: String,
    message: Message,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    let result = send_message(tc, recipient, message).await;

    let _ = reply.send(result);
}

async fn send_message(
    tc: &Option<Arc<TorClient<PreferredRuntime>>>,
    recipient: String,
    message: Message,
) -> Result<(), P2pError> {
    let tc = tc.as_ref().ok_or(P2pError::TorNotConnected)?;

    let mut stream = tc
        .connect(recipient)
        .await
        .map_err(|e| P2pError::Network(e.to_string()))?;

    let encoded = message.encode()?;

    stream
        .write_all(&encoded)
        .await
        .map_err(|e| P2pError::Network(e.to_string()))?;

    stream
        .flush()
        .await
        .map_err(|e| P2pError::Network(e.to_string()))?;

    Ok(())
}
