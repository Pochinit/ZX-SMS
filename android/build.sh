#!/bin/bash
# Сборка ZX-SMS без Gradle. Нужны: JDK 17+, Android build-tools 35, platform android-34.
# Использование: SDK=/путь/к/android-sdk ./android/build.sh  (из корня репозитория)
# Подпись: KS=ключ.jks KS_PASS=пароль (по умолчанию zxsms-release.jks и keystore-password.txt).
# Если ключа нет — создаётся свой debug-ключ: такая сборка работает, но не встанет поверх официальной.
set -e
cd "$(dirname "$0")"
BT=${BT:-$SDK/build-tools/35.0.0}
JAR=${JAR:-$SDK/platforms/android-34/android.jar}
KS=${KS:-zxsms-release.jks}
if [ -z "$KS_PASS" ] && [ -f keystore-password.txt ]; then KS_PASS=$(cat keystore-password.txt); fi
if [ ! -f "$KS" ]; then
    KS=debug.jks; KS_PASS=${KS_PASS:-android}
    [ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias zxsms -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=ZX-SMS self-build" >/dev/null
    echo "ВНИМАНИЕ: подпись своим ключом $KS (не официальная сборка)"
fi
PASS=$KS_PASS
rm -rf build && mkdir -p build/classes build/gen build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -A assets build/res.zip \
    --java build/gen -o build/unsigned.apk
javac -source 8 -target 8 -encoding UTF-8 -nowarn -Xlint:-options -bootclasspath "$JAR" -classpath "$BT/core-lambda-stubs.jar" \
    -d build/classes $(find src build/gen -name '*.java')
(cd build/classes && jar cf ../classes.jar .)
"$BT/d8" --release --min-api 23 --lib "$JAR" --output build/dex build/classes.jar
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q -j ../with-dex.apk classes.dex)
# нативный Codec2 (libzxc2.so) для arm64-v8a, armeabi-v7a, x86_64
zip -q -r build/with-dex.apk lib
"$BT/zipalign" -f -p 4 build/with-dex.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-key-alias zxsms --ks-pass pass:"$PASS" --key-pass pass:"$PASS" \
    --out ZX-SMS.apk build/aligned.apk
"$BT/apksigner" verify ZX-SMS.apk && echo "OK: ZX-SMS.apk"
