#!/bin/bash
# Forge 原生适配器构建：自动下载依赖（缺省 1.21.1-52.0.24，可 FORGE_MC/FORGE_V 覆盖）
# 用法: FORGE_MC=1.20.1 FORGE_V=47.4.29 ./build.sh
set -e
cd "$(dirname "$0")"
JAVA=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}
export PATH=$JAVA/bin:$PATH
MV=https://maven.minecraftforge.net/net/minecraftforge
FORGE_MC=${FORGE_MC:-1.21.1}
FORGE_V=${FORGE_V:-52.0.24}

mkdir -p libs deps
dl() { # url out
  if [ -f "$2" ] && head -c2 "$2" | grep -q PK; then return 0; fi
  echo "下载 $(basename "$2")..."
  curl -sL --max-time 180 -o "$2" "$1" || { rm -f "$2"; return 1; }
  head -c2 "$2" | grep -q PK || { rm -f "$2"; echo "下载失败: $1"; return 1; }
}

# universal
dl "$MV/forge/$FORGE_MC-$FORGE_V/forge-$FORGE_MC-$FORGE_V-universal.jar" "libs/forge-universal.jar"

# fmlcore / javafmllanguage：MC-FV 版式
for A in fmlcore javafmllanguage; do
  dl "$MV/$A/$FORGE_MC-$FORGE_V/$A-$FORGE_MC-$FORGE_V.jar" "libs/$A.jar" || echo "$A 下载失败（可从已装服务端 libraries/ 手动复制）"
done

# eventbus：独立版本号，按 Forge 大版本映射
EB_KNOWN="52.0.24:6.2.7 47.4.29:6.2.33"
EB=$(echo "$EB_KNOWN" | tr ' ' '\n' | grep "^$FORGE_V:" | cut -d: -f2)
if [ -z "$EB" ]; then
  EB=$(curl -s --max-time 30 "$MV/eventbus/maven-metadata.xml" | grep -oE "<version>[^<]+</version>" | sed 's/<[^>]*>//g' | sort -V | tail -1)
fi
[ -n "$EB" ] && dl "$MV/eventbus/$EB/eventbus-$EB.jar" "libs/eventbus.jar" || echo "eventbus 下载失败（可从已装服务端 libraries/ 手动复制）"

# kotlin-stdlib / slf4j
[ -f libs/kotlin-stdlib.jar ] || { find ~/.gradle/caches -name 'kotlin-stdlib-2*.jar' 2>/dev/null | head -1 | xargs -I{} cp {} libs/kotlin-stdlib.jar 2>/dev/null; }
[ -f libs/kotlin-stdlib.jar ] || dl "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.2.20/kotlin-stdlib-2.2.20.jar" "libs/kotlin-stdlib.jar"
[ -f libs/slf4j-api.jar ] || { find ~/.gradle/caches -name 'slf4j-api-2*.jar' 2>/dev/null | head -1 | xargs -I{} cp {} libs/slf4j-api.jar 2>/dev/null; }
[ -f libs/slf4j-api.jar ] || dl "https://repo1.maven.org/maven2/org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar" "libs/slf4j-api.jar"

CP="libs/forge-universal.jar:libs/eventbus.jar:libs/fmlcore.jar:libs/javafmllanguage.jar:libs/kotlin-stdlib.jar:libs/slf4j-api.jar:../../common/Bot/build/libs/common-Bot-2.2.0.jar"
rm -rf build/classes build/jar && mkdir -p build/classes build/jar
$JAVA/bin/javac --release 17 -cp "$CP" -d build/classes $(find src/main/java -name '*.java')
cp -r build/classes/* build/jar/
cp -r src/main/resources/* build/jar/
(cd build/jar && $JAVA/bin/jar cf ../HuHoBot-Penguin-Forge-2.2.0.jar .)
echo "产出: build/HuHoBot-Penguin-Forge-2.2.0.jar（mod 主体；全量运行时合并见 build-matrix.sh）"
