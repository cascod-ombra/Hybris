// Senza console quando si apre la finestra; `--features console` per le prove da riga di comando.
#![cfg_attr(not(feature = "console"), windows_subsystem = "windows")]

// Prima di tutti: tf! va visto dagli altri moduli.
#[macro_use]
mod i18n;
mod audio;
mod autoeq;
mod speed;
mod backup;
mod cloud;
mod config;
/// Versione mostrata e usata nei rilasci (Telegram, Drive): +0.01 a ogni EXE inviato.
pub const APP_VERSION: &str = "0.22";
/// Pagina Ko-fi del tasto "Sostienimi" in fondo alle Impostazioni .
pub const KOFI_URL: &str = "https://ko-fi.com/cascodombra";

mod cast;
mod connect;
mod covercache;
mod covers;
mod diag;
mod discord;
mod dsp;
mod export;
mod extractor;
mod gate;
mod gui;
mod importer;
mod innertube;
mod library;
mod personal;
mod playlistcover;
mod loudness;
mod lyrics;
mod queue;
mod ranking;
mod searchhist;
mod releases;
mod upcoming;
mod settings;
mod smart;
mod songswap;
mod startup;
mod store;
mod sort;
mod stats;
mod tags;
mod timeutil;
mod tracker;
mod update;
mod theme;
mod win;
mod wrapped_image;
mod ytmusic;
mod ytsync;

use std::sync::Arc;

use config::{CONFIG_PUBLIC_KEY, CONFIG_URL, ConfigRepository};
use extractor::{AudioQuality, Extractor};
use innertube::{InnerTube, http_agent};
use crate::i18n::tr;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let http = http_agent();
    let repo = Arc::new(ConfigRepository::new(diag::data_dir().join("innertube_config.json"), CONFIG_PUBLIC_KEY));
    repo.load_saved();
    match args.first().map(String::as_str) {
        Some("config") => {
            let changed = repo.refresh(&http, CONFIG_URL);
            let c = repo.current();
            let s = repo.state();
            println!("aggiornata: {changed}, attiva: {}, in prova: {}", s.active_issued_at, s.on_trial());
            for p in c.player_chain() {
                println!("player {} {}", p.client_name, p.client_version);
            }
            println!("music {} {}", c.music.client_name, c.music.client_version);
        }
        Some("search") => {
            let ex = Extractor::new(InnerTube::new(http, repo));
            match ex.it.search_songs(&args[1..].join(" ")) {
                Ok(items) => items.iter().take(10).for_each(|i| println!("{} | {} | {} | {}", i.video_id, i.title, i.artists, i.duration)),
                Err(e) => println!("errore: {e}"),
            }
        }
        Some("yt") => {
            // Prova del client YouTube Music: hybris yt <search|artist|album|playlist|radio|meta|links|import|releases> <arg>
            let it = InnerTube::new(http.clone(), repo);
            let yt = ytmusic::YtMusic { it: &it };
            let arg = args.get(2..).map(|a| a.join(" ")).unwrap_or_default();
            let show = |t: &queue::Track| println!("  {} | {} | {} | {} | main={} | {}", t.id, t.title, t.artists, t.duration, t.main_artist, t.plays);
            match args.get(1).map(String::as_str) {
                Some("search") => match yt.search_all(&arg) {
                    Ok(r) => {
                        println!("top: {:?}", r.top.as_ref().map(|t| format!("{t:?}").chars().take(160).collect::<String>()));
                        println!("brani ({}, video={}):", r.songs.len(), r.is_fallback);
                        r.songs.iter().for_each(show);
                        r.artists.iter().for_each(|a| println!("  artista {} | {} | {}", a.id, a.name, a.subtitle));
                        r.albums.iter().for_each(|a| println!("  album {} | {} | {} | single={}", a.id, a.title, a.subtitle, a.is_single));
                        r.playlists.iter().for_each(|p| println!("  playlist {} | {} | {}", p.id, p.title, p.subtitle));
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some(f @ ("songs" | "artists" | "albums" | "playlists")) => {
                    let filter = match f {
                        "songs" => ytmusic::SearchFilter::Songs,
                        "artists" => ytmusic::SearchFilter::Artists,
                        "albums" => ytmusic::SearchFilter::Albums,
                        _ => ytmusic::SearchFilter::Playlists,
                    };
                    match yt.search_filtered(&arg, filter) {
                        Ok(v) => v.iter().take(8).for_each(|x| println!("  {}", format!("{x:?}").chars().take(200).collect::<String>())),
                        Err(e) => println!("errore: {e}"),
                    }
                }
                // Playlist editoriali di YouTube Music ("RDCLAK…"), per sostituire quelle sparite
                // da Sfoglia tutto: hybris yt featured <testo>.
                Some("featured") => match it.music("search", serde_json::json!({ "query": arg, "params": "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU=" })) {
                    Ok(v) => {
                        let text = v.to_string();
                        if let Ok(p) = std::env::var("HYBRIS_DUMP") {
                            let _ = std::fs::write(p, &text);
                        }
                        let re = regex_lite::Regex::new(r#""title":\{"runs":\[\{"text":"([^"]+)"[^\[]*?"browseId":"VL(RDCLAK5uy_[A-Za-z0-9_-]{33})""#).expect("regex");
                        let mut seen = std::collections::HashSet::new();
                        for c in re.captures_iter(&text) {
                            if seen.insert(c[2].to_string()) {
                                println!("{} | {}", &c[2], &c[1]);
                            }
                        }
                        let ids = regex_lite::Regex::new(r"RDCLAK5uy_[A-Za-z0-9_-]{33}").expect("regex");
                        let all: std::collections::BTreeSet<&str> = ids.find_iter(&text).map(|m| m.as_str()).collect();
                        println!("({} playlist editoriali nella risposta)", all.len());
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("playlist-thumb") => match yt.playlist_thumb(&arg) {
                    Ok(u) => println!("{u}"),
                    Err(e) => println!("errore: {e}"),
                },
                // Riquadri di "Sfoglia tutto" come PNG (512x288, senza scritta), per controllarli
                // senza aprire la finestra: stessa copertina e stessa bicromia dell'app.
                Some("browse-tiles") => {
                    let dir = std::path::PathBuf::from(&arg);
                    let _ = std::fs::create_dir_all(&dir);
                    for c in &gui::browse::CATEGORIES {
                        let id = c.playlists[0].0;
                        let url = match yt.playlist_thumb(id) {
                            Ok(u) if !u.is_empty() => u,
                            Ok(_) => {
                                println!("{}: nessuna copertina", c.key);
                                continue;
                            }
                            Err(e) => {
                                println!("{}: errore {e}", c.key);
                                continue;
                            }
                        };
                        let (w, h) = (512u32, 288u32);
                        let rgb = gui::browse::rgb_of(c.color);
                        let mut tile = image::RgbaImage::from_pixel(w, h, image::Rgba([rgb.0, rgb.1, rgb.2, 255]));
                        match covers::load_image(&http, &gui::browse::duo_url(c.color, &url), h) {
                            Some(art) => {
                                let art = image::imageops::resize(&art, h, h, image::imageops::FilterType::Triangle);
                                image::imageops::replace(&mut tile, &art, (w - h) as i64, 0);
                                let out = dir.join(format!("{}.png", c.key));
                                match tile.save(&out) {
                                    Ok(()) => println!("{}: {}", c.key, out.display()),
                                    Err(e) => println!("{}: non salvato: {e}", c.key),
                                }
                            }
                            None => println!("{}: immagine non scaricata ({url})", c.key),
                        }
                    }
                }
                Some("artist") => match yt.artist(&arg) {
                    Ok(p) => {
                        println!("{} | {} | img {} | desc {} car.", p.name, p.monthly_listeners, !p.image.is_empty(), p.description.len());
                        p.top_songs.iter().for_each(show);
                        println!("all_songs {:?}", p.all_songs);
                        println!("album {} (more {:?}), singoli {} (more {:?}), playlist {}, correlati {}", p.albums.len(), p.albums_more.is_some(), p.singles.len(), p.singles_more.is_some(), p.playlists.len(), p.related.len());
                        p.albums.iter().take(3).for_each(|a| println!("  album {} | {} | {}", a.id, a.title, a.subtitle));
                        p.singles.iter().take(3).for_each(|a| println!("  singolo {} | {} | {}", a.id, a.title, a.subtitle));
                        p.related.iter().take(3).for_each(|a| println!("  correlato {} | {} | {}", a.id, a.name, a.subtitle));
                        if let Some(m) = &p.albums_more {
                            match yt.discography(m) {
                                Ok(d) => println!("discografia album: {}", d.len()),
                                Err(e) => println!("discografia: errore {e}"),
                            }
                        }
                        if let Some(rf) = &p.all_songs {
                            match yt.artist_credits(rf) {
                                Ok(c) => println!("crediti: {} (primo {:?})", c.len(), c.first().map(|x| (&x.track.title, &x.artist_ids, &x.album_title))),
                                Err(e) => println!("crediti: errore {e}"),
                            }
                        }
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("album") => match yt.album(&arg) {
                    Ok(a) => {
                        println!("{} | {} | {} ({:?}) | {} | thumb {}", a.title, a.type_and_year, a.artist, a.artist_id, a.info, !a.thumb.is_empty());
                        a.tracks.iter().for_each(show);
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("playlist") => match yt.playlist(&arg, None, usize::MAX, |t, n| println!("  … {t}: {n}")) {
                    Ok(p) => {
                        println!("{} | {} | {} brani, {} saltati", p.title, p.subtitle, p.tracks.len(), p.skipped.len());
                        p.tracks.iter().take(5).for_each(show);
                        p.skipped.iter().take(5).for_each(|s| println!("  saltato: {} ({}) x{}", s.label, s.reason, s.count));
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("radio") => match yt.radio(&arg) {
                    Ok(v) => {
                        println!("{} brani", v.len());
                        v.iter().take(8).for_each(show);
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("meta") => {
                    println!("{:?}", yt.track_meta(&arg).map_err(|e| e.to_string()));
                    println!("{:?}", yt.publish_date(&arg).map_err(|e| e.to_string()));
                    match yt.song_links(&arg) {
                        Ok(l) => println!("artisti {:?} album {:?}", l.artists.iter().map(|a| (&a.id, &a.name)).collect::<Vec<_>>(), l.album.map(|a| (a.id, a.title))),
                        Err(e) => println!("errore: {e}"),
                    }
                    // Come il pannello "Artisti e album": con l'album del brano per i videoclip.
                    let title = std::env::args().nth(4).unwrap_or_default();
                    let artists = std::env::args().nth(5).unwrap_or_default();
                    if !title.is_empty() {
                        let t = crate::queue::Track { id: arg.clone(), title, artists, ..Default::default() };
                        match yt.song_links_full(&t, None) {
                            Ok(l) => println!("completo: artisti {:?} album {:?}", l.artists.iter().map(|a| (&a.id, &a.name)).collect::<Vec<_>>(), l.album.map(|a| (a.id, a.title))),
                            Err(e) => println!("errore: {e}"),
                        }
                    }
                }
                Some("releases") => match releases::refresh_artist(&yt, &arg, None, &[], true) {
                    Ok((p, rs)) => {
                        println!("{}: {} uscite", p.name, rs.len());
                        let now = timeutil::now_ms();
                        let y = timeutil::today().y;
                        for r in releases::for_artist(&rs, now, y) {
                            println!("  {:?} {} | {} | {:?} | {:?}", r.kind, r.id, r.title, r.year, r.released_at);
                        }
                    }
                    Err(e) => println!("errore: {e}"),
                },
                Some("import") => {
                    let cancel = std::sync::atomic::AtomicBool::new(false);
                    let mut last = std::time::Instant::now();
                    match importer::import(&it, &arg, &cancel, |p| {
                        if last.elapsed().as_millis() > 1500 {
                            println!("  … {} {}/{} trovati {} {}", p.title, p.processed, p.total, p.matched, p.label);
                            last = std::time::Instant::now();
                        }
                    }) {
                        Ok(r) => {
                            println!("{} ({}) {} brani, {} saltati", r.name, r.source, r.tracks.len(), r.skipped.len());
                            r.tracks.iter().take(5).for_each(show);
                            r.skipped.iter().take(8).for_each(|s| println!("  saltato: {} ({}) x{}", s.label, s.reason, s.count));
                        }
                        Err(e) => println!("errore: {e}"),
                    }
                }
                _ => println!("uso: hybris yt <search|songs|artists|albums|playlists|artist|album|playlist|radio|meta|releases|import> <arg>"),
            }
        }
        Some("resolve") => {
            let ex = Extractor::new(InnerTube::new(http, repo));
            let q = if args.get(2).map(String::as_str) == Some("saver") { AudioQuality::DataSaver } else { AudioQuality::High };
            // hybris resolve <id> [high|saver] [CLIENT]: CLIENT parte per primo nella rotazione.
            if let Some(c) = args.get(3) {
                ex.prefer(c);
            }
            match ex.resolve(args.get(1).map(String::as_str).unwrap_or(""), q) {
                Ok(r) => {
                    println!(
                        "client {} itag {} {} {} kbps, {} byte, {} s, volume {}",
                        r.client,
                        r.format.itag,
                        r.format.mime_type,
                        r.format.kbps(),
                        r.format.content_length,
                        r.length_seconds,
                        r.format.loudness_db.map_or("non indicato".to_string(), |d| format!("{d:+.2} dB"))
                    );
                    // Solo per le prove locali (URL legato al nostro IP).
                    if std::env::var_os("HYBRIS_PRINT_URL").is_some() {
                        println!("{}", r.format.url);
                    }
                }
                Err(e) => println!("errore: {e}"),
            }
        }
        Some("swap") => {
            // hybris swap <playlist>: quali brani della playlist sono video e con cosa verrebbero sostituiti.
            let it = InnerTube::new(http, repo);
            let yt = ytmusic::YtMusic { it: &it };
            let swap = songswap::SongSwap::default();
            match yt.playlist(args.get(1).map(String::as_str).unwrap_or(""), None, 200, |_, _| {}) {
                Ok(p) => {
                    for t in &p.tracks {
                        let s = swap.lookup(&it, &t.id);
                        println!("{} | {} | {} | {} -> {}", t.id, t.title, t.artists, t.duration, s.as_ref().map(|t| format!("{} ({}, {})", t.id, t.duration, t.thumbnail)).unwrap_or("=".into()));
                    }
                }
                Err(e) => println!("errore: {e}"),
            }
        }
        Some("swapids") => {
            // hybris swapids <id>...: per ogni video, il brano che lo sostituisce (o "=").
            let it = InnerTube::new(http, repo);
            let swap = songswap::SongSwap::default();
            for id in &args[1..] {
                let s = swap.lookup(&it, id);
                println!("{id} -> {}", s.map(|t| format!("{} \"{}\" di {} ({})", t.id, t.title, t.artists, t.duration)).unwrap_or("=".into()));
            }
        }
        Some("suggest") => {
            // hybris suggest <testo>: suggerimenti di YouTube Music come li vede la ricerca.
            let it = InnerTube::new(http, repo);
            let yt = ytmusic::YtMusic { it: &it };
            match yt.suggestions(&args[1..].join(" ")) {
                Ok(s) => {
                    for t in &s.texts {
                        println!("testo | {t}");
                    }
                    for i in &s.items {
                        match i {
                            ytmusic::Filtered::Song(t) => println!("brano | {} | {} | {} | {}", t.id, t.title, t.artists, t.thumbnail),
                            ytmusic::Filtered::Artist(a) => println!("artista | {} | {} | {} | {}", a.id, a.name, a.subtitle, a.thumb),
                            ytmusic::Filtered::Album(a) => println!("album | {} | {} | {}", a.id, a.title, a.thumb),
                            ytmusic::Filtered::Playlist(p) => println!("playlist | {} | {} | {}", p.id, p.title, p.thumb),
                        }
                    }
                }
                Err(e) => println!("errore: {e}"),
            }
        }
        Some("probe") => {
            // Prova dei client: hybris probe <id>... mostra i formati audio offerti da ogni client.
            let it = InnerTube::new(http, repo);
            let chain = it.config.current().player_chain();
            for id in &args[1..] {
                println!("== {id}");
                for c in &chain {
                    match it.player(id, c) {
                        Ok(p) => {
                            let mut f: Vec<String> = p
                                .formats
                                .iter()
                                .map(|f| format!("{}:{}{}{} {}k", f.itag, if f.is_opus() { "opus" } else { "aac" }, if f.is_drc { "/drc" } else { "" }, if f.is_default_track { "" } else { "/alt" }, f.kbps()))
                                .collect();
                            f.sort();
                            println!("  {:<14} {:<16} {}", c.client_name, p.status, f.join(" "));
                        }
                        Err(e) => println!("  {:<14} errore {e}", c.client_name),
                    }
                }
            }
        }
        Some("play") => {
            // Prova da riga di comando: un brano per N secondi, con pausa e seek opzionali.
            let secs: u64 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(10);
            let mode = args.get(3).cloned().unwrap_or_default();
            let ids = vec![args.get(1).cloned().unwrap_or_default()];
            cli_queue(http, repo, secs, &mode, ids);
        }
        Some("discord") => {
            // Prova dello stato su Discord: hybris discord <secondi in riproduzione> [<id> [<copertina>]], poi pausa.
            let Some(app) = discord::app_id() else {
                println!("Nessun ID Discord nella build (HYBRIS_DISCORD_APP_ID)");
                return;
            };
            let secs: u64 = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(20);
            let id = args.get(2).cloned().unwrap_or_else(|| "jXKYTBJG2ok".into());
            let thumbnail = args.get(3).cloned().unwrap_or_default();
            let t = queue::Track { id: id.clone(), title: tr("Victory Lap").into(), artists: tr("SHIVA e Sfera Ebbasta").into(), duration: "3:48".into(), thumbnail, ..Default::default() };
            let mut d = discord::Discord::start(app);
            let t0 = timeutil::now_ms();
            d.update(Some(discord::Presence::new(&t, 30_000, 228_000, t0)));
            println!("[{}] stato mandato: {} per {secs} s", epoch(), t.title);
            std::thread::sleep(std::time::Duration::from_secs(secs));
            d.update(None);
            println!("[{}] pausa: lo stato deve sparire in circa 5 s", epoch());
            std::thread::sleep(std::time::Duration::from_secs(10));
            println!("[{}] fine", epoch());
        }
        Some("queue") => {
            // Prova della coda: hybris queue <secondi> [seekend|stress|nexts|prev|quality|add|crossfade|norm|raw] <id>...
            let secs: u64 = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(60);
            let mut rest: Vec<String> = args.iter().skip(2).cloned().collect();
            let mode = if rest.first().is_some_and(|m| ["seekend", "stress", "nexts", "prev", "quality", "add", "crossfade", "norm", "raw"].contains(&m.as_str())) {
                rest.remove(0)
            } else {
                String::new()
            };
            cli_queue(http, repo, secs, &mode, rest);
        }
        // Senza argomenti, o partito da solo con il PC (startup.rs): si apre la finestra.
        None | Some(startup::AUTOSTART_ARG) => {
            if let Err(e) = gui::run(http, repo) {
                diag::log(format!("Finestra non avviata: {e}"));
            }
        }
        _ => println!(
            "uso: hybris [config | search <testo> | resolve <videoId> [saver] | play <videoId> [secondi] [seek|pause] | queue <secondi> [seekend|stress|nexts|prev|quality|add|crossfade|norm] <videoId>...]"
        ),
    }
}

fn epoch() -> String {
    let ms = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    format!("{}.{:03}", ms / 1000, ms % 1000)
}

/// Prova della riproduzione senza finestra. Modi:
/// - seekend: ogni brano, appena suona, salta a 20 s dalla fine (cancello dei 15 s e passaggi);
/// - stress: ogni brano salta a 2,5 s dalla fine (tanti passaggi naturali di fila);
/// - nexts: a 5 s sei "Avanti" di fila in 150 ms, poi due "Indietro";
/// - prev: a 6 s "Indietro" (ricomincia), a 6,5 s "Indietro" (brano precedente);
/// - quality: a 6 s Risparmio dati, a 14 s di nuovo la qualità di partenza;
/// - add: coda vuota, i brani arrivano con "Aggiungi alla coda";
/// - seek / pause (solo play): come prima.
fn cli_queue(http: ureq::Agent, repo: Arc<ConfigRepository>, secs: u64, mode: &str, ids: Vec<String>) {
    use audio::{Cmd, PlayState};
    use std::time::{Duration, Instant};
    let ex = Arc::new(Extractor::new(InnerTube::new(http, repo)));
    let start_q = settings::Settings::load_from(&settings::Settings::path()).quality();
    let player = audio::Player::new(ex, start_q);
    let tracks: Vec<queue::Track> = ids.iter().map(|id| queue::Track { id: id.clone(), title: id.clone(), ..Default::default() }).collect();
    // 0,67 sulla barra = guadagno 0,3 (curva di dsp::volume_gain).
    player.send(Cmd::Volume(0.67));
    // Crossfade e normalizzazione: si misura quello che Hybris consegna a Windows (HYBRIS_TEST_TAP).
    let meter = mode == "crossfade" || mode == "norm" || mode == "raw";
    if meter {
        audio::tap_enable();
    }
    if mode == "raw" {
        player.send(Cmd::Fx(dsp::FxSettings { normalize: false, ..Default::default() }));
    }
    if mode == "crossfade" {
        player.send(Cmd::Fx(dsp::FxSettings { normalize: false, ..Default::default() }));
        player.send(Cmd::Crossfade(6));
    }
    if mode == "add" {
        tracks.into_iter().for_each(|t| player.send(Cmd::Add(t)));
    } else {
        player.send(Cmd::SetQueue(tracks, 0));
    }
    let t0 = Instant::now();
    let mut last = (String::new(), String::new(), String::new());
    let mut last_print = 0u128;
    let mut seeked_for = String::new();
    let mut fired = 0u32;
    while t0.elapsed().as_secs() < secs {
        std::thread::sleep(Duration::from_millis(250));
        let el = t0.elapsed().as_millis();
        let s = player.status();
        let qv = player.queue();
        let state = format!("{:?}", s.state);
        let key = (state.clone(), s.video_id.clone(), s.note.clone());
        if key != last || el - last_print >= 2000 {
            println!(
                "[{}] +{el:>6} ms {state} {} {} / {} ms, coda {}/{}, {} {} kbps {} {} Hz, scaricati {:?}{}",
                epoch(),
                s.video_id,
                s.position_ms,
                s.duration_ms,
                qv.current.map(|c| c + 1).unwrap_or(0),
                qv.items.len(),
                s.codec,
                s.kbps,
                s.client,
                s.rate,
                s.downloaded,
                if s.note.is_empty() { String::new() } else { format!(" [{}]", s.note) }
            );
            last_print = el;
        }
        last = key;
        if meter {
            let each = audio::tap_take().unwrap_or_default();
            let to_db = |p: f64| if p > 0.0 { 10.0 * p.log10() } else { -120.0 };
            let db = to_db(each.iter().sum());
            // Durante il crossfade: livello di ogni sessione (quella che sfuma, poi la nuova).
            let parts = if each.len() > 1 { tf!(" (sessioni: {})", each.iter().map(|p| format!("{:.1}", to_db(*p))).collect::<Vec<_>>().join(" / ")) } else { String::new() };
            println!("[{}] +{el:>6} ms uscita {db:>6.1} dBFS{parts}, {} a {} ms", epoch(), s.video_id, s.position_ms);
        }
        let last_track = qv.current.is_some_and(|c| c + 1 >= qv.items.len());
        if matches!(s.state, PlayState::Error(_)) || (s.state == PlayState::Ended && last_track) {
            break;
        }
        let at = |ms: u128, n: u32, fired: &mut u32| {
            if el >= ms && *fired < n {
                *fired = n;
                true
            } else {
                false
            }
        };
        match mode {
            "seek" if at(4000, 1, &mut fired) => player.send(Cmd::Seek(s.duration_ms.saturating_sub(8000))),
            "pause" if at(4000, 1, &mut fired) => player.send(Cmd::Toggle),
            "stress" if s.state == PlayState::Playing && seeked_for != s.video_id && s.position_ms > 300 && s.duration_ms > 10_000 => {
                player.send(Cmd::Seek(s.duration_ms - 2_500));
                seeked_for = s.video_id.clone();
            }
            "crossfade" | "seekend" if s.state == PlayState::Playing && seeked_for != s.video_id && (mode != "crossfade" || seeked_for.is_empty()) && s.position_ms > 1500 && s.duration_ms > 25_000 => {
                println!("[{}] seek a {} ms (20 s dalla fine)", epoch(), s.duration_ms - 20_000);
                player.send(Cmd::Seek(s.duration_ms - 20_000));
                seeked_for = s.video_id.clone();
            }
            "nexts" if at(5000, 1, &mut fired) => {
                println!("[{}] 6 x Avanti in fila", epoch());
                for _ in 0..6 {
                    player.send(Cmd::Next);
                    std::thread::sleep(Duration::from_millis(25));
                }
            }
            "nexts" if at(14000, 2, &mut fired) => {
                println!("[{}] Indietro (oltre 3 s: ricomincia)", epoch());
                player.send(Cmd::Prev);
            }
            "nexts" if at(14500, 3, &mut fired) => {
                println!("[{}] Indietro (sotto 3 s: brano precedente)", epoch());
                player.send(Cmd::Prev);
            }
            "prev" if at(6000, 1, &mut fired) => {
                println!("[{}] Indietro a {} ms", epoch(), s.position_ms);
                player.send(Cmd::Prev);
            }
            "prev" if at(6500, 2, &mut fired) => {
                println!("[{}] Indietro a {} ms", epoch(), s.position_ms);
                player.send(Cmd::Prev);
            }
            "norm" if at(8000, 1, &mut fired) => {
                println!("[{}] normalizzazione SPENTA", epoch());
                player.send(Cmd::Fx(dsp::FxSettings { normalize: false, ..Default::default() }));
            }
            "norm" if at(14000, 2, &mut fired) => {
                println!("[{}] normalizzazione ACCESA", epoch());
                player.send(Cmd::Fx(dsp::FxSettings::default()));
            }
            "quality" if at(6000, 1, &mut fired) => {
                println!("[{}] Qualità Risparmio dati a {} ms", epoch(), s.position_ms);
                player.send(Cmd::Quality(AudioQuality::DataSaver));
            }
            "quality" if at(14000, 2, &mut fired) => {
                println!("[{}] Qualità {start_q:?} a {} ms", epoch(), s.position_ms);
                player.send(Cmd::Quality(start_q));
            }
            _ => {}
        }
    }
    if mode == "quality" {
        player.send(Cmd::Quality(start_q));
    }
    player.send(Cmd::Stop);
    std::thread::sleep(Duration::from_millis(300));
}

