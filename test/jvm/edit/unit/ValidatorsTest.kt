package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.CheckMode
import com.lulabs.consolu.core.edit.Validators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ValidatorsTest {
    private fun ids(path: String) = Validators.pick(path, "").map { it.id }

    /** The D-9 table, row by row (EDITOR_CONTRACT.md §1). */
    @Test fun d9Table() {
        val cases = linkedMapOf(
            "/etc/nginx/nginx.conf" to listOf("nginx"),
            "/etc/nginx/sites-available/api.conf" to listOf("nginx"),
            "/etc/nginx/sites-enabled/api.conf" to listOf("nginx"),
            "/etc/nginx/conf.d/x.json" to listOf("json", "nginx"),
            "/usr/local/etc/nginx/servers/a.conf" to listOf("nginx"),
            "/opt/app/nginx/site.conf" to listOf("nginx"),
            "/opt/nginx/site.conf" to listOf(),               // /opt/*/nginx/ needs a component in between
            "/home/u/proj/nginx.conf" to listOf("nginx"),
            "/home/u/nginx.conf.bak" to listOf(),
            "/etc/ssh/sshd_config" to listOf("sshd"),
            "/home/u/test/sshd_config" to listOf("sshd"),
            "/etc/ssh/sshd_config.d/10-consolu.conf" to listOf("sshd-dropin"),
            "/etc/ssh/ssh_config" to listOf(),
            "/etc/caddy/Caddyfile" to listOf("caddy"),
            "/srv/site/api.caddyfile" to listOf("caddy"),
            "/srv/site/caddyfile" to listOf(),
            "/srv/app/docker-compose.yml" to listOf("yaml", "compose"),
            "/srv/app/compose.yaml" to listOf("yaml", "compose"),
            "/srv/app/compose.prod.yml" to listOf("yaml", "compose"),
            "/srv/app/docker-compose.override.yaml" to listOf("yaml", "compose"),
            "/srv/app/compose.v2-beta.yml" to listOf("yaml", "compose"),
            "/srv/app/my-compose.yml" to listOf("yaml"),
            "/srv/app/compose.yml.bak" to listOf(),
            "/etc/systemd/system/demo-api.service" to listOf("systemd"),
            "/etc/systemd/system/backup.timer" to listOf("systemd"),
            "/home/u/.config/systemd/user/a.socket" to listOf("systemd"),
            "/lib/systemd/system/x.mount" to listOf("systemd"),
            "/etc/systemd/system/x.path" to listOf("systemd"),
            "/etc/systemd/system/multi-user.target" to listOf("systemd"),
            "/home/u/a.service" to listOf(),
            "/etc/systemd/journald.conf" to listOf(),
            "/srv/a.json" to listOf("json"),
            "/srv/A.JSON" to listOf("json"),
            "/srv/a.yml" to listOf("yaml"),
            "/srv/a.yaml" to listOf("yaml"),
            "/srv/pyproject.toml" to listOf("toml"),
            "/srv/notes.txt" to listOf(),
            "/srv/noext" to listOf(),
            "/etc/hosts" to listOf(),
        )
        for ((p, want) in cases) assertEquals(p, want, ids(p))
    }

    @Test fun localFirstAndModes() {
        val v = Validators.pick("/srv/app/compose.yaml", "")
        assertEquals(CheckMode.LOCAL, v[0].mode); assertEquals(CheckMode.PRE_SAVE_TEMP, v[1].mode)
        assertEquals(CheckMode.POST_SAVE, Validators.NGINX.mode)
        assertEquals(CheckMode.PRE_SAVE_TEMP, Validators.SSHD.mode)
        assertEquals(CheckMode.POST_SAVE, Validators.SSHD_DROPIN.mode)
        assertEquals(CheckMode.PRE_SAVE_TEMP, Validators.CADDY.mode)
        assertEquals(CheckMode.POST_SAVE, Validators.SYSTEMD.mode)
        assertEquals("sshd -t -f {temp}", Validators.SSHD.command)
        assertEquals("caddy validate --config {temp} --adapter caddyfile", Validators.CADDY.command)
        assertEquals("docker compose -f {temp} --project-directory {dir} config -q", Validators.COMPOSE.command)
        assertEquals("systemd-analyze verify {file}", Validators.SYSTEMD.command)
        assertEquals("nginx -t", Validators.NGINX.command)
        assertEquals("systemctl daemon-reload", Validators.SYSTEMD.reload!!.command)
        assertEquals("systemctl reload ssh || systemctl reload sshd", Validators.SSHD.reload!!.command)
        assertEquals("Apply", Validators.COMPOSE.reload!!.label)
        assertNull(Validators.JSON.reload)
        assertEquals("nginx", Validators.NGINX.tool); assertEquals("sshd", Validators.SSHD_DROPIN.tool)
        assertEquals("docker compose", Validators.COMPOSE.tool); assertEquals("systemd-analyze", Validators.SYSTEMD.tool)
        assertEquals(listOf("nginx", "sshd", "sshd-dropin"), Validators.ALL.filter { it.prefersSudo }.map { it.id })
        assertEquals(9, Validators.ALL.size)
        assertEquals(Validators.CADDY, Validators.byId("caddy"))
    }

    @Test fun renderQuotes() {
        val r = Validators.render("sshd -t -f {temp} # {file} in {dir}", "/etc/ssh/sshd_config", "/etc/ssh/.sshd_config.consolu-ab12cd.tmp", "/etc/ssh")
        assertEquals("sshd -t -f '/etc/ssh/.sshd_config.consolu-ab12cd.tmp' # '/etc/ssh/sshd_config' in '/etc/ssh'", r)
        assertEquals("cat '/a b/it'\\''s'", Validators.render("cat {file}", "/a b/it's", null, "/a b"))
        assertEquals("cat '/x'\\\\'y'", Validators.render("cat {file}", "/x\\y", null, "/"))
        assertEquals("cat './-n'", Validators.render("cat {file}", "-n", null, "."))
        assertEquals("{unknown} '/f' {file", Validators.render("{unknown} {file} {file", "/f", null, "/"))
        // every placeholder occurrence replaced
        assertEquals("'/f' '/f'", Validators.render("{file} {file}", "/f", null, "/"))
    }

    @Test fun renderRejects() {
        for (bad in listOf("/a\nb", "/a\rb", "/a\u0000b", "/bad\uDCE9byte")) {
            try { Validators.render("cat {file}", bad, null, "/"); fail("accepted ${bad.length}") } catch (e: IllegalArgumentException) { }
        }
        try { Validators.render("x {temp}", "/f", null, "/"); fail("temp null accepted") } catch (e: IllegalArgumentException) { }
    }

    @Test fun wrapForms() {
        assertEquals("sh -c 'nginx -t'", Validators.wrap("nginx -t", false))
        assertEquals("sudo -n sh -c 'nginx -t'", Validators.wrap("nginx -t", true))
        assertEquals("sh -c 'cat '\\''/a b'\\'''", Validators.wrap("cat '/a b'", false))
        try { Validators.wrap("a\nb", false); fail() } catch (e: IllegalArgumentException) { }
    }

    @Test fun checkScriptShape() {
        val s = Validators.checkScript(Validators.NGINX, "nginx -t", "/etc/nginx/nginx.conf", null, "/etc/nginx")
        assertTrue(s.startsWith(Validators.PATH_PREFIX))
        assertTrue(s.contains("if ! { command -v nginx; } >/dev/null 2>&1; then echo '${Validators.MARK_NOT_AVAILABLE}' >&2; exit 120; fi; nginx -t"))
        assertFalse(s.contains("\n"))
        val noProbe = Validators.checkScript(Validators.JSON, "true", "/f", null, "/")
        assertEquals(Validators.PATH_PREFIX + "true", noProbe)
        assertEquals(Validators.PATH_PREFIX + "systemctl daemon-reload", Validators.reloadScript(Validators.SYSTEMD.reload!!, "/f", "/"))
    }

    @Test fun quoteBasics() {
        assertEquals("''", Validators.quote(""))
        assertEquals("'abc'", Validators.quote("abc"))
        assertEquals("''\\'''", Validators.quote("'"))
        assertEquals("''\\\\''", Validators.quote("\\"))
        assertEquals("'\$HOME `id` \"x\" 中文'", Validators.quote("\$HOME `id` \"x\" 中文"))
    }

    /** secfix03 (RC14-E04): Review shows plain, runnable commands — never `sudo if command -v …` — and runs stay unchanged. */
    @Test fun displayCommandsArePlainAndTrue() {
        val ng = Validators.NGINX.reload!!.command
        assertEquals(listOf("sudo systemctl reload nginx", "sudo nginx -s reload"), Validators.displayCommands(ng, true))
        assertEquals(listOf("systemctl reload nginx", "nginx -s reload"), Validators.displayCommands(ng, false))
        assertEquals(listOf("sudo systemctl reload ssh", "sudo systemctl reload sshd"), Validators.displayCommands(Validators.SSHD.reload!!.command, true))
        assertEquals(listOf("sudo systemctl reload caddy"), Validators.displayCommands(Validators.CADDY.reload!!.command, true))
        assertEquals(listOf("systemctl daemon-reload"), Validators.displayCommands(Validators.SYSTEMD.reload!!.command, false))
        val fill = { s: String -> s.replace("{file}", "/srv/app/compose.yml").replace("{dir}", "/srv/app").replace("{temp}", "‹temp copy›") }
        assertEquals(listOf("sudo docker compose -f /srv/app/compose.yml up -d"), Validators.displayCommands(Validators.COMPOSE.reload!!.command, true, fill))
        assertEquals(listOf("docker compose -f ‹temp copy› --project-directory /srv/app config -q"), Validators.displayCommands(Validators.COMPOSE.command, false, fill))
        assertEquals(listOf("sudo sshd -t -f ‹temp copy›"), Validators.displayCommands(Validators.SSHD.command, true, fill))
        // every built-in check and reload: one line each, no shell plumbing, sudo on every shown command
        var shown = 0
        for (v in Validators.ALL) for (t in listOfNotNull(v.command.takeIf { it.isNotBlank() }, v.reload?.command)) {
            for (sudo in listOf(false, true)) for (c in Validators.displayCommands(t, sudo, fill)) {
                shown++
                assertFalse(c, c.contains('\n') || c.contains(';') || c.contains("2>&1") || c.contains("||"))
                assertFalse(c, Regex("\\b(if|then|else|fi)\\b").containsMatchIn(c))
                assertEquals(c, sudo, c.startsWith("sudo "))
                assertFalse(c, c.startsWith("sudo sudo"))
            }
        }
        assertTrue("shown=$shown", shown >= 24)
        // a user-edited compound template runs whole under sh -c, so with sudo it shows exactly that
        assertEquals(listOf("sudo sh -c 'nginx -t && echo ok'"), Validators.displayCommands("nginx -t && echo ok", true))
        assertEquals(listOf("nginx -t && echo ok"), Validators.displayCommands("nginx -t && echo ok", false))
        assertEquals(listOf("sudo sh -c 'nginx -T | head'"), Validators.displayCommands("nginx -T | head", true))
        assertEquals(listOf("sudo sh -c 'echo \$(id) > /tmp/x'"), Validators.displayCommands("echo \$(id) > /tmp/x", true))
        assertEquals(listOf("sudo sh -c 'a || b; c'"), Validators.displayCommands("a || b; c", true))
        // quoted operators are just words
        assertEquals(listOf("sudo grep -c 'a||b;c' /f"), Validators.displayCommands("grep -c 'a||b;c' /f", true))
        assertEquals(listOf("sudo echo \"x|y\""), Validators.displayCommands("echo \"x|y\"", true))
        // the command that runs is unchanged
        assertTrue(Validators.reloadScript(Validators.NGINX.reload!!, "/etc/nginx/nginx.conf", "/etc/nginx")
            .endsWith("if command -v systemctl >/dev/null 2>&1; then systemctl reload nginx; else nginx -s reload; fi"))
        assertEquals("sudo -n sh -c 'systemctl reload ssh || systemctl reload sshd'", Validators.wrap(Validators.SSHD.reload!!.command, true))
    }
}
