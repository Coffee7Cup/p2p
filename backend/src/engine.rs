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
    sync::{Mutex, RwLock, mpsc, oneshot},
};
use tor_cell::relaycell::msg::Connected;
use tor_hsservice::StreamRequest;
use tor_rtcompat::PreferredRuntime;
use tracing::{debug, error, info, warn};

use crate::messages::Message;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TorStatus {
    NotConnected,
    Connecting,
    Connected,
    Disconnecting,
    Failed { reason: Option<String> }, // String stores the reason last time failed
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

        info!(
            threads = config.threads,
            state_dir = %config.state_dir.display(),
            cache_dir = %config.cache_dir.display(),
            "Building Tor client configuration"
        );

        let tor_config =
            TorClientConfigBuilder::from_directories(&config.state_dir, &config.cache_dir)
                .build()
                .map_err(|e| {
                    error!(error = %e, "Failed to build Tor client configuration");
                    P2pError::TorInit {
                        message: e.to_string(),
                    }
                })?;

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
                        error!(error = %err, "Failed to build Tokio runtime");
                        let _ = ready_tx.send(Err(err.to_string()));
                        return;
                    }
                };

                // Runtime is ready.
                if ready_tx.send(Ok(())).is_err() {
                    warn!("Engine readiness receiver dropped before startup completed");
                    return;
                }

                // Run the actor for the lifetime of the runtime.
                let result = panic::catch_unwind(AssertUnwindSafe(|| {
                    rt.block_on(Self::run_engine(cmd_rx, worker_status.clone(), tor_config));
                }));

                if result.is_err() {
                    error!("Engine worker thread panicked");
                    let mut st = worker_status.blocking_write();
                    *st = TorStatus::Failed {
                        reason: Some("The worker thread paniced !!!".to_string()),
                    };
                }
            })
            .map_err(|e| P2pError::Runtime {
                message: e.to_string(),
            })?;

        match ready_rx.recv() {
            Ok(Ok(())) => {
                info!("Engine runtime thread initialized");
            }

            Ok(Err(err)) => {
                error!(error = %err, "Engine runtime initialization failed");
                let _ = handle.join();
                return Err(P2pError::Runtime {
                    message: "Failed to initialize Engine".into(),
                });
            }

            Err(_) => {
                error!("Engine runtime thread terminated unexpectedly during startup");
                let _ = handle.join();
                return Err(P2pError::Internal {
                    message: "Runtime thread terminated unexpectedly".into(),
                });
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
        let mut msg_receiver: Option<Arc<Mutex<mpsc::Receiver<Result<Message, P2pError>>>>> = None;

        info!("Engine actor loop started");

        while let Some(action) = cmd_rx.recv().await {
            match action {
                EngineActions::TorInit { reply } => {
                    debug!("Handling TorInit action");
                    handle_tor_init(&mut tc, &tor_status, &config, reply).await;
                }

                EngineActions::TorExit { reply } => {
                    debug!("Handling TorExit action");
                    handle_tor_exit(&mut tc, &tor_status, reply).await;
                }

                EngineActions::GetStatus { reply } => {
                    debug!("Handling GetStatus action");
                    handle_get_status(&tor_status, reply).await;
                }

                EngineActions::ListenForMessages { onion_service_conf } => {
                    if msg_receiver.is_some() {
                        warn!("Onion service listener already active; ignoring duplicate request");
                        continue;
                    }

                    debug!("Handling ListenForMessages action");
                    let (sender, receiver) = mpsc::channel::<Result<Message, P2pError>>(64);
                    msg_receiver = Some(Arc::new(Mutex::new(receiver)));
                    handle_listen(&tc, sender, onion_service_conf).await;
                }

                EngineActions::SendMessage {
                    recipient,
                    message,
                    reply,
                } => {
                    debug!(%recipient, "Handling SendMessage action");
                    handle_send_message(&tc, recipient, message, reply).await;
                }

                EngineActions::Shutdown => {
                    info!("Shutting down engine actor loop");
                    *tor_status.write().await = TorStatus::Disconnecting;
                    tc = None;
                    *tor_status.write().await = TorStatus::NotConnected;
                    break;
                }

                EngineActions::NextMessage { reply } => {
                    let Some(receiver) = msg_receiver.clone() else {
                        warn!("NextMessage requested while no listener is active");
                        let _ = reply.send(Err(P2pError::TorNotConnected));
                        continue;
                    };

                    tokio::spawn(async move {
                        let mut receiver = receiver.lock().await;
                        let result = receiver.recv().await.unwrap_or(Err(P2pError::ChannelClosed));
                        let _ = reply.send(result);
                    });
                }
            }
        }

        info!("Engine actor loop exited");
    }
}

async fn handle_tor_init(
    tc: &mut Option<Arc<TorClient<PreferredRuntime>>>,
    tor_status: &Arc<RwLock<TorStatus>>,
    config: &TorClientConfig,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    *tor_status.write().await = TorStatus::Connecting;
    info!("Bootstrapping Tor client");

    let result = async {
        let client = TorClient::create_bootstrapped(config.clone())
            .await
            .map_err(|e| P2pError::TorBootstrap {
                message: e.to_string(),
            })?;

        *tc = Some(client);

        Ok(())
    }
    .await;

    match result {
        Ok(()) => {
            *tor_status.write().await = TorStatus::Connected;
            info!("Tor client bootstrapped successfully");
            let _ = reply.send(Ok(()));
        }

        Err(err) => {
            error!(error = %err, "Tor client bootstrap failed");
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
    info!("Stopping Tor client");
    *tor_status.write().await = TorStatus::Disconnecting;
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
        warn!("Cannot start onion listener: Tor is not connected");
        let _ = sender.send(Err(P2pError::TorNotConnected)).await;
        return;
    };

    let tc = tc.clone();

    tokio::spawn(async move {
        if let Err(err) = run_onion_listener(tc, onion_service_conf, sender.clone()).await {
            error!(error = %err, "Onion listener exited with error");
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
        .map_err(|e| P2pError::TorInit {
            message: e.to_string(),
        })?
        .ok_or_else(|| P2pError::TorInit {
            message: "Onion service is disabled".into(),
        })?;

    info!("Onion service launched; awaiting rendezvous requests");
    let mut stream = tor_hsservice::handle_rend_requests(rend_stream);

    while let Some(request) = stream.next().await {
        debug!("Received incoming rendezvous request");
        let sender = sender.clone();

        tokio::spawn(async move {
            let result = handle_incoming_connection(request).await;

            if let Err(ref err) = result {
                error!(error = %err, "Failed to handle incoming connection");
            }

            let _ = sender.send(result).await;
        });
    }

    drop(service);
    info!("Onion service listener stopped");

    Ok(())
}

async fn handle_incoming_connection(request: StreamRequest) -> Result<Message, P2pError> {
    let mut stream = request
        .accept(Connected::new_empty())
        .await
        .map_err(|e| P2pError::Network {
            message: e.to_string(),
        })?;

    let mut buf = Vec::new();

    stream
        .read_to_end(&mut buf)
        .await
        .map_err(|e| P2pError::Network {
            message: e.to_string(),
        })?;

    debug!(bytes = buf.len(), "Read incoming message bytes");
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

    debug!(%recipient, "Connecting to recipient");
    let mut stream = tc
        .connect(recipient.clone())
        .await
        .map_err(|e| {
            error!(%recipient, error = %e, "Failed to connect to recipient");
            P2pError::Network {
                message: e.to_string(),
            }
        })?;

    let encoded = message.encode()?;

    stream
        .write_all(&encoded)
        .await
        .map_err(|e| {
            error!(%recipient, error = %e, "Failed to write message bytes");
            P2pError::Network {
                message: e.to_string(),
            }
        })?;

    stream
        .flush()
        .await
        .map_err(|e| {
            error!(%recipient, error = %e, "Failed to flush message stream");
            P2pError::Network {
                message: e.to_string(),
            }
        })?;

    stream
        .close()
        .await
        .map_err(|e| {
            error!(%recipient, error = %e, "Failed to close message stream");
            P2pError::Network {
                message: e.to_string(),
            }
        })?;

    debug!(%recipient, bytes = encoded.len(), "Message sent successfully");
    Ok(())
}
