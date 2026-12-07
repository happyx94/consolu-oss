# Consolu test bed 0.5 hop image (lane testbed05, Nov 14, 2026): consolu-testbed-aux:0.4 + git, and NOTHING else.
# The hop must have git (git view tests under sh / fish / zsh login shells) but must NOT have ripgrep, so Find takes its
# grep fallback there (busybox grep). Built FROM the local 0.4 image so the hop keeps the exact 0.4 sshd/fish/zsh bits
# (no --pull; rebuild 0.4 first with `tools/testbed_aux04.sh image` if it is ever missing).
# Only the hop runs this image; consolu-testbed-echo stays on consolu-testbed-aux:0.4.
ARG BASE=consolu-testbed-aux:0.4
FROM ${BASE}
RUN apk add --no-cache git \
 && rm -rf /usr/share/man /usr/share/doc \
 && if command -v rg >/dev/null 2>&1; then echo "ripgrep must not be in the hop image" >&2; exit 1; fi \
 && git --version
LABEL lulabs.project=consolu-testbed lulabs.consolu.bed=hop-0.5
# No EXPOSE on purpose (as aux04): nothing from this image is ever published on a a build host host port.
