"""
Aggiornamento automatico dei parametri InnerTube di Hybris.

  python innertube_config.py check            controlla e basta (non pubblica)
  python innertube_config.py publish          pubblica solo se qualcosa è cambiato
  python innertube_config.py publish --force  pubblica comunque (nuovo issuedAt)
  python innertube_config.py verify           scarica il file online e ne verifica la firma
  python innertube_config.py probe            prova ogni client candidato e stampa l'esito

Cosa fa "publish":
  1. legge da music.youtube.com la versione attuale del client WEB_REMIX e la prova con una
     ricerca vera: se YouTube la rifiuta tiene quella di prima;
  2. raccoglie i client "player" candidati: quelli già pubblicati più quelli che il progetto
     yt-dlp ha nella sua ultima versione (letti dal sorgente come testo, MAI eseguito);
  3. prova ogni candidato come farebbe l'app: chiede un brano noto e scarica davvero l'inizio e
     la fine dell'audio. Un client che dà gli URL ma poi riceve 403 (token anti-bot), anche solo
     dopo il primo MB, è scartato;
  4. pubblica la catena dei client che funzionano, nell'ordine in cui l'app li proverà;
  5. firma il file con la chiave privata (ECDSA P-256, mai nel progetto), lo pubblica su
     Cloudflare Pages con wrangler e avvisa su Telegram (Lucy) solo se qualcosa non va
     o se il client principale è cambiato.

Usa solo la libreria standard e openssl di Git for Windows. Non stampa mai chiavi o token.
"""
import argparse
import ast
import base64
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
PUBLISH_DIR = HERE / "published"
# Wrangler installato qui con versione fissa (package.json + package-lock.json): il task
# pianificato non scarica mai codice nuovo da npm. Per aggiornarlo: npm install wrangler@X.Y.Z
WRANGLER = HERE / "node_modules" / ".bin" / "wrangler.cmd"
CONFIG_FILE = PUBLISH_DIR / "config.json"
KEY_DIR = Path(os.environ.get("USERPROFILE", str(Path.home()))) / ".hybris" / "config-signing"
PRIVATE_KEY = KEY_DIR / "private.pem"
PUBLIC_KEY_B64 = KEY_DIR / "public.b64"
LOG_FILE = KEY_DIR / "job.log"
TELEGRAM = Path(os.environ.get("USERPROFILE", str(Path.home()))) / ".hybris" / "telegram.json"

PROJECT = "hybris-config"
LIVE_URL = f"https://{PROJECT}.pages.dev/config.json"
OPENSSL_CANDIDATES = [
    r"C:\Program Files\Git\usr\bin\openssl.exe",
    r"C:\Program Files\Git\ucrt64\bin\openssl.exe",
    r"C:\Program Files\Git\mingw64\bin\openssl.exe",
    "openssl",
]
# Brani di prova: un video ufficiale stabile da anni e un brano musicale molto ascoltato.
TEST_VIDEOS = ["dQw4w9WgXcQ", "kJQP7kiw5Fk"]
# Sessioni anonime provate prima di scartare un client (vedi player_works).
SESSIONS = 4
# Avviato da Utilità di pianificazione con pythonw: nessuna finestra per openssl e wrangler.
NO_WINDOW = {"creationflags": 0x08000000} if os.name == "nt" else {}

YTDLP_RELEASE_API = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
YTDLP_SOURCE = "https://raw.githubusercontent.com/yt-dlp/yt-dlp/{tag}/yt_dlp/extractor/youtube/_base.py"
MAX_CHAIN = 4
# Ordine di preferenza tra client nuovi a parità di esito (i già pubblicati restano davanti).
PREFERENCE = ["VISIONOS", "IOS_PRODUCER", "ANDROID_VR", "IOS", "ANDROID"]

VISIONOS_DEVICE = {
    "clientScreen": "WATCH", "platform": "MOBILE", "deviceMake": "Apple",
    "deviceModel": "RealityDevice17,1", "osName": "visionOS", "osVersion": "26.6.0.23O770",
}
# Valori integrati nell'app (InnerTubeDefaults): base se non c'è ancora niente di pubblicato.
DEFAULT_PLAYER = {
    "clientName": "VISIONOS",
    "clientVersion": "1.04",
    "apiKey": "",
    "userAgent": "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; IT)",
    "baseUrl": "https://youtubei.googleapis.com/youtubei/v1/",
    "clientId": "101",
    "context": VISIONOS_DEVICE,
}
DEFAULT_MUSIC = {
    "clientName": "WEB_REMIX",
    "clientVersion": "1.20260804.16.00",
    "apiKey": "",
    "userAgent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
    "baseUrl": "https://music.youtube.com/youtubei/v1/",
}
CLIENT_IDS = {"WEB_REMIX": "67", "VISIONOS": "101", "IOS": "5", "ANDROID_VR": "28", "WEB": "1", "ANDROID": "3"}
VERSION_RE = re.compile(r'"INNERTUBE_CLIENT_VERSION"\s*:\s*"([0-9]{1,4}(?:\.[0-9]{1,10}){1,4})"')

# Stesse regole del validatore dell'app (InnerTubeConfigValidator): un client che non le
# rispetta verrebbe scartato dal telefono, quindi non si pubblica nemmeno.
NAME_RE = re.compile(r"^[A-Z][A-Z0-9_]{1,39}$")
VERSION_FIELD_RE = re.compile(r"^[0-9]{1,4}(\.[0-9]{1,10}){1,4}$")
UA_RE = re.compile(r"^[A-Za-z0-9 ._,;:/()+-]{8,256}$")
CTX_KEY_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9]{1,39}$")
CTX_VALUE_RE = re.compile(r"^[A-Za-z0-9 ._,;:/()+-]{0,256}$")
RESERVED_CTX = {"clientName", "clientVersion", "hl", "gl", "visitorData"}
# Stessi domini ammessi dall'app (InnerTubeConfigValidator.ALLOWED_HOSTS).
ALLOWED_HOSTS = {"youtubei.googleapis.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube.com"}


def log(msg: str) -> None:
    line = time.strftime("%Y-%m-%d %H:%M:%S ") + msg
    print(line, flush=True)
    try:
        KEY_DIR.mkdir(parents=True, exist_ok=True)
        with open(LOG_FILE, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except OSError:
        pass


def http(url: str, body: dict | None = None, headers: dict | None = None, timeout: int = 25,
         max_bytes: int | None = None) -> tuple[int, str | bytes]:
    data = json.dumps(body).encode() if body is not None else None
    # Cloudflare rifiuta lo User-Agent predefinito di urllib (403).
    req = urllib.request.Request(url, data=data, headers={"User-Agent": "hybris-config-check/1.0", **(headers or {})},
                                 method="POST" if data else "GET")
    if data:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            if max_bytes is not None:
                return r.status, r.read(max_bytes)
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except (urllib.error.URLError, TimeoutError, OSError) as e:
        return 0, type(e).__name__


def headers_for(c: dict) -> dict:
    h = {
        "User-Agent": c["userAgent"],
        "X-Goog-Api-Format-Version": "2",
        "X-YouTube-Client-Version": c["clientVersion"],
    }
    cid = c.get("clientId") or CLIENT_IDS.get(c["clientName"])
    if cid:
        h["X-YouTube-Client-Name"] = cid
    if c["clientName"] == "WEB_REMIX":
        h["Origin"] = "https://music.youtube.com"
        h["Referer"] = "https://music.youtube.com/"
    return h


def endpoint(c: dict, name: str, extra: str = "") -> str:
    key = f"&key={c['apiKey']}" if c.get("apiKey") else ""
    return f"{c['baseUrl']}{name}?prettyPrint=false{key}{extra}"


def client_ctx(c: dict, visitor: str | None = None) -> dict:
    ctx = {"clientName": c["clientName"], "clientVersion": c["clientVersion"], "hl": "it", "gl": "IT"}
    extra = c.get("context")
    if extra is None and c["clientName"] == "VISIONOS":
        extra = VISIONOS_DEVICE
    ctx.update(extra or {})
    if visitor:
        ctx["visitorData"] = visitor
    return ctx


def spec_key(c: dict) -> tuple:
    return c["clientName"], c["clientVersion"], c["userAgent"], json.dumps(c.get("context") or {}, sort_keys=True)


def valid_spec(c: dict) -> bool:
    if not NAME_RE.match(c.get("clientName", "")) or not VERSION_FIELD_RE.match(c.get("clientVersion", "")):
        return False
    if not UA_RE.match(c.get("userAgent", "")) or not re.match(r"^[0-9]{0,4}$", c.get("clientId", "")):
        return False
    m = re.match(r"^https://([a-z.]+)/youtubei/v1/?$", c.get("baseUrl", ""))
    if not m or m.group(1) not in ALLOWED_HOSTS:
        return False
    ctx = c.get("context") or {}
    if len(ctx) > 16:
        return False
    for k, v in ctx.items():
        if not CTX_KEY_RE.match(k) or k in RESERVED_CTX:
            return False
        if isinstance(v, bool) or not (isinstance(v, int) and 0 <= v <= 1_000_000_000 or isinstance(v, str) and CTX_VALUE_RE.match(v)):
            return False
    return True


# ---------------------------------------------------------------- client da yt-dlp

def _literal(node):
    """Valore di un nodo AST solo se è un letterale; le espressioni (chiamate, enum…) diventano None."""
    if isinstance(node, ast.Constant):
        return node.value
    if isinstance(node, ast.Dict):
        out = {}
        for k, v in zip(node.keys, node.values):
            if isinstance(k, ast.Constant) and isinstance(k.value, str):
                out[k.value] = _literal(v)
        return out
    if isinstance(node, (ast.List, ast.Tuple)):
        return [_literal(x) for x in node.elts]
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.USub) and isinstance(node.operand, ast.Constant):
        return -node.operand.value
    return None


def ytdlp_clients() -> tuple[str | None, list[dict]]:
    """
    Client InnerTube dell'ultima versione di yt-dlp. Il sorgente viene solo analizzato come
    testo (ast): nessuna riga di codice scaricato viene eseguita.
    """
    status, text = http(YTDLP_RELEASE_API, headers={"Accept": "application/vnd.github+json"})
    if status != 200:
        log(f"yt-dlp: release non letta (HTTP {status}), uso solo i client già pubblicati")
        return None, []
    tag = json.loads(text).get("tag_name", "")
    if not re.match(r"^[0-9]{4}\.[0-9]{2}\.[0-9]{2}(\.[0-9]+)?$", tag):
        log("yt-dlp: nome della release inatteso, ignoro")
        return None, []
    status, src = http(YTDLP_SOURCE.format(tag=tag))
    if status != 200:
        log(f"yt-dlp {tag}: sorgente non letto (HTTP {status})")
        return tag, []
    try:
        tree = ast.parse(src)
    except SyntaxError:
        log(f"yt-dlp {tag}: sorgente non analizzabile")
        return tag, []
    clients = None
    for n in tree.body:
        if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "INNERTUBE_CLIENTS" for t in n.targets):
            clients = _literal(n.value)
    if not isinstance(clients, dict):
        log(f"yt-dlp {tag}: elenco dei client non trovato (struttura cambiata?)")
        return tag, []
    out = []
    for key, cfg in clients.items():
        if not isinstance(cfg, dict):
            continue
        # Senza JavaScript (come l'app) servono client che danno URL diretti.
        if cfg.get("REQUIRE_JS_PLAYER", True) is not False:
            continue
        client = ((cfg.get("INNERTUBE_CONTEXT") or {}).get("client")) or {}
        name, version, ua = client.get("clientName"), client.get("clientVersion"), client.get("userAgent")
        if not (isinstance(name, str) and isinstance(version, str) and isinstance(ua, str)):
            continue
        host = cfg.get("INNERTUBE_HOST") if isinstance(cfg.get("INNERTUBE_HOST"), str) else "www.youtube.com"
        cid = cfg.get("INNERTUBE_CONTEXT_CLIENT_NAME")
        ctx = {k: v for k, v in client.items() if k not in RESERVED_CTX and isinstance(v, (str, int)) and not isinstance(v, bool)}
        spec = {
            "clientName": name, "clientVersion": version, "apiKey": "", "userAgent": ua,
            "baseUrl": f"https://{host}/youtubei/v1/", "clientId": str(cid) if isinstance(cid, int) else "",
            "context": ctx,
        }
        if valid_spec(spec):
            out.append(spec)
        else:
            log(f"yt-dlp {tag}: client {key} con valori non ammessi dall'app, ignorato")
    log(f"yt-dlp {tag}: {len(out)} client senza JavaScript: " + ", ".join(f"{c['clientName']} {c['clientVersion']}" for c in out))
    return tag, out


# ---------------------------------------------------------------- controlli su YouTube

def live_music_version(ua: str) -> str | None:
    status, text = http("https://music.youtube.com/", headers={
        "User-Agent": ua, "Accept-Language": "it-IT,it;q=0.9", "Cookie": "SOCS=CAI",
    })
    m = VERSION_RE.search(text) if status == 200 else None
    return m.group(1) if m else None


def music_works(c: dict) -> tuple[bool, str]:
    status, text = http(endpoint(c, "search"), {"context": {"client": client_ctx(c)}, "query": "queen bohemian rhapsody"}, headers_for(c))
    if status != 200:
        return False, f"HTTP {status}"
    ok = "musicResponsiveListItemRenderer" in text or "musicCardShelfRenderer" in text
    return ok, "risultati presenti" if ok else "nessun risultato nella risposta"


def player_works(c: dict) -> tuple[bool, str]:
    """YouTube limita a caso alcune sessioni (12/2026: 3 su 8 con VISIONOS) e l'app ne chiede un'altra:
    un client si scarta solo se l'audio è rifiutato in tutte le sessioni di prova."""
    for attempt in range(SESSIONS):
        ok, why = player_works_once(c)
        if ok or "rifiutato" not in why:
            break
        time.sleep(2)
    return ok, why + (f", sessione {attempt + 1}" if attempt else "")


def player_works_once(c: dict) -> tuple[bool, str]:
    """Come l'app: visitor_id, player e poi l'inizio e la fine dell'audio. Deve riuscire su tutti i brani di prova."""
    status, text = http(endpoint(c, "visitor_id"), {"context": {"client": client_ctx(c)}}, headers_for(c))
    visitor = None
    if status == 200:
        try:
            visitor = json.loads(text).get("responseContext", {}).get("visitorData")
        except ValueError:
            pass
    for video in TEST_VIDEOS:
        tok = secrets.token_urlsafe(9)
        body = {"context": {"client": client_ctx(c, visitor)}, "videoId": video, "contentCheckOk": True, "racyCheckOk": True}
        status, text = http(endpoint(c, "player", f"&t={tok}&id={video}"), body, headers_for(c))
        if status != 200:
            return False, f"{video}: player HTTP {status}"
        try:
            r = json.loads(text)
        except ValueError:
            return False, f"{video}: risposta non JSON"
        ps = r.get("playabilityStatus", {}).get("status")
        if ps != "OK":
            return False, f"{video}: stato {ps}"
        audio = [f for f in r.get("streamingData", {}).get("adaptiveFormats", [])
                 if f.get("mimeType", "").startswith("audio/") and f.get("url")]
        if not audio:
            return False, f"{video}: nessun flusso audio diretto"
        status, data = http(audio[0]["url"], headers={"User-Agent": c["userAgent"], "Range": "bytes=0-65535"}, max_bytes=65536)
        if status not in (200, 206) or not isinstance(data, bytes) or len(data) < 1024:
            return False, f"{video}: audio rifiutato (HTTP {status})"
        # Senza token alcuni client (ANDROID_VR, 12/2026) ricevono il primo MB e poi 403: si prova
        # anche ogni formato dall'inizio alla fine, con l'intervallo aperto che usa l'app Android.
        for f in audio:
            size = int(f.get("contentLength") or 0)
            ranges = ["0-"] + ([f"{max(0, size - 65536)}-{size - 1}"] if size else [])
            for rng in ranges:
                status, data = http(f["url"], headers={"User-Agent": c["userAgent"], "Range": f"bytes={rng}"}, max_bytes=65536)
                if status not in (200, 206) or not isinstance(data, bytes) or len(data) < 1024:
                    return False, f"{video}: audio itag {f.get('itag')} rifiutato oltre l'inizio (HTTP {status}, byte {rng})"
    return True, f"audio scaricato da {len(TEST_VIDEOS)} brani"


def build_chain(published: list[dict], harvested: list[dict]) -> tuple[list[dict], list[str]]:
    """Prova i candidati e restituisce la catena dei funzionanti (max MAX_CHAIN, un solo client per nome)."""
    seen, candidates = set(), []
    pref = {n: i for i, n in enumerate(PREFERENCE)}
    newcomers = sorted(harvested, key=lambda c: pref.get(c["clientName"], len(PREFERENCE)))
    for c in published + newcomers:
        if valid_spec(c) and spec_key(c) not in seen:
            seen.add(spec_key(c))
            candidates.append(c)
    chain, notes, names = [], [], set()
    for c in candidates:
        if c["clientName"] in names:
            continue  # di questo client funziona già una versione più in alto nella catena
        ok, why = player_works(c)
        log(f"player {c['clientName']} {c['clientVersion']}: {'OK' if ok else 'NO'} ({why})")
        notes.append(f"{c['clientName']} {c['clientVersion']}: {'ok' if ok else why}")
        if ok:
            chain.append(c)
            names.add(c["clientName"])
            if len(chain) >= MAX_CHAIN:
                break
    return chain, notes


# ---------------------------------------------------------------- firma

def openssl() -> str:
    for c in OPENSSL_CANDIDATES:
        if c == "openssl" or Path(c).exists():
            return c
    raise SystemExit("openssl non trovato")


def sign(payload: bytes) -> str:
    if not PRIVATE_KEY.exists():
        raise SystemExit(f"chiave privata mancante in {KEY_DIR}")
    with tempfile.TemporaryDirectory() as td:
        src = Path(td) / "payload.json"
        src.write_bytes(payload)
        sig = subprocess.run([openssl(), "dgst", "-sha256", "-sign", str(PRIVATE_KEY), str(src)],
                             capture_output=True, check=True, **NO_WINDOW).stdout
    return base64.b64encode(sig).decode()


def verify(envelope_text: str) -> dict:
    """Verifica la firma con la chiave pubblica (come fa l'app) e restituisce il payload."""
    env = json.loads(envelope_text)
    payload = base64.b64decode(env["payload"], validate=True)
    sig = base64.b64decode(env["signature"], validate=True)
    der = base64.b64decode(PUBLIC_KEY_B64.read_text().strip())
    with tempfile.TemporaryDirectory() as td:
        pub, p, s = Path(td) / "pub.der", Path(td) / "p.json", Path(td) / "s.bin"
        pub.write_bytes(der)
        p.write_bytes(payload)
        s.write_bytes(sig)
        r = subprocess.run([openssl(), "dgst", "-sha256", "-verify", str(pub), "-keyform", "DER", "-signature", str(s), str(p)],
                           capture_output=True, text=True, **NO_WINDOW)
    if r.returncode != 0 or "Verified OK" not in r.stdout:
        raise ValueError("firma non valida")
    return json.loads(payload)


# L'app 1.03 accetta al massimo 8 KB di contenuto: oltre ignorerebbe il file.
MAX_PAYLOAD = 8000


def build_envelope(chain: list[dict], music: dict) -> tuple[str, dict]:
    # "player" resta per le app fino alla 1.03, che non conoscono la catena "players".
    payload = {"issuedAt": int(time.time()), "player": chain[0], "players": chain, "music": music}
    raw = json.dumps(payload, separators=(",", ":"), ensure_ascii=True).encode()
    if len(raw) > MAX_PAYLOAD:
        raise SystemExit(f"contenuto troppo grande ({len(raw)} byte)")
    env = {"payload": base64.b64encode(raw).decode(), "signature": sign(raw)}
    text = json.dumps(env, separators=(",", ":"))
    verify(text)  # mai pubblicare qualcosa che l'app rifiuterebbe
    return text, payload


def published_payload() -> dict | None:
    if not CONFIG_FILE.exists():
        return None
    try:
        return verify(CONFIG_FILE.read_text(encoding="utf-8"))
    except Exception:
        return None


def published_chain(p: dict) -> list[dict]:
    chain = p.get("players") or [p["player"]]
    out = []
    for c in chain:
        c = dict(c)
        if "context" not in c and c["clientName"] == "VISIONOS":
            c["context"] = VISIONOS_DEVICE  # file della 1.03: il contesto era nel codice dell'app
        c.setdefault("clientId", CLIENT_IDS.get(c["clientName"], ""))
        out.append(c)
    return out


# ---------------------------------------------------------------- pubblicazione e avvisi

def deploy(branch: str) -> None:
    if not re.match(r"^[a-z0-9-]{1,28}$", branch):
        raise SystemExit(f"nome del ramo non ammesso: {branch}")
    if not WRANGLER.exists():
        raise SystemExit(f"wrangler non installato: esegui npm ci in {HERE}")
    cmd = [str(WRANGLER), "pages", "deploy", str(PUBLISH_DIR), "--project-name", PROJECT, "--branch", branch, "--commit-dirty=true"]
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", **NO_WINDOW)
    if r.returncode != 0:
        tail = (r.stdout + r.stderr).strip().splitlines()[-5:]
        raise SystemExit("deploy non riuscito: " + " | ".join(tail))


def telegram(text: str) -> None:
    try:
        cfg = json.loads(TELEGRAM.read_text(encoding="utf-8"))
        token, chat = cfg.get("token") or cfg.get("bot_token"), cfg.get("chat_id") or cfg.get("chatId")
        if not token or not chat:
            log("Telegram: credenziali non trovate, avviso non inviato")
            return
        status, _ = http(f"https://api.telegram.org/bot{token}/sendMessage", {"chat_id": chat, "text": text})
        log("Telegram: avviso inviato" if status == 200 else f"Telegram: errore HTTP {status}")
    except Exception as e:  # niente dettagli: potrebbero contenere il token
        log(f"Telegram: avviso non inviato ({type(e).__name__})")


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    ap = argparse.ArgumentParser()
    ap.add_argument("command", choices=["check", "publish", "verify", "probe"])
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--branch", default="main")
    ap.add_argument("--players-json", help="solo per prove: catena di client da pubblicare così com'è (file JSON)")
    ap.add_argument("--no-ytdlp", action="store_true", help="non leggere i client di yt-dlp")
    ap.add_argument("--no-notify", action="store_true")
    a = ap.parse_args()

    if a.command == "verify":
        url = LIVE_URL if a.branch == "main" else f"https://{a.branch}.{PROJECT}.pages.dev/config.json"
        status, text = http(url)
        if status != 200:
            log(f"verify: {url} HTTP {status}")
            return 1
        p = verify(text)
        chain = " > ".join(f"{c['clientName']} {c['clientVersion']}" for c in published_chain(p))
        log(f"verify: firma valida, issuedAt {p['issuedAt']}, player {chain}, music {p['music']['clientVersion']}")
        return 0

    current = published_payload() or {"issuedAt": 0, "player": DEFAULT_PLAYER, "music": DEFAULT_MUSIC}
    old_chain = published_chain(current)
    music = dict(current["music"])
    problems = []

    if a.command == "probe":
        _, harvested = ([], []) if a.no_ytdlp else ytdlp_clients()
        chain, _ = build_chain(old_chain, harvested)
        log("probe: catena possibile: " + (" > ".join(f"{c['clientName']} {c['clientVersion']}" for c in chain) or "nessun client funziona"))
        return 0

    version = live_music_version(music["userAgent"])
    if version is None:
        log("music: versione non trovata nella pagina di YouTube Music, tengo quella attuale")
    elif version != music["clientVersion"]:
        candidate = dict(music, clientVersion=version)
        ok, why = music_works(candidate)
        log(f"music: {music['clientVersion']} -> {version}, prova ricerca: {why}")
        if ok:
            music = candidate
        else:
            problems.append(f"la nuova versione music {version} non supera la prova ({why})")
    else:
        ok, why = music_works(music)
        log(f"music: {version} invariata, prova ricerca: {why}")
        if not ok:
            problems.append(f"ricerca con la versione music attuale non riuscita ({why})")

    if a.players_json:
        chain = json.loads(Path(a.players_json).read_text(encoding="utf-8"))
        log("player: catena da file (prova): " + " > ".join(f"{c['clientName']} {c['clientVersion']}" for c in chain))
    else:
        harvested = [] if a.no_ytdlp else ytdlp_clients()[1]
        chain, notes = build_chain(old_chain, harvested)
        if not chain:
            # Nessun client funziona: si lascia il file com'è (l'app ha comunque NewPipe come riserva).
            problems.append("nessun client player dà audio (" + "; ".join(notes) + "). Nell'app resta solo NewPipe: serve un intervento")
            chain = old_chain

    head_changed = bool(chain) and old_chain and chain[0]["clientName"] != old_chain[0]["clientName"]
    changed = ([spec_key(c) for c in chain] != [spec_key(c) for c in old_chain] or music != current["music"]
               or current["issuedAt"] == 0 or "players" not in current)
    if a.command == "publish" and not a.no_notify:
        if problems:
            telegram("Hybris, controllo InnerTube: " + "; ".join(problems))
        elif head_changed:
            telegram(f"Hybris: YouTube ha cambiato qualcosa, ora l'app usa {chain[0]['clientName']} {chain[0]['clientVersion']} "
                     f"invece di {old_chain[0]['clientName']}. Nessun intervento necessario.")

    if a.command == "check":
        log("check: " + ("ci sono novità da pubblicare" if changed else "niente da pubblicare"))
        return 0
    if not changed and not a.force:
        log("publish: niente di cambiato, non pubblico")
        return 0

    text, payload = build_envelope(chain, music)
    PUBLISH_DIR.mkdir(exist_ok=True)
    backup = CONFIG_FILE.read_text(encoding="utf-8") if CONFIG_FILE.exists() else None
    CONFIG_FILE.write_text(text, encoding="utf-8")
    (PUBLISH_DIR / "_headers").write_text("/config.json\n  Cache-Control: max-age=300\n  Content-Type: application/json\n", encoding="utf-8")
    try:
        deploy(a.branch)
    except SystemExit:
        # Mai lasciare in locale un file che online non c'è: al giro dopo sembrerebbe già pubblicato.
        if backup is not None:
            CONFIG_FILE.write_text(backup, encoding="utf-8")
        else:
            CONFIG_FILE.unlink()
        raise
    if a.branch != "main":  # la copia locale segue solo main
        if backup is not None:
            CONFIG_FILE.write_text(backup, encoding="utf-8")
        else:
            CONFIG_FILE.unlink()
    log(f"publish: pubblicato issuedAt {payload['issuedAt']} su {a.branch} (player "
        + " > ".join(f"{c['clientName']} {c['clientVersion']}" for c in chain) + f", music {music['clientVersion']})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
