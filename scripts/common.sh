# 供其他脚本 source 的公共函数：查找 Android SDK、JDK、adb，选择手表。
# shellcheck shell=bash

die() { printf '错误：%s\n' "$*" >&2; exit 1; }
info() { printf '%s\n' "$*" >&2; }

find_sdk() {
    local d
    for d in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/Android/sdk"; do
        [[ -n $d && -d $d/platform-tools ]] && { printf '%s\n' "$d"; return 0; }
    done
    return 1
}

find_adb() {
    local sdk
    if sdk=$(find_sdk) && [[ -x $sdk/platform-tools/adb ]]; then printf '%s\n' "$sdk/platform-tools/adb"; return 0; fi
    command -v adb && return 0
    die "找不到 adb。请安装 Android SDK Platform-Tools，并把 platform-tools 加入 PATH。"
}

# 选择目标设备：优先 ADB_SERIAL；只连了一台就用它；多台时列出让用户指定。
pick_device() {
    local adb=$1 list n
    if [[ -n ${ADB_SERIAL:-} ]]; then printf '%s\n' "$ADB_SERIAL"; return 0; fi
    list=$("$adb" devices | awk 'NR>1 && $2=="device" {print $1}')
    n=$(printf '%s\n' "$list" | grep -c . || true)
    if [[ $n -eq 0 ]]; then
        "$adb" devices -l >&2
        die "没有找到已授权的设备。请先在手表上打开 ADB 调试并连接（见 docs/安装与设置.md）。"
    fi
    if [[ $n -gt 1 ]]; then
        info "连接了多台设备，请用 ADB_SERIAL 指定手表，例如："
        printf '%s\n' "$list" | sed 's/^/  ADB_SERIAL=/' >&2
        exit 1
    fi
    printf '%s\n' "$list"
}
