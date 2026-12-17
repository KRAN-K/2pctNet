#!/bin/bash
# Builds and signs 2PctNet.apk without Gradle. Needs JDK 17+ and the Android SDK (ANDROID_HOME).
set -e
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?set ANDROID_HOME}}
BT=$SDK/build-tools/35.0.0
AJ=$SDK/platforms/android-34/android.jar
P=$(cd "$(dirname "$0")" && pwd); B=$P/build; OUT=$P/2PctNet.apk
KS=${KEYSTORE:-$P/2pctnet.keystore}; KPASS=${KEYSTORE_PASS:-2pctnet}
rm -rf "$B"; mkdir -p "$B/gen" "$B/classes" "$B/dex"
"$BT/aapt2" compile --dir "$P/res" -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$AJ" --manifest "$P/AndroidManifest.xml" --min-sdk-version 24 --target-sdk-version 33 \
  --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-1.0}" --java "$B/gen" "$B/res.zip"
javac --release 8 -g:none -Xlint:-options -cp "$AJ" -d "$B/classes" $(find "$B/gen" "$P/src" -name '*.java')
"$BT/d8" --lib "$AJ" --min-api 24 --thread-count 1 --output "$B/dex" $(find "$B/classes" -name '*.class')
(cd "$B/dex" && zip -q -j "$B/base.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$B/base.apk" "$B/aligned.apk"
if [ ! -f "$KS" ]; then
  echo "No keystore found, generating a throwaway one (updates will not install over earlier builds)"
  keytool -genkeypair -keystore "$KS" -storepass "$KPASS" -keypass "$KPASS" -alias 2pctnet -keyalg RSA -keysize 2048 -validity 12000 -dname "CN=2PctNet"
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KPASS" --key-pass "pass:$KPASS" --out "$OUT" "$B/aligned.apk"
"$BT/apksigner" verify "$OUT" && ls -l "$OUT"
