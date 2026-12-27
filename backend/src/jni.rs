use tokio::sync::oneshot;
use tor_hsservice::HsNickname;
use tracing::{debug, error, info};

use crate::{
    P2pError,
    engine::{Engine, EngineActions},
    logging,
    config::EngineConfig,
    TorStatus,
    Message
};

use arti_client::config::onion_service::OnionServiceConfigBuilder;

pub struct P2pEngine {
    engine: Engine,
}

impl P2pEngine {
    pub fn start(
        threads: u64,
        state_dir: String,
        cache_dir: String,
        log_file: String,
    ) -> Result<Self, P2pError> {
        let threads = usize::try_from(threads).map_err(|_| P2pError::TorConfig {
            reason: "Thread count exceeds platform usize".into(),
        })?;
        logging::init_tracing(&log_file)?;
        info!(threads, %state_dir, %cache_dir, %log_file, "Starting P2P engine");

        let config = EngineConfig::new(threads, state_dir, cache_dir);
        let engine = Engine::new(config)?;

        info!("P2P engine started");
        Ok(Self { engine })
    }

    pub fn shutdown_runtime(&self) -> Result<(), P2pError> {
        info!("Requesting engine runtime shutdown");
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::Shutdown)
            .map_err(|e| {
                error!(error = %e, "Failed to send shutdown command");
                P2pError::CommandFailed
            })?;

        Ok(())
    }

    pub fn initialize_tor(&self) -> Result<(), P2pError> {
        info!("Requesting Tor initialization");
        let (reply_tx, reply_rx) = oneshot::channel();

        self.engine
            .cmd_tx
            .blocking_send(EngineActions::TorInit { reply: reply_tx })
            .map_err(|e| {
                error!(error = %e, "Failed to send TorInit command");
                P2pError::CommandFailed
            })?;

        reply_rx.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to receive TorInit reply");
            P2pError::CommandFailed
        })?
    }

    pub fn exit_tor(&self) -> Result<(), P2pError> {
        info!("Requesting Tor exit");
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::TorExit { reply })
            .map_err(|e| {
                error!(error = %e, "Failed to send TorExit command");
                P2pError::CommandFailed
            })?;

        listen.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to receive TorExit reply");
            P2pError::CommandFailed
        })?
    }

    pub fn tor_status(&self) -> Result<TorStatus, P2pError> {
        debug!("Querying Tor status");
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::GetStatus { reply })
            .map_err(|e| {
                error!(error = %e, "Failed to send GetStatus command");
                P2pError::CommandFailed
            })?;
        let status = listen.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to receive GetStatus reply");
            P2pError::CommandFailed
        })?;

        Ok(status)
    }

    pub fn listen_for_messages(&self, nickname: String) -> Result<(), P2pError> {
        info!(%nickname, "Requesting onion service message listener");
        let nickname = HsNickname::new(nickname).map_err(|e| {
            error!(error = %e, "Invalid onion service nickname");
            P2pError::Internal {
                reason: e.to_string(),
            }
        })?;

        // WARN: I dont know why rustc and clippy are struggling here...

        let conf = OnionServiceConfigBuilder::new()
            .nickname(nickname)
            .build()
            .map_err(|e| {
                error!(error = %e, "Failed to build onion service config");
                P2pError::Internal {
                    reason: e.to_string(),
                }
            })?;
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::ListenForMessages {
                onion_service_conf: conf,
            })
            .map_err(|e| {
                error!(error = %e, "Failed to send ListenForMessages command");
                P2pError::Internal {
                    reason: e.to_string(),
                }
            })?;

        Ok(())
    }

    pub fn next_message(&self) -> Result<Message, P2pError> {
        debug!("Waiting for next incoming message");
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::NextMessage { reply })
            .map_err(|e| {
                error!(error = %e, "Failed to send NextMessage command");
                P2pError::Internal {
                    reason: e.to_string(),
                }
            })?;

        listen.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to receive NextMessage reply");
            P2pError::CommandFailed
        })?
    }

    pub fn send_message(&self, send_to: String, message: Message) -> Result<(), P2pError> {
        let (reply, listen) = oneshot::channel();

        self.engine
            .cmd_tx
            .blocking_send(EngineActions::SendMessage {
                reply,
                recipient: send_to,
                message,
            })
            .map_err(|e| {
                error!(error = %e, "Failed to send SendMessage command");
                P2pError::Internal {
                    reason: e.to_string(),
                }
            })?;

        listen.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to recv SendMessage reply");
            P2pError::CommandFailed
        })?
    }

    pub fn get_onion_address(&self) -> Result<String, P2pError> {
        debug!("Querying onion address");
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::GetOnionAddress { reply })
            .map_err(|e| {
                error!(error = %e, "Failed to send GetOnionAddress command");
                P2pError::CommandFailed
            })?;

        listen.blocking_recv().map_err(|e| {
            error!(error = %e, "Failed to receive GetOnionAddress reply");
            P2pError::CommandFailed
        })?
    }
}
