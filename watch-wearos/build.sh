#!/usr/bin/env bash
# Construit l'APK de la montre (Galaxy Watch SM-R800 sous Wear OS) sans Gradle (aapt2 + javac + d8 + apksigner).
# Prérequis : JDK 17+, Android SDK avec build-tools;37.0.0 et platforms;android-30.
# Usage : ./build.sh            -> build/nouvelan-montre.apk
#         ./build.sh --install  -> construit, installe et lance sur la montre ($WATCH, défaut 192.168.1.197:45455)
#         ./build.sh --restore-home -> rend l'écran d'accueil au cadran Wear OS (fin du kiosque)
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/37.0.0"
JAR="$SDK/platforms/android-30/android.jar"
OUT="$HERE/build"
KEYSTORE="${KIOSK_KEYSTORE:-$HOME/.config/noel-kiosk/kiosk.jks}"
VERSION_CODE="${VERSION_CODE:-$(date +%y%m%d%H)}"
ADB="${ADB:-/mnt/c/platform-tools/adb.exe}"
WATCH="${WATCH:-192.168.1.197:45455}"
PKG=fr.nouvelan2027.montre

if [ "${1:-}" = "--restore-home" ]; then   # quitte le kiosque pour de bon : le cadran redevient l'accueil
  exec "$ADB" -s "$WATCH" shell cmd package set-home-activity \
    com.google.android.wearable.sysui/com.google.android.wearable.sysui.mainui.activity.SysUiActivity
fi

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/gen" "$OUT/dex"

"$BT/aapt2" compile --dir "$HERE/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest "$HERE/AndroidManifest.xml" "$OUT/res.zip" \
  --java "$OUT/gen" --min-sdk-version 30 --target-sdk-version 30 --version-code "$VERSION_CODE" --version-name 1.0

javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -classpath "$JAR" -d "$OUT/classes" \
  $(find "$HERE/src" "$OUT/gen" -name '*.java')

"$BT/d8" --release --min-api 30 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python3 -c "import sys,zipfile; zipfile.ZipFile(sys.argv[1],'a').write(sys.argv[2],'classes.dex')" "$OUT/unsigned.apk" "$OUT/dex/classes.dex"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -keystore "$KEYSTORE" -storepass noelkiosk -keypass noelkiosk -alias kiosk \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Noel 2026 Kiosk" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:noelkiosk --out "$OUT/nouvelan-montre.apk" "$OUT/aligned.apk"
echo "APK : $OUT/nouvelan-montre.apk"

if [ "${1:-}" = "--install" ]; then
  "$ADB" connect "$WATCH" >/dev/null || true
  APK="$OUT/nouvelan-montre.apk"
  case "$ADB" in *.exe) APK="$(wslpath -w "$APK")" ;; esac
  "$ADB" -s "$WATCH" install -r "$APK"
  "$ADB" -s "$WATCH" shell pm grant "$PKG" android.permission.BODY_SENSORS
  "$ADB" -s "$WATCH" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow   # repasser au premier plan depuis le service
  "$ADB" -s "$WATCH" shell dumpsys deviceidle whitelist +"$PKG" >/dev/null   # pas de mise en veille réseau
  # Kiosque : l'appli devient l'écran d'accueil (retour au cadran : ./build.sh --restore-home)
  "$ADB" -s "$WATCH" shell cmd package set-home-activity "$PKG/.MainActivity"
  "$ADB" -s "$WATCH" shell am start -n "$PKG/.MainActivity"
fi
