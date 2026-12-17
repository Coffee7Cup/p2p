//TODO: build a object that tsked the function that need to be executed in order, take the &mut Vec<u8> and
//changes it.

use crate::errors::P2pError;

// trait Pipe<I, O> {
//     fn convert(&self, buf: Vec<I>) -> Result<O, P2pError>;
// }
//
// struct PipeLine<I, O> {
//     pipeline: Vec<Box<dyn Pipe<I, O>>>
// }
//
//
pub trait Pipe {
    fn forward(&self, buf: Vec<u8>) -> Result<Vec<u8>, P2pError>;
    fn backward(&self, buf: Vec<u8>) -> Result<Vec<u8>, P2pError>;
}

pub struct PipeLine {
    layers: Vec<Box<dyn Pipe>>,
}

impl PipeLine {
    pub fn new() -> Self {
        Self { layers: Vec::new() }
    }

    pub fn add(&mut self, obj: impl Pipe + 'static) {
        self.layers.push(Box::new(obj));
    }

    fn add_multiple(&mut self, objs: Vec<impl Pipe + 'static>) {
        let mut layers: Vec<Box<dyn Pipe>> = objs
            .into_iter()
            .map(|obj| Box::new(obj) as Box<dyn Pipe>)
            .collect();

        self.layers.append(&mut layers);
    }

    fn execute(&self, mut buf: Vec<u8>) -> Result<Vec<u8>, P2pError> {
        for layer in &self.layers {
            buf = layer.forward(buf)?;
        }

        Ok(buf)
    }
}

pub fn encrypt(data: Vec<u8>) -> Result<Vec<u8>, P2pError> {
    Ok(data)
}

pub fn decrypt(data: Vec<u8>) -> Result<Vec<u8>, P2pError> {
    Ok(data)
}

pub fn compress(data: Vec<u8>) -> Result<Vec<u8>, P2pError> {
    Ok(data)
}

pub fn decompress(data: Vec<u8>) -> Result<Vec<u8>, P2pError> {
    Ok(data)
}
