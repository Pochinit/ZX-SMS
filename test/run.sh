#!/usr/bin/env bash
# Все тесты кодека: Java (JVM, без Android SDK) и перекрёстная проверка с JavaScript (Node 18+).
#
#   ./test/run.sh
#
# Код возврата 0 — всё прошло.
set -euo pipefail
cd "$(dirname "$0")/.."

OUT=build/test
rm -rf "$OUT" && mkdir -p "$OUT/classes"

# Кодек — чистая Java: компилируем только его, без android.jar
CODEC=(android/src/ru/pokrova/zxsms/Zx{Codec,Model,Image,Wave,Voice,Math,Vector}.java)
javac -encoding UTF-8 -nowarn -d "$OUT/classes" "${CODEC[@]}" test/java/CodecTest.java

JAVA=(java -Dstdout.encoding=UTF-8 -Dzx.assets=android/assets -cp "$OUT/classes" CodecTest)

echo "### 1/3  Java"
"${JAVA[@]}" --emit "$OUT/java-frames.tsv"

echo
echo "### 2/3  JavaScript ← Java"
node test/js/cross.js "$OUT/java-frames.tsv" "$OUT/js-frames.tsv"

echo
echo "### 3/3  Java ← JavaScript"
"${JAVA[@]}" --verify "$OUT/js-frames.tsv"

echo
echo "### 4/4  Symbian (Java ME) ↔ Android"
javac -encoding UTF-8 -nowarn -cp "$OUT/classes" -d "$OUT/classes" symbian/src/zx/ZxCore.java test/java/J2meTest.java
java -Dstdout.encoding=UTF-8 -Dzx.assets=android/assets -cp "$OUT/classes" J2meTest

echo
echo "Все тесты прошли."
