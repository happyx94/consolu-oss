# Consolu test bed (for the opt-in live integration tests)

The offline suites (`bash tools/run_all_tests.sh`) need none of this. The live ITs (`tools/core_it.sh`,
`edit_it.sh`, `fwd_it.sh`, `sftp_it.sh`, `ws_it.sh`, `net_integration.sh`) talk to a real, throwaway OpenSSH server and
skip unless `CONSOLU_IT=1`.

## What you need

1. A disposable Docker host. Build and run the image in this directory with the SSH port bound to localhost only:
   `docker build -t consolu-testbed . && docker run -d --name consolu-testbed-sshd -p 127.0.0.1:2222:22
   -v consolu-hostkeys:/etc/ssh/keys -v $PWD/secrets/consolupw.pass:/run/secrets/consolupw.pass:ro consolu-testbed`.
   `aux04/` (jump host + echo server) and `aux05/`, `aux10/` (workspace fixtures) are optional extra containers used by
   the port-forward and workspace ITs.
2. Your own throwaway test identities: put their **public** keys in `authorized_keys` before building. Never reuse real
   keys.
3. For the Cloudflare Access route: a Cloudflare Tunnel publishing the container's SSH port at a hostname you control,
   an Access application on it, and an Access service token. Set `CONSOLU_IT_CF_HOST` to that hostname (the tests
   default to the placeholder `ssh-test.example.com`).
4. A secrets directory outside the tree (default `~/consolu-testbed/secrets`, override with
   `CONSOLU_TESTBED_SECRETS`) holding: `id_ed25519`, `id_rsa4096`, `id_ecdsa256` (private keys matching
   `authorized_keys`), `consolupw.pass` (password of the `consolupw` user), `cf_service_token.json`
   (`{"client_id": "...", "client_secret": "..."}`), and for the jump-host tests `id_ed25519_hop` and `hoppw.pass`.
   The tests read these files by path and never print them.
5. The bed's public key fingerprints, pinned by the tests, in three environment variables (no defaults; a test that
   needs a missing one fails): `CONSOLU_IT_BED_FPS` and `CONSOLU_IT_HOP_FPS` as comma-separated `<key type>=SHA256:…`
   pairs for the bed's and the hop container's host keys (for example
   `ssh-ed25519=SHA256:…,ecdsa-sha2-nistp256=SHA256:…,ssh-rsa=SHA256:…`; read them with `ssh-keyscan` + `ssh-keygen -lf`),
   and `CONSOLU_IT_CLIENT_FPS` as `<key file>=SHA256:…` pairs for `id_ed25519`, `id_rsa4096` and `id_ecdsa256`.

Then run, for example: `CONSOLU_IT=1 bash tools/core_it.sh`. `CONSOLU_IT_COMPILE_ONLY=1` (without `CONSOLU_IT`) only
compiles an IT, with no bed checks and no network; `bash tools/ci/compile_its.sh` does that for all of them.
