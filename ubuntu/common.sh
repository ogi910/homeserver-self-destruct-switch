# shellcheck shell=bash disable=SC2034
# setup.sh と uninstall.sh が共通で使う処理です。単体では実行しません。

APP_ID=server-kill-switch
USER_NAME=sshstop
APP_DIR=/var/lib/$APP_ID
STATE_FILE=$APP_DIR/state
KEYS_FILE=$APP_DIR/authorized_keys
SSHD_DROPIN=/etc/ssh/sshd_config.d/10-$APP_ID.conf
SUDOERS_FILE=/etc/sudoers.d/$APP_ID

step() { printf '\n== %s\n' "$1"; }
warn() { printf '注意: %s\n' "$1"; }
die() { printf '\n失敗しました: %s\n' "$1" >&2; exit 1; }

confirm() {
    local answer=
    read -r -p "$1 [y/N] " answer || true
    [[ $answer == [yY]* ]]
}

# ---- 状態の記録 (導入前の状態に戻すために使う) ----

INSTALLED_SSHD=no   # setup が openssh-server を追加した
ENABLED_UNIT=       # setup が自動起動にした sshd のユニット
WAS_RUNNING=no      # そのユニットは setup の前から動いていた
UFW_RULES=()        # setup が ufw に加えた許可 ("ネットワーク ポート")

save_state() { declare -p INSTALLED_SSHD ENABLED_UNIT WAS_RUNNING UFW_RULES | sed 's/^declare --/declare -g/; s/^declare -a/declare -ga/' > "$STATE_FILE"; }

# shellcheck disable=SC1090
load_state() { . "$STATE_FILE"; }

# ---- sshd ----

check_sshd_config() {
    mkdir -p /run/sshd  # まだ一度も起動していないと存在せず、確認が失敗する
    /usr/sbin/sshd -t
}

# 接続中の SSH は切れない。ソケットで待ち受けている場合は、次の接続から反映される。
reload_sshd() {
    if systemctl is-active -q ssh.service; then systemctl reload ssh.service; fi
}
