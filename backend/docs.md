# P2P Backend Documentation

A Rust peer-to-peer messaging backend built on **Tor** (via [Arti](https://gitlab.torproject.org/tpo/core/arti)), **Tokio**, and **UniFFI**. It runs an actor-based networking engine on a dedicated background runtime and exposes a synchronous FFI layer for host applications (e.g., Android/Kotlin).

## Features

- **Embedded Tor client & onion services** via `arti-client` (`tokio`, `rustls`, `onion-service-client`, `onion-service-service`, `static-sqlite`).
- **Dedicated async runtime** managed by an actor loop (`Engine`) on its own OS thread (`p2p_main`) with configurable Tokio worker threads (`p2p_tokio`).
- **Cross-language bindings** via `uniffi` (`0.33.0`) defined in [src/backend.udl](src/backend.udl), with a built-in `uniffi-bindgen` binary.
- **Custom binary message framing** (`MessageV1`) with protocol versioning, flags, payload size limits, and optional onion identity validation.
- **Rolling file logging** via `tracing` and `ltrace`.

## Project Structure

```text
.
├── Cargo.toml            # Package manifest (crate types: lib, cdylib; bin: uniffi-bindgen)
├── build.rs              # Generates UniFFI scaffolding from src/backend.udl
├── uniffi-bindgen.rs     # CLI entrypoint for generating foreign-language bindings
├── README.md             # Quick start: building, UniFFI bindings, and usage
├── docs.md               # Full technical documentation
└── src/
    ├── lib.rs            # Public re-exports and UniFFI scaffolding inclusion
    ├── backend.udl       # UniFFI interface specification
    ├── config.rs         # EngineConfig validation and directory setup
    ├── engine.rs         # Tokio actor loop, Tor lifecycle, onion listener, and sender
    ├── jni.rs            # Blocking P2pEngine facade exposed through UniFFI
    ├── messages.rs       # Message / MessageV1 binary encoder and decoder
    ├── proto.rs          # Compression and encryption hooks (currently stubs)
    ├── errors.rs         # P2pError definitions (via thiserror)
    └── logging.rs        # Rolling file tracing subscriber initialization
```

## API Overview

The public API is exposed via `P2pEngine` in [src/jni.rs](src/jni.rs) and [src/backend.udl](src/backend.udl). Methods communicate with the background actor loop over a bounded `mpsc` channel (capacity `64`) and `oneshot` reply channels (except `listen_for_messages` and `shutdown_runtime`, which only enqueue their command and return).

### `P2pEngine`

| Method | Signature | Description |
| --- | --- | --- |
| `start` | `(threads: u64, state_dir: String, cache_dir: String, log_file: String) -> Result<P2pEngine, P2pError>` | Converts `threads` to `usize`, initializes tracing, validates config, and spawns the actor thread and Tokio runtime. |
| `initialize_tor` | `(&self) -> Result<(), P2pError>` | Bootstraps the embedded Arti Tor client. |
| `exit_tor` | `(&self) -> Result<(), P2pError>` | Drops the active Tor client and resets status to `NotConnected`. |
| `tor_status` | `(&self) -> Result<TorStatus, P2pError>` | Returns the current `TorStatus`. |
| `listen_for_messages` | `(&self, nickname: String) -> Result<(), P2pError>` | Enqueues launching an onion service with the given `HsNickname` and listening for incoming streams. Duplicate requests while a listener is active are ignored. Errors during listener startup (or if Tor is not connected) are forwarded to `next_message`. |
| `next_message` | `(&self) -> Result<Message, P2pError>` | Blocks until the next decoded incoming `Message` (or error) arrives from the active listener. Returns `TorNotConnected` if no listener has been started. |
| `send_message` | `(&self, send_to: String, message: Message) -> Result<(), P2pError>` | Connects to `send_to` over Tor, encodes `message`, writes it to the stream, flushes, and closes the stream. Returns `TorNotConnected` if Tor is not initialized. |
| `shutdown_runtime` | `(&self) -> Result<(), P2pError>` | Enqueues stopping the actor loop, which drops the Tor client and sets status to `NotConnected`. |

> Note: In `src/jni.rs`, command-send failures return `P2pError::CommandFailed` for `shutdown_runtime`, `initialize_tor`, `exit_tor`, and `tor_status`, and `P2pError::Internal` for `listen_for_messages`, `next_message`, and `send_message`. Reply-receive failures return `P2pError::CommandFailed`.

### Configuration Rules

`P2pEngine::start` and `EngineConfig::verify` ([src/config.rs](src/config.rs)) enforce:

- `threads` must fit in platform `usize` and be greater than `0` (otherwise `P2pError::TorConfig`).
- `state_dir` and `cache_dir` are created if they do not exist (I/O failures return `P2pError::TorInit`).
- After canonicalization, `state_dir` and `cache_dir` must point to **different** directories (otherwise `P2pError::TorConfig`).

### Types

#### `TorStatus`

- `NotConnected`
- `Connecting`
- `Connected`
- `Disconnecting`
- `Failed { reason: Option<String> }` (set if the engine worker thread panics)

#### `User`

- `Anonymous`
- `Known { identity: String }`

#### `MessageV1` / `Message`

- `MessageV1 { protocol_version: u8, identity: User, payload: Vec<u8>, is_encrypted: bool, is_compressed: bool }`
- `Message::MessageV1 { message: MessageV1 }`

#### `P2pError`

- With message (`{ message: String }`): `TorInit`, `TorBootstrap`, `Encoding`, `Decoding`, `Network`, `Runtime`, `Internal`, `TorConfig`
- Unit variants: `TorNotConnected`, `AlreadyConnected`, `NotConnected`, `EngineShuttingDown`, `ChannelClosed`, `CommandFailed`

Currently defined but not returned anywhere: `AlreadyConnected`, `NotConnected`, `EngineShuttingDown`.

## Wire Protocol (`MessageV1`)

Implemented in [src/messages.rs](src/messages.rs). Messages use a 7-byte big-endian header followed by an optional identity and the payload:

```text
+---------+-------+----------------+-----------------+--------------------+-----------------+
| Version | Flags | Payload Length | Identity Length | Identity           | Payload         |
| 1 byte  | 1 byte| 4 bytes (BE)   | 1 byte          | 0, 56, or 62 bytes | N bytes         |
+---------+-------+----------------+-----------------+--------------------+-----------------+
```

- **Version**: Must be `1`.
- **Flags**:
  - `1 << 0` (`0x01`): `is_encrypted`
  - `1 << 1` (`0x02`): `is_compressed`
  - `1 << 2` (`0x04`): known user (`User::Known`)
  - All other bits must be `0`.
- **Payload Length**: `u32` big-endian; maximum size is **16 MiB** (`16 * 1024 * 1024` bytes) both before and after compression/decompression.
- **Identity Length / Identity**:
  - For `User::Anonymous`, length must be `0`.
  - For `User::Known`, length must be `56` or `62` bytes (max `62`). Decoded identities are validated as UTF-8.

## Logging

Initialized once per process by `logging::init_tracing` ([src/logging.rs](src/logging.rs)) when `P2pEngine::start` is called (after validating `threads` fits in `usize`, before `EngineConfig::verify`):

- Uses `ltrace::RollingWriter` with `Rotation::Never`, max file size **5 MiB**, and up to **3** files.
- Bare filenames (e.g., `"app.log"`) are normalized to `./app.log` so parent directory creation succeeds.
- Controlled via the `RUST_LOG` environment variable (defaults to `warn`).
- Output includes target and thread names with ANSI colors disabled.

## Current Limitations

- **Encryption & compression are stubs**: `encrypt`, `decrypt`, `compress`, and `decompress` in [src/proto.rs](src/proto.rs) currently return their input unchanged. `compress`/`decompress` are invoked by `MessageV1` when `is_compressed` is set; `encrypt`/`decrypt` are not yet wired into encoding/decoding.
- **`listen_for_messages` feedback**: Because it only enqueues the command, callers cannot tell immediately whether the onion service launched or obtain the generated `.onion` address from the API.
