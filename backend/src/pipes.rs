
use crate::proto::Pipe;
use crate::errors::P2pError;
pub struct SimplePipe;

impl Pipe for SimplePipe {
    fn forward(&self, buf: Vec<u8>) -> Result<Vec<u8>, P2pError> {
        Ok(buf)
    }

    fn backward(&self, buf: Vec<u8>) -> Result<Vec<u8>, P2pError> {
        Ok(buf)
    }

}

impl SimplePipe {
    pub fn new() -> Self {
        Self{}
    }
}
