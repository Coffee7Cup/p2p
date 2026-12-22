use thiserror::Error;

#[derive(Debug, Error)]
pub enum P2pError {
    #[error("Tor initialization failed: {message}")]
    TorInit { message: String },

    #[error("Tor bootstrap failed: {message}")]
    TorBootstrap { message: String },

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

    #[error("Message encoding failed: {message}")]
    Encoding { message: String },

    #[error("Message decoding failed: {message}")]
    Decoding { message: String },

    #[error("Network operation failed: {message}")]
    Network { message: String },

    #[error("Runtime initialization failed: {message}")]
    Runtime { message: String },

    #[error("Internal engine error: {message}")]
    Internal { message: String },

    #[error("Invalid config: {message}")]
    TorConfig { message: String },

    #[error("Command Failed")]
    CommandFailed,
}
