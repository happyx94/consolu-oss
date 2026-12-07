#!/bin/sh
# consolu-testbed-echo entrypoint (lane testbed04, Nov 13, 2026). Port-forward targets as the bed sees them
# (name consolu-testbed-echo, 172.30.77.20 on consolu-testbed-net); runs as nobody, read-only root fs:
#   7777  TCP echo: every byte comes back; after the client's EOF (half-close) the rest is sent back, then the server closes
#   8080  HTTP: GET / -> 200, body "hello from consolu-testbed-echo\n" (32 B; busybox httpd, static /www/index.html)
#   9000  bulk: sends exactly 10,485,760 zero bytes, then closes (input ignored)
#   9001  sha: reads until EOF, answers "<sha256 hex>  -\n" of the bytes received, then closes
# Each connection gets its own process whose stdin/stdout IS the socket (socat fork + `nofork` exec): no socat-internal pipe.
# (v1 used socat `PIPE` for 7777: a 1 MiB echo through an ssh local forward stalled at 437,728 B on Nov 13 — socat's blocking
# 8 KiB writes into its own full pipe deadlock it — so PIPE is not used.) No idle timeout: a stuck client keeps its cat until
# the client side goes away (pids-limit 128 bounds it). Each listener is restarted if it ever exits; docker-init (--init) reaps.
set -u
loop() { while :; do "$@"; echo "echo-target: $1 exited rc=$?, restarting in 1 s" >&2; sleep 1; done; }
loop socat TCP-LISTEN:7777,fork,reuseaddr,backlog=128 EXEC:cat,nofork &
loop socat TCP-LISTEN:9000,fork,reuseaddr,backlog=128 'SYSTEM:head -c 10485760 /dev/zero,nofork' &
loop socat TCP-LISTEN:9001,fork,reuseaddr,backlog=128 SYSTEM:sha256sum,nofork &
loop busybox-extras httpd -f -v -p 8080 -h /www &
wait
