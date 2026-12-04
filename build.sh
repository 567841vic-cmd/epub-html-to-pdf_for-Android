#!/usr/bin/env bash
# 不需 Gradle 的精簡建置腳本：aapt2 → javac → d8/dx → zipalign → 簽章
#
# 需要的環境變數（有 Android SDK 時通常只要設 ANDROID_HOME）：
#   ANDROID_HOME   Android SDK 路徑（自動找 build-tools 與 platforms/android-35/android.jar）
#   或分別指定：AAPT2、ANDROID_JAR（給 aapt2 link 用）、COMPILE_JAR（給 javac 用，預設同 ANDROID_JAR）
#   DEX            d8 指令路徑；沒有時可改設 DX_JAR（dalvik-dx jar）
#   APKSIG_JAR     沒有 apksigner 時，用 apksig 函式庫簽章
#   KEYSTORE / KS_PASS / KEY_ALIAS / KEY_PASS   簽章金鑰（未設定時自動產生 debug 金鑰）
set -euo pipefail
cd "$(dirname "$0")"
ROOT=$(pwd)
SRC=app/src/main
OUT=build
VERSION=$(grep -o 'android:versionName="[^"]*"' $SRC/AndroidManifest.xml | cut -d'"' -f2)

if [ -n "${ANDROID_HOME:-}" ]; then
  BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
  : "${AAPT2:=$BT/aapt2}"
  : "${DEX:=$BT/d8}"
  : "${APKSIGNER:=$BT/apksigner}"
  : "${ZIPALIGN:=$BT/zipalign}"
  : "${ANDROID_JAR:=$ANDROID_HOME/platforms/android-35/android.jar}"
fi
: "${COMPILE_JAR:=$ANDROID_JAR}"

rm -rf $OUT && mkdir -p $OUT/res $OUT/classes $OUT/dex $OUT/gen

echo "== aapt2 compile/link"
"$AAPT2" compile --dir $SRC/res -o $OUT/res/res.zip
"$AAPT2" link -o $OUT/unsigned.apk -I "$ANDROID_JAR" --manifest $SRC/AndroidManifest.xml \
  --java $OUT/gen --min-sdk-version 26 --target-sdk-version 35 $OUT/res/res.zip

echo "== javac"
find $SRC/java $OUT/gen -name '*.java' > $OUT/sources.txt
javac -encoding UTF-8 --release 8 -nowarn \
  -classpath "$COMPILE_JAR" -d $OUT/classes @$OUT/sources.txt

echo "== dex"
if [ -n "${DEX:-}" ] && [ -x "${DEX:-}" ]; then
  "$DEX" --min-api 26 --release --lib "$ANDROID_JAR" --output $OUT/dex $(find $OUT/classes -name '*.class')
else
  java -cp "$DX_JAR" com.android.dx.command.Main --dex --min-sdk-version=26 --output=$OUT/dex/classes.dex $OUT/classes
fi
(cd $OUT/dex && zip -q -X ../unsigned.apk classes.dex)

ALIGNED=$OUT/aligned.apk
if [ -n "${ZIPALIGN:-}" ] && [ -x "${ZIPALIGN:-}" ]; then
  "$ZIPALIGN" -f -p 4 $OUT/unsigned.apk $ALIGNED
else
  cp $OUT/unsigned.apk $ALIGNED   # apksig 簽章時會自動對齊
fi

if [ -z "${KEYSTORE:-}" ]; then
  KEYSTORE=$OUT/debug.jks; KS_PASS=android; KEY_ALIAS=epubtool; KEY_PASS=android
  keytool -genkeypair -keystore $KEYSTORE -storepass $KS_PASS -keypass $KEY_PASS -alias $KEY_ALIAS \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=EPUB Tool Debug" >/dev/null 2>&1
fi

FINAL=$OUT/EPUB-Tool_Android_v$VERSION.apk
echo "== sign"
if [ -n "${APKSIGNER:-}" ] && [ -x "${APKSIGNER:-}" ]; then
  "$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" --out "$FINAL" $ALIGNED
else
  mkdir -p $OUT/signer
  javac -cp "$APKSIG_JAR" -d $OUT/signer tools/SignApk.java
  java --add-exports java.base/sun.security.x509=ALL-UNNAMED --add-exports java.base/sun.security.pkcs=ALL-UNNAMED --add-exports java.base/sun.security.util=ALL-UNNAMED \
    -cp "$APKSIG_JAR:$OUT/signer" SignApk "$KEYSTORE" "$KS_PASS" "$KEY_ALIAS" "$KEY_PASS" $ALIGNED "$FINAL"
fi
echo "OK -> $ROOT/$FINAL"
