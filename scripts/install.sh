#!/usr/bin/env bash
# 把 APK 装到手表并打开，然后引导写入 Key。
# 用法：scripts/install.sh [APK 路径]
#   不给路径时用 dist/ 里最新的 APK（先运行 scripts/build.sh，或从 Releases 下载放进 dist/）。
#   ADB_SERIAL=<设备名>  连了多台设备时指定手表
set -euo pipefail
apk=${1:-}
[[ -z $apk || $apk == /* ]] || apk=$PWD/$apk   # 相对路径按调用时的目录解析
cd "$(dirname "$0")/.."
source scripts/common.sh

adb=$(find_adb)
dev=$(pick_device "$adb")
A=("$adb" -s "$dev")
model=$("${A[@]}" shell getprop ro.product.model | tr -d '\r')
sdk=$("${A[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
abi=$("${A[@]}" shell getprop ro.product.cpu.abilist | tr -d '\r')
info "目标设备：$dev（型号 ${model:-未知}，Android API ${sdk:-?}，ABI ${abi:-?}）"
[[ ${sdk:-0} -ge 26 ]] || die "需要 Android 8.0（API 26）或更高。"
[[ $abi == *arm* ]] || die "该设备不是 ARM 架构，滴图地图 SDK 不支持。"

# 没指定 APK 时，按设备支持的 ABI 顺序在 dist/ 里挑对应的包。
if [[ -z $apk ]]; then
    IFS=, read -ra abis <<< "$abi"
    for a in "${abis[@]}"; do
        apk=$(ls -t dist/watch-didi-*-"$a".apk 2>/dev/null | head -1 || true)
        [[ -n $apk ]] && break
    done
fi
[[ -n $apk && -f $apk ]] || die "找不到适合 ${abi} 的 APK。请先运行 scripts/build.sh，或把下载的 APK 路径作为参数传入。"

info "正在安装 $(basename "$apk")（约 20 MB，手表上可能需要一两分钟）…"
"${A[@]}" install -r "$apk"
"${A[@]}" shell pm grant io.homelab.wristdidi android.permission.ACCESS_FINE_LOCATION 2>/dev/null || true
"${A[@]}" shell pm grant io.homelab.wristdidi android.permission.ACCESS_COARSE_LOCATION 2>/dev/null || true
"${A[@]}" shell am start -n io.homelab.wristdidi/.MainActivity >/dev/null 2>&1
info "已安装并打开。"

if [[ -t 0 ]]; then
    printf '现在写入滴滴 MCP Key 吗？[Y/n] ' >&2
    read -r yn || yn=n
    [[ $yn == [nN]* ]] || ADB_SERIAL=$dev scripts/set-keys.sh
fi
