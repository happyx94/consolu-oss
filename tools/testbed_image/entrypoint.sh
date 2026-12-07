#!/bin/sh
# Consolu test bed entrypoint: persistent host keys (volume /etc/ssh/keys), consolupw password
# from a read-only bind mount, then sshd in the foreground (logs to stderr -> docker logs).
set -eu
K=/etc/ssh/keys
[ -f $K/ssh_host_ed25519_key ] || ssh-keygen -q -t ed25519 -N '' -C consolu-testbed -f $K/ssh_host_ed25519_key
[ -f $K/ssh_host_ecdsa_key ]   || ssh-keygen -q -t ecdsa -b 256 -N '' -C consolu-testbed -f $K/ssh_host_ecdsa_key
[ -f $K/ssh_host_rsa_key ]     || ssh-keygen -q -t rsa -b 3072 -N '' -C consolu-testbed -f $K/ssh_host_rsa_key
chmod 600 $K/*_key
if [ -s /run/secrets/consolupw.pass ]; then
  printf 'consolupw:%s\n' "$(cat /run/secrets/consolupw.pass)" | chpasswd -c sha512 >/dev/null
else
  echo "entrypoint: no /run/secrets/consolupw.pass, consolupw stays locked" >&2
fi
mkdir -p /run/sshd
exec /usr/sbin/sshd.pam -D -e
