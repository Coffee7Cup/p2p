use thiserror::Error;

#[derive(Debug, Error)]
pub enum P2pError {
    #[error("Tor initialization failed: {0}")]
    TorInit(String),

    #[error("Tor bootstrap failed: {0}")]
    TorBootstrap(String),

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

    #[error("Message encoding failed: {0}")]
    Encoding(String),

    #[error("Message decoding failed: {0}")]
    Decoding(String),

    #[error("Network operation failed: {0}")]
    Network(String),

    #[error("Runtime initialization failed: {0}")]
    Runtime(#[from] std::io::Error),

    #[error("Internal engine error: {0}")]
    Internal(String),

    #[error("Invalid config: {0}")]
    TorConfig(String),

    #[error("Error while preparing data: {0}")]
    ForwardDataTransformation(String),

    #[error("Error while extratracting data: {0}")]
    BackwardDataTransformation(String),

    #[error("Protocol configuration error: {0}")]
    ProtocolConfigError(String),
}
