# Contributing

Thanks for helping. Issues and pull requests are welcome.

- Open an issue first for anything larger than a small fix, so we can agree on the approach.
- Keep the dependency list short: the Android SDK, the Kotlin standard library, JSch and Bouncy Castle. No AndroidX,
  no analytics, no network calls other than the SSH / Cloudflare Access connections the user sets up.
- Run `bash tools/run_all_tests.sh` before opening a pull request, and make sure `bash tools/build_apk.sh <vc> <vn>`
  still builds. Changes to connection, Access or vault code should come with tests in `test/jvm/`.
- Changes to the vendored Termux code in `third_party/termux/` must keep the `MODIFIED BY LU LABS` / `ADDED BY LU LABS`
  markers and the list in its README up to date.
- User-facing strings go in `app/src/main/res/values/` with a zh-TW translation in `values-zh-rTW/` when you can.
- Never commit credentials: keystores, key files, passwords, service tokens or test-bed secrets. The live integration
  tests read theirs from `CONSOLU_TESTBED_SECRETS` at run time.
- Security issues: please follow [SECURITY.md](SECURITY.md) instead of opening a public issue.

By contributing you agree that your contribution is licensed under the Apache License 2.0.
