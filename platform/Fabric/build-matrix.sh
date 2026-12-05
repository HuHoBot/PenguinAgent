#!/bin/bash
# Fabric 多版本构建矩阵：1.19.4 ~ 1.21.8（yarn 组）
# 用法: ./build-matrix.sh [版本列表，缺省全部]
# 产出: build/matrix/HuHoBot-Penguin-Fabric-<mc>-1.0.0.jar + 合并运行时后的 -full.jar
set -e
cd "$(dirname "$0")"
JAVA=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}
G8=${GRADLE_BIN:-/root/.gradle/wrapper/dists/gradle-8.14.5-bin/3w1tvbe412g1z3jsd16ketrw6/gradle-8.14.5/bin/gradle}
export PATH=$JAVA/bin:$PATH

# mc:yarn:api 三元组（yarn 组）
ALL="1.19.4:0.87.2+1.19.4:1.19.4+build.2
1.20.1:0.92.13+1.20.1:1.20.1+build.10
1.20.4:0.97.3+1.20.4:1.20.4+build.3
1.21.1:0.116.19+1.21.1:1.21.1+build.3
1.21.4:0.119.4+1.21.4:1.21.4+build.8
1.21.8:0.136.1+1.21.8:1.21.8+build.1"
LIST=${1:-$ALL}

COMMON_JAR=../../repo/common/Bot/build/libs/common-Bot-2.2.0.jar
[ -f "$COMMON_JAR" ] || { echo "先构建 common-Bot: (repo) ./gradlew :common-Bot:jar"; exit 1; }

mkdir -p build/matrix
for ENTRY in $LIST; do
  MC=$(echo $ENTRY | cut -d: -f1)
  API=$(echo $ENTRY | cut -d: -f2)
  YARN=$(echo $ENTRY | cut -d: -f3)
  echo "════ Fabric $MC (api=$API yarn=$YARN) ════"
  # 参数化 build.gradle.kts
  python3 - "$MC" "$API" "$YARN" <<'PY'
import sys
mc, api, yarn = sys.argv[1:4]
s = open('build.gradle.kts').read()
import re
s = re.sub(r'minecraft\("com\.mojang:minecraft:[^"]+"\)', f'minecraft("com.mojang:minecraft:{mc}")', s)
s = re.sub(r'mappings\("net\.fabricmc:yarn:[^"]+"\)', f'mappings("net.fabricmc:yarn:{yarn}:v2")', s)
s = re.sub(r'modImplementation\("net\.fabricmc:fabric-api:fabric-api:[^"]+"\)', f'modImplementation("net.fabricmc:fabric-api:fabric-api:{api}")', s)
open('build.gradle.kts','w').write(s)
PY
  rm -rf build/libs
  timeout 480 $G8 build --no-daemon --max-workers=1 -Dorg.gradle.jvmargs=-Xmx768m > build/matrix-$MC.log 2>&1 || true
  MOD=build/libs/HuHoBot-Penguin-Fabric-1.0.0.jar
  if [ -f "$MOD" ]; then
    # 合并 common-Bot 运行时（从 Spigot shadow 提取非平台类）
    python3 - "$MOD" "$COMMON_JAR" ../../repo/server/Spigot/build/libs/HuHoBot-Penguin-2.2.0.jar "build/matrix/HuHoBot-Penguin-Fabric-$MC-1.0.0.jar" <<'PY'
import sys, zipfile
mod, common, shadow, out = sys.argv[1:5]
EXCLUDE = ("org/bukkit", "io/papermc", "agent/spigot", "dev/roune", "net/kyori", "org/bstats")
merged = {}
with zipfile.ZipFile(mod) as z:
    for n in z.namelist():
        if not n.endswith((".SF",".DSA")): merged[n] = z.read(n)
with zipfile.ZipFile(common) as z:
    for n in z.namelist():
        if not n.endswith("/") and n not in merged: merged[n] = z.read(n)
with zipfile.ZipFile(shadow) as z:
    for n in z.namelist():
        if n in merged or n.endswith("/"): continue
        if n.startswith(EXCLUDE): continue
        if n.startswith("META-INF/") and (n.endswith((".SF",".DSA")) or "signatures" in n): continue
        merged[n] = z.read(n)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for n, d in merged.items(): z.writestr(n, d)
print("合并完成:", out)
PY
  else
    echo "$MC 构建失败"
  fi
done
ls -la build/matrix/ 2>/dev/null
