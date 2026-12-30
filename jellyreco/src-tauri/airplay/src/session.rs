//! One video playing on the TV: set up, controlled and followed. Dropping it stops playback there.

use crate::crypto::{derive, Opener, Sealer};
use crate::pairing::{verify, Credentials};
use crate::wire::{connect, encode, refusal, Message};
use crate::{text, Result};
use plist::{Dictionary, Value};
use serde::Serialize;
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[derive(Clone, Debug, Default, Serialize, PartialEq)]
pub struct Status {
    /// loading, playing, paused or stopped
    pub state: String,
    pub position: Option<f64>,
    pub duration: Option<f64>,
    /// Why it ended, when it wasn't on purpose.
    pub error: Option<String>,
}

type Listener = Box<dyn Fn(Status) + Send + Sync>;

struct Control { stream: TcpStream, address: SocketAddr, seal: Sealer, open: Opener, waiting: Vec<u8>, count: u32, id: String, remote: u32 }

struct Shared {
    /// The connection once more, to end it without waiting for an answer that's on its way.
    line: TcpStream,
    control: Mutex<Control>,
    status: Mutex<Status>,
    /// A jump made while paused: some tvOS versions go on from the old place (from, to).
    jumped: Mutex<Option<(f64, f64)>>,
    ended: AtomicBool,
    info: AtomicI64,
    seeks: AtomicI64,
    uuid: String,
    item: String,
    channel: Mutex<String>,
    listener: Listener,
}

pub struct Session { shared: Arc<Shared> }

pub(crate) fn uuid() -> String {
    let mut b: [u8; 16] = rand::random();
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let hex: String = b.iter().map(|x| format!("{x:02X}")).collect();
    format!("{}-{}-{}-{}-{}", &hex[..8], &hex[8..12], &hex[12..16], &hex[16..20], &hex[20..])
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

fn dict<const N: usize>(items: [(&str, Value); N]) -> Dictionary { items.into_iter().map(|(k, v)| (k.to_string(), v)).collect() }
fn bytes(d: Dictionary) -> Vec<u8> {
    let mut out = Vec::new();
    Value::Dictionary(d).to_writer_binary(&mut out).expect("writing to memory");
    out
}
fn read(data: &[u8]) -> Option<Dictionary> { Value::from_reader(std::io::Cursor::new(data)).ok()?.into_dictionary() }
fn int(v: Option<&Value>) -> Option<i64> { v.and_then(|v| v.as_signed_integer().or_else(|| v.as_unsigned_integer().and_then(|u| u.try_into().ok()))) }

fn time(seconds: f64) -> Value {
    Value::Dictionary(dict([("value", ((seconds.max(0.0) * 1000.0).round() as i64).into()), ("timescale", 1000.into()), ("flags", 1.into()), ("epoch", 0.into())]))
}
/// Apple's time: a value, its scale, and whether it counts.
fn seconds(v: Option<&Value>) -> Option<f64> {
    let d = v?.as_dictionary()?;
    let (scale, flags) = (int(d.get("timescale"))?, int(d.get("flags"))?);
    (scale > 0 && flags & 1 == 1).then(|| int(d.get("value")).map(|v| v as f64 / scale as f64)).flatten()
}

/// The answer to the TV's question what time it is here.
pub(crate) fn clock_answer(request: &[u8], now: Duration) -> Option<[u8; 32]> {
    if request.len() != 32 || request[1] & 0x7f != 0x52 { return None; }
    let stamp = [(now.as_secs() as u32).wrapping_add(2_208_988_800).to_be_bytes(), (((now.subsec_nanos() as u64) << 32) / 1_000_000_000).try_into().map(u32::to_be_bytes).unwrap_or_default()].concat();
    let mut out = [0u8; 32];
    out[0] = request[0];
    out[1] = 0xd3;
    out[3] = 7;
    out[8..16].copy_from_slice(&request[24..32]);
    out[16..24].copy_from_slice(&stamp);
    out[24..32].copy_from_slice(&stamp);
    Some(out)
}

impl Control {
    fn ask(&mut self, method: &str, path: &str, protocol: &str, body: Vec<u8>, more: &[(&str, String)]) -> Result<Vec<u8>> {
        self.count += 1;
        let mut headers = vec![
            ("Host", self.address.to_string()), ("Connection", "keep-alive".into()), ("User-Agent", "AirPlay/550.10".into()), ("CSeq", self.count.to_string()),
            ("DACP-ID", self.id.clone()), ("Active-Remote", self.remote.to_string()), ("Client-Instance", self.id.clone()),
        ];
        if !body.is_empty() { headers.push(("Content-Type", "application/x-apple-binary-plist".into())); }
        headers.extend(more.iter().cloned());
        let message = self.seal.seal(&encode(&format!("{method} {path} {protocol}"), &headers, &body));
        let gone = || "The connection to the Apple TV was lost.".to_string();
        self.stream.write_all(&message).map_err(|_| gone())?;
        let (deadline, mut piece) = (Instant::now() + Duration::from_secs(8), [0u8; 8192]);
        loop {
            if let Some(answer) = Message::take(&mut self.waiting)? {
                // (An answer that came too late for the question before.)
                if answer.headers.get("cseq").is_some_and(|c| *c != self.count.to_string()) { continue; }
                return if (200..300).contains(&answer.status()) { Ok(answer.body) } else { Err(refusal(answer.status())) };
            }
            if Instant::now() > deadline { return Err("The Apple TV doesn't answer.".into()); }
            match self.stream.read(&mut piece) {
                Ok(0) => return Err(gone()),
                Ok(n) => { let plain = self.open.open(&piece[..n])?; self.waiting.extend(plain); }
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
                Err(_) => return Err(gone()),
            }
        }
    }
}

impl Session {
    /// Starts `url` on the TV at `position` seconds. `listener` hears every change until the end.
    pub fn play(address: SocketAddr, credentials: &Credentials, url: &str, position: f64, name: &str, listener: impl Fn(Status) + Send + Sync + 'static) -> Result<Session> {
        let mut stream = connect(address)?;
        let local = stream.local_addr().map_err(text("Network"))?;
        let secret = verify(&mut stream, address, credentials)?;
        stream.set_read_timeout(Some(Duration::from_millis(500))).map_err(text("Network"))?;
        let remote: u32 = rand::random();
        let mut control = Control {
            stream, address, waiting: Vec::new(), count: 0, remote, id: format!("{:016x}", rand::random::<u64>()),
            seal: Sealer::new(derive(&secret, "Control-Salt", "Control-Write-Encryption-Key")),
            open: Opener::new(derive(&secret, "Control-Salt", "Control-Read-Encryption-Key")),
        };
        let clock = UdpSocket::bind(SocketAddr::new(local.ip(), 0)).map_err(text("Network"))?;
        let clock_port = clock.local_addr().map_err(text("Network"))?.port();
        let line = control.stream.try_clone().map_err(text("Network"))?;
        let shared = |control| Arc::new(Shared {
            line,
            control: Mutex::new(control), status: Mutex::new(Status { state: "loading".into(), position: Some(position), ..Default::default() }), jumped: Mutex::new(None),
            ended: AtomicBool::new(false), info: AtomicI64::new(0), seeks: AtomicI64::new(0), uuid: uuid(), item: uuid(), channel: Mutex::new(String::new()), listener: Box::new(listener),
        });

        // The TV asks for the time while it's being set up, and doesn't go on without an answer.
        let answering = Arc::new(AtomicBool::new(true));
        clock.set_read_timeout(Some(Duration::from_millis(500))).map_err(text("Network"))?;
        let (still, tv) = (answering.clone(), address.ip());
        std::thread::spawn(move || {
            let mut packet = [0u8; 64];
            while still.load(Ordering::Relaxed) {
                let Ok((n, from)) = clock.recv_from(&mut packet) else { continue };
                let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
                if from.ip().to_canonical() == tv.to_canonical() { if let Some(answer) = clock_answer(&packet[..n], now) { let _ = clock.send_to(&answer, from); } }
            }
        });
        let stop_clock = Guard(answering);

        let path = format!("rtsp://{}/{}", if local.is_ipv6() { format!("[{}]", local.ip()) } else { local.ip().to_string() }, remote);
        let mac = { let b: [u8; 6] = rand::random(); format!("{:02X}:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}", b[0] & 0xfe | 2, b[1], b[2], b[3], b[4], b[5]) };
        let setup = control.ask("SETUP", &path, "RTSP/1.0", bytes(dict([
            ("deviceID", mac.clone().into()), ("macAddress", mac.clone().into()), ("sessionUUID", uuid().into()), ("timingPort", (clock_port as i64).into()),
            ("timingProtocol", "NTP".into()), ("isMultiSelectAirPlay", true.into()), ("groupContainsGroupLeader", false.into()),
            ("model", "iPhone14,3".into()), ("name", name.into()), ("osBuildVersion", "20F66".into()), ("osName", "iPhone OS".into()), ("osVersion", "16.5".into()),
            ("senderSupportsRelay", false.into()), ("sourceVersion", "690.7.1".into()), ("statsCollectionEnabled", false.into()),
        ])), &[])?;
        let port = read(&setup).and_then(|d| int(d.get("eventPort"))).and_then(|p| u16::try_from(p).ok()).filter(|p| *p > 0).ok_or("The Apple TV didn't open a channel for its messages.")?;
        let events = connect(SocketAddr::new(address.ip(), port))?;
        events.set_read_timeout(Some(Duration::from_millis(500))).map_err(text("Network"))?;
        let shared = shared(control);
        let session = Session { shared: shared.clone() };
        let (seal, open) = (derive(&secret, "Events-Salt", "Events-Read-Encryption-Key"), derive(&secret, "Events-Salt", "Events-Write-Encryption-Key"));
        std::thread::spawn({ let shared = shared.clone(); move || {
            let _clock = stop_clock;
            if let Err(e) = follow(&shared, events, Sealer::new(seal), Opener::new(open)) { shared.end(Some(e)); }
        } });

        let ask = |method: &str, path: &str, body| lock(&shared.control).ask(method, path, "RTSP/1.0", body, &[]);
        ask("POST", "/feedback", vec![])?;
        ask("RECORD", &path, vec![])?;
        let answer = ask("SETUP", &path, bytes(dict([("streams", Value::Array(vec![Value::Dictionary(dict([
            ("type", 130.into()), ("controlType", 1.into()), ("channelID", uuid().into()), ("clientUUID", uuid().into()),
            ("clientTypeUUID", "A6B27562-B43A-4F2D-B75F-82391E250194".into()),
        ]))]))])))?;
        let id = read(&answer).and_then(|d| { let s = d.get("streams")?.as_array()?.first()?.as_dictionary()?.get("streamID")?.clone(); int(Some(&s)).map(|n| n.to_string()).or_else(|| s.as_string().map(String::from)) })
            .ok_or("This Apple TV's software is too old for video from a PC.")?;
        *lock(&shared.channel) = id;

        let mut item = dict([("uuid", shared.item.clone().into()), ("mediaType", "file".into()), ("Content-Location", reachable(url, local.ip()).into())]);
        if position > 0.0 { item.insert("Start-Position".into(), time(position)); }
        shared.command(dict([("type", "insertPlayQueueItem".into()), ("item", Value::Dictionary(item))]))?;
        shared.command(dict([("type", "setProperty".into()), ("property", "actionAtItemEnd".into()), ("value", 1.into())]))?;
        shared.command(dict([("type", "setRate".into()), ("rate", Value::Real(1.0))]))?;
        std::thread::spawn(move || shared.keep_up());
        Ok(session)
    }

    pub fn status(&self) -> Status { lock(&self.shared.status).clone() }

    pub fn set_paused(&self, paused: bool) -> Result<()> { self.shared.command(dict([("type", "setRate".into()), ("rate", Value::Real(if paused { 0.0 } else { 1.0 }))])) }

    pub fn seek(&self, to: f64) -> Result<()> {
        let now = self.status();
        *lock(&self.shared.jumped) = (now.state == "paused").then(|| (now.position.unwrap_or(0.0), to));
        self.shared.jump(to)?;
        // (Some versions stay at "loading" without this. Never while paused: it would start playing.)
        if now.state == "playing" { self.set_paused(false)?; }
        self.shared.update(|s| s.position = Some(to));
        Ok(())
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.shared.ended.store(true, Ordering::Relaxed);
        let _ = self.shared.line.shutdown(std::net::Shutdown::Both);
    }
}

struct Guard(Arc<AtomicBool>);
impl Drop for Guard { fn drop(&mut self) { self.0.store(false, Ordering::Relaxed); } }

impl Shared {
    fn command(&self, command: Dictionary) -> Result<()> {
        let body = bytes(dict([("params", Value::Dictionary(dict([("data", Value::Data(bytes(command)))])))]));
        let more = [("X-Apple-ProtocolVersion", "1".to_string()), ("X-Apple-Session-ID", self.uuid.clone()), ("X-Apple-StreamID", lock(&self.channel).clone())];
        lock(&self.control).ask("POST", "/command", "HTTP/1.1", body, &more).map(|_| ())
    }

    fn jump(&self, to: f64) -> Result<()> {
        let n = self.seeks.fetch_add(1, Ordering::Relaxed) + 1;
        self.command(dict([("type", "seek".into()), ("time", time(to)), ("item", Value::Dictionary(dict([("uuid", self.item.clone().into())]))), ("SeekID", n.into())]))
    }

    fn update(&self, change: impl FnOnce(&mut Status)) {
        if self.ended.load(Ordering::Relaxed) { return; }
        let now = { let mut s = lock(&self.status); let old = s.clone(); change(&mut s); if *s == old { return; } s.clone() };
        (self.listener)(now);
    }

    fn end(&self, error: Option<String>) {
        if self.ended.swap(true, Ordering::Relaxed) { return; }
        let now = { let mut s = lock(&self.status); s.state = "stopped".into(); s.error = error; s.clone() };
        (self.listener)(now);
    }

    /// Keeps the session alive (the TV drops it otherwise) and asks where it is.
    fn keep_up(&self) {
        let mut round = 0u32;
        while !self.ended.load(Ordering::Relaxed) {
            std::thread::sleep(Duration::from_secs(1));
            if self.ended.load(Ordering::Relaxed) { return; }
            let n = self.info.fetch_add(1, Ordering::Relaxed) + 1;
            let asked = self.command(dict([("type", "playbackInfo".into()), ("kind", "request".into()), ("messageID", n.into())]));
            let alive = if round % 2 == 0 { lock(&self.control).ask("POST", "/feedback", "RTSP/1.0", vec![], &[]).map(|_| ()) } else { Ok(()) };
            round += 1;
            if let Err(e) = asked.and(alive) { return self.end(Some(e)); }
        }
    }

    /// What the TV says: a change of state, or the answer to "where are you?".
    fn heard(&self, body: &[u8]) {
        let Some(event) = read(body).and_then(|d| read(d.get("params")?.as_dictionary()?.get("data")?.as_data()?)) else { return };
        let word = |d: &Dictionary, k: &str| d.get(k).and_then(Value::as_string).map(String::from);
        let failed = |e: Option<&Value>| {
            let code = e.and_then(Value::as_dictionary).and_then(|e| int(e.get("code")));
            self.end(Some(format!("The Apple TV couldn't play this{}.", code.map_or(String::new(), |c| format!(" (error {c})")))));
        };
        if word(&event, "kind").as_deref() == Some("response") {
            // Only the newest answer counts (after a jump, an older one still says the old place).
            if int(event.get("messageID")) != Some(self.info.load(Ordering::Relaxed)) { return; }
            let Some(info) = event.get("info").and_then(Value::as_dictionary) else { return };
            if info.get("error").is_some() { return failed(info.get("error")); }
            let (state, position, duration) = (word(info, "playbackState"), seconds(info.get("position")), seconds(info.get("duration")));
            if let (Some("playing"), Some(at)) = (state.as_deref(), position) {
                let jumped = lock(&self.jumped).take();
                if let Some((from, to)) = jumped {
                    // It went on from the old place: jump once more.
                    if (at - from).abs() <= 1.5 && (at - to).abs() > 2.0 { let _ = self.jump(to); return; }
                }
            }
            if state.as_deref() == Some("stopped") { return self.end(None); }
            self.update(|s| { if let Some(x) = state { s.state = x; } if position.is_some() { s.position = position; } if duration.is_some() { s.duration = duration; } });
        } else if word(&event, "type").as_deref() == Some("error") {
            failed(event.get("error"));
        } else if word(&event, "type").as_deref() == Some("playbackState") {
            match word(&event, "name") {
                Some(name) if name == "stopped" => self.end(None),
                Some(name) => self.update(|s| s.state = name),
                None => {}
            }
        }
    }
}

/// The TV's own channel: it sends requests, each wants an answer.
fn follow(shared: &Shared, mut stream: TcpStream, mut seal: Sealer, mut open: Opener) -> Result<()> {
    let (mut waiting, mut piece) = (Vec::new(), [0u8; 8192]);
    while !shared.ended.load(Ordering::Relaxed) {
        match stream.read(&mut piece) {
            Ok(0) => return Err("The Apple TV ended the connection.".into()),
            Ok(n) => waiting.extend(open.open(&piece[..n])?),
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => continue,
            Err(_) => return Err("The connection to the Apple TV was lost.".into()),
        }
        while let Some(message) = Message::take(&mut waiting)? {
            let protocol = message.start.split(' ').nth(2).unwrap_or("RTSP/1.0").to_string();
            let mut headers = vec![("Audio-Latency", "0".to_string())];
            if let Some(c) = message.headers.get("cseq") { headers.push(("CSeq", c.clone())); }
            if let Some(s) = message.headers.get("server") { headers.push(("Server", s.clone())); }
            stream.write_all(&seal.seal(&encode(&format!("{protocol} 200 OK"), &headers, &[]))).map_err(|_| "The connection to the Apple TV was lost.".to_string())?;
            shared.heard(&message.body);
        }
    }
    Ok(())
}

/// A server on this very PC: "localhost" would be the TV itself, over there.
fn reachable(url: &str, here: IpAddr) -> String {
    let Some((scheme, rest)) = url.split_once("://") else { return url.into() };
    let end = rest.find(['/', '?']).unwrap_or(rest.len());
    let (host, path) = rest.split_at(end);
    let split = if host.starts_with('[') { host.find(']').map_or(host.len(), |i| i + 1) } else { host.find(':').unwrap_or(host.len()) };
    let (name, port) = host.split_at(split);
    if name != "localhost" && name != "[::1]" && !name.starts_with("127.") { return url.into(); }
    let here = if here.is_ipv6() { format!("[{here}]") } else { here.to_string() };
    format!("{scheme}://{here}{port}{path}")
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn a_server_on_this_pc_is_reachable_from_the_tv() {
        let here: IpAddr = "192.168.1.20".parse().unwrap();
        assert_eq!(reachable("http://localhost:8096/videos/a/master.m3u8?x=http://localhost", here), "http://192.168.1.20:8096/videos/a/master.m3u8?x=http://localhost");
        assert_eq!(reachable("http://127.0.0.1/a", here), "http://192.168.1.20/a");
        assert_eq!(reachable("http://[::1]:8096/a", here), "http://192.168.1.20:8096/a");
        assert_eq!(reachable("https://media.example.com/jf/a?b", here), "https://media.example.com/jf/a?b");
    }
    #[test]
    fn the_clock_answer_repeats_the_question() {
        let mut q = [0u8; 32];
        (q[0], q[1]) = (0x80, 0xd2);
        q[24..32].copy_from_slice(&[1, 2, 3, 4, 5, 6, 7, 8]);
        let a = clock_answer(&q, Duration::new(1, 500_000_000)).unwrap();
        assert_eq!((a[0], a[1], a[3]), (0x80, 0xd3, 7));
        assert_eq!(a[8..16], q[24..32]);
        assert_eq!(a[16..24], [0x83, 0xaa, 0x7e, 0x81, 0x80, 0, 0, 0]);
        assert!(clock_answer(&q[..31], Duration::ZERO).is_none());
    }
}
