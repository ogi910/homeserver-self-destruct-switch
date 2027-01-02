#!/bin/bash
# スマホからこの Ubuntu を停止できるようにします。もう一度実行すると、スマホを追加できます。
set -Eeuo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
if [ "$(id -u)" -ne 0 ]; then exec sudo bash "$here/setup.sh"; fi
umask 022

# shellcheck source=common.sh
. "$here/common.sh"

work=$(mktemp -d)
test_key=
# shellcheck disable=SC2317
on_exit() {
    local code=$?
    if [ -n "$test_key" ] && [ -f "$KEYS_FILE" ]; then
        grep -vF "$test_key" "$KEYS_FILE" > "$work/keys" || true
        cat "$work/keys" > "$KEYS_FILE"
    fi
    rm -rf "$work"
    if [ "$code" -ne 0 ] && [ -f "$STATE_FILE" ]; then
        echo "途中までの変更は sudo bash $here/uninstall.sh で元に戻せます。" >&2
    fi
}
trap on_exit EXIT
trap 'echo "失敗しました (setup.sh の $LINENO 行目)" >&2' ERR

check_environment() {
    if ! command -v apt-get >/dev/null || [ ! -d /run/systemd/system ]; then
        die 'Ubuntu (systemd で動いているもの) で実行してください。'
    fi
    if [ ! -x /sbin/shutdown ]; then die '/sbin/shutdown が見つかりません。'; fi
    if ! command -v visudo >/dev/null; then die 'sudo が入っていません。'; fi
    if [ ! -f "$STATE_FILE" ]; then
        if id "$USER_NAME" >/dev/null 2>&1; then
            die "ユーザー「$USER_NAME」が既に使われています。不要なら sudo deluser $USER_NAME で削除してから、やり直してください。"
        fi
        if [ -e "$APP_DIR" ]; then
            die "$APP_DIR が既にあります。中を確認し、不要なら削除してから、やり直してください。"
        fi
    fi
    if systemd-detect-virt -q; then
        warn 'これは仮想環境です。停止するのはこの Ubuntu だけで、それを動かしている機械は停止しません。'
    fi
}

phone_key=
read_phone_key() {
    local line found
    echo
    echo 'スマホのアプリで「Server Kill Switch の登録用公開鍵をコピー」を押し、'
    echo 'コピーした文字列をこの機械に送って、ここに貼り付けてください。'

    while true; do
        line=
        read -r -p '貼り付け (空のまま Enter で中止): ' line || true
        if [ -z "${line//[[:space:]]/}" ]; then return 1; fi

        # アプリがコピーする行 (command="..." 付き) から、鍵の部分だけを取り出す
        found=$(grep -oE '(ecdsa-sha2-nistp(256|384|521)|ssh-ed25519|ssh-rsa) +[A-Za-z0-9+/]+=*' <<< "$line" || true)
        printf '%s\n' "$found" > "$work/phone.pub"
        if [ -n "$found" ] && [ "$(wc -l <<< "$found")" -eq 1 ] && ssh-keygen -l -f "$work/phone.pub" >/dev/null 2>&1; then
            phone_key=$found
            return 0
        fi
        echo '公開鍵を読み取れません。途中で切れたり改行が入ったりしていないか確認してください。'
    done
}

install_sshd() {
    step 'OpenSSH Server'
    if [ -x /usr/sbin/sshd ]; then
        echo '導入済みです。'
    else
        echo 'openssh-server を追加します。'
        INSTALLED_SSHD=yes
        save_state
        apt-get update -q
        DEBIAN_FRONTEND=noninteractive apt-get install -y -q openssh-server
    fi

    # Ubuntu 22.10 以降は ssh.socket、それより前は ssh.service で待ち受ける
    if ! systemctl is-enabled -q ssh.service 2>/dev/null && ! systemctl is-enabled -q ssh.socket 2>/dev/null; then
        local version
        version=$(. /etc/os-release && echo "${VERSION_ID:-0}")
        ENABLED_UNIT=ssh.service
        if dpkg --compare-versions "$version" ge 22.10; then ENABLED_UNIT=ssh.socket; fi
        if systemctl is-active -q ssh.service || systemctl is-active -q ssh.socket; then WAS_RUNNING=yes; fi
        save_state
        systemctl enable "$ENABLED_UNIT"
    fi
    if ! systemctl is-active -q ssh.service && ! systemctl is-active -q ssh.socket; then
        if systemctl is-enabled -q ssh.socket 2>/dev/null; then
            systemctl start ssh.socket
        else
            systemctl start ssh.service
        fi
    fi
}

create_user() {
    step "停止専用ユーザー $USER_NAME"
    if ! id "$USER_NAME" >/dev/null 2>&1; then
        useradd --system --user-group --no-create-home --home-dir "$APP_DIR" --shell /bin/sh \
            --comment 'Remote shutdown only' "$USER_NAME"
    fi
    usermod -p '*' "$USER_NAME"  # パスワードではログインできない

    # 許可するのは「1分後に停止」だけ。ほかの引数では実行できない。
    printf '%s ALL=(root) NOPASSWD: /sbin/shutdown -h +1\n' "$USER_NAME" > "$work/sudoers"
    visudo -cf "$work/sudoers" >/dev/null
    install -m 440 -o root -g root "$work/sudoers" "$SUDOERS_FILE"
}

register_key() {
    step '実行できる操作と鍵の登録'
    local name
    for name in remote.sh common.sh uninstall.sh; do
        if [ "$here" != "$APP_DIR" ]; then install -m 755 "$here/$name" "$APP_DIR/$name"; fi
    done
    touch "$KEYS_FILE"
    chmod 644 "$KEYS_FILE"
    if ! grep -qxF "restrict $phone_key" "$KEYS_FILE"; then echo "restrict $phone_key" >> "$KEYS_FILE"; fi
    echo "登録済みのスマホ: $(grep -c . "$KEYS_FILE") 台"
}

configure_sshd() {
    step 'sshd の設定'
    if ! grep -qsiE '^\s*Include\s+"?/etc/ssh/sshd_config\.d/' /etc/ssh/sshd_config; then
        die '/etc/ssh/sshd_config に「Include /etc/ssh/sshd_config.d/*.conf」がありません。先頭の行に加えてから、やり直してください。'
    fi
    if ! check_sshd_config; then die '今の sshd の設定に誤りがあります。上の表示を確認して直してから、やり直してください。'; fi

    {
        # ほかのユーザーのパスワードで入れないようにする。元から SSH を使っている場合は変えない。
        if [ "$INSTALLED_SSHD" = yes ]; then echo "AllowUsers $USER_NAME"; fi
        cat <<CONFIG
Match User $USER_NAME
    AllowUsers $USER_NAME
    AllowGroups $USER_NAME
    AuthorizedKeysFile $KEYS_FILE
    PubkeyAuthentication yes
    AuthenticationMethods publickey
    PasswordAuthentication no
    KbdInteractiveAuthentication no
    DisableForwarding yes
    PermitTTY no
    ForceCommand /bin/sh $APP_DIR/remote.sh
Match all
CONFIG
    } > "$work/dropin"

    if [ -f "$SSHD_DROPIN" ]; then cp "$SSHD_DROPIN" "$work/dropin.before"; fi
    install -m 644 "$work/dropin" "$SSHD_DROPIN"
    if ! check_sshd_config; then
        if [ -f "$work/dropin.before" ]; then
            cp "$work/dropin.before" "$SSHD_DROPIN"
        else
            rm -f "$SSHD_DROPIN"
        fi
        die 'sshd の設定の確認でエラーになったため、元に戻しました。'
    fi
    reload_sshd
    if [ "$INSTALLED_SSHD" = yes ]; then echo "SSH で接続できるユーザーを $USER_NAME だけにしました。"; fi
}

# 途中で読むのをやめると、書く側が SIGPIPE で失敗した扱いになるため、最後まで読む
ssh_port() { /usr/sbin/sshd -T | awk '$1 == "port" && !n++ { print $2 }'; }

allow_firewall() {
    if ! command -v ufw >/dev/null || ! LC_ALL=C ufw status | grep '^Status: active' >/dev/null; then return 0; fi

    step 'ファイアウォール (ufw)'
    local port device network result
    port=$(ssh_port)
    device=$(ip -4 route show default | awk '!n++ { for (i = 1; i < NF; i++) if ($i == "dev") print $(i + 1) }')
    while read -r network _; do
        if [[ $network != */* ]]; then continue; fi
        result=$(LC_ALL=C ufw allow proto tcp from "$network" to any port "$port")
        if [[ $result == *'Skipping'* ]]; then continue; fi  # 元からある許可は uninstall で消さない
        UFW_RULES+=("$network $port")
        save_state
    done < <(if [ -n "$device" ]; then ip -4 route show dev "$device" scope link; fi)
    echo "ポート $port への接続を、同じネットワークの機器に許可しました。"
}

# 一時的な鍵で実際にログインし、スマホと同じ「接続テスト」を送る
verify() {
    step '動作の確認'
    local port address i
    port=$(ssh_port)
    address=$(/usr/sbin/sshd -T | awk '$1 == "listenaddress" && $2 !~ /^\[/ && !n++ { sub(/:.*/, "", $2); print $2 }')
    if [ -z "$address" ] || [ "$address" = 0.0.0.0 ]; then address=127.0.0.1; fi

    ssh-keygen -q -t ecdsa -N '' -C '' -f "$work/test"
    test_key=$(cut -d' ' -f2 "$work/test.pub")
    echo "restrict $(cat "$work/test.pub")" >> "$KEYS_FILE"
    for i in 1 2 3 4 5; do
        if ssh -F none -n -i "$work/test" -p "$port" -o IdentitiesOnly=yes -o BatchMode=yes -o ConnectTimeout=5 \
            -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR \
            "$USER_NAME@$address" 'wall test' > "$work/result" 2>&1; then
            echo '停止専用ユーザーでのログインと、停止の権限を確認しました。(停止はしていません)'
            return 0
        fi
        sleep "$i"
    done
    cat "$work/result" >&2
    die "$USER_NAME でのログインを確認できませんでした。sshd_config に DenyUsers などの制限がないか確認してください。"
}

show_result() {
    local file
    printf '\n完了しました。\n\n'
    echo 'アプリの「3. 停止するサーバの設定」に、次の内容を入力してください。'
    printf '\nサーバのIPアドレス (今使っているネットワークのもの)\n'
    ip -4 -o addr show scope global | awk '$2 !~ /^(docker|br-|veth|virbr)/ { sub(/\/.*/, "", $4); print "  " $4 "  (" $2 ")" }'
    printf 'サーバのユーザー名\n  %s\n' "$USER_NAME"
    printf 'ポート番号\n  %s\n' "$(ssh_port)"
    echo '指紋 (初回の接続テストで、スマホの表示がこの中のどれかと同じか確認)'
    for file in /etc/ssh/ssh_host_*_key.pub; do echo "  $(ssh-keygen -l -E sha256 -f "$file")"; done

    if grep -qsF "$phone_key" /root/.ssh/authorized_keys; then
        echo
        warn 'このスマホの鍵は root にも登録されています (以前の手順)。'
        echo '新しい設定で接続テストに成功したら、/root/.ssh/authorized_keys からその行を削除してください。'
    fi
    printf '\n続きは説明書の「4. 接続テスト」へ進んでください。\n'
    echo '実行の記録は journalctl -t server-kill-switch で見られます。'
    echo "元に戻すときは sudo bash $APP_DIR/uninstall.sh を実行します。"
    warn 'ルーターのポートは開けないでください。接続は VPN 経由だけで行います。'
}

echo 'この Ubuntu をスマホから停止できるように設定します。'
echo '  - OpenSSH Server の追加 (入っていない場合) と自動起動'
echo "  - 停止専用ユーザー「$USER_NAME」の作成と、停止権限の付与"
echo '  - sshd とファイアウォール (ufw を使っている場合) の設定'
warn '停止するとき、保存していないデータは失われます。'
check_environment
if ! confirm '続けますか?'; then exit 0; fi
if [ -f "$STATE_FILE" ]; then load_state; fi

if ! command -v ssh-keygen >/dev/null; then
    apt-get update -q
    apt-get install -y -q openssh-client
fi
if ! read_phone_key; then exit 0; fi

install -d -m 755 -o root -g root "$APP_DIR"
save_state
install_sshd
create_user
register_key
configure_sshd
allow_firewall
verify
show_result
