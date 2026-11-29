//! SPAKE2 sul gruppo MODP a 2048 bit dell'RFC 3526 (gruppo 14), per abbinare un telefono con
//! un PIN di 6 cifre senza che il PIN si possa ricavare offline.
//!
//! Perché non basta "manda l'HMAC del PIN": chi intercetta quell'HMAC prova il milione di PIN in
//! un attimo. Con SPAKE2 ogni connessione verifica al massimo UN PIN (quello che l'attaccante
//! indovina), e il PC ne accetta 3 per PIN prima di annullarlo: 3 su un milione.
//! Nella chiave entra anche l'impronta del certificato TLS vista da ciascuna parte: se qualcuno
//! si mette in mezzo con un altro certificato le chiavi non coincidono e l'abbinamento fallisce.
//!
//! Stessa matematica di `spake2_ref.py` (riferimento in Python) e di Spake2.kt su Android; i
//! test confrontano i tre con gli stessi vettori.

use std::sync::OnceLock;

use num_bigint::BigUint;

use super::crypto::{hmac, random, sha256};

const P_HEX: &str = concat!(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1",
    "29024E088A67CC74020BBEA63B139B22514A08798E3404DD",
    "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245",
    "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED",
    "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D",
    "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F",
    "83655D23DCA3AD961C62F356208552BB9ED529077096966D",
    "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B",
    "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9",
    "DE2BCBF6955817183995497CEA956AE515D2261898FA0510",
    "15728E5A8AACAA68FFFFFFFFFFFFFFFF",
);

pub const ELEMENT_LEN: usize = 256;

pub struct Group {
    pub p: BigUint,
    pub q: BigUint,
    pub g: BigUint,
    pub m: BigUint,
    pub n: BigUint,
}

fn hash_to_group(p: &BigUint, label: &[u8]) -> BigUint {
    let mut buf = Vec::with_capacity(288);
    for i in 0..9u8 {
        buf.extend_from_slice(&sha256(&[label, &[i]]));
    }
    let e = BigUint::from_bytes_be(&buf) % p;
    // Il quadrato sta nel sottogruppo di ordine q, con logaritmo discreto ignoto.
    e.modpow(&BigUint::from(2u8), p)
}

pub fn group() -> &'static Group {
    static G: OnceLock<Group> = OnceLock::new();
    G.get_or_init(|| {
        let p = BigUint::parse_bytes(P_HEX.as_bytes(), 16).expect("primo RFC 3526");
        let q: BigUint = (&p - 1u8) >> 1;
        let m = hash_to_group(&p, b"hybris-spake2-v1 M");
        let n = hash_to_group(&p, b"hybris-spake2-v1 N");
        Group { g: BigUint::from(2u8), p, q, m, n }
    })
}

pub fn password_scalar(pin: &str) -> BigUint {
    BigUint::from_bytes_be(&sha256(&[b"hybris-spake2-v1 pw", pin.as_bytes()])) % &group().q
}

pub fn random_scalar() -> BigUint {
    let g = group();
    loop {
        let s = BigUint::from_bytes_be(&random::<40>()) % &g.q;
        if s > BigUint::from(1u8) {
            return s;
        }
    }
}

/// g^x · base^w (base = M per il telefono, N per il PC).
pub fn blind(x: &BigUint, w: &BigUint, base: &BigUint) -> BigUint {
    let g = group();
    g.g.modpow(x, &g.p) * base.modpow(w, &g.p) % &g.p
}

/// Elemento valido del sottogruppo: 1 < e < p−1 ed e^q = 1. Rifiuta 0, 1, p−1 e i valori fuori
/// gruppo con cui un attaccante potrebbe ricavare bit del segreto.
pub fn is_valid_element(e: &BigUint) -> bool {
    let g = group();
    let one = BigUint::from(1u8);
    e > &one && e < &(&g.p - 1u8) && e.modpow(&g.q, &g.p) == one
}

/// (peer · peer_base^(−w))^own.
pub fn shared(peer: &BigUint, peer_base: &BigUint, w: &BigUint, own: &BigUint) -> BigUint {
    let g = group();
    let inv = peer_base.modpow(&(&g.q - (w % &g.q)), &g.p);
    (peer * inv % &g.p).modpow(own, &g.p)
}

pub fn to_fixed(e: &BigUint) -> Vec<u8> {
    let b = e.to_bytes_be();
    let mut out = vec![0u8; ELEMENT_LEN.saturating_sub(b.len())];
    out.extend_from_slice(&b);
    out
}

/// Elemento da 256 byte esatti, valido; altrimenti None.
pub fn parse_element(b: &[u8]) -> Option<BigUint> {
    if b.len() != ELEMENT_LEN {
        return None;
    }
    let e = BigUint::from_bytes_be(b);
    is_valid_element(&e).then_some(e)
}

fn lp(out: &mut Vec<u8>, b: &[u8]) {
    out.extend_from_slice(&(b.len() as u32).to_be_bytes());
    out.extend_from_slice(b);
}

/// Chiave della sessione di abbinamento: tutto quello che le due parti si sono dette, più il
/// segreto condiviso e l'impronta del certificato TLS.
pub fn transcript_key(dev: &str, pc: &str, t: &BigUint, s: &BigUint, k: &BigUint, w: &BigUint, fp: &[u8]) -> [u8; 32] {
    let mut buf = Vec::with_capacity(1400);
    lp(&mut buf, dev.as_bytes());
    lp(&mut buf, pc.as_bytes());
    lp(&mut buf, &to_fixed(t));
    lp(&mut buf, &to_fixed(s));
    lp(&mut buf, &to_fixed(k));
    lp(&mut buf, &to_fixed(w));
    lp(&mut buf, fp);
    sha256(&[b"hybris-spake2-v1 key", &buf])
}

pub fn confirm_server(key: &[u8; 32]) -> [u8; 32] {
    hmac(key, b"server")
}

pub fn confirm_client(key: &[u8; 32]) -> [u8; 32] {
    hmac(key, b"client")
}

/// Il token viaggia già dentro TLS; in più è mascherato con la chiave di sessione.
pub fn token_pad(key: &[u8; 32]) -> [u8; 32] {
    hmac(key, b"token")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::connect::crypto::hex;

    fn n(h: &str) -> BigUint {
        BigUint::parse_bytes(h.as_bytes(), 16).unwrap()
    }

    #[test]
    fn matches_the_python_reference() {
        let g = group();
        assert_eq!(g.p.bits(), 2048);
        assert_eq!(g.g.modpow(&g.q, &g.p), BigUint::from(1u8));
        assert!(hex(&to_fixed(&g.m)).starts_with("cad130a5f87d41c1bb3f6af851b26648"));
        let w = password_scalar("042917");
        assert_eq!(w, n("6a2cc6f0644d490569784172be1633bafa0bd1a9fa2007ed8bd8878cebc0b3c6"));
        let x = n("2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881");
        let y = n("a1fce4363854ff888cff4b8e7875d600c2682390412a8cf79b37d0b11148b0fa");
        let t = blind(&x, &w, &g.m);
        let s = blind(&y, &w, &g.n);
        assert_eq!(hex(&sha256(&[&to_fixed(&t)])), "2377828ddf168bac4aab68d4e89067f7c6434c7a172c38703b812e9519ff2395");
        assert_eq!(hex(&sha256(&[&to_fixed(&s)])), "4f120aac075e77b855477a9f48caefdcd80578036def0808a3f80aaf16b83996");
        let kc = shared(&s, &g.n, &w, &x);
        let ks = shared(&t, &g.m, &w, &y);
        assert_eq!(kc, ks);
        assert_eq!(hex(&sha256(&[&to_fixed(&kc)])), "bcd5f6a6cb7ead47d4881d6327925683faf3ba39b0dff8f6231fae15e02aa628");
        let fp: Vec<u8> = (0..32).collect();
        let key = transcript_key("0123456789abcdef0123456789abcdef", "fedcba9876543210fedcba9876543210", &t, &s, &kc, &w, &fp);
        assert_eq!(hex(&key), "58f94472578159e629ee62eb75624f520da8ce121d577e5499e9219cb312fbac");
        assert_eq!(hex(&confirm_server(&key)), "8a241d05342680e3c15b5ce56a931012b67d768ecd3e5d7f55a8bc997d74c320");
        assert_eq!(hex(&confirm_client(&key)), "9fecdcaed8f821e4666c782259f05e0f16dbf2d156b841efaf7ed69476ef4ec7");
        assert_eq!(hex(&token_pad(&key)), "32558195f7f8d88713bdc3f6de8dde546bf31ff5d22c071bdcfc83604cc15da1");
    }

    #[test]
    fn wrong_pin_or_other_certificate_gives_other_keys() {
        let g = group();
        let (x, y) = (random_scalar(), random_scalar());
        let (wc, ws) = (password_scalar("111111"), password_scalar("111112"));
        let t = blind(&x, &wc, &g.m);
        let s = blind(&y, &ws, &g.n);
        let kc = shared(&s, &g.n, &wc, &x);
        let ks = shared(&t, &g.m, &ws, &y);
        assert_ne!(kc, ks);
        // Stesso PIN, impronte diverse (uomo in mezzo con un suo certificato): chiavi diverse.
        let w = password_scalar("123456");
        let t = blind(&x, &w, &g.m);
        let s = blind(&y, &w, &g.n);
        let k = shared(&s, &g.n, &w, &x);
        assert_ne!(transcript_key("d", "p", &t, &s, &k, &w, &[1; 32]), transcript_key("d", "p", &t, &s, &k, &w, &[2; 32]));
    }

    #[test]
    fn rejects_degenerate_elements() {
        let g = group();
        assert!(!is_valid_element(&BigUint::from(0u8)));
        assert!(!is_valid_element(&BigUint::from(1u8)));
        assert!(!is_valid_element(&(&g.p - 1u8)));
        assert!(!is_valid_element(&g.p));
        // Un non-residuo quadratico (fuori dal sottogruppo): p−2 per un primo sicuro con p ≡ 7 mod 8.
        assert!(!is_valid_element(&(&g.p - 2u8)));
        assert!(parse_element(&[0u8; 255]).is_none(), "lunghezza sbagliata");
        assert!(parse_element(&[0xff; 256]).is_none(), "oltre p");
        assert!(is_valid_element(&g.m) && is_valid_element(&g.n));
    }
}
