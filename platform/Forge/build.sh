#!/bin/bash
# Forge 原生适配器构建：javac 编译 + common-Bot 运行时合并
set -e
cd "$(dirname "$0")"
JAVA=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}/bin
CP="libs/forge-universal.jar:libs/eventbus.jar:libs/fmlcore2.jar:libs/javafmllanguage.jar:libs/kotlin-stdlib.jar:libs/slf4j-api.jar:../../repo/common/Bot/build/libs/common-Bot-2.2.0.jar"
rm -rf build/classes build/jar && mkdir -p build/classes build/jar
$JAVA/javac --release 17 -cp "$CP" -d build/classes $(find src/main/java -name '*.java')
cp -r build/classes/* build/jar/
cp -r src/main/resources/* build/jar/
(cd build/jar && $JAVA/jar cf ../HuHoBot-Penguin-Forge-2.2.0.jar .)
echo "产出: build/HuHoBot-Penguin-Forge-2.2.0.jar"
