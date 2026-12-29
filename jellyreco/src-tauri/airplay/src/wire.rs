//! What goes over the connection: HomeKit's tag-length-value lists and HTTP-like messages.

use crate::{text, Result};
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::time::{Duration, Instant};

pub mod tag {
    pub const METHOD: u8 = 0;
    pub const IDENTIFIER: u8 = 1;
    pub const SALT: u8 = 2;
    pub const PUBLIC_KEY: u8 = 3;
    pub const PROOF: u8 = 4;
    pub const ENCRYPTED: u8 = 5;
    pub const STATE: u8 = 6;
    pub const ERROR: u8 = 7;
    pub const SIGNATURE: u8 = 10;
}

pub fn tlv(items: &[(u8, &[u8])]) -> Vec<u8> {
    let mut out = Vec::new();
    for (tag, value) in items {
        if value.is_empty() { out.extend([*tag, 0]); }
        for chunk in value.chunks(255) {
            out.extend([*tag, chunk.len() as u8]);
            out.extend_from_slice(chunk);
        }
    }
    out
}

pub fn untlv(mut data: &[u8]) -> Result<BTreeMap<u8, Vec<u8>>> {
    let mut out: BTreeMap<u8, Vec<u8>> = BTreeMap::new();
    while let [tag, length, rest @ ..] = data {
        let length = *length as usize;
        if rest.len() < length { return Err("The Apple TV's answer was cut off.".into()); }
        out.entry(*tag).or_default().extend_from_slice(&rest[..length]);
        data = &rest[length..];
    }
    Ok(out)
}

#[derive(Debug, Clone)]
pub struct Message {
    pub start: String,
    pub headers: BTreeMap<String, String>,
    pub body: Vec<u8>,
}

impl Message {
    pub fn status(&self) -> u16 { self.start.split(' ').nth(1).and_then(|c| c.parse().ok()).unwrap_or(0) }

    /// Takes one complete message off the front of what has arrived so far.
    pub fn take(buffer: &mut Vec<u8>) -> Result<Option<Message>> {
        let Some(end) = buffer.windows(4).position(|w| w == b"\r\n\r\n") else {
            return if buffer.len() > 64 * 1024 { Err("The Apple TV sent something unexpected.".into()) } else { Ok(None) };
        };
        let head = String::from_utf8_lossy(&buffer[..end]).into_owned();
        let mut lines = head.split("\r\n");
        let start = lines.next().unwrap_or_default().to_string();
        let headers: BTreeMap<_, _> = lines.filter_map(|l| l.split_once(':')).map(|(k, v)| (k.trim().to_ascii_lowercase(), v.trim().to_string())).collect();
        let length = headers.get("content-length").map_or(Ok(0), |v| v.parse::<usize>()).map_err(text("Bad length"))?;
        if length > 4 * 1024 * 1024 { return Err("The Apple TV's answer is too long.".into()); }
        if buffer.len() < end + 4 + length { return Ok(None); }
        let body = buffer[end + 4..end + 4 + length].to_vec();
        buffer.drain(..end + 4 + length);
        Ok(Some(Message { start, headers, body }))
    }
}

pub fn encode(start: &str, headers: &[(&str, String)], body: &[u8]) -> Vec<u8> {
    let mut out = format!("{start}\r\n");
    for (k, v) in headers { out.push_str(&format!("{k}: {v}\r\n")); }
    out.push_str(&format!("Content-Length: {}\r\n\r\n", body.len()));
    let mut out = out.into_bytes();
    out.extend_from_slice(body);
    out
}

pub fn connect(address: SocketAddr) -> Result<TcpStream> {
    let stream = TcpStream::connect_timeout(&address, Duration::from_secs(5)).map_err(|_| "The Apple TV doesn't answer. Is it on, and on the same network?".to_string())?;
    let _ = stream.set_nodelay(true);
    Ok(stream)
}

/// A request and its answer on a connection that isn't encrypted (yet).
pub fn exchange(stream: &mut TcpStream, address: SocketAddr, path: &str, body: &[u8]) -> Result<Message> {
    let request = encode(&format!("POST {path} HTTP/1.1"), &[
        ("Host", address.to_string()), ("User-Agent", "AirPlay/320.20".into()), ("Connection", "keep-alive".into()),
        ("X-Apple-HKP", "3".into()), ("Content-Type", "application/octet-stream".into()),
    ], body);
    stream.write_all(&request).map_err(text("The Apple TV closed the connection"))?;
    stream.set_read_timeout(Some(Duration::from_secs(10))).map_err(text("Network"))?;
    let (deadline, mut waiting, mut piece) = (Instant::now() + Duration::from_secs(10), Vec::new(), [0u8; 4096]);
    loop {
        if let Some(answer) = Message::take(&mut waiting)? {
            if !waiting.is_empty() { return Err("The Apple TV sent more than was asked.".into()); }
            return if (200..300).contains(&answer.status()) { Ok(answer) } else { Err(refusal(answer.status())) };
        }
        if Instant::now() > deadline { return Err("The Apple TV doesn't answer.".into()); }
        match stream.read(&mut piece) {
            Ok(0) => return Err("The Apple TV closed the connection.".into()),
            Ok(n) => waiting.extend_from_slice(&piece[..n]),
            Err(_) => return Err("The Apple TV doesn't answer.".into()),
        }
    }
}

pub fn refusal(status: u16) -> String {
    match status {
        403 => "The Apple TV doesn't allow this PC. On the Apple TV: Settings › AirPlay and HomeKit › Allow Access › Anyone on the Same Network.".into(),
        470 | 401 => "The Apple TV has to be paired again.".into(),
        _ => format!("The Apple TV refused ({status})."),
    }
}
