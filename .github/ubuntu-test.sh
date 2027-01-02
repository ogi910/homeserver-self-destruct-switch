# Runs setup.sh and uninstall.sh on a throwaway CI machine, and talks to it over SSH as the app does.
# It really schedules a shutdown and cancels it at once. Do not run it on your own machine.
set -euo pipefail
[ "${GITHUB_ACTIONS:-}" = true ] || { echo 'Only for GitHub Actions'; exit 1; }

work=$(mktemp -d)
address=$(hostname -I | awk '{print $1}')
ok() { echo "CASE ok: $1"; }
fail() { echo "CASE FAILED: $1"; sudo journalctl -u ssh -n 30 --no-pager || true; exit 1; }
expect() { local name=$1; shift; if "$@"; then ok "$name"; else fail "$name"; fi; }
refuse() { local name=$1; shift; if "$@"; then fail "$name"; else ok "$name"; fi; }

ssh-keygen -q -t ecdsa -m PEM -N '' -C server-kill-switch -f "$work/phone"
ssh-keygen -q -t ecdsa -m PEM -N '' -C server-kill-switch -f "$work/phone2"
# The same line as the app copies
line() { echo "restrict,command=\"case \\\"\$SSH_ORIGINAL_COMMAND\\\" in 'wall test') exec /usr/bin/wall test;; 'shutdown -h +1') exec /sbin/shutdown -h +1;; *) echo denied >&2; exit 1;; esac\" $(cat "$1")"; }
phone() { local key=$1; shift; timeout 20 ssh -n -i "$work/$key" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR "$@"; }
scheduled() { sudo test -e /run/systemd/shutdown/scheduled; }
settings() { sudo sshd -T -C user=runner,host=h,addr=192.0.2.1 | sort; }
units() { systemctl is-enabled ssh.service ssh.socket 2>&1 || true; }

check_phone() {
    expect "$1: connection test" phone phone "sshstop@$address" 'wall test'
    refuse "$1: the test does not stop anything" scheduled
    refuse "$1: other commands" phone phone "sshstop@$address" 'id'
    refuse "$1: shell" phone phone "sshstop@$address"
    refuse "$1: similar command" phone phone "sshstop@$address" 'shutdown -h +1; id'
    refuse "$1: forwarding" phone phone -W 127.0.0.1:22 "sshstop@$address"
    refuse "$1: other arguments of shutdown" sudo -u sshstop sudo -n /sbin/shutdown -h now
    refuse "$1: other commands as root" sudo -u sshstop sudo -n id
    expect "$1: shutdown is accepted" phone phone "sshstop@$address" 'shutdown -h +1'
    expect "$1: shutdown is scheduled" scheduled
    sudo cat /run/systemd/shutdown/scheduled
    sudo shutdown -c
    refuse "$1: shutdown is cancelled" scheduled
}

echo '=== 1. SSH was already used, with a restriction of users and a firewall'
sudo apt-get update -q >/dev/null
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -q openssh-server ufw >/dev/null
echo 'AllowUsers runner' | sudo tee -a /etc/ssh/sshd_config >/dev/null
sudo systemctl restart ssh
sudo ufw allow 22/tcp
sudo ufw --force enable
settings > "$work/settings"; units > "$work/units"; sudo ufw status > "$work/ufw"
printf 'y\nnot a key\n%s\n' "$(line "$work/phone.pub" | cut -c1-300)" | sudo bash ubuntu/setup.sh && true
refuse '1: a broken key changes nothing' test -e /var/lib/server-kill-switch
printf 'y\n%s\n' "$(line "$work/phone.pub")" | bash ubuntu/setup.sh
check_phone 1
expect '1: one key is left' test "$(grep -c . /var/lib/server-kill-switch/authorized_keys)" = 1
settings | diff "$work/settings" - && ok '1: settings of other users are the same' || fail '1: settings of other users'
expect '1: ufw rule' sh -c 'sudo ufw status | grep -E "22/tcp +ALLOW +[0-9.]+/"'
printf 'y\n%s\n' "$(line "$work/phone2.pub")" | sudo bash ubuntu/setup.sh
expect '1: second phone' phone phone2 "sshstop@$address" 'wall test'
expect '1: first phone is kept' phone phone "sshstop@$address" 'wall test'
echo y | sudo bash /var/lib/server-kill-switch/uninstall.sh
refuse '1: login after uninstall' phone phone "sshstop@$address" 'wall test'
settings | diff "$work/settings" - && units | diff "$work/units" - && sudo ufw status | diff "$work/ufw" - && ok '1: everything is restored' || fail '1: restore'

echo '=== 2. SSH was installed but not started automatically'
sudo ufw --force disable
sudo systemctl disable --now ssh.socket ssh.service || true
units > "$work/units"
printf 'y\n%s\n' "$(line "$work/phone.pub")" | sudo bash ubuntu/setup.sh
check_phone 2
echo y | sudo bash ubuntu/uninstall.sh
units | diff "$work/units" - && ok '2: units are restored' || fail '2: units'
refuse '2: sshd is stopped' sh -c 'systemctl is-active -q ssh.service || systemctl is-active -q ssh.socket'

echo '=== 3. SSH was not installed'
sudo DEBIAN_FRONTEND=noninteractive apt-get purge -y -q openssh-server >/dev/null
sudo rm -rf /etc/ssh/sshd_config.d /etc/ssh/sshd_config
refuse '3: not installed' test -e /usr/sbin/sshd
printf 'y\n%s\n' "$(line "$work/phone.pub")" | sudo bash ubuntu/setup.sh
check_phone 3
expect '3: only the dedicated user can log in' sh -c "sudo sshd -T | grep -qx 'allowusers sshstop'"
printf 'y\ny\n' | sudo bash ubuntu/uninstall.sh
refuse '3: removed' test -e /usr/sbin/sshd

for path in /var/lib/server-kill-switch /etc/sudoers.d/server-kill-switch /etc/ssh/sshd_config.d/10-server-kill-switch.conf; do
    refuse "$path is removed" sudo test -e "$path"
done
refuse 'the user is removed' id sshstop
