#!/usr/bin/env bash
# Invia l'APK release di Hybris su Telegram tramite il bot di Lucy.
# Uso: tools/send-apk-telegram.sh "didascalia" [percorso.apk]  (di base l'APK release)
# Token e chatId si leggono da %USERPROFILE%\.hybris\telegram.json e non vengono mai stampati.
set -euo pipefail

CAPTION="${1:?Serve una didascalia}"
DIR="$(cd "$(dirname "$0")/.." && pwd)"
# Di base l'APK release: android/app/build/outputs/apk/release/app-release.apk (nessuna versione a pagamento).
APK="${2:-$DIR/android/app/build/outputs/apk/release/app-release.apk}"
CONF="${USERPROFILE:-$HOME}/.hybris/telegram.json"

[ -f "$APK" ] || { echo "APK non trovato: $APK (compilalo con gradlew :app:assembleRelease)" >&2; exit 1; }
[ -f "$CONF" ] || { echo "Config Telegram non trovata" >&2; exit 1; }
# Su Git Bash curl/python possono essere quelli di Windows: servono percorsi C:\...
if command -v cygpath >/dev/null 2>&1; then APK="$(cygpath -w "$APK")"; CONF="$(cygpath -w "$CONF")"; fi

PY=python
command -v "$PY" >/dev/null 2>&1 || PY=python3
read_key() { "$PY" -I -c "import json,sys;print(json.load(open(sys.argv[1],encoding='utf-8'))[sys.argv[2]])" "$CONF" "$1"; }
TOKEN="$(read_key token)"
CHAT="$(read_key chatId)"

VERSION="$(grep -m1 -o 'versionName = "[^"]*"' "$DIR/android/app/build.gradle.kts" | cut -d'"' -f2)"
NAME="${HYBRIS_FILE_NAME:-Hybris-${VERSION:-release}.apk}"
# Con HYBRIS_FILE_NAME si manda anche un altro file (per esempio l'EXE di Windows).
TYPE="application/vnd.android.package-archive"
case "$NAME" in *.exe) TYPE="application/vnd.microsoft.portable-executable" ;; *.apk) ;; *) TYPE="application/octet-stream" ;; esac

# La didascalia passa da un file UTF-8: il curl di Windows ricodifica gli argomenti
# nella codepage di sistema e Telegram rifiuta le lettere accentate.
CAPFILE="$(mktemp)"
trap 'rm -f "$CAPFILE"' EXIT
printf '%s' "$CAPTION" > "$CAPFILE"
CAPARG="$CAPFILE"
command -v cygpath >/dev/null 2>&1 && CAPARG="$(cygpath -w "$CAPFILE")"

# Il token resta solo nell'URL della richiesta; la risposta viene ridotta a ok/errore.
RESP="$(curl -sS --max-time 300 \
  -F "document=@${APK};filename=${NAME};type=${TYPE}" \
  --form-string "chat_id=${CHAT}" \
  -F "caption=<${CAPARG};type=text/plain;charset=utf-8" \
  "https://api.telegram.org/bot${TOKEN}/sendDocument")"
unset TOKEN CHAT

printf '%s' "$RESP" | "$PY" -I -c "
import json,sys
r=json.load(sys.stdin)
if r.get('ok'):
    d=r['result'].get('document',{})
    print('Inviato:', d.get('file_name'), d.get('file_size'), 'byte, messaggio', r['result'].get('message_id'))
else:
    print('Errore Telegram:', r.get('error_code'), r.get('description')); sys.exit(1)
"
