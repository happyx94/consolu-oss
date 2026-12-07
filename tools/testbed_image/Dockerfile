# Consolu test bed — throwaway OpenSSH server (lane testbed, Nov 10, 2026; 0.3 validators + edit samples: lane testbed03, Nov 12).
# Public keys only are baked in; the consolupw password is read at start from a
# read-only bind mount (/run/secrets/consolupw.pass). Host keys live in a volume.
# 0.3: nginx + caddy + openssl are installed for the editor's validators ONLY (nginx -t, caddy validate); neither is
# ever started as a server (nothing new listens). The api.home.lan TLS pair is a throwaway self-signed one made at build.
FROM alpine:latest
RUN apk add --no-cache openssh-server openssh-server-pam openssh-sftp-server \
        linux-pam tmux htop vim nano less bash sudo ncurses-terminfo-base \
        nginx caddy openssl \
 && rm -rf /usr/share/vim/vim*/doc /usr/share/vim/vim*/lang /usr/share/vim/vim*/tutor /usr/share/vim/vim*/spell /usr/share/man /usr/share/doc \
 && addgroup -S consolu && adduser -D -s /bin/bash -G consolu consolu \
 && addgroup -S consolupw && adduser -D -s /bin/bash -G consolupw consolupw \
 && sed -i -E 's/^(consolu):!:/\1:*:/' /etc/shadow \
 && mkdir -p /home/consolu/.ssh /etc/ssh/keys /etc/sudoers.d \
 && echo 'consolu ALL=(ALL) NOPASSWD: ALL' > /etc/sudoers.d/consolu && chmod 440 /etc/sudoers.d/consolu \
 && rm -f /etc/ssh/ssh_host_*
COPY authorized_keys /home/consolu/.ssh/authorized_keys
COPY sshd_config /etc/ssh/sshd_config
COPY entrypoint.sh /entrypoint.sh
COPY rootfs/ /
RUN mv /home/consolu/apps/stack/env.sample /home/consolu/apps/stack/.env \
 && chmod 755 / /etc /etc/ssh /home \
 && find /etc/nginx /etc/caddy /etc/systemd /home/consolu /home/consolupw -type d -exec chmod 755 {} + \
 && find /etc/nginx /etc/caddy /etc/systemd /home/consolu /home/consolupw -type f -exec chmod 644 {} + \
 && chmod 644 /etc/motd /etc/ssh/sshd_config && chmod 755 /home/consolu/samples/colors.sh && chmod 600 /home/consolu/apps/stack/.env \
 && chown -R consolu:consolu /home/consolu && chmod 700 /home/consolu/.ssh && chmod 600 /home/consolu/.ssh/authorized_keys \
 && chown -R consolupw:consolupw /home/consolupw \
 && chmod 755 /entrypoint.sh \
 && head -c 7864320 /dev/urandom | base64 -w 76 | head -c 10485760 > /home/consolu/samples/10mb.txt \
 && chown consolu:consolu /home/consolu/samples/10mb.txt
# 0.3 (testbed03): sites-enabled symlink + throwaway self-signed cert for sites-available/api.conf (after the chmod
# pass above so the key stays 600), drop apk's .apk-new copies, then the edit samples (same script as tools/edit_samples.sh).
COPY edit_samples.sh /tmp/edit_samples.sh
RUN rm -f /etc/nginx/nginx.conf.apk-new /etc/caddy/Caddyfile.apk-new \
 && mkdir -p /etc/nginx/sites-enabled /etc/nginx/ssl && chmod 755 /etc/nginx/sites-enabled && chmod 700 /etc/nginx/ssl \
 && ln -sfn /etc/nginx/sites-available/api.conf /etc/nginx/sites-enabled/api.conf \
 && openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 3650 -subj /CN=api.home.lan \
        -addext subjectAltName=DNS:api.home.lan -keyout /etc/nginx/ssl/api.home.lan.key -out /etc/nginx/ssl/api.home.lan.crt 2>/dev/null \
 && chmod 600 /etc/nginx/ssl/api.home.lan.key && chmod 644 /etc/nginx/ssl/api.home.lan.crt \
 && nginx -t \
 && bash /tmp/edit_samples.sh --build && rm -f /tmp/edit_samples.sh
EXPOSE 22
ENTRYPOINT ["/entrypoint.sh"]
