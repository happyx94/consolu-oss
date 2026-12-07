package com.lulabs.consolu.term;

import junit.framework.TestCase;

/** Lu Labs (Consolu 0.2, term-polish): the folder "Show in Files" opens when OSC 7 is absent (WorkingDirectory.fromPrompt). */
public class PromptDirectoryTest extends TestCase {

    public void testFullPathsInCommonPrompts() {
        assertEquals("/etc/nginx", WorkingDirectory.fromPrompt("deploy@web-1:/etc/nginx$ "));
        assertEquals("/", WorkingDirectory.fromPrompt("root@h:/# "));
        assertEquals("/var/log", WorkingDirectory.fromPrompt("root@h:/var/log# tail -f syslog")); // typed input ignored
        assertEquals("/srv/文件", WorkingDirectory.fromPrompt("u@h:/srv/文件$ "));
        assertEquals("/var/log", WorkingDirectory.fromPrompt("/var/log $ ")); // PS1='\w $ '
        assertEquals("/opt/app", WorkingDirectory.fromPrompt("u@h /opt/app % ")); // zsh "%n@%m %~ %#"
        assertEquals("/opt/app", WorkingDirectory.fromPrompt("u@h:/opt/app/$ ")); // trailing slash dropped
    }

    public void testHomeRelativeIsReturnedAsWritten() {
        assertEquals("~", WorkingDirectory.fromPrompt("deploy@web-1:~$ "));
        assertEquals("~/src/app", WorkingDirectory.fromPrompt("deploy@web-1:~/src/app$ "));
    }

    public void testNoUsablePath() {
        assertNull(WorkingDirectory.fromPrompt("[deploy@web-1 nginx]$ ")); // folder name only
        assertNull(WorkingDirectory.fromPrompt("➜  nginx git:(main) ✗ "));
        assertNull(WorkingDirectory.fromPrompt("u@h:.../conf.d$ ")); // truncated
        assertNull(WorkingDirectory.fromPrompt("u@h:\u2026/conf.d$ "));
        assertNull(WorkingDirectory.fromPrompt(">>> "));
        assertNull(WorkingDirectory.fromPrompt("postgres=# "));
        assertNull(WorkingDirectory.fromPrompt("[sudo] password for deploy: "));
        assertNull(WorkingDirectory.fromPrompt("Downloading 45%"));
        assertNull(WorkingDirectory.fromPrompt("$ "));
        assertNull(WorkingDirectory.fromPrompt(""));
        assertNull(WorkingDirectory.fromPrompt(null));
    }

    /** fix10-core (RC9-E04): the Files button passes "~" / "~/..." on only when that "~" is the login user's home. */
    public void testTildeOnlyForTheLoginUser() {
        assertEquals("~", WorkingDirectory.fromPromptFor("consolu@consolu-testbed:~$ ", "consolu"));
        assertEquals("~/samples/0.2/emu9", WorkingDirectory.fromPromptFor("consolu-testbed:~/samples/0.2/emu9$ ", "consolu")); // RC9-E04 prompt
        assertEquals("~/src", WorkingDirectory.fromPromptFor("(venv) deploy@web-1:~/src$ ", "deploy"));
        assertEquals("~/src", WorkingDirectory.fromPromptFor("deploy@web-1 ~/src % ", "deploy")); // zsh
        assertEquals("~", WorkingDirectory.fromPromptFor("~ $ ", "deploy")); // ash "\\w \\$ "
        // someone else's home: after sudo -i, su, or a root "#" prompt of a non-root login
        assertNull(WorkingDirectory.fromPromptFor("root@web-1:~# ", "deploy"));
        assertNull(WorkingDirectory.fromPromptFor("other@web-1:~/x$ ", "deploy"));
        assertNull(WorkingDirectory.fromPromptFor("~ # ", "deploy"));
        assertEquals("~", WorkingDirectory.fromPromptFor("~ # ", "root"));
        assertEquals("~", WorkingDirectory.fromPromptFor("root@h:~# ", "root"));
        // login user unknown: a non-root prompt passes, a root one doesn't
        assertEquals("~/a", WorkingDirectory.fromPromptFor("deploy@h:~/a$ ", null));
        assertNull(WorkingDirectory.fromPromptFor("root@h:~# ", ""));
        // absolute paths are unaffected by the user check
        assertEquals("/etc/nginx", WorkingDirectory.fromPromptFor("root@h:/etc/nginx# ", "deploy"));
        assertNull(WorkingDirectory.fromPromptFor("[deploy@web-1 nginx]$ ", "deploy"));
        assertNull(WorkingDirectory.fromPromptFor(null, "deploy"));
    }
}
