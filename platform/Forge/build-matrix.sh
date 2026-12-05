#!/bin/bash
# Forge 多版本构建矩阵：1.20.1 ~ 1.21.8（反射方案，单源码跨版本）
# 用法: ./build-matrix.sh
# 每版本: 从 maven.minecraftforge.net 拉三件套 + universal，javac 编译验证，合并运行时
set -e
cd "$(dirname "$0")"
JAVA=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}
export PATH=$JAVA/bin:$PATH
MV=https://maven.minecraftforge.net/net/minecraftforge

# mc:forge 三元组（ Forge 47=1.20.1 49=1.20.4 52=1.21.1 54=1.21.4 58=1.21.8 ）
ALL="1.20.1:47.4.29
1.20.4:49.2.13
1.21.1:52.1.21
1.21.4:54.1.22
1.21.8:58.1.26"
LIST=${1:-$ALL}
COMMON_JAR=../../repo/common/Bot/build/libs/common-Bot-2.2.0.jar

mkdir -p build/matrix libs deps
for ENTRY in $LIST; do
  MC=$(echo $ENTRY | cut -d: -f1)
  FV=$(echo $ENTRY | cut -d: -f2)
  D="deps/$FV"
  mkdir -p "$D"
  echo "════ Forge $MC ($FV) ════"
  # universal 必需；eventbus/fmlcore/javafmllanguage 版本号随 forge 变，按已有缓存或 metadata 探测
  [ -f "$D/forge-universal.jar" ] || curl -sL --max-time 120 -o "$D/forge-universal.jar" "$MV/forge/$MC-$FV/forge-$MC-$FV-universal.jar"
  for A in javafmllanguage fmlcore; do
    VV=$(curl -s --max-time 30 "$MV/$A/maven-metadata.xml" | grep -oE "<version>${MC}-${FV}</version>" | head -1 | sed "s/.*<version>\(.*\)<\/version>/\1/")
    if [ -n "$VV" ] && [ ! -f "$D/$A.jar" ]; then
      curl -sL --max-time 60 -o "$D/$A.jar" "$MV/net/minecraftforge/$A/$VV/$A-$VV.jar" || true
    fi
  done
  # eventbus 版本探测（forge 版本 → eventbus 大版本）
  EB=$(curl -s --max-time 30 "$MV/eventbus/maven-metadata.xml" | grep -oE '<version>[0-9.]+</version>' | sed 's/<[^>]*>//g' | sort -V | tail -1)
  [ -f "$D/eventbus.jar" ] || curl -sL --max-time 60 -o "$D/eventbus.jar" "$MV/net/minecraftforge/eventbus/$EB/eventbus-$EB.jar" || true
  head -c2 "$D/forge-universal.jar" | grep -q PK || { echo "$MC universal 下载失败"; continue; }
  head -c2 "$D/eventbus.jar" 2>/dev/null | grep -q PK || EB_JAR=""
  head -c2 "$D/javafmllanguage.jar" 2>/dev/null | grep -q PK || JF_JAR=""
  # 编译验证（反射方案只需 forge 类 + 注解）
  rm -rf build/matrix-classes && mkdir -p build/matrix-classes
  CP="$D/forge-universal.jar:$D/eventbus.jar:$D/fmlcore.jar:$D/javafmllanguage.jar:$COMMON_JAR"
  if $JAVA/bin/javac --release 17 -cp "$CP" -d build/matrix-classes $(find src/main/java -name '*.java') 2>build/matrix-err.txt; then
    # 合并运行时
    python3 - "$COMMON_JAR" "../../repo/server/Spigot/build/libs/HuHoBot-Penguin-2.2.0.jar" "build/matrix/HuHoBot-Penguin-Forge-$MC-1.0.0.jar" "$D" <<'PY'
import sys, zipfile
common, shadow, out, dep_dir = sys.argv[1:5]
EXCLUDE = ("org/bukkit", "io/papermc", "agent/spigot", "dev/roune", "net/kyori", "org/bstats",
           "net/minecraftforge", "net/minecraft", "com/google/gson", "org/slf4j")
merged = {}
with zipfile.ZipFile(common) as z:
    for n in z.namelist():
        if not n.endswith("/"): merged[n] = z.read(n)
with zipfile.ZipFile(shadow) as z:
    for n in z.namelist():
        if n in merged or n.endswith("/"): continue
        if n.startswith(EXCLUDE): continue
        if n.startswith("META-INF/") and (n.endswith((".SF",".DSA")) or "signatures" in n): continue
        merged[n] = z.read(n)
# mod 自己的类（含 mods.toml）
import os
mod_src = "build/matrix-classes"
for root, _, files in os.walk(mod_src):
    for f in files:
        p = os.path.join(root, f)
        n = os.path.relpath(p, mod_src)
        merged[n] = open(p, "rb").read()
for f in os.listdir("src/main/resources/META-INF"):
    merged["META-INF/" + f] = open("src/main/resources/META-INF/" + f, "rb").read()
merged["config.yml"] = open("src/main/resources/config.yml", "rb").read()
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for n, d in merged.items(): z.writestr(n, d)
print("合并完成:", out)
PY
  else
    echo "$MC 编译失败:"; head -5 build/matrix-err.txt
  fi
done
ls -la build/matrix/ 2>/dev/null
