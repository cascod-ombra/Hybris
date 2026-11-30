#!/usr/bin/env bash
# Compila la versione personale di Hybris per Windows (Pro su questo PC per sempre, anche dopo
# gli aggiornamenti fatti dall'app con l'EXE pubblico) in windows/target/owner/.
# Cartella di build separata: l'EXE pubblico (windows/target/release/hybris.exe) non si tocca.
# NON va su GitHub né su Drive. Per mandarla su Telegram:
#   HYBRIS_FILE_NAME="Hybris-<versione>.exe" tools/send-apk-telegram.sh "didascalia" windows/target/owner/Hybris-owner.exe
set -euo pipefail

DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$DIR/windows"
export HYBRIS_OWNER_PRO=1
export CARGO_TARGET_DIR="$DIR/windows/target/owner-build"
if command -v cmd >/dev/null 2>&1; then
  cmd //c "start /low /b /wait cargo build --release < NUL"
else
  cargo build --release
fi
mkdir -p "$DIR/windows/target/owner"
cp -f "$CARGO_TARGET_DIR/release/hybris.exe" "$DIR/windows/target/owner/Hybris-owner.exe"
echo "Versione personale: $DIR/windows/target/owner/Hybris-owner.exe"
