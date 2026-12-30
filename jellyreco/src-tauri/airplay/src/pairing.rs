//! Pairing with the PIN the TV shows (SRP), and proving it again on every connection.

use crate::crypto::{derive, named, open, seal, Key};
use crate::wire::{connect, exchange, tag, tlv, untlv};
use crate::Result;
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use num_bigint::BigUint;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha512};
use std::collections::BTreeMap;
use std::net::{SocketAddr, TcpStream};
use x25519_dalek::{PublicKey, StaticSecret};

/// What stays on this PC after pairing (kept encrypted by the app).
#[derive(Clone, Serialize, Deserialize, PartialEq, Debug)]
pub struct Credentials {
    pub client_id: String,
    pub client_key: Key,
    pub server_id: String,
    pub server_key: Key,
}

/// RFC 5054's 3072-bit group, generator 5.
const PRIME: &str = "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF";
pub const USER: &str = "Pair-Setup";

pub fn prime() -> BigUint { BigUint::parse_bytes(PRIME.as_bytes(), 16).expect("a constant") }
pub fn pad(n: &BigUint) -> Vec<u8> {
    let bytes = n.to_bytes_be();
    let mut out = vec![0; 384usize.saturating_sub(bytes.len())];
    out.extend(bytes);
    out
}
pub fn hash(parts: &[&[u8]]) -> Vec<u8> {
    let mut h = Sha512::new();
    for p in parts { h.update(p); }
    h.finalize().to_vec()
}
pub fn number(parts: &[&[u8]]) -> BigUint { BigUint::from_bytes_be(&hash(parts)) }
/// The client's proof that it knows the PIN.
pub fn proof(salt: &[u8], a: &[u8], b: &[u8], key: &[u8]) -> Vec<u8> {
    let mix: Vec<u8> = hash(&[&pad(&prime())]).iter().zip(hash(&[&[5]])).map(|(x, y)| x ^ y).collect();
    hash(&[&mix, &hash(&[USER.as_bytes()]), salt, a, b, key])
}

struct Srp { public: Vec<u8>, proof: Vec<u8>, key: Vec<u8> }

fn srp(pin: &str, salt: &[u8], server: &[u8], secret: Key) -> Result<Srp> {
    let (n, g) = (prime(), BigUint::from(5u8));
    let b = BigUint::from_bytes_be(server);
    if &b % &n == BigUint::ZERO { return Err("The Apple TV's pairing answer isn't valid.".into()); }
    let secret = BigUint::from_bytes_be(&secret);
    let (public, server) = (pad(&g.modpow(&secret, &n)), pad(&b));
    let k = number(&[&pad(&n), &pad(&g)]);
    let u = number(&[&public, &server]);
    let x = number(&[salt, &hash(&[format!("{USER}:{pin}").as_bytes()])]);
    let gx = (k * g.modpow(&x, &n)) % &n;
    let shared = ((b % &n) + &n - gx).modpow(&(secret + u * x), &n);
    let key = hash(&[&pad(&shared)]);
    Ok(Srp { proof: proof(salt, &public, &server, &key), public, key })
}

fn need<'a>(answer: &'a BTreeMap<u8, Vec<u8>>, tag: u8) -> Result<&'a [u8]> {
    if let Some(code) = answer.get(&tag::ERROR).and_then(|e| e.first()) {
        return Err(match code {
            2 => "That PIN isn't right. Try again.".into(),
            3 | 5 => "Too many tries. Wait a while and try again.".into(),
            _ => format!("The Apple TV refused the pairing ({code})."),
        });
    }
    answer.get(&tag).map(Vec::as_slice).ok_or_else(|| "The Apple TV's pairing answer isn't complete.".into())
}

fn key(bytes: &[u8]) -> Result<Key> { bytes.try_into().map_err(|_| "The Apple TV's key isn't valid.".to_string()) }
fn check(key: &Key, message: &[u8], signature: &[u8]) -> Result<()> {
    let bad = |_| crate::PAIR_AGAIN.to_string();
    VerifyingKey::from_bytes(key).map_err(bad)?.verify(message, &Signature::from_slice(signature).map_err(bad)?).map_err(bad)
}

/// A pairing in progress: the TV is showing its PIN.
pub struct Pairing { stream: TcpStream, address: SocketAddr }

impl Pairing {
    pub fn start(address: SocketAddr) -> Result<Pairing> {
        let mut stream = connect(address)?;
        exchange(&mut stream, address, "/pair-pin-start", &[])?;
        Ok(Pairing { stream, address })
    }

    fn step(&mut self, body: &[(u8, &[u8])]) -> Result<BTreeMap<u8, Vec<u8>>> {
        untlv(&exchange(&mut self.stream, self.address, "/pair-setup", &tlv(body))?.body)
    }

    pub fn finish(mut self, pin: &str) -> Result<Credentials> {
        let hello = self.step(&[(tag::METHOD, &[0]), (tag::STATE, &[1])])?;
        let srp = srp(pin.trim(), need(&hello, tag::SALT)?, need(&hello, tag::PUBLIC_KEY)?, rand::random())?;
        let answer = self.step(&[(tag::STATE, &[3]), (tag::PUBLIC_KEY, &srp.public), (tag::PROOF, &srp.proof)])?;
        if need(&answer, tag::PROOF)? != hash(&[&srp.public, &srp.proof, &srp.key]) { return Err("The Apple TV couldn't prove who it is.".into()); }

        let mine = SigningKey::from_bytes(&rand::random());
        let client_id = crate::session::uuid();
        let public = mine.verifying_key().to_bytes();
        let signed = [&derive(&srp.key, "Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info")[..], client_id.as_bytes(), &public].concat();
        let secret = derive(&srp.key, "Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info");
        let me = tlv(&[(tag::IDENTIFIER, client_id.as_bytes()), (tag::PUBLIC_KEY, &public), (tag::SIGNATURE, &mine.sign(&signed).to_bytes())]);
        let answer = self.step(&[(tag::STATE, &[5]), (tag::ENCRYPTED, &seal(&secret, named(b"PS-Msg05"), &me, &[]))])?;

        let tv = untlv(&open(&secret, named(b"PS-Msg06"), need(&answer, tag::ENCRYPTED)?, &[])?)?;
        let (id, server_key) = (need(&tv, tag::IDENTIFIER)?, key(need(&tv, tag::PUBLIC_KEY)?)?);
        let signed = [&derive(&srp.key, "Pair-Setup-Accessory-Sign-Salt", "Pair-Setup-Accessory-Sign-Info")[..], id, &server_key].concat();
        check(&server_key, &signed, need(&tv, tag::SIGNATURE)?)?;
        Ok(Credentials { client_id, client_key: mine.to_bytes(), server_id: String::from_utf8_lossy(id).into_owned(), server_key })
    }
}

/// Proves the pairing on a new connection; gives the secret its keys come from.
pub fn verify(stream: &mut TcpStream, address: SocketAddr, credentials: &Credentials) -> Result<Key> {
    let secret = StaticSecret::from(rand::random::<Key>());
    let public = PublicKey::from(&secret).to_bytes();
    let answer = untlv(&exchange(stream, address, "/pair-verify", &tlv(&[(tag::STATE, &[1]), (tag::PUBLIC_KEY, &public)]))?.body)?;
    if answer.contains_key(&tag::ERROR) { return Err(crate::wire::refusal(470)); }
    let theirs = key(need(&answer, tag::PUBLIC_KEY)?)?;
    let shared = secret.diffie_hellman(&PublicKey::from(theirs)).to_bytes();
    let session = derive(&shared, "Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info");
    let tv = untlv(&open(&session, named(b"PV-Msg02"), need(&answer, tag::ENCRYPTED)?, &[])?)?;
    let id = need(&tv, tag::IDENTIFIER)?;
    check(&credentials.server_key, &[&theirs[..], id, &public].concat(), need(&tv, tag::SIGNATURE)?)?;
    if id != credentials.server_id.as_bytes() { return Err(crate::PAIR_AGAIN.into()); }

    let mine = SigningKey::from_bytes(&credentials.client_key);
    let signature = mine.sign(&[&public[..], credentials.client_id.as_bytes(), &theirs].concat()).to_bytes();
    let me = tlv(&[(tag::IDENTIFIER, credentials.client_id.as_bytes()), (tag::SIGNATURE, &signature)]);
    let answer = untlv(&exchange(stream, address, "/pair-verify", &tlv(&[(tag::STATE, &[3]), (tag::ENCRYPTED, &seal(&session, named(b"PV-Msg03"), &me, &[]))]))?.body)?;
    if answer.get(&tag::ERROR).is_some_and(|e| e.first() != Some(&0)) { return Err(crate::wire::refusal(470)); }
    if need(&answer, tag::STATE)? != [4] { return Err("The Apple TV's answer isn't what was expected.".into()); }
    Ok(shared)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The other side of the exchange (RFC 5054), with its own arithmetic: both have to end up with the same key.
    #[test]
    fn both_sides_agree_on_the_key_only_with_the_right_pin() {
        let (n, g, salt) = (prime(), BigUint::from(5u8), [7u8; 16]);
        assert_eq!(n.bits(), 3072);
        let x = number(&[&salt, &hash(&[b"Pair-Setup:4821"])]);
        let (v, b) = (g.modpow(&x, &n), BigUint::from_bytes_be(&[9u8; 32]));
        let k = number(&[&pad(&n), &pad(&g)]);
        let public = pad(&((&k * &v + g.modpow(&b, &n)) % &n));
        for (pin, right) in [("4821", true), ("4822", false)] {
            let us = srp(pin, &salt, &public, [3u8; 32]).unwrap();
            let u = number(&[&us.public, &public]);
            let theirs = hash(&[&pad(&(BigUint::from_bytes_be(&us.public) * v.modpow(&u, &n)).modpow(&b, &n))]);
            assert_eq!(theirs == us.key, right, "{pin}");
            assert_eq!(proof(&salt, &us.public, &public, &theirs) == us.proof, right, "{pin}");
        }
        assert!(srp("4821", &salt, &pad(&n), [3u8; 32]).is_err(), "a key of zero isn't accepted");
    }
}
