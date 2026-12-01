//! Protocollo dei dispositivi Chromecast (CASTV2): ogni messaggio è lungo 4 byte (big endian)
//! seguito da un CastMessage protobuf con il JSON dentro. Solo le parti pure, provate nei test.
//! Stesso formato di `CastProtocol.kt` su Android.

pub const NS_CONNECTION: &str = "urn:x-cast:com.google.cast.tp.connection";
pub const NS_HEARTBEAT: &str = "urn:x-cast:com.google.cast.tp.heartbeat";
pub const NS_RECEIVER: &str = "urn:x-cast:com.google.cast.receiver";
pub const NS_MEDIA: &str = "urn:x-cast:com.google.cast.media";
/// Ricevitore multimediale predefinito di Google: c'è su ogni Chromecast e Google TV.
pub const DEFAULT_RECEIVER: &str = "CC1AD845";
pub const RECEIVER: &str = "receiver-0";
pub const SENDER: &str = "sender-hybris";
pub const PORT: u16 = 8009;
pub const MAX_MESSAGE: usize = 65536;

#[derive(Clone, Debug, PartialEq)]
pub struct Message {
    pub source: String,
    pub destination: String,
    pub namespace: String,
    pub payload: String,
}

fn varint(out: &mut Vec<u8>, mut v: u64) {
    loop {
        let b = (v & 0x7F) as u8;
        v >>= 7;
        if v == 0 {
            out.push(b);
            return;
        }
        out.push(b | 0x80);
    }
}

fn string(out: &mut Vec<u8>, num: u64, s: &str) {
    varint(out, num << 3 | 2);
    varint(out, s.len() as u64);
    out.extend_from_slice(s.as_bytes());
}

/// CastMessage: 1 versione (0), 2 mittente, 3 destinatario, 4 namespace, 5 tipo (0 = testo), 6 testo.
pub fn encode(m: &Message) -> Vec<u8> {
    let mut out = Vec::with_capacity(m.payload.len() + 96);
    varint(&mut out, 1 << 3);
    varint(&mut out, 0);
    string(&mut out, 2, &m.source);
    string(&mut out, 3, &m.destination);
    string(&mut out, 4, &m.namespace);
    varint(&mut out, 5 << 3);
    varint(&mut out, 0);
    string(&mut out, 6, &m.payload);
    out
}

/// Messaggio pronto da scrivere, con la lunghezza davanti.
pub fn frame(m: &Message) -> Vec<u8> {
    let body = encode(m);
    let mut out = (body.len() as u32).to_be_bytes().to_vec();
    out.extend_from_slice(&body);
    out
}

/// None se il messaggio è rovinato o binario (i dispositivi li usano solo per l'autenticazione).
pub fn decode(b: &[u8]) -> Option<Message> {
    let mut i = 0usize;
    let read_varint = |i: &mut usize| -> Option<u64> {
        let mut v = 0u64;
        let mut shift = 0;
        while *i < b.len() && shift < 64 {
            let x = b[*i];
            *i += 1;
            v |= ((x & 0x7F) as u64) << shift;
            if x & 0x80 == 0 {
                return Some(v);
            }
            shift += 7;
        }
        None
    };
    let mut fields: [Option<String>; 7] = Default::default();
    let mut payload_type = 0u64;
    while i < b.len() {
        let key = read_varint(&mut i)?;
        let num = (key >> 3) as usize;
        match key & 7 {
            0 => {
                let v = read_varint(&mut i)?;
                if num == 5 {
                    payload_type = v;
                }
            }
            2 => {
                let len = read_varint(&mut i)? as usize;
                if len > b.len() - i {
                    return None;
                }
                if matches!(num, 2..=4 | 6) {
                    fields[num] = Some(String::from_utf8_lossy(&b[i..i + len]).into_owned());
                }
                i += len;
            }
            5 => i += 4,
            1 => i += 8,
            _ => return None,
        }
    }
    if payload_type != 0 {
        return None;
    }
    let [_, _, src, dst, ns, _, payload] = fields;
    Some(Message { source: src?, destination: dst?, namespace: ns?, payload: payload.unwrap_or_default() })
}

/// Tipo del file dai primi byte: il ricevitore lo vuole nel LOAD e nella risposta HTTP.
pub fn sniff_mime(head: &[u8]) -> Option<&'static str> {
    let at = |off: usize, v: &[u8]| head.len() >= off + v.len() && &head[off..off + v.len()] == v;
    Some(if at(0, &[0x1A, 0x45, 0xDF, 0xA3]) {
        "audio/webm"
    } else if at(4, b"ftyp") {
        "audio/mp4"
    } else if at(0, b"fLaC") {
        "audio/flac"
    } else if at(0, b"OggS") {
        "audio/ogg"
    } else if at(0, b"RIFF") {
        "audio/wav"
    } else if at(0, b"ID3") || (head.len() >= 2 && head[0] == 0xFF && head[1] & 0xE0 == 0xE0) {
        "audio/mpeg"
    } else {
        return None;
    })
}

/// "Range: bytes=a-b" di una richiesta HTTP: (inizio, fine compresa). None se manca o non si capisce.
pub fn parse_range(h: Option<&str>) -> Option<(u64, Option<u64>)> {
    let h = h?.trim();
    let spec = h.strip_prefix("bytes=").or_else(|| h.strip_prefix("Bytes="))?.trim();
    if spec.contains(',') {
        return None;
    }
    let (a, b) = spec.split_once('-')?;
    let start: u64 = a.trim().parse().ok()?;
    let end = if b.trim().is_empty() { None } else { Some(b.trim().parse::<u64>().ok()?) };
    if end.is_some_and(|e| e < start) {
        return None;
    }
    Some((start, end))
}

/// Indirizzo scritto a mano ("192.168.1.20" o "192.168.1.20:8009"): (host, porta).
pub fn parse_address(text: &str) -> Option<(String, u16)> {
    let t = text.trim();
    if t.is_empty() || t.len() > 100 || t.chars().any(char::is_whitespace) {
        return None;
    }
    let (host, port) = match t.rsplit_once(':') {
        Some((h, p)) if t.matches(':').count() == 1 => (h.to_string(), p.parse::<u16>().ok().filter(|p| *p > 0)?),
        _ => (t.trim_start_matches('[').trim_end_matches(']').to_string(), PORT),
    };
    if host.is_empty() || !host.chars().all(|c| c.is_ascii_alphanumeric() || ".-:".contains(c)) {
        return None;
    }
    Some((host, port))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_and_known_bytes() {
        let m = Message { source: "a".into(), destination: "b".into(), namespace: "c".into(), payload: "{}".into() };
        let b = encode(&m);
        assert_eq!(b, vec![0x08, 0x00, 0x12, 0x01, b'a', 0x1a, 0x01, b'b', 0x22, 0x01, b'c', 0x28, 0x00, 0x32, 0x02, b'{', b'}']);
        assert_eq!(decode(&b), Some(m.clone()));
        assert_eq!(&frame(&m)[..4], &[0, 0, 0, 17]);
        let long = Message { payload: "è".repeat(200), ..m };
        assert_eq!(decode(&encode(&long)), Some(long));
    }

    #[test]
    fn bad_or_binary_messages_are_ignored() {
        assert_eq!(decode(&[0x12, 0x7F, 0x61]), None);
        assert_eq!(decode(&[0x12, 0x01, 0x61, 0x1a, 0x01, 0x62, 0x22, 0x01, 0x63, 0x28, 0x01]), None);
        assert_eq!(decode(&[0x12, 0x01, 0x61]), None);
    }

    #[test]
    fn sniffs_and_parses() {
        assert_eq!(sniff_mime(&[0x1A, 0x45, 0xDF, 0xA3, 1]), Some("audio/webm"));
        assert_eq!(sniff_mime(b"\0\0\0\x18ftypdash"), Some("audio/mp4"));
        assert_eq!(sniff_mime(b"ID3\x04"), Some("audio/mpeg"));
        assert_eq!(sniff_mime(b"<html>"), None);
        assert_eq!(parse_range(Some("bytes=0-")), Some((0, None)));
        assert_eq!(parse_range(Some("bytes=100-199")), Some((100, Some(199))));
        assert_eq!(parse_range(Some("bytes=-5")), None);
        assert_eq!(parse_range(Some("bytes=5-1")), None);
        assert_eq!(parse_range(Some("bytes=0-1,4-5")), None);
        assert_eq!(parse_range(None), None);
        assert_eq!(parse_address(" 192.168.1.20 "), Some(("192.168.1.20".into(), 8009)));
        assert_eq!(parse_address("10.0.0.5:8010"), Some(("10.0.0.5".into(), 8010)));
        assert_eq!(parse_address("10.0.0.5:99999"), None);
        assert_eq!(parse_address("non va"), None);
        assert_eq!(parse_address("fe80::1"), Some(("fe80::1".into(), 8009)));
    }
}
