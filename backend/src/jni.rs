use std::path::PathBuf;

use tokio::sync::{mpsc, oneshot};
use tor_hsservice::HsNickname;

use crate::{
    config::EngineConfig,
    engine::{Engine, EngineActions, TorStatus},
    errors::P2pError,
    messages::Message,
};

use arti_client::config::onion_service::OnionServiceConfigBuilder;

// TODO: Is ARC required ?
struct P2pEngine {
    engine: Engine,
    sender: mpsc::Sender<Result<Message, P2pError>>,
    reciever: mpsc::Receiver<Result<Message, P2pError>>,
}

impl P2pEngine {
    pub fn start(
        threads: usize,
        state_dir: impl Into<PathBuf>,
        cache_dir: impl Into<PathBuf>,
    ) -> Result<Self, P2pError> {
        let config = EngineConfig::new(threads, state_dir, cache_dir);

        let engine = Engine::new(config)?;
        let (sender, reciever) = mpsc::channel(64);

        Ok(Self {
            engine,
            sender,
            reciever,
        })
    }

    pub fn shutdown_runtime(&mut self) -> Result<(), P2pError> {
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::Shutdown)
            .map_err(|e| P2pError::CommandFailed)?;

        Ok(())
    }

    pub fn initialize_tor(&self) -> Result<(), P2pError> {
        let (reply_tx, reply_rx) = oneshot::channel();

        self.engine
            .cmd_tx
            .blocking_send(EngineActions::TorInit { reply: reply_tx })
            .map_err(|e| P2pError::CommandFailed)?;

        reply_rx
            .blocking_recv()
            .map_err(|e| P2pError::CommandFailed)?
    }

    pub fn exit_tor(&self) -> Result<(), P2pError> {
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::TorExit { reply })
            .map_err(|e| P2pError::CommandFailed);

        listen
            .blocking_recv()
            .map_err(|e| P2pError::CommandFailed)?
    }

    pub fn tor_status(&self) -> Result<TorStatus, P2pError> {
        let (reply, listen) = oneshot::channel();
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::GetStatus { reply })
            .map_err(|e| P2pError::CommandFailed)?;
        let status = listen
            .blocking_recv()
            .map_err(|e| P2pError::CommandFailed)?;

        Ok(status)
    }

    pub fn listen_for_messages(&self, nickname: String) -> Result<(), P2pError> {
        let nickname = HsNickname::new(nickname).map_err(|e| P2pError::Internal(e.to_string()))?;

        // WARN: I dont know why rustc and clippy are struggling here... 

        let conf = OnionServiceConfigBuilder::new().nickname(nickname).build().map_err(|e| P2pError::Internal(e.to_string()))?;
        self.engine
            .cmd_tx
            .blocking_send(EngineActions::ListenForMessages {
                onion_service_conf: conf,
            });

        Ok(())
    }

    pub fn next_message(&self) -> Result<Message, P2pError> {
        let (reply, listen) = oneshot::channel();
        self.engine.cmd_tx.blocking_send(EngineActions::NextMessage { reply });

        listen.blocking_recv().map_err(|e| P2pError::CommandFailed)?
    }
}
