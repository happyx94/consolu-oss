# ~glance2/.bash_profile — Consolu 1.0 test bed (lane testbed10, Nov 15, 2026). Login shells (the terminal) read /etc/profile first,
# which resets PATH; put the glance2 shims (systemctl, docker, df) first again so the terminal matches what Glance sees (exec
# channels get the same PATH from sshd_config `Match User glance2` → SetEnv).
PATH=/usr/local/lib/consolu-tb10/g2bin:/usr/bin:/bin:/usr/sbin:/sbin
export PATH
