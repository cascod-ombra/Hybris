//! Annuncio del PC sulla rete locale (mDNS, `_hybris._tcp.local.`), come NsdManager si aspetta.
//! Il nome dell'istanza è l'ID casuale del PC: chi guarda la rete non vede né il nome del PC né
//! quello di chi lo usa. Il nome leggibile c'è solo nei 60 secondi dell'abbinamento, per farlo
//! riconoscere sul telefono.

use mdns_sd::{ServiceDaemon, ServiceInfo};

pub const SERVICE: &str = "_hybris._tcp.local.";

pub struct Advertiser {
    daemon: ServiceDaemon,
    fullname: String,
}

impl Advertiser {
    pub fn start(pc_id: &str, port: u16, pairing_name: Option<&str>) -> Result<Advertiser, String> {
        let daemon = ServiceDaemon::new().map_err(|e| e.to_string())?;
        let mut props: Vec<(&str, &str)> = vec![("v", "1"), ("pv", "2"), ("p", if pairing_name.is_some() { "1" } else { "0" })];
        if let Some(n) = pairing_name {
            props.push(("n", n));
        }
        let host = format!("hybris-{}.local.", &pc_id[..8.min(pc_id.len())]);
        let info = ServiceInfo::new(SERVICE, pc_id, &host, "", port, &props[..]).map_err(|e| e.to_string())?.enable_addr_auto();
        let fullname = info.get_fullname().to_string();
        daemon.register(info).map_err(|e| e.to_string())?;
        Ok(Advertiser { daemon, fullname })
    }
}

impl Drop for Advertiser {
    fn drop(&mut self) {
        if let Ok(rx) = self.daemon.unregister(&self.fullname) {
            // Aspetta che il "addio" parta, così il telefono toglie subito il PC dall'elenco.
            let _ = rx.recv_timeout(std::time::Duration::from_millis(500));
        }
        let _ = self.daemon.shutdown();
    }
}
