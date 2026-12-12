#!/bin/bash
# Сборка ZX-SMS для Java ME (Symbian S60, кнопочные Nokia/SE/Samsung): ecj (Java 1.3, CLDC 1.1 со StackMap) → JAR + JAD.
set -e
cd "$(dirname "$0")"
L=lib
# библиотеки: заглушки CLDC/MIDP/WMA (MicroEmulator) и компилятор Eclipse — с Maven Central, один раз
mkdir -p $L
for a in org/microemu/cldcapi11/2.0.4/cldcapi11-2.0.4.jar org/microemu/midpapi20/2.0.4/midpapi20-2.0.4.jar \
         org/microemu/microemu-jsr-120/2.0.4/microemu-jsr-120-2.0.4.jar org/eclipse/jdt/ecj/3.26.0/ecj-3.26.0.jar; do
  f=$L/$(basename $a)
  [ -f "$f" ] || curl -sSfL --retry 5 --retry-delay 5 -o "$f" "https://repo1.maven.org/maven2/$a"
done
# корпус и формулы — те же, что у Android (иначе сжатие не совпадёт)
mkdir -p res && cp ../android/assets/corpus.txt ../android/assets/formulas.txt res/
API="$L/cldcapi11-2.0.4.jar:$L/midpapi20-2.0.4.jar:$L/microemu-jsr-120-2.0.4.jar"
rm -rf build && mkdir -p build/classes build/res
# Eclipse-компилятор умеет то, чего уже не умеет javac: исходники Java 1.3 и классы CLDC 1.1
# сразу с картой стека (StackMap) — отдельная предверификация не нужна
java -jar $L/ecj-3.26.0.jar -source 1.3 -target cldc1.1 -encoding UTF-8 -nowarn -bootclasspath "$API" -d build/classes src/zx 2>&1 | grep -v "Picked up" || true
test -f build/classes/zx/ZxMidlet.class
cp res/* build/res/
cat > build/MANIFEST.MF <<M
MIDlet-1: ZX-SMS, /icon.png, zx.ZxMidlet
MIDlet-Name: ZX-SMS
MIDlet-Vendor: GeX
MIDlet-Version: 3.10.0
MIDlet-Description: Сжатые SMS без интернета
MicroEdition-Configuration: CLDC-1.1
MicroEdition-Profile: MIDP-2.0
MIDlet-Permissions: javax.wireless.messaging.sms.send
M
(cd build/res && jar cfm ../ZX-SMS.jar ../MANIFEST.MF -C ../classes . .)
SIZE=$(stat -c %s build/ZX-SMS.jar)
cat > build/ZX-SMS.jad <<J
MIDlet-1: ZX-SMS, /icon.png, zx.ZxMidlet
MIDlet-Name: ZX-SMS
MIDlet-Vendor: GeX
MIDlet-Version: 3.10.0
MIDlet-Description: Сжатые SMS без интернета
MIDlet-Jar-URL: ZX-SMS.jar
MIDlet-Jar-Size: $SIZE
MicroEdition-Configuration: CLDC-1.1
MicroEdition-Profile: MIDP-2.0
MIDlet-Permissions: javax.wireless.messaging.sms.send
J
echo "OK: build/ZX-SMS.jar ($SIZE байт) + build/ZX-SMS.jad"
