#!/bin/bash
# setup.sh で加えた変更を元に戻します。途中で失敗しても、もう一度実行できます。
set -Eeuo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
if [ "$(id -u)" -ne 0 ]; then exec sudo bash "$here/uninstall.sh"; fi

# shellcheck source=common.sh
. "$here/common.sh"
trap 'echo "失敗しました (uninstall.sh の $LINENO 行目)。原因を直してから、もう一度実行してください。" >&2' ERR

if [ ! -f "$STATE_FILE" ]; then
    echo 'このアプリの設定は見つかりませんでした。'
    exit 0
fi
load_state

echo 'スマホから停止するための設定を削除し、導入前の状態に戻します。'
echo "ユーザー「$USER_NAME」も削除します。"
if ! confirm '続けますか?'; then exit 0; fi

# 先に停止できなくしてから、ほかを片付ける
step "停止権限とユーザー $USER_NAME"
rm -f "$SUDOERS_FILE"
if id "$USER_NAME" >/dev/null 2>&1; then
    pkill -KILL -u "$USER_NAME" || true
    userdel "$USER_NAME"
fi

step 'sshd の設定'
if [ "$INSTALLED_SSHD" = yes ]; then
    echo 'OpenSSH Server は setup のときに追加したものです。ほかで使っていなければ削除できます。'
    if confirm 'OpenSSH Server も削除しますか?'; then
        DEBIAN_FRONTEND=noninteractive apt-get remove -y -q openssh-server
    else
        systemctl disable --now ssh.socket ssh.service 2>/dev/null || true
        echo 'OpenSSH Server を残しました。停止した状態で、自動では起動しません。'
    fi
    rm -f "$SSHD_DROPIN"
else
    rm -f "$SSHD_DROPIN"
    if [ -n "$ENABLED_UNIT" ]; then
        systemctl disable "$ENABLED_UNIT"
        if [ "$WAS_RUNNING" = no ]; then systemctl stop ssh.socket ssh.service 2>/dev/null || true; fi
    fi
    reload_sshd
fi

if [ "${#UFW_RULES[@]}" -gt 0 ] && command -v ufw >/dev/null; then
    step 'ファイアウォール (ufw)'
    for rule in "${UFW_RULES[@]}"; do
        ufw delete allow proto tcp from "${rule% *}" to any port "${rule#* }" || true
    done
fi

cd /
rm -rf "$APP_DIR"
printf '\n元に戻しました。スマホのアプリはアンインストールしてください。\n'
