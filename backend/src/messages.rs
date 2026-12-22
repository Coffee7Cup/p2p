use crate::errors::P2pError;
use crate::proto::{compress, decompress};
use std::convert::TryInto;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum User {
    Anonymous,
    Known { identity: String },
}

#[derive(Debug, Clone)]
pub struct MessageV1 {
    pub protocol_version: u8,
    pub identity: User,
    pub payload: Vec<u8>,
    pub is_encrypted: bool,
    pub is_compressed: bool,
}

#[derive(Debug, Clone)]
pub enum Message {
    MessageV1 { message: MessageV1 },
}

const PROTOCOL_VERSION: u8 = 1;

const FLAG_ENCRYPTED: u8 = 1 << 0;
const FLAG_COMPRESSED: u8 = 1 << 1;
const FLAG_KNOWN_USER: u8 = 1 << 2;

const VALID_FLAGS: u8 = FLAG_ENCRYPTED | FLAG_COMPRESSED | FLAG_KNOWN_USER;

const HEADER_SIZE: usize = 7;

const MAX_PAYLOAD_SIZE: usize = 16 * 1024 * 1024;
const MAX_IDENTITY_SIZE: usize = 62;

impl Message {
    pub fn encode(self) -> Result<Vec<u8>, P2pError> {
        match self {
            Message::MessageV1 { message } => message.encode(),
        }
    }

    pub fn decode(buf: &[u8]) -> Result<Self, P2pError> {
        if buf.is_empty() {
            return Err(P2pError::Decoding {
                message: "Empty message".into(),
            });
        }

        match buf[0] {
            1 => Ok(Self::MessageV1 {
                message: MessageV1::decode(buf)?,
            }),

            _ => Err(P2pError::Decoding {
                message: "Unsupported protocol version".into(),
            }),
        }
    }
}

impl MessageV1 {
    pub fn encode(mut self) -> Result<Vec<u8>, P2pError> {
        if self.protocol_version != PROTOCOL_VERSION {
            return Err(P2pError::Encoding {
                message: "Unsupported protocol version".into(),
            });
        }

        if self.payload.len() > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Encoding {
                message: "Payload exceeds maximum size".into(),
            });
        }

        // Compress payload before serialization.
        if self.is_compressed {
            self.payload = compress(self.payload)?
        }

        if self.payload.len() > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Encoding {
                message: "Encoded payload exceeds maximum size".into(),
            });
        }

        let mut flags = 0u8;

        if self.is_encrypted {
            flags |= FLAG_ENCRYPTED;
        }

        if self.is_compressed {
            flags |= FLAG_COMPRESSED;
        }

        let identity_bytes: &[u8] = match &self.identity {
            User::Anonymous => &[],

            User::Known { identity } => {
                flags |= FLAG_KNOWN_USER;

                if identity.len() != 56 && identity.len() != 62 {
                    return Err(P2pError::Encoding {
                        message: "Invalid onion identity length".into(),
                    });
                }

                identity.as_bytes()
            }
        };

        if identity_bytes.len() > MAX_IDENTITY_SIZE {
            return Err(P2pError::Encoding {
                message: "Identity exceeds maximum size".into(),
            });
        }

        let payload_length = u32::try_from(self.payload.len()).map_err(|_| P2pError::Encoding {
            message: "Payload length overflow".into(),
        })?;

        let mut buf = Vec::with_capacity(HEADER_SIZE + identity_bytes.len() + self.payload.len());

        buf.push(self.protocol_version);
        buf.push(flags);

        buf.extend_from_slice(&payload_length.to_be_bytes());

        buf.push(identity_bytes.len() as u8);

        buf.extend_from_slice(identity_bytes);
        buf.extend_from_slice(&self.payload);

        Ok(buf)
    }

    pub fn decode(buf: &[u8]) -> Result<Self, P2pError> {
        if buf.len() < HEADER_SIZE {
            return Err(P2pError::Decoding {
                message: "Incomplete message header".into(),
            });
        }

        let protocol_version = buf[0];

        if protocol_version != PROTOCOL_VERSION {
            return Err(P2pError::Decoding {
                message: "Unsupported protocol version".into(),
            });
        }

        let flags = buf[1];

        if flags & !VALID_FLAGS != 0 {
            return Err(P2pError::Decoding {
                message: "Unknown message flags".into(),
            });
        }

        let is_encrypted = flags & FLAG_ENCRYPTED != 0;
        let is_compressed = flags & FLAG_COMPRESSED != 0;
        let is_known_user = flags & FLAG_KNOWN_USER != 0;

        let payload_length = u32::from_be_bytes(
            buf[2..6].try_into().map_err(|_| P2pError::Decoding {
                message: "Invalid payload length".into(),
            })?,
        ) as usize;

        if payload_length > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Decoding {
                message: "Payload exceeds maximum size".into(),
            });
        }

        let identity_length = buf[6] as usize;

        if identity_length > MAX_IDENTITY_SIZE {
            return Err(P2pError::Decoding {
                message: "Identity exceeds maximum size".into(),
            });
        }

        let expected_length = HEADER_SIZE
            .checked_add(identity_length)
            .and_then(|n| n.checked_add(payload_length))
            .ok_or_else(|| P2pError::Decoding {
                message: "Invalid message length".into(),
            })?;

        if buf.len() != expected_length {
            return Err(P2pError::Decoding {
                message: "Message length mismatch".into(),
            });
        }

        let identity_end = HEADER_SIZE + identity_length;

        let identity = if is_known_user {
            if identity_length != 56 && identity_length != 62 {
                return Err(P2pError::Decoding {
                    message: "Invalid onion identity length".into(),
                });
            }

            let identity =
                std::str::from_utf8(&buf[HEADER_SIZE..identity_end]).map_err(|_| {
                    P2pError::Decoding {
                        message: "Identity is not valid UTF-8".into(),
                    }
                })?;

            User::Known {
                identity: identity.to_string(),
            }
        } else {
            if identity_length != 0 {
                return Err(P2pError::Decoding {
                    message: "Anonymous identity must be empty".into(),
                });
            }

            User::Anonymous
        };

        let encoded_payload = &buf[identity_end..];

        // Decompress after parsing the frame.
        let payload = if is_compressed {
            decompress(encoded_payload.to_vec())?
        } else {
            encoded_payload.to_vec()
        };

        if payload.len() > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Decoding {
                message: "Decompressed payload exceeds maximum size".into(),
            });
        }

        Ok(Self {
            protocol_version,
            identity,
            payload,
            is_encrypted,
            is_compressed,
        })
    }
}
