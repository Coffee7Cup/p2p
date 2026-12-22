use std::path::PathBuf;

use crate::errors::P2pError;

#[derive(Debug)]
pub struct EngineConfig {
    pub threads: usize,
    pub state_dir: PathBuf,
    pub cache_dir: PathBuf,
}

impl EngineConfig {
    pub fn new(trds: usize, state_dir: impl Into<PathBuf>, cache_dir: impl Into<PathBuf>) -> Self {
        Self {
            state_dir: state_dir.into(),
            cache_dir: cache_dir.into(),
            threads: trds,
        }
    }
    pub fn verify(&self) -> Result<(), P2pError> {
        if self.threads == 0 {
            return Err(P2pError::TorConfig {
                message: "0 is not the valid no of threads".to_string(),
            });
        }

        std::fs::create_dir_all(&self.state_dir).map_err(|e| P2pError::TorInit {
            message: e.to_string(),
        })?;
        std::fs::create_dir_all(&self.cache_dir).map_err(|e| P2pError::TorInit {
            message: e.to_string(),
        })?;

        let state = std::fs::canonicalize(&self.state_dir).map_err(|e| P2pError::TorInit {
            message: e.to_string(),
        })?;
        let cache = std::fs::canonicalize(&self.cache_dir).map_err(|e| P2pError::TorInit {
            message: e.to_string(),
        })?;

        if state == cache {
            return Err(P2pError::TorConfig {
                message: "State and cache directories must be different".into(),
            });
        }

        Ok(())
    }
}
