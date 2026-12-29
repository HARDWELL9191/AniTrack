//! Keys and the encrypted frames of the connection (HomeKit's).

use crate::Result;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::ChaCha20Poly1305;
use hkdf::Hkdf;
use sha2::Sha512;

pub type Key = [u8; 32];

pub fn derive(secret: &[u8], salt: &str, info: &str) -> Key {
    let mut key = [0u8; 32];
    Hkdf::<Sha512>::new(Some(salt.as_bytes()), secret).expand(info.as_bytes(), &mut key).expect("32 bytes is a valid length");
    key
}

fn cipher(key: &Key) -> ChaCha20Poly1305 {
    ChaCha20Poly1305::new_from_slice(key).expect("a 32-byte key")
}

pub fn seal(key: &Key, nonce: [u8; 12], data: &[u8], aad: &[u8]) -> Vec<u8> {
    cipher(key).encrypt(&nonce.into(), Payload { msg: data, aad }).expect("short messages always fit")
}

pub fn open(key: &Key, nonce: [u8; 12], data: &[u8], aad: &[u8]) -> Result<Vec<u8>> {
    cipher(key).decrypt(&nonce.into(), Payload { msg: data, aad }).map_err(|_| "The Apple TV's answer couldn't be decrypted.".into())
}

/// "PS-Msg05" and the like, after four zero bytes.
pub fn named(name: &[u8; 8]) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[4..].copy_from_slice(name);
    nonce
}

/// One direction of an encrypted connection: frames of at most 1024 bytes, counted.
pub struct Sealer { key: Key, count: u64 }
impl Sealer {
    pub fn new(key: Key) -> Self { Self { key, count: 0 } }
    pub fn seal(&mut self, data: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(data.len() + 32);
        for chunk in data.chunks(1024) {
            let length = (chunk.len() as u16).to_le_bytes();
            out.extend_from_slice(&length);
            out.extend(seal(&self.key, named(&self.count.to_le_bytes()), chunk, &length));
            self.count += 1;
        }
        out
    }
}

pub struct Opener { key: Key, count: u64, waiting: Vec<u8> }
impl Opener {
    pub fn new(key: Key) -> Self { Self { key, count: 0, waiting: Vec::new() } }
    /// Takes in what arrived; gives back every complete frame's contents.
    pub fn open(&mut self, data: &[u8]) -> Result<Vec<u8>> {
        self.waiting.extend_from_slice(data);
        let (mut at, mut out) = (0, Vec::new());
        while self.waiting.len() - at >= 2 {
            let length = [self.waiting[at], self.waiting[at + 1]];
            let end = at + 2 + u16::from_le_bytes(length) as usize + 16;
            if self.waiting.len() < end { break; }
            out.extend(open(&self.key, named(&self.count.to_le_bytes()), &self.waiting[at + 2..end], &length)?);
            self.count += 1;
            at = end;
        }
        self.waiting.drain(..at);
        Ok(out)
    }
}
