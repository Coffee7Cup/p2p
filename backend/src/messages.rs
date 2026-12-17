use crate::errors::P2pError;
use std::convert::TryInto;

// WARN: Encription and compression flags do nothing add this features in v2

#[derive(Debug, Clone)]
pub enum User {
    Anonymous,
    Known(String),
}

#[derive(Debug)]
pub struct Message {
    pub protocol_version: u8,
    pub identity: User,
    pub payload: Vec<u8>,
    pub is_encrypted: bool,
    pub is_compressed: bool,
}

const PROTOCOL_VERSION: u8 = 1;

const FLAG_ENCRYPTED: u8 = 1 << 0;
const FLAG_COMPRESSED: u8 = 1 << 1;
const FLAG_KNOWN_USER: u8 = 1 << 2;

const HEADER_SIZE: usize = 7;
const MAX_PAYLOAD_SIZE: usize = 16 * 1024 * 1024;
const MAX_IDENTITY_SIZE: usize = 62;

impl Message {
    pub fn new_default(payload: String) -> Self {
        Message {
            protocol_version: 1,
            identity: User::Anonymous,
            payload: payload.as_bytes().to_vec(),
            is_encrypted: true,
            is_compressed: true,
        }
    }

    pub fn encode(&self) -> Result<Vec<u8>, P2pError> {
        if self.protocol_version != PROTOCOL_VERSION {
            return Err(P2pError::Encoding("Unsupported protocol version".into()));
        }

        if self.payload.len() > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Encoding("Payload exceeds maximum size".into()));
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
            User::Known(identity) => {
                flags |= FLAG_KNOWN_USER;

                // The 56 when we have just {base64} and 62 ehrn we have {base64}.onion
                if identity.len() != 56 && identity.len() != 62 {
                    return Err(P2pError::Encoding("Invalid onion identity length".into()));
                }

                identity.as_bytes()
            }
        };

        if identity_bytes.len() > MAX_IDENTITY_SIZE {
            return Err(P2pError::Encoding("Identity exceeds maximum size".into()));
        }

        let mut buf = Vec::with_capacity(HEADER_SIZE + identity_bytes.len() + self.payload.len());

        // Protocol version
        buf.push(self.protocol_version);

        // Flags
        buf.push(flags);

        // Payload length (big-endian)
        buf.extend_from_slice(&(self.payload.len() as u32).to_be_bytes());

        // Identity length
        buf.push(identity_bytes.len() as u8);

        // Identity
        buf.extend_from_slice(identity_bytes);

        // Payload
        buf.extend_from_slice(&self.payload);

        Ok(buf)
    }

    pub fn decode(buf: &[u8]) -> Result<Self, P2pError> {
        if buf.len() < HEADER_SIZE {
            return Err(P2pError::Decoding("Incomplete message header".into()));
        }

        let protocol_version = buf[0];

        if protocol_version != PROTOCOL_VERSION {
            return Err(P2pError::Decoding("Unsupported protocol version".into()));
        }

        let flags = buf[1];

        if flags & !0b0000_0111 != 0 {
            return Err(P2pError::Decoding("Unknown message flags".into()));
        }

        let is_encrypted = flags & FLAG_ENCRYPTED != 0;
        let is_compressed = flags & FLAG_COMPRESSED != 0;
        let is_known_user = flags & FLAG_KNOWN_USER != 0;

        let payload_length = u32::from_be_bytes(
            buf[2..6]
                .try_into()
                .map_err(|_| P2pError::Decoding("Invalid payload length".into()))?,
        ) as usize;

        if payload_length > MAX_PAYLOAD_SIZE {
            return Err(P2pError::Decoding("Payload exceeds maximum size".into()));
        }

        let identity_length = buf[6] as usize;

        if identity_length > MAX_IDENTITY_SIZE {
            return Err(P2pError::Decoding("Identity exceeds maximum size".into()));
        }

        let expected_length = HEADER_SIZE
            .checked_add(identity_length)
            .and_then(|n| n.checked_add(payload_length))
            .ok_or_else(|| P2pError::Decoding("Invalid message length".into()))?;

        if buf.len() != expected_length {
            return Err(P2pError::Decoding("Message length mismatch".into()));
        }

        let identity_end = HEADER_SIZE + identity_length;

        let identity = if is_known_user {
            if identity_length != 56 && identity_length != 62 {
                return Err(P2pError::Decoding("Invalid onion identity length".into()));
            }

            let identity = std::str::from_utf8(&buf[HEADER_SIZE..identity_end])
                .map_err(|_| P2pError::Decoding("Identity is not valid UTF-8".into()))?;

            User::Known(identity.to_string())
        } else {
            if identity_length != 0 {
                return Err(P2pError::Decoding(
                    "Anonymous identity must be empty".into(),
                ));
            }

            User::Anonymous
        };

        let payload = buf[identity_end..].to_vec();

        Ok(Self {
            protocol_version,
            identity,
            payload,
            is_encrypted,
            is_compressed,
        })
    }
}
