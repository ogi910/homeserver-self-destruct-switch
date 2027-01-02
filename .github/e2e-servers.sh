# Prepares throwaway VPN and SSH servers on the CI machine and registers them in the emulator.
# The keys and the password below are created here for this run only.
set -ex
sudo apt-get update -q >/dev/null
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -q build-essential libssl-dev libreadline-dev libncurses-dev zlib1g-dev openssh-server >/dev/null

repo=$PWD
work=$(mktemp -d)
password=$(openssl rand -hex 12)
address=$(hostname -I | awk '{print $1}')

# VPN server, of the same version as the real one
git clone -q --depth 1 -b v4.41-9787-rtm https://github.com/SoftEtherVPN/SoftEtherVPN_Stable.git "$work/se"
cp "$work/se/src/makefiles/linux_64bit.mak" "$work/se/Makefile"
make -C "$work/se" -j2 >"$work/make.log" 2>&1 || { tail -20 "$work/make.log"; exit 1; }
sudo "$work/se/bin/vpnserver/vpnserver" start
sleep 5
# Port 5555 belongs to the emulator
vpn() { sudo "$work/se/bin/vpncmd/vpncmd" localhost:992 /SERVER "$@"; }
vpn /ADMINHUB:DEFAULT /CMD UserCreate ci /GROUP:none /REALNAME:none /NOTE:none
vpn /ADMINHUB:DEFAULT /CMD UserPasswordSet ci /PASSWORD:"$password" >/dev/null
vpn /ADMINHUB:DEFAULT /CMD SecureNatEnable
vpn /CMD SstpEnable yes
cd /tmp && vpn /CMD ServerCertGet vpn.crt
sudo chmod 644 /tmp/vpn.crt

# The app connects to port 992, because the CI machine itself sometimes uses 443
ready=no
for i in $(seq 30); do
    if openssl s_client -connect 127.0.0.1:992 </dev/null 2>/dev/null | grep -q 'BEGIN CERTIFICATE'; then ready=yes; break; fi
    sleep 2
done
sudo ss -tlnp | grep -E ':(443|992) ' || true
[ "$ready" = yes ] || { echo "The VPN server does not answer on port 992"; exit 1; }

# SSH server, whose "shutdown" only stops the SSH server itself after 58 seconds
ssh-keygen -q -t ecdsa -m PEM -N '' -f "$work/key"
printf '#!/bin/sh\nsystemd-run --on-active=58 systemctl stop ssh.socket ssh.service\n' | sudo tee /usr/local/bin/pretend-shutdown >/dev/null
sudo chmod 755 /usr/local/bin/pretend-shutdown
sudo install -d -m 700 /root/.ssh
echo "restrict,command=\"case \\\"\$SSH_ORIGINAL_COMMAND\\\" in 'wall test') exec /usr/bin/wall test;; 'shutdown -h +1') exec /usr/local/bin/pretend-shutdown;; *) echo denied >&2; exit 1;; esac\" $(cat "$work/key.pub")" | sudo tee -a /root/.ssh/authorized_keys >/dev/null
sudo chmod 600 /root/.ssh/authorized_keys
sudo ssh-keygen -A
sudo systemctl restart ssh
ssh -i "$work/key" -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new "root@$address" 'wall test'

# The dedicated user, as made by the script for Ubuntu
printf 'y\n%s\n' "$(cat "$work/key.pub")" | sudo bash "$repo/ubuntu/setup.sh"

# Emulator
adb root
sleep 3
adb wait-for-device
hash=$(openssl x509 -subject_hash_old -noout -in /tmp/vpn.crt)
adb shell mkdir -p /data/misc/user/0/cacerts-added
adb push /tmp/vpn.crt "/data/misc/user/0/cacerts-added/$hash.0"
adb shell chown -R system:system /data/misc/user/0/cacerts-added
adb shell chmod 755 /data/misc/user/0/cacerts-added
adb shell chmod 644 "/data/misc/user/0/cacerts-added/$hash.0"
set +x
{
    echo "key=$(base64 -w0 "$work/key")"
    echo "vpnUser=ci@DEFAULT"
    echo "vpnPassword=$password"
    echo "host=$address"
    echo "hostKey=$(cut -d' ' -f1,2 /etc/ssh/ssh_host_ecdsa_key.pub)"
} > "$work/e2e.txt"
adb push "$work/e2e.txt" /data/local/tmp/e2e.txt
adb shell chmod 644 /data/local/tmp/e2e.txt
