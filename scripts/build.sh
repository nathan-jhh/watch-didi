#!/usr/bin/env bash
# 构建腕上滴滴打车 APK，产物复制到 dist/，并打印包名和签名 SHA1（申请滴图地图 Key 时要填）。
# 用法：scripts/build.sh
# 可选环境变量：
#   JAVA_HOME           JDK 17 或更高（默认自动找 Android Studio 自带的 JDK）
#   ANDROID_HOME        Android SDK 路径（默认自动查找常见位置）
#   HTTPS_PROXY         需要代理时设置，例如 http://127.0.0.1:7890，会转交给 Gradle
#   WATCH_DIDI_MIRROR   设为 aliyun 时优先用阿里云 Maven 镜像
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/common.sh

if [[ -z ${JAVA_HOME:-} ]]; then
    for d in "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
             "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
             /opt/android-studio/jbr "$HOME/android-studio/jbr" /snap/android-studio/current/jbr; do
        [[ -x $d/bin/java ]] && { export JAVA_HOME=$d; break; }
    done
fi
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
command -v "$java" >/dev/null || die "找不到 Java。请安装 JDK 17+ 或 Android Studio，或设置 JAVA_HOME。"
major=$("$java" -version 2>&1 | awk -F'"' '/version/ {split($2,v,"."); print (v[1]=="1"?v[2]:v[1]); exit}')
[[ ${major:-0} -ge 17 ]] || die "需要 JDK 17 或更高，当前是 ${major:-未知}。请设置 JAVA_HOME。"

sdk=$(find_sdk) || die "找不到 Android SDK。请安装 Android Studio 或命令行 SDK，并设置 ANDROID_HOME。"
export ANDROID_HOME=$sdk
[[ -f local.properties ]] || printf 'sdk.dir=%s\n' "$sdk" > local.properties

# Java 不读 HTTPS_PROXY 环境变量，这里转成 Gradle 能识别的系统属性。
proxy=${HTTPS_PROXY:-${https_proxy:-}}
if [[ -n $proxy ]]; then
    hp=${proxy#*://}; hp=${hp%%/*}; hp=${hp##*@}
    host=$hp port=""
    # 只有写了数字端口时才传端口，否则让 Java 用默认端口。
    if [[ $hp =~ ^(.+):([0-9]+)$ ]]; then host=${BASH_REMATCH[1]} port=${BASH_REMATCH[2]}; fi
    opts="-Dhttps.proxyHost=$host -Dhttp.proxyHost=$host"
    [[ -n $port ]] && opts="$opts -Dhttps.proxyPort=$port -Dhttp.proxyPort=$port"
    export GRADLE_OPTS="${GRADLE_OPTS:-} $opts"
    info "经代理 ${hp} 下载依赖"
fi

./gradlew --no-daemon -q assembleRelease
rm -f dist/watch-didi-*.apk
mkdir -p dist
cp app/build/outputs/apk/release/watch-didi-*.apk dist/
out=$(ls dist/watch-didi-*.apk | head -1)

bt=$(ls -d "$sdk"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)
sha1=""
if [[ -x $bt/apksigner ]]; then
    sha1=$("$bt/apksigner" verify --print-certs "$out" | awk '/SHA-1 digest/ {print $NF; exit}' \
        | tr 'a-f' 'A-F' | sed 's/../&:/g; s/:$//')
fi
printf '\n构建完成：\n'; ls -1 "$PWD"/dist/watch-didi-*.apk
printf '包名：io.homelab.wristdidi\n'
[[ -n $sha1 ]] && printf '签名 SHA1：%s\n（申请滴图地图 Key 时填写包名和这个 SHA1）\n' "$sha1"
