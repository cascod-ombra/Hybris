//! Connect & Sync: il telefono comanda il player del PC e sincronizza playlist e preferiti,
//! solo sulla rete locale (Wi-Fi/LAN), dentro TLS con il certificato fissato all'abbinamento.

pub mod crypto;
pub mod merge;
mod mdns;
pub mod proto;
pub mod server;
pub mod spake2;
pub mod store;

pub use server::{Command, Connect, Request};

#[cfg(test)]
mod tests;
