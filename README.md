# Consolu

[![CI](https://github.com/happyx94/consolu-oss/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/happyx94/consolu-oss/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

**A native SSH console for Android that also reaches servers behind Cloudflare Access, with no `cloudflared` on the phone.**

**Consolu by Lu Labs, maintained by [@happyx94](https://github.com/happyx94).**

Every saved host opens one workspace: a terminal, a file browser, a config-safe editor and a few server tools, all
sharing a single SSH connection. The app runs on Android 12+ (minSdk 31) with the package name `com.lulabs.consolu`.
It has no trackers, no ads and no AndroidX.

## Why Consolu

- **Cloudflare Access built in.** You can connect to an SSH server that is published through a Cloudflare Tunnel and
  protected by Cloudflare Zero Trust. Consolu speaks the same SSH-over-WebSocket protocol as
  `cloudflared access ssh`, so the phone needs no `cloudflared` and no separate VPN app. Sign in with a browser
  (identity policy) or use a service token (Client ID + Secret).
- **Three routes per host:**
  - direct TCP, which also covers private IPs on Tailscale or WARP;
  - Cloudflare Access;
  - a `ProxyJump`-style chain of up to 3 saved hosts. Any hop can be a Cloudflare Access host.
- **A real terminal.** It runs the Termux terminal engine (vendored, Apache-2.0), with true colour and session tabs.
  The key bar has Esc, Tab, sticky Ctrl/Alt, and arrows that repeat while held. You also get hardware-keyboard
  shortcuts, scrollback search, link detection, snippets and optional tmux auto-attach.
- **An editor that won't break a server.** It is CodeMirror 6, bundled offline in a sealed WebView.
  - Files open read-only until you tap Edit.
  - You see a diff before every save.
  - Each save takes an automatic backup, and one tap rolls it back.
  - The matching validator runs: `nginx -t`, `sshd -t`, `docker compose config`, `caddy validate`,
    `systemd-analyze verify`, or a JSON / YAML / TOML parse.
- **Files over SFTP.** Browse, upload, download, rename, chmod and chown, with a confirmation for risky paths.
- **Port forwarding.** Local (`-L`) and dynamic SOCKS5 (`-D`) forwards, listening on `127.0.0.1` on the phone.
- **Server tools.**
  - Glance shows uptime, load, memory, disks, failed systemd units and Docker containers, from one read-only command.
  - Find in folder uses `rg`, or `grep` where `rg` is missing.
  - A read-only Git view.
  - A log viewer that follows a file, `journalctl` or `docker logs`.
- **Vault.**
  - Generate or import Ed25519, ECDSA (P-256/384/521) and RSA keys.
  - Passwords, Cloudflare Access identities and known host keys are stored alongside them.
  - Everything is encrypted with the Android Keystore.
  - An optional biometric app lock and encrypted backups are available.
- **Import from `~/.ssh/config`** on a server, `Include` files too. Files that look like keys are never read.
- English and Traditional Chinese (zh-TW).

## Screenshots

| Hosts | Terminal | Snippets with placeholders | Cloudflare Access | Key vault |
| :---: | :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/01-hosts.png" width="160" alt="Host list with Direct and Cloudflare Access hosts"> | <img src="docs/screenshots/02-terminal.png" width="160" alt="Terminal screen"> | <img src="docs/screenshots/03-editor.png" width="160" alt="Snippet editor with placeholders"> | <img src="docs/screenshots/04-cloudflare-access.png" width="160" alt="New host with the Cloudflare Access route"> | <img src="docs/screenshots/05-keys.png" width="160" alt="Vault with an ed25519 key"> |

_Screenshots from a test install with example hosts only._

## Install

Download `consolu-<version>.apk` and `SHA256SUMS` from [Releases](https://github.com/happyx94/consolu-oss/releases),
then check both before installing:

```sh
sha256sum -c SHA256SUMS                         # the APK's hash must report OK
apksigner verify --print-certs consolu-<version>.apk
```

`apksigner` is part of the Android SDK build-tools. The signer must be `CN=Lu Labs, O=Lu Labs`, with this certificate
SHA-256 digest (every release's notes repeat it):

```
a3a620f7a12e5a23eafee6fa542dc7a565ecd8b664657444da0a5604c69d508c
```

To install, run `adb install consolu-<version>.apk`, or open the file on the phone and allow installs from that
source. A build signed with a different key can't update in place, so uninstall it first.

## Connecting through Cloudflare Access

1. On the server side, publish SSH through a Cloudflare Tunnel (for example `ssh.example.com` →
   `ssh://localhost:22`) and protect it with an Access application.
2. In Consolu, add a host, pick the **Cloudflare Access** route and enter `ssh.example.com`.
3. Pick how to pass Access: **browser sign-in**, which opens your team's login page, or a **service token**, where you
   paste the Client ID and Secret of a token your Access policy allows.
4. Connect. The SSH session runs inside a `wss://` WebSocket to `ssh.example.com`, and the tunnel hands it to the real
   SSH server. Host keys are checked as usual.

## Build from source

There is no Gradle: `tools/build_apk.sh` drives aapt2, kotlinc/javac, R8, zipalign and apksigner directly. CI uses the
same scripts (see [.github/workflows](.github/workflows)).

You need:
- JDK 17, `curl`, `unzip` and Python 3;
- Node 24, but only for the JS tests and for rebuilding the editor;
- an Android SDK with `platforms;android-36` and `build-tools;36.1.0`.

```sh
export ANDROID_HOME=$HOME/Android/Sdk            # or wherever your SDK lives
bash tools/ci/setup_toolchain.sh                 # kotlinc 1.9.22 + stdlib + annotations into ~/consolu-toolchain (SHA-256 checked);
                                                 # also installs platform 36 / build-tools 36.1.0 with sdkmanager
bash tools/fetch_libs.sh                         # JSch 2.28.8, Bouncy Castle 1.86, JUnit, Hamcrest from Maven Central (SHA-256 checked)
bash tools/build_apk.sh 10247 1.2.47             # -> dist/Consolu-1.2.47-vc10247.apk
```

Without signing settings, the APK is signed with a throwaway key, which is fine for testing. To use your own key, set
`CONSOLU_KEYSTORE`, `CONSOLU_KEY_ALIAS` and `CONSOLU_KS_PASS_FILE`, plus `CONSOLU_KEY_PASS_FILE` if the key password
is different. Keep the keystore outside the tree. Toolchain paths can be overridden through `tools/env.sh`
(`CONSOLU_TOOLCHAIN`, `JAVA_HOME`, `ANDROID_HOME`, `KOTLINC`, …).

The editor bundle (`app/src/main/assets/editor/editor.html`) is committed. To rebuild it, run
`cd editor-src && npm ci`, then `bash tools/editor_build.sh`.

### Tests

```sh
bash tools/run_all_tests.sh                                       # all offline JVM + JS suites (no network, no device)
bash tools/run_all_tests.sh core net_unit term                    # a subset
```

Results go to `build-all/summary.txt`.

- **CI** runs the fast subset in [`tools/ci/fast_suites.txt`](tools/ci/fast_suites.txt) on every push and pull request.
  It covers every layer in a few minutes. You can also start the full set by hand: Actions → CI → Run workflow →
  `full`.
- **Releases** run every suite, and compile (without running) the live integration tests, before building.
- **Live integration tests** (`tools/*_it.sh`, `tools/net_integration.sh`) need a throwaway SSH server and an Access
  application of your own. They skip unless `CONSOLU_IT=1`, and CI never runs them. See
  [`tools/testbed_image/README.md`](tools/testbed_image/README.md).

### Releases (maintainers)

Pushing a tag `vMAJOR.MINOR.PATCH` (for example `v1.2.47`) runs [`release.yml`](.github/workflows/release.yml). It:

1. runs every suite;
2. builds the APK and signs it with the release key from the Actions secrets `RELEASE_KEYSTORE_B64`,
   `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`;
3. publishes a GitHub Release with `consolu-<version>.apk` and `SHA256SUMS`.

The version code is `10000·major + 100·minor + patch`. A tag that contains `-` (for example `v1.3.0-rc1`) becomes a
pre-release.

## Repository layout

| Path | What |
| --- | --- |
| `app/src/main/` | The app (Kotlin + Java, Android Views) |
| `third_party/termux/` | Vendored Termux `terminal-emulator` + `terminal-view` (Apache-2.0; changes marked per file) |
| `editor-src/` | Source of the bundled CodeMirror editor, built with esbuild |
| `libs/` | R8 keep rules and licences for the runtime jars (the jars are fetched, not committed) |
| `test/jvm/`, `test/fixtures/` | JVM unit tests and fixtures, plus opt-in live integration tests |
| `tools/` | Build, test and CI scripts; the integration test-bed image (`tools/testbed_image/`) |

## Security

Consolu holds SSH keys, passwords and Access tokens, so it is careful with them:
- Secrets are encrypted with the Android Keystore, and the app can sit behind a biometric lock.
- A host key is confirmed on first use. After that, a changed key is a hard stop.
- The editor's WebView blocks every network request.
- Forwards listen on loopback only.

Please report vulnerabilities privately through GitHub's **Report a vulnerability** button, as described in
[SECURITY.md](SECURITY.md), and not in a public issue.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[Apache License 2.0](LICENSE). Copyright 2026 Lu Labs contributors.

Third-party code and assets keep their own licences, all listed in [NOTICE](NOTICE):
- the vendored Termux terminal libraries (Apache-2.0, `third_party/termux/`);
- CodeMirror 6 and its packages (MIT and others, `app/src/main/assets/licenses/editor-LICENSES.txt`);
- JetBrains Mono (SIL OFL 1.1);
- JSch (BSD-style) and Bouncy Castle (MIT), both fetched at build time.

The app's Licences screen shows the same texts.
