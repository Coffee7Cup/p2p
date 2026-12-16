use std::convert::TryInto;

#[derive(Debug, Clone)]
pub enum User {
    Anonymous,
    Known(String),
}

#[derive(Debug, Clone)]
pub struct IncomingMessage {
    pub protocol_version: u8,
    pub identity: User,
    pub payload: Vec<u8>,
    pub is_encrypted: bool,
    pub is_compressed: bool,
}

#[derive(Debug, Clone)]
pub struct OutgoingMessage {
    pub protocol_version: u8,
    pub identity: User,
    pub payload: Vec<u8>,
    pub is_encrypted: bool,
    pub is_compressed: bool,
}

#[derive(Debug)]
pub enum ProtocolError {
    InvalidVersion,
    InvalidFlags,
    InvalidLength,
    MessageTooLarge,
    InvalidIdentity,
    UnexpectedEof,
}

const PROTOCOL_VERSION: u8 = 1;

const FLAG_ENCRYPTED: u8  = 1 << 0;
const FLAG_COMPRESSED: u8 = 1 << 1;
const FLAG_KNOWN_USER: u8 = 1 << 2;

const HEADER_SIZE: usize = 7;
const MAX_PAYLOAD_SIZE: usize = 16 * 1024 * 1024;

impl OutgoingMessage {
    pub fn to_v1(&self, buf: &mut Vec<u8>) -> Result<(), ProtocolError> {
        if self.protocol_version != PROTOCOL_VERSION {
            return Err(ProtocolError::InvalidVersion);
        }

        if self.payload.len() > MAX_PAYLOAD_SIZE {
            return Err(ProtocolError::MessageTooLarge);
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
                identity.as_bytes()
            }
        };

        if identity_bytes.len() > u8::MAX as usize {
            return Err(ProtocolError::InvalidIdentity);
        }

        // Protocol version
        buf.push(self.protocol_version);

        // Flags
        buf.push(flags);

        // Payload length (big-endian)
        buf.extend_from_slice(
            &(self.payload.len() as u32).to_be_bytes()
        );

        // Identity length
        buf.push(identity_bytes.len() as u8);

        // Identity
        buf.extend_from_slice(identity_bytes);

        // Payload
        buf.extend_from_slice(&self.payload);

        Ok(())
    }
}

impl IncomingMessage {
    pub fn parse(buf: Vec<u8>) -> Result<Self, ProtocolError> {
        if buf.len() < HEADER_SIZE {
            return Err(ProtocolError::UnexpectedEof);
        }

        let protocol_version = buf[0];

        if protocol_version != PROTOCOL_VERSION {
            return Err(ProtocolError::InvalidVersion);
        }

        let flags = buf[1];

        // Reject unknown flags
        if flags & !0b0000_0111 != 0 {
            return Err(ProtocolError::InvalidFlags);
        }

        let is_encrypted = flags & FLAG_ENCRYPTED != 0;
        let is_compressed = flags & FLAG_COMPRESSED != 0;
        let is_known_user = flags & FLAG_KNOWN_USER != 0;

        let payload_length = u32::from_be_bytes(
            buf[2..6].try_into().unwrap()
        ) as usize;

        if payload_length > MAX_PAYLOAD_SIZE {
            return Err(ProtocolError::MessageTooLarge);
        }

        let identity_length = buf[6] as usize;

        let expected_length = HEADER_SIZE
            .checked_add(identity_length)
            .and_then(|n| n.checked_add(payload_length))
            .ok_or(ProtocolError::InvalidLength)?;

        if buf.len() != expected_length {
            return Err(ProtocolError::InvalidLength);
        }

        let identity_end = HEADER_SIZE + identity_length;

        let identity = if is_known_user {
            if identity_length == 0 {
                return Err(ProtocolError::InvalidIdentity);
            }

            let identity_string = std::str::from_utf8(
                &buf[HEADER_SIZE..identity_end]
            ).map_err(|_| ProtocolError::InvalidIdentity)?;

            User::Known(identity_string.to_string())
        } else {
            if identity_length != 0 {
                return Err(ProtocolError::InvalidIdentity);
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

