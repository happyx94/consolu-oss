#!/bin/sh
# consolu-testbed-hop entrypoint (lane testbed04, Nov 13, 2026): persistent host keys (volume /etc/ssh/keys), hopper's
# authorized_keys and hoppw's password from read-only bind mounts, then sshd (PAM build) in the foreground
# (logs to stderr -> docker logs). Never prints key or password contents.
set -eu
K=/etc/ssh/keys
[ -f $K/ssh_host_ed25519_key ] || ssh-keygen -q -t ed25519 -N '' -C consolu-testbed-hop -f $K/ssh_host_ed25519_key
[ -f $K/ssh_host_ecdsa_key ]   || ssh-keygen -q -t ecdsa -b 256 -N '' -C consolu-testbed-hop -f $K/ssh_host_ecdsa_key
chmod 600 $K/*_key
if [ -s /run/secrets/hopper_authorized_keys ]; then
  for u in hopper hopfish hopzsh; do
    install -o $u -g $u -m 600 /run/secrets/hopper_authorized_keys /home/$u/.ssh/authorized_keys
  done
else
  echo "entrypoint-hop: no /run/secrets/hopper_authorized_keys, hopper/hopfish/hopzsh have no keys" >&2
fi
if [ -s /run/secrets/hoppw.pass ]; then
  printf 'hoppw:%s\n' "$(cat /run/secrets/hoppw.pass)" | chpasswd -c sha512 >/dev/null
else
  echo "entrypoint-hop: no /run/secrets/hoppw.pass, hoppw stays locked" >&2
fi
mkdir -p /run/sshd
exec /usr/sbin/sshd.pam -D -e
