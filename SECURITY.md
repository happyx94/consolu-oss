# Security policy

Consolu handles SSH keys, passwords and Cloudflare Access tokens, so security reports are very welcome.

## Reporting a vulnerability

Please **do not open a public issue**. Use GitHub's private vulnerability reporting instead: on this repository's
**Security** tab choose **Report a vulnerability**. Include the app version (Settings › About), the steps to reproduce
and what an attacker could gain. You will get an answer as soon as the maintainer (@happyx94) can look at it; please
allow time for a fix before any public disclosure.

## Supported versions

Only the latest release gets security fixes.

## Scope

In scope: the app's SSH, SFTP and Cloudflare Access code, the vault (key and token storage), the sealed editor
WebView, and anything that could leak credentials or run commands the user didn't ask for. Bugs in upstream
libraries (JSch, Bouncy Castle, CodeMirror, Termux) are best reported upstream as well.
