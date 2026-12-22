# P2P Backend

Tor-based peer-to-peer messaging backend in Rust, exposed to host apps (e.g., Android/Kotlin) via UniFFI. For architecture, API reference, wire protocol, and limitations, see [docs.md](docs.md).

## Prerequisites

- **Rust** toolchain supporting **Edition 2024**
- Standard C build toolchain (required by `arti-client` with `static-sqlite`)

## Building

```bash
cargo build
# or for release:
cargo build --release
```

This produces both `lib` and `cdylib` artifacts.

## Generating UniFFI Bindings

Run the bundled `uniffi-bindgen` binary ([uniffi-bindgen.rs](uniffi-bindgen.rs)) against [src/backend.udl](src/backend.udl):

```bash
cargo run --bin uniffi-bindgen -- generate src/backend.udl --language kotlin --out-dir out/uniffi
```

Kotlin bindings are written to `out/uniffi/uniffi/backend/backend.kt` (package `uniffi.backend`). Replace `--language kotlin` with another UniFFI-supported target (e.g., `swift`, `python`, `ruby`) as needed. Re-run this command whenever `src/backend.udl` changes.

## Basic Usage (Kotlin)

```kotlin
import uniffi.backend.*

val engine = P2pEngine.start(
    threads = 2uL,
    stateDir = "/path/to/tor/state", // must differ from cacheDir
    cacheDir = "/path/to/tor/cache",
    logFile = "/path/to/logs/app.log",
)

engine.initializeTor()
engine.listenForMessages("my-service")

val msg = Message.MessageV1(
    MessageV1(
        protocolVersion = 1u,
        identity = User.Anonymous,
        payload = "hello".toByteArray(),
        isEncrypted = false,
        isCompressed = false,
    )
)
engine.sendMessage("peer-address.onion:80", msg)

val incoming = engine.nextMessage() // blocks until a message arrives
engine.shutdownRuntime()
```

Note: `P2pEngine` methods are blocking — call them off the UI/main thread. See [docs.md](docs.md) for configuration rules, error handling, and current limitations.
