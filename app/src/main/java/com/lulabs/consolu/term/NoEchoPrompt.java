package com.lulabs.consolu.term;

import java.util.regex.Pattern;

/**
 * Lu Labs (Consolu 0.2, lane term-polish, security review NIT-D11): does the cursor line look like a no-echo secret
 * prompt ({@code [sudo] password for deploy: }, {@code Enter passphrase for key '/home/u/.ssh/id_ed25519': },
 * {@code Password for 'https://u@git.example': }, {@code Verification code: }, {@code Enter PIN for 'token': },
 * {@code [sudo] deploy 的密碼：})? Then command chips must never type: a HISTORY / SNIPPET chip would send a command
 * (or a past secret-looking line) as the password, unseen. Over SSH the remote terminal's echo flag isn't visible, so
 * this reads the prompt text. Pure Java (JVM-tested: NoEchoPromptTest).
 *
 * <p>Rule: within the last 200 characters before the cursor, a secret word (password, passphrase, passcode, PIN,
 * verification code, one-time / OTP / 2FA / MFA / authentication code, token code, 密碼 / 密码 / 口令 / 驗證碼 / 验证码 /
 * パスワード / 암호 / 비밀번호) followed by anything and a colon (":" or "：") with only blanks after it. "PIN" / "OTP"
 * must be whole words ({@code spinning:} isn't a prompt). A false positive only hides the text chips until the line
 * changes; the KEY chips (Ctrl-C) stay.
 */
public final class NoEchoPrompt {

    private NoEchoPrompt() {
    }

    private static final Pattern PROMPT = Pattern.compile(
        "(?iu)(?:pass(?:word|phrase|code)|\\bpin\\b|verification\\s+code|one[- ]time\\s+(?:code|password|pin)|\\botp\\b|"
            + "\\b(?:2fa|mfa|authentication|auth|security|token)\\s+code|密碼|密码|口令|驗證碼|验证码|パスワード|暗証番号|암호|비밀번호)"
            + "[^\\n]*[:：]\\s*$");

    /** Characters before the cursor looked at (a prompt is short; keeps the regex cheap on a long wrapped line). */
    static final int WINDOW = 200;

    /** True when {@code beforeCursor} (the cursor's logical line up to the cursor) ends in a secret prompt. */
    public static boolean matches(String beforeCursor) {
        if (beforeCursor == null || beforeCursor.isEmpty()) return false;
        String s = beforeCursor.length() > WINDOW ? beforeCursor.substring(beforeCursor.length() - WINDOW) : beforeCursor;
        int colon = Math.max(s.lastIndexOf(':'), s.lastIndexOf('：'));
        if (colon < 0 || !s.substring(colon + 1).trim().isEmpty()) return false; // fast path: no trailing colon
        return PROMPT.matcher(s).find();
    }
}
