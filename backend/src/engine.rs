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
use safelog::DisplayRedacted;
use tokio::{
    io::AsyncReadExt,
    runtime::Builder,
    sync::{Mutex, RwLock, mpsc, oneshot},
};
use tor_cell::relaycell::msg::Connected;
use tor_hsservice::{RunningOnionService, StreamRequest};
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

    GetOnionAddress {
        reply: oneshot::Sender<Result<String, P2pError>>,
    },
}

pub struct Engine {
    pub cmd_tx: mpsc::Sender<EngineActions>,
    tor_status: Arc<RwLock<TorStatus>>,
}

impl Engine {
    pub fn new(config: EngineConfig) -> Result<Self, P2pError> {
        config.verify()?;
        let _ = rustls::crypto::ring::default_provider().install_default();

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
                        reason: e.to_string(),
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
                reason: e.to_string(),
            })?;

        match ready_rx.recv() {
            Ok(Ok(())) => {
                info!("Engine runtime thread initialized");
            }

            Ok(Err(err)) => {
                error!(error = %err, "Engine runtime initialization failed");
                let _ = handle.join();
                return Err(P2pError::Runtime {
                    reason: "Failed to initialize Engine".into(),
                });
            }

            Err(_) => {
                error!("Engine runtime thread terminated unexpectedly during startup");
                let _ = handle.join();
                return Err(P2pError::Internal {
                    reason: "Runtime thread terminated unexpectedly".into(),
                });
            }
        }

        drop(handle);

        Ok(Self { cmd_tx, tor_status })
    }
    // INFO: In this pattern, if the actor is busy in processing a request, i will only buffer other
    // requests, this might be good or bad, only experimenttion will tell. the other approch might
    // be to use tokio::select, or dispatctching the work to tokio::spawn
    async fn run_engine(
        mut cmd_rx: mpsc::Receiver<EngineActions>,
        tor_status: Arc<RwLock<TorStatus>>,
        config: TorClientConfig,
    ) {
        // WARN: I guess there is no other way... I Fucking hate this shit
        let tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>> = Arc::new(RwLock::new(None));
        let msg_receiver: Arc<
            RwLock<Option<Arc<Mutex<mpsc::Receiver<Result<Message, P2pError>>>>>>,
        > = Arc::new(RwLock::new(None));
        let running_onion_service: Arc<RwLock<Option<Arc<RunningOnionService>>>> =
            Arc::new(RwLock::new(None));
        let config = Arc::new(config);

        info!("Engine actor loop started");

        while let Some(action) = cmd_rx.recv().await {
            match action {
                EngineActions::TorInit { reply } => {
                    let tc = Arc::clone(&tc);
                    let tor_status = Arc::clone(&tor_status);
                    let config = Arc::clone(&config);

                    tokio::spawn(async move {
                        debug!("Handling TorInit action");
                        handle_tor_init(tc, tor_status, config, reply).await;
                    });
                }

                EngineActions::TorExit { reply } => {
                    let tc = Arc::clone(&tc);
                    let tor_status = Arc::clone(&tor_status);
                    let msg_receiver = Arc::clone(&msg_receiver);
                    let running_onion_service = Arc::clone(&running_onion_service);

                    tokio::spawn(async move {
                        debug!("Handling TorExit action");
                        handle_tor_exit(tc, tor_status, msg_receiver, running_onion_service, reply)
                            .await;
                    });
                }

                EngineActions::GetStatus { reply } => {
                    let tor_status = Arc::clone(&tor_status);

                    tokio::spawn(async move {
                        debug!("Handling GetStatus action");
                        handle_get_status(tor_status, reply).await;
                    });
                }

                EngineActions::ListenForMessages { onion_service_conf } => {
                    let tc = Arc::clone(&tc);
                    let msg_receiver = Arc::clone(&msg_receiver);
                    let running_onion_service = Arc::clone(&running_onion_service);

                    tokio::spawn(async move {
                        let mut receiver_guard = msg_receiver.write().await;
                        if receiver_guard.is_some() {
                            warn!(
                                "Onion service listener already active; ignoring duplicate request"
                            );
                            return;
                        }

                        debug!("Handling ListenForMessages action");
                        let (sender, receiver) = mpsc::channel::<Result<Message, P2pError>>(64);
                        *receiver_guard = Some(Arc::new(Mutex::new(receiver)));
                        drop(receiver_guard);

                        handle_listen(tc, running_onion_service, sender, onion_service_conf).await;
                    });
                }

                EngineActions::SendMessage {
                    recipient,
                    message,
                    reply,
                } => {
                    let tc = Arc::clone(&tc);

                    tokio::spawn(async move {
                        debug!(%recipient, "Handling SendMessage action");
                        handle_send_message(tc, recipient, message, reply).await;
                    });
                }

                EngineActions::Shutdown => {
                    let tc = Arc::clone(&tc);
                    let tor_status = Arc::clone(&tor_status);
                    let msg_receiver = Arc::clone(&msg_receiver);
                    let running_onion_service = Arc::clone(&running_onion_service);

                    let handle = tokio::spawn(async move {
                        info!("Shutting down engine actor loop");
                        *tor_status.write().await = TorStatus::Disconnecting;
                        *running_onion_service.write().await = None;
                        *msg_receiver.write().await = None;
                        *tc.write().await = None;
                        *tor_status.write().await = TorStatus::NotConnected;
                    });

                    let _ = handle.await;
                    break;
                }

                EngineActions::NextMessage { reply } => {
                    let msg_receiver = Arc::clone(&msg_receiver);

                    tokio::spawn(async move {
                        let Some(receiver) = msg_receiver.read().await.clone() else {
                            warn!("NextMessage requested while no listener is active");
                            let _ = reply.send(Err(P2pError::TorNotConnected));
                            return;
                        };

                        let mut receiver = receiver.lock().await;
                        let result = receiver
                            .recv()
                            .await
                            .unwrap_or(Err(P2pError::ChannelClosed));
                        let _ = reply.send(result);
                    });
                }

                EngineActions::GetOnionAddress { reply } => {
                    let running_onion_service = Arc::clone(&running_onion_service);

                    tokio::spawn(async move {
                        debug!("Handling GetOnionAddress action");
                        handle_get_onion_address(running_onion_service, reply).await;
                    });
                }
            }
        }

        info!("Engine actor loop exited");
    }
}

async fn handle_tor_init(
    tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>>,
    tor_status: Arc<RwLock<TorStatus>>,
    config: Arc<TorClientConfig>,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    *tor_status.write().await = TorStatus::Connecting;
    info!("Bootstrapping Tor client");

    let result = TorClient::create_bootstrapped(config.as_ref().clone())
        .await
        .map_err(|e| P2pError::TorBootstrap {
            reason: e.to_string(),
        });

    match result {
        Ok(client) => {
            *tc.write().await = Some(client);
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
    tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>>,
    tor_status: Arc<RwLock<TorStatus>>,
    msg_receiver: Arc<RwLock<Option<Arc<Mutex<mpsc::Receiver<Result<Message, P2pError>>>>>>>,
    running_onion_service: Arc<RwLock<Option<Arc<RunningOnionService>>>>,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    info!("Stopping Tor client");
    *tor_status.write().await = TorStatus::Disconnecting;
    *running_onion_service.write().await = None;
    *msg_receiver.write().await = None;
    *tc.write().await = None;
    *tor_status.write().await = TorStatus::NotConnected;

    let _ = reply.send(Ok(()));
}

async fn handle_get_status(tor_status: Arc<RwLock<TorStatus>>, reply: oneshot::Sender<TorStatus>) {
    let status = tor_status.read().await.clone();

    let _ = reply.send(status);
}

async fn handle_get_onion_address(
    running_onion_service: Arc<RwLock<Option<Arc<RunningOnionService>>>>,
    reply: oneshot::Sender<Result<String, P2pError>>,
) {
    let service = running_onion_service.read().await.clone();

    let result = match service {
        Some(service) => match service.onion_address() {
            Some(hsid) => Ok(hsid.display_unredacted().to_string()),
            None => Err(P2pError::Internal {
                reason: "Onion address not available".into(),
            }),
        },
        None => Err(P2pError::TorNotConnected),
    };

    let _ = reply.send(result);
}

async fn handle_listen(
    tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>>,
    running_onion_service: Arc<RwLock<Option<Arc<RunningOnionService>>>>,
    sender: mpsc::Sender<Result<Message, P2pError>>,
    onion_service_conf: OnionServiceConfig,
) {
    let Some(tc) = tc.read().await.clone() else {
        warn!("Cannot start onion listener: Tor is not connected");
        let _ = sender.send(Err(P2pError::TorNotConnected)).await;
        return;
    };

    if let Err(err) = run_onion_listener(
        tc,
        running_onion_service,
        onion_service_conf,
        sender.clone(),
    )
    .await
    {
        error!(error = %err, "Onion listener exited with error");
        let _ = sender.send(Err(err)).await;
    }
}

async fn run_onion_listener(
    tc: Arc<TorClient<PreferredRuntime>>,
    running_onion_service: Arc<RwLock<Option<Arc<RunningOnionService>>>>,
    config: OnionServiceConfig,
    sender: mpsc::Sender<Result<Message, P2pError>>,
) -> Result<(), P2pError> {
    let (service, rend_stream) = tc
        .launch_onion_service(config)
        .map_err(|e| P2pError::TorInit {
            reason: e.to_string(),
        })?
        .ok_or_else(|| P2pError::TorInit {
            reason: "Onion service is disabled".into(),
        })?;

    *running_onion_service.write().await = Some(Arc::clone(&service));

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

    *running_onion_service.write().await = None;
    drop(service);
    info!("Onion service listener stopped");

    Ok(())
}

async fn handle_incoming_connection(request: StreamRequest) -> Result<Message, P2pError> {
    let mut stream =
        request
            .accept(Connected::new_empty())
            .await
            .map_err(|e| P2pError::Network {
                reason: e.to_string(),
            })?;

    let mut header = [0u8; 4];

    stream
        .read_exact(&mut header)
        .await
        .map_err(|e| P2pError::Network {
            reason: e.to_string(),
        })?;

    let len = u32::from_be_bytes(header) as usize;

    if len > 16 * 1024 * 1024 {
        return Err(P2pError::Decoding {
            reason: "Message too large".into(),
        });
    }

    let mut buf = vec![0u8; len];

    stream
        .read_exact(&mut buf)
        .await
        .map_err(|e| P2pError::Network {
            reason: e.to_string(),
        })?;

    Message::decode(&buf)
}

async fn handle_send_message(
    tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>>,
    recipient: String,
    message: Message,
    reply: oneshot::Sender<Result<(), P2pError>>,
) {
    let result = send_message(tc, recipient, message).await;

    let _ = reply.send(result);
}

// WARN: stream.read_to_end() will not work, so first get length and then get message (equal to the
// length)


async fn send_message(
    tc: Arc<RwLock<Option<Arc<TorClient<PreferredRuntime>>>>>,
    recipient: String,
    message: Message,
) -> Result<(), P2pError> {
    let tc = tc.read().await.clone().ok_or(P2pError::TorNotConnected)?;

    debug!(
        recipient = %recipient,
        len = recipient.len(),
        trimmed_len = recipient.trim().len(),
        "Recipient address"
    );

    debug!(
            msg = ?message
    );

    // INFO: Its important to do, .at_str(). and mention port 80. or the message will be discarded.
    let mut stream = tc.connect((recipient.as_str(), 80)).await.map_err(|e| {
        error!(%recipient, error = %e, "Failed to connect to recipient");
        P2pError::Network {
            reason: e.to_string(),
        }
    })?;

    let encoded = message.encode()?;

    let len = u32::try_from(encoded.len()).map_err(|e| P2pError::Encoding {
        reason: e.to_string(),
    })?;

    stream.write_all(&len.to_be_bytes()).await.map_err(|e| {
        error!(%recipient, error = %e, "Failed to write message bytes");
        P2pError::Network {
            reason: e.to_string(),
        }
    })?;

    stream.write_all(&encoded).await.map_err(|e| {
        error!(%recipient, error = %e, "Failed to write message bytes");
        P2pError::Network {
            reason: e.to_string(),
        }
    })?;

    stream.flush().await.map_err(|e| {
        error!(%recipient, error = %e, "Failed to flush message stream");
        P2pError::Network {
            reason: e.to_string(),
        }
    })?;

    stream.close().await.map_err(|e| {
        error!(%recipient, error = %e, "Failed to close message stream");
        P2pError::Network {
            reason: e.to_string(),
        }
    })?;

    debug!(%recipient, bytes = encoded.len(), "Message sent successfully");
    Ok(())
}
