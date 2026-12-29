//! Finds the Apple TVs (and AirPlay TVs) on the network.

use crate::{text, Result};
use mdns_sd::{ServiceDaemon, ServiceEvent};
use serde::Serialize;
use std::collections::BTreeMap;
use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, Instant};

#[derive(Clone, Debug, Serialize, PartialEq)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub model: String,
    pub address: SocketAddr,
}

/// Whether a device takes video, from what it announces: a HomePod or an AirPlay speaker doesn't.
pub(crate) fn takes_video(features: &str, model: &str) -> bool {
    if model.starts_with("AudioAccessory") { return false; }
    let part = |s: Option<&str>| s.and_then(|s| u64::from_str_radix(s.trim().trim_start_matches("0x").trim_start_matches("0X"), 16).ok()).unwrap_or(0);
    let mut parts = features.split(',');
    let bits = part(parts.next()) | part(parts.next()) << 32;
    model.starts_with("AppleTV") || bits & (1 | 1 << 33 | 1 << 49) != 0
}

pub fn discover(time: Duration) -> Result<Vec<Device>> {
    let daemon = ServiceDaemon::new().map_err(text("The network can't be searched"))?;
    let events = daemon.browse("_airplay._tcp.local.").map_err(text("The network can't be searched"))?;
    let (end, mut found) = (Instant::now() + time, BTreeMap::new());
    while let Some(left) = end.checked_duration_since(Instant::now()) {
        let Ok(event) = events.recv_timeout(left) else { break };
        let ServiceEvent::ServiceResolved(info) = event else { continue };
        let get = |k: &str| info.get_property_val_str(k).unwrap_or_default().to_string();
        let model = get("model");
        if !takes_video(&get("features"), &model) { continue; }
        // IPv4 where there is one (an IPv6 link-local address needs its network card named too).
        let addresses: Vec<IpAddr> = info.get_addresses().iter().map(|a| a.to_ip_addr()).collect();
        let Some(ip) = addresses.iter().find(|a| a.is_ipv4()).or_else(|| addresses.iter().find(|a| matches!(a, IpAddr::V6(v) if v.segments()[0] & 0xffc0 != 0xfe80))) else { continue };
        let name = info.get_fullname().split("._airplay").next().unwrap_or_default().replace("\\ ", " ").replace("\\.", ".");
        let id = Some(get("deviceid")).filter(|i| !i.is_empty()).unwrap_or_else(|| name.clone());
        found.insert(id.clone(), Device { id, name, model, address: SocketAddr::new(*ip, info.get_port()) });
    }
    let _ = daemon.shutdown();
    let mut all: Vec<Device> = found.into_values().collect();
    all.sort_by_key(|d| d.name.to_lowercase());
    Ok(all)
}

#[cfg(test)]
mod tests {
    use super::takes_video;
    #[test]
    fn only_devices_with_a_picture() {
        assert!(takes_video("0x4A7FDFD5,0xBC157FDE", "AppleTV14,1"));
        assert!(takes_video("0x7F8AD0,0x38BCB46", "UN55LS03")); // a TV: the play queue bit
        assert!(!takes_video("0x4A7FCA00,0x3C356BD0", "AudioAccessory5,1"));
        assert!(!takes_video("0x445F8A00,0x1C340", "Speaker1,1"));
    }
}
