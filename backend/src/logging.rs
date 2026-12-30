use std::{
    path::{Path, PathBuf},
    sync::{Mutex, OnceLock},
};

use ltrace::{RollingWriter, Rotation};
use tracing_subscriber::EnvFilter;

use crate::errors::P2pError;

const MAX_LOG_FILE_SIZE: u64 = 5 * 1024 * 1024;

const MAX_LOG_FILES: usize = 3;

static TRACING_INIT: OnceLock<()> = OnceLock::new();

// WARN: Log messages are messey as fuck. try to fix them.

pub fn init_tracing(log_file: impl Into<PathBuf>) -> Result<(), P2pError> {
    if TRACING_INIT.get().is_some() {
        return Ok(());
    }

    let path = normalize_log_path(log_file.into());
    let writer = RollingWriter::builder(path)
        .rotation(Rotation::Never)
        .max_file_size(MAX_LOG_FILE_SIZE)
        .max_files(MAX_LOG_FILES)
        .build()
        .map_err(|e| P2pError::Runtime {
            reason: e.to_string(),
        })?;

    let filter = EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("debug"));

    match tracing_subscriber::fmt()
        .with_env_filter(filter)
        .with_ansi(false)
        .with_target(true)
        .with_thread_names(true)
        .with_writer(Mutex::new(writer))
        .try_init()
    {
        Ok(()) => {
            let _ = TRACING_INIT.set(());
        }
        Err(err) => {
            let _ = TRACING_INIT.set(());
            tracing::warn!(error = %err, "Tracing subscriber was already initialized");
        }
    }

    Ok(())
}

/// Ensures bare filenames (e.g. `"app.log"`) have a non-empty parent directory,
/// since `ltrace::RollingWriterBuilder::build` passes `path.parent()` directly
/// to `std::fs::create_dir_all`.
fn normalize_log_path(path: PathBuf) -> PathBuf {
    if path.parent().is_some_and(|p| p.as_os_str().is_empty()) {
        Path::new(".").join(path)
    } else {
        path
    }
}
