#!/usr/bin/env bash
# 经 ADB 把滴滴 MCP Key 和（可选的）滴图地图 Key 写入手表，免去在手表上输入长串。
# 用法：
#   scripts/set-keys.sh                 交互输入（输入内容不回显、不进 shell 历史）
#   scripts/set-keys.sh --map           只设置地图 Key
#   scripts/set-keys.sh --mcp           只设置滴滴 MCP Key
#   MCP_KEY_FILE=路径 MAP_KEY_FILE=路径 scripts/set-keys.sh   从文件读取（文件里只放 Key）
#   ADB_SERIAL=<设备名>                 连了多台设备时指定手表
# Key 只在手表本机用 Android Keystore 加密保存，本脚本不在电脑上留副本。
set -euo pipefail
# 先把相对路径的 Key 文件换成绝对路径，再切到仓库目录。
abs() { [[ -z $1 || $1 == /* ]] && printf '%s' "$1" || printf '%s/%s' "$PWD" "$1"; }
MCP_KEY_FILE=$(abs "${MCP_KEY_FILE:-}")
MAP_KEY_FILE=$(abs "${MAP_KEY_FILE:-}")
cd "$(dirname "$0")/.."
source scripts/common.sh

PKG=io.homelab.wristdidi
URI=content://io.homelab.wristdidi.setup
want_mcp=1 want_map=1
case ${1:-} in
    --mcp) want_map=0 ;;
    --map) want_mcp=0 ;;
    "") ;;
    *) die "未知参数：$1（可用 --mcp 或 --map）" ;;
esac

adb=$(find_adb)
dev=$(pick_device "$adb")
A=("$adb" -s "$dev")
"${A[@]}" shell pm path "$PKG" >/dev/null 2>&1 || die "手表上还没有安装腕上滴滴打车，请先运行 scripts/install.sh。"

# 部分手表（如 OPPO）禁止 adb 直接拉起未运行的应用，先打开应用再写入。
"${A[@]}" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
sleep 2

read_key() {  # $1 提示  $2 文件变量名
    local file=${!2:-} key
    if [[ -n $file ]]; then
        [[ -r $file ]] || die "读不到 $file"
        key=$(tr -d ' \r\n\t' < "$file")
    else
        printf '%s' "$1" >&2
        IFS= read -rs key || true; printf '\n' >&2
        key=$(printf '%s' "$key" | tr -d ' \r\n\t')
    fi
    printf '%s' "$key"
}

# 与手表端校验一致：Base64／URL 安全字符，末尾最多两个 =，长度 16～$2。
# （macOS 自带 bash 3.2 的正则不支持超过 255 的重复次数，所以长度单独判断。）
valid_key() {
    local re='^[A-Za-z0-9_.~+/-]+={0,2}$' body=${1%%=*}
    [[ $1 =~ $re && ${#body} -ge 16 && ${#body} -le $2 ]]
}

call() {  # $1 方法  $2 Key
    local res
    # Key 经标准输入交给手表上的 shell，不出现在电脑端 adb 的命令行参数里（ps 看不到）。
    res=$(printf '%s\n' "$2" | "${A[@]}" shell "IFS= read -r k && content call --uri $URI --method $1 --arg \"\$k\"" 2>&1 || true)
    local msg
    msg=$(printf '%s' "$res" | sed -n 's/.*message=\(.*\)}\].*/\1/p' | sed 's/, ok=.*//')
    if printf '%s' "$res" | grep -q 'ok=true'; then
        info "✓ ${msg:-已保存}"
    else
        info "✗ ${msg:-$res}"
        return 1
    fi
}

ok=0 refresh=0
# 全部写完后再重开一次应用刷新首页；写入过程中不重启，避免和下一项写入撞车。
# 更换 MCP Key 前应用已确认没有进行中的行程，重开应用不会打断查单。
finish() {
    if [[ $refresh == 1 ]]; then
        "${A[@]}" shell am force-stop "$PKG"
        "${A[@]}" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1
    fi
    exit $ok
}
if [[ $want_mcp == 1 ]]; then
    key=$(read_key "粘贴滴滴 MCP Key（来自 mcp.didichuxing.com 控制台）：" MCP_KEY_FILE)
    valid_key "$key" 256 || die "滴滴 MCP Key 格式不对，请复制完整的 Key。"
    info "正在让手表向滴滴验证 Key（需要手表已联网）…"
    if call mcp "$key"; then refresh=1; else ok=1; fi
fi
if [[ $want_map == 1 ]]; then
    if [[ -z ${MAP_KEY_FILE:-} && $want_mcp == 1 ]]; then
        printf '要设置滴图地图 Key 吗？（可选，用于地图选点和接驾地图）[y/N] ' >&2
        read -r yn || yn=n
        [[ $yn == [yY]* ]] || finish
    fi
    key=$(read_key "粘贴滴图地图 Key：" MAP_KEY_FILE)
    valid_key "$key" 2048 || die "地图 Key 格式不对，请复制完整的 Key。"
    call map "$key" || ok=1
fi
unset key
finish
