# Consolu test bed 0.4 helpers (lane testbed04, Nov 13, 2026): ONE tiny image for two throwaway containers on the
# bed-only Docker network `consolu-testbed-net` (internal; never published on a a build host host port):
#   consolu-testbed-hop   OpenSSH jump-host target: hopper (public key) + hoppw (password)      -> /entrypoint-hop.sh
#                         + hopfish (login shell fish) / hopzsh (login shell zsh), same key as hopper, for exec-quoting tests
#   consolu-testbed-echo  port-forward targets: TCP echo, HTTP hello, bulk sender, sha256 sink   -> /entrypoint-echo.sh
# No keys or passwords are baked in: hopper's authorized_keys and hoppw's password come from read-only bind mounts,
# host keys are made at first start into the volume consolu-hop-hostkeys.
FROM alpine:latest
RUN apk add --no-cache openssh-server openssh-server-pam linux-pam socat busybox-extras fish zsh \
 && rm -rf /usr/share/man /usr/share/doc \
 && addgroup -S hopper && adduser -D -s /bin/sh -G hopper hopper \
 && addgroup -S hoppw && adduser -D -s /bin/sh -G hoppw hoppw \
 && addgroup -S hopfish && adduser -D -s /usr/bin/fish -G hopfish hopfish \
 && addgroup -S hopzsh && adduser -D -s /bin/zsh -G hopzsh hopzsh \
 && sed -i -E 's/^(hopper|hopfish|hopzsh):!:/\1:*:/' /etc/shadow \
 && mkdir -p /home/hopper/.ssh /home/hopfish/.ssh /home/hopzsh/.ssh /etc/ssh/keys /www \
 && rm -f /etc/ssh/ssh_host_*
COPY sshd_config_hop /etc/ssh/sshd_config
COPY entrypoint-hop.sh /entrypoint-hop.sh
COPY entrypoint-echo.sh /entrypoint-echo.sh
COPY motd /etc/motd
COPY index.html /www/index.html
RUN chmod 755 / /etc /etc/ssh /home /www \
 && chmod 644 /etc/ssh/sshd_config /etc/motd /www/index.html \
 && chmod 755 /entrypoint-hop.sh /entrypoint-echo.sh \
 && chown -R hopper:hopper /home/hopper && chmod 700 /home/hopper/.ssh \
 && chown -R hopfish:hopfish /home/hopfish && chmod 700 /home/hopfish/.ssh \
 && chown -R hopzsh:hopzsh /home/hopzsh && chmod 700 /home/hopzsh/.ssh \
 && chown -R hoppw:hoppw /home/hoppw
# No EXPOSE on purpose: nothing from this image is ever published on a a build host host port.
