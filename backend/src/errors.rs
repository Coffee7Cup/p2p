use thiserror::Error;

#[derive(Debug, Error)]
pub enum P2pError {
    #[error("Tor initialization failed: {reason}")]
    TorInit { reason: String },

    #[error("Tor bootstrap failed: {reason}")]
    TorBootstrap { reason: String },

    #[error("Tor is not connected")]
    TorNotConnected,

    #[error("Tor is already running")]
    AlreadyConnected,

    #[error("Tor is not running")]
    NotConnected,

    #[error("Engine is shutting down")]
    EngineShuttingDown,

    #[error("Channel closed")]
    ChannelClosed,

    #[error("Message encoding failed: {reason}")]
    Encoding { reason: String },

    #[error("Message decoding failed: {reason}")]
    Decoding { reason: String },

    #[error("Network operation failed: {reason}")]
    Network { reason: String },

    #[error("Runtime initialization failed: {reason}")]
    Runtime { reason: String },

    #[error("Internal engine error: {reason}")]
    Internal { reason: String },

    #[error("Invalid config: {reason}")]
    TorConfig { reason: String },

    #[error("Command Failed")]
    CommandFailed,
}
