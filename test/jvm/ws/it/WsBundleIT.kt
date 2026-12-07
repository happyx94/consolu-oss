package com.lulabs.consolu.wstest.it

import com.lulabs.consolu.core.ssh.RawChannelRequest
import com.lulabs.consolu.core.ssh.SshSession
import com.lulabs.consolu.core.ws.GitCommands
import com.lulabs.consolu.core.ws.WsCommand
import com.lulabs.consolu.core.ws.WsQuote
import com.lulabs.consolu.wstest.Metrics
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * sec-0.5c finding 1 / contract rev 4c D22 (C14, Sat Nov 14, 2026): `fetch.bundleURI` in a lazy fetch. Kept out of WsLiveIT on
 * purpose (small file, its own bed + hop sessions). Two promisor repos (partial clones missing HEAD:a.txt's blob, origin
 * `ftp://127.0.0.1:1/x`): lb (fetch.bundleURI `http://u@127.0.0.1:1/b` + http.emptyAuth + a credential helper that only
 * `touch`es a marker under the temp root) and lf (fetch.bundleURI = a real bundle file; the measure is .git/objects +
 * refs/bundles + objects/bundles before/after). Everything lives under /tmp/ws-it-<run>-<variant>-bundle, removed at the end.
 * Nothing leaves 127.0.0.1 (port 1 refuses). Asserted: the new builders never fire or change anything; the old command fires
 * both; keys + GIT_ALLOW_PROTOCOL without the D22 blanks (and without GIT_NO_LAZY_FETCH) still fire both (= why D22 exists;
 * the credential row only when git-remote-https exists on the host, recorded otherwise); GIT_NO_LAZY_FETCH alone, and keys +
 * D22 + GIT_ALLOW_PROTOCOL without GIT_NO_LAZY_FETCH, fire nothing and change nothing.
 */
class WsBundleIT {
    companion object {
        lateinit var bed: SshSession
        var hop: SshSession? = null
        var left = 0

        @BeforeClass @JvmStatic fun open() {
            bed = connectBed()
            hop = connectHop(bed, "hopper")
        }

        @AfterClass @JvmStatic fun close() {
            Metrics.num("it12_cleanup_left", left)
            hop?.let { runCatching { it.close() } }
            runCatching { bed.close() }
        }

        /** POSIX sh; @R@ = quoted temp root; § = $. */
        private const val SETUP = """set -eu
R=@R@
rm -rf "§R"; mkdir -p "§R"; cd "§R"
G="git -c user.name=t -c user.email=t@t.invalid -c init.defaultBranch=main"
§G init -q src
echo hello > src/a.txt
§G -C src add a.txt
§G -C src commit -qm one
git -C src config uploadpack.allowFilter true
git -C src bundle create "§R/b.bundle" main >/dev/null 2>&1
for r in lb lf0; do
  git -c protocol.file.allow=always clone -q --no-checkout --filter=blob:none "file://§R/src" "§R/§r"
  git -C "§R/§r" config remote.origin.url "ftp://127.0.0.1:1/x"
done
git -C lb config fetch.bundleURI "http://u@127.0.0.1:1/b"
git -C lb config http.emptyAuth true
git -C lb config credential.helper "!touch §R/lb.hit; :"
git -C lf0 config fetch.bundleURI "§R/b.bundle"
for r in lb lf0; do echo "REPO §r §(git -C "§R/§r" rev-parse HEAD) §(find "§R/§r/.git/objects" -type f | wc -l)"; done"""
    }

    private fun q(s: String) = WsQuote.q(s)

    private fun sessions(): List<Pair<String, SshSession>> = listOf("bed" to bed, "hop" to hop).mapNotNull { (a, b) -> b?.let { a to it } }

    /** WsLiveIT.without, for the tokens this test needs (env = GIT_NO_LAZY_FETCH, allow = GIT_ALLOW_PROTOCOL, keys, d22). */
    private fun without(c: WsCommand, env: Boolean = false, allow: Boolean = false, keys: Boolean = false, d22: Boolean = false): WsCommand {
        var t = c.command
        if (env) t = t.replace("GIT_NO_LAZY_FETCH=1 ", "")
        if (allow) t = t.replace("GIT_ALLOW_PROTOCOL=none ", "")
        if (keys) t = t.replace(Regex("-c protocol\\.(?:[a-z]+\\.)?allow=never "), "")
        if (d22) t = t.replace("-c credential.helper= -c core.askPass= -c fetch.bundleURI= ", "")
        if (env) assertFalse("control still has GIT_NO_LAZY_FETCH", t.contains("GIT_NO_LAZY_FETCH"))
        if (allow) assertFalse("control still has GIT_ALLOW_PROTOCOL", t.contains("GIT_ALLOW_PROTOCOL"))
        if (keys) assertFalse("control still has protocol keys", t.contains("protocol."))
        if (d22) assertFalse("control still has the D22 blanks", t.contains("credential.helper") || t.contains("fetch.bundleURI") || t.contains("core.askPass"))
        if (!d22) assertTrue("D22 blanks missing from the built command", t.contains("-c credential.helper= -c core.askPass= -c fetch.bundleURI= "))
        return WsCommand(t, c.timeoutMs, c.maxOutputBytes, c.display)
    }

    private fun hits(s: SshSession, root: String) = s.sh("ls -A -- ${q(root)}").lines().filter { it.endsWith(".hit") }.toSet()

    /** Runs [cmd]; returns the `.hit` files it made under [root] (then removes them). */
    private fun fired(s: SshSession, root: String, cmd: WsCommand): List<String> {
        val pre = hits(s, root)
        s.run(cmd)
        val made = (hits(s, root) - pre).sorted()
        for (h in made) s.sh("rm -f -- ${q("$root/$h")}")
        return made
    }

    /** "<object files> <refs/bundles count> <objects/bundles dir yes|no>" for [dir]. */
    private fun state(s: SshSession, dir: String): String = s.sh(
        "o=\$(find ${q("$dir/.git/objects")} -type f | wc -l); b=\$(git -C ${q(dir)} for-each-ref refs/bundles | wc -l); " +
            "if [ -d ${q("$dir/.git/objects/bundles")} ]; then d=yes; else d=no; fi; echo \$o \$b \$d").trim().replace(Regex("\\s+"), " ")

    private fun shStdin(s: SshSession, script: String, ms: Long): String {
        val raw = s.openRaw(RawChannelRequest.Exec("sh -s"), 15_000)
        val f = Follow(raw)
        raw.output.write(("exec 2>&1\n" + script + "\n").toByteArray(Charsets.UTF_8)); raw.output.flush(); raw.sendEof()
        val ended = f.waitEnd(ms)
        val text = String(f.out(), Charsets.UTF_8)
        if (!ended) { f.close(); throw AssertionError("setup timed out: ${text.takeLast(400)}") }
        if (f.exit != 0) throw AssertionError("setup exit ${f.exit}: ${text.takeLast(600)}")
        return text
    }

    @Test fun t12_bundleUriCanary() {
        for ((variant, s) in sessions()) {
            val root = "/tmp/ws-it-${Bed.runId}-$variant-bundle"
            try {
                val out = shStdin(s, SETUP.replace("@R@", q(root)).replace('§', '$'), 90_000)
                val rows = out.lines().filter { it.startsWith("REPO ") }.associate { l -> l.trim().split(Regex("\\s+")).let { it[1] to it[2] } }
                assertEquals("$variant: setup made 2 repos ($out)", setOf("lb", "lf0"), rows.keys)
                val head = rows["lb"]!!
                val lb = "$root/lb"; val lf = "$root/lf"; val lf0 = "$root/lf0"
                fun reset() { s.sh("rm -rf -- ${q(lf)} && cp -a -- ${q(lf0)} ${q(lf)}") }
                val version = s.sh("git --version").trim()
                val https = s.sh("if PATH=\"\$(git --exec-path):\$PATH\" command -v git-remote-https >/dev/null 2>&1; then echo yes; else echo no; fi").trim() == "yes"

                // new builders: nothing fires, nothing changes
                var calls = 0; val newHits = ArrayList<String>(); val changed = ArrayList<String>()
                reset()
                for (d in listOf(lb, lf)) {
                    val before = state(s, d)
                    val list = listOf(GitCommands.probe(d), GitCommands.probeMany(listOf(d, d)), GitCommands.status(d, true),
                        GitCommands.status(d, false), GitCommands.diff(d, "a.txt", false), GitCommands.diff(d, "a.txt", true),
                        GitCommands.log(d, 20), GitCommands.show(d, head))
                    for ((i, c) in list.withIndex()) {
                        if (d == lb && i == 7) save(variant, "g1b-lb-show", c, null)
                        newHits += fired(s, root, c).map { "${d.substringAfterLast('/')}#$i:$it" }; calls++
                    }
                    val after = state(s, d)
                    if (before != after) changed += "${d.substringAfterLast('/')}: $before -> $after"
                }

                // controls on show HEAD: credential hits on lb, lf state before -> after, lb state before -> after (recorded; the
                // http try can leave a 0-byte objects/bundles/tmp_uri_*.temp there — sec-0.5d NIT 3)
                data class Row(val cred: List<String>, val file: Pair<String, String>, val lbState: Pair<String, String>)
                fun row(mk: (WsCommand) -> WsCommand): Row {
                    val lb0 = state(s, lb); val h = fired(s, root, mk(GitCommands.show(lb, head))); val lb1 = state(s, lb)
                    reset(); val b = state(s, lf); s.run(mk(GitCommands.show(lf, head))); val a = state(s, lf)
                    return Row(h, b to a, lb0 to lb1)
                }
                // the file bundle carries refs/heads/main: unbundling grows .git/objects AND writes refs/bundles/main
                fun grew(p: Pair<String, String>): Boolean {
                    val x = p.first.split(' '); val y = p.second.split(' ')
                    return y[0].toInt() > x[0].toInt() && y[1].toInt() > x[1].toInt()
                }
                val old = row { without(it, env = true, allow = true, keys = true, d22 = true) }
                val keysAllow = row { without(it, env = true, d22 = true) }
                val nlfOnly = row { without(it, allow = true, keys = true, d22 = true) }
                val keysD22Allow = row { without(it, env = true) }
                val d22Only = row { without(it, env = true, allow = true, keys = true) }
                val stray = hits(s, root).size
                fun Row.txt() = "cred=$cred file=$file lb=$lbState"
                Metrics.num("d22_bundle_$variant", "$version (git-remote-https ${if (https) "present" else "ABSENT"}): $calls new-builder calls " +
                    "on 2 bundle-URI promisor repos → hits ${newHits.size} ${newHits.take(4)}, changed $changed; state = objects refs/bundles dir; " +
                    "OLD ${old.txt()}; keys+allow ${keysAllow.txt()}; nlf-only ${nlfOnly.txt()}; keys+D22+allow ${keysD22Allow.txt()}; " +
                    "D22-only (recorded) ${d22Only.txt()}; stray hits $stray")
                assertEquals("$variant: no bundle-URI credential helper ran under the new builders", emptyList<String>(), newHits)
                assertEquals("$variant: repos unchanged by the new builders", emptyList<String>(), changed)
                if (https) assertEquals("$variant: control old show ran the bundle-URI credential helper (else the canary proves nothing)", listOf("lb.hit"), old.cred)
                assertTrue("$variant: control old show unbundled the file bundle (objects + refs/bundles grew) ${old.file}", grew(old.file))
                if (https) assertEquals("$variant: keys + GIT_ALLOW_PROTOCOL without D22 (no GIT_NO_LAZY_FETCH) still ran the helper", listOf("lb.hit"), keysAllow.cred)
                assertTrue("$variant: keys + GIT_ALLOW_PROTOCOL without D22 still unbundled (objects + refs/bundles grew) ${keysAllow.file}", grew(keysAllow.file))
                assertEquals("$variant: GIT_NO_LAZY_FETCH alone: no helper", emptyList<String>(), nlfOnly.cred)
                assertEquals("$variant: GIT_NO_LAZY_FETCH alone: file repo unchanged", nlfOnly.file.first, nlfOnly.file.second)
                assertEquals("$variant: GIT_NO_LAZY_FETCH alone: lb unchanged", nlfOnly.lbState.first, nlfOnly.lbState.second)
                assertEquals("$variant: keys + D22 + GIT_ALLOW_PROTOCOL (no GIT_NO_LAZY_FETCH): no helper", emptyList<String>(), keysD22Allow.cred)
                assertEquals("$variant: keys + D22 + GIT_ALLOW_PROTOCOL (no GIT_NO_LAZY_FETCH): file repo unchanged", keysD22Allow.file.first, keysD22Allow.file.second)
                assertEquals("$variant: keys + D22 + GIT_ALLOW_PROTOCOL (no GIT_NO_LAZY_FETCH): lb unchanged", keysD22Allow.lbState.first, keysD22Allow.lbState.second)
                assertEquals("$variant: no stray hit files", 0, stray)
            } finally {
                runCatching { s.sh("rm -rf -- ${q(root)}", 60_000) }
                if (runCatching { s.sh("if [ -e ${q(root)} ]; then echo LEFT; fi") }.getOrDefault("LEFT") == "LEFT") left++
            }
        }
        assertEquals("temp roots removed", 0, left)
    }
}
