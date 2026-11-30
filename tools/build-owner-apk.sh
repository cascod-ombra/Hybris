#!/usr/bin/env bash
# Compila la versione personale di Hybris (Pro su questo telefono per sempre, anche dopo gli
# aggiornamenti fatti dall'app con l'APK pubblico) e la mette in android/app/build/outputs/owner/.
# È quella che manda tools/send-apk-telegram.sh. NON va su GitHub né su Drive: l'APK pubblico
# è android/app/build/outputs/apk/release/app-release.apk di una build normale.
# Serve JAVA_HOME (JDK 17).
set -euo pipefail

DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$DIR/android/app/build/outputs/owner"
REL="$DIR/android/app/build/outputs/apk/release/app-release.apk"
[ -n "${JAVA_HOME:-}" ] || { echo "Imposta JAVA_HOME (JDK 17)" >&2; exit 1; }

# L'APK pubblico eventualmente già compilato si mette da parte: la build personale lo sovrascrive.
SAVED=""
if [ -f "$REL" ]; then SAVED="$(mktemp)"; cp "$REL" "$SAVED"; fi

cd "$DIR/android"
if command -v cmd >/dev/null 2>&1; then
  cmd //c "start /low /b /wait .\gradlew.bat :app:assembleRelease -Phybris.ownerPro=true -q < NUL"
else
  ./gradlew :app:assembleRelease -Phybris.ownerPro=true -q
fi
grep -q "OWNER_PRO = true" app/build/generated/source/buildConfig/release/com/hybris/app/BuildConfig.java \
  || { echo "La build non è quella personale" >&2; exit 1; }

mkdir -p "$OUT"
mv -f "$REL" "$OUT/Hybris-owner.apk"
# Torna l'APK pubblico (se c'era), così non si confondono mai.
if [ -n "$SAVED" ]; then mv -f "$SAVED" "$REL"; fi
echo "Versione personale: $OUT/Hybris-owner.apk"
