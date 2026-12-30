//! AirPlay video from Windows and Linux. Apple has no official way to do this outside its own systems; the protocol
//! was worked out by others. This follows node-appletv-remote (MIT, © 2025 Ted Slesinski), checked by its authors on
//! Apple TVs with tvOS 26.6; how a session is set up was compared with send-airplay2 (Apache-2.0) and pyatv (MIT).
//!
//! The TV fetches the video itself from the address it's given: nothing is streamed through this PC.

mod crypto;
mod discovery;
pub mod pairing;
mod session;
pub mod wire;

pub use discovery::{discover, Device};
pub use pairing::{Credentials, Pairing};
pub use session::{Session, Status};

/// This PC isn't paired (any more) with the TV.
pub const PAIR_AGAIN: &str = "The Apple TV has to be paired again.";

pub type Result<T> = std::result::Result<T, String>;

pub(crate) fn text<E: std::fmt::Display>(what: &str) -> impl Fn(E) -> String + '_ {
    move |e| format!("{what}: {e}")
}
