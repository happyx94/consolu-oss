package com.lulabs.consolu.files10test

import com.lulabs.consolu.ui.files.model.HostLabel
import com.lulabs.consolu.ui.files.model.NavStack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** files10 (dev-emu-vc34 N1): the Files header / ended state never shows a blank server name. */
class EndedLabelTest {
    @Test fun liveSessionNameWins() = assertEquals("web-1", HostLabel.pick("web-1", "web-1 (renamed)", "old"))
    @Test fun afterACrashRestartTheSavedHostsLabel() = assertEquals("web-1 (renamed)", HostLabel.pick(null, "web-1 (renamed)", "old"))
    @Test fun thenTheNameSavedWithTheScreen() = assertEquals("old", HostLabel.pick("", null, "old"))
    @Test fun blankNamesAreSkipped() = assertEquals("old", HostLabel.pick("  ", " ", "old"))
    @Test fun nothingKnownMeansTheScreenSaysThisServer() {
        assertNull(HostLabel.pick(null, null, null))
        assertNull(HostLabel.pick("", "\t", " "))
    }
    @Test fun zhNamesAreKept() = assertEquals("家用伺服器", HostLabel.pick(null, "家用伺服器", null))
}

/** files10 (dev-emu-vc35 N8): a jump collapses the Back history; folder Back is unchanged. */
class NavJumpTest {
    private fun walk(n: NavStack): List<String> {
        val out = ArrayList<String>()
        out.add(n.current()!!.path)
        while (true) { val p = n.pop() ?: break; out.add(p.path) }
        return out
    }

    @Test fun folderBackIsUnchanged() {
        val n = NavStack()
        for (p in listOf("/home/u", "/home/u/a", "/home/u/a/b", "/home/u/a/b/c")) n.push(p, n.current())
        assertEquals(listOf("/home/u/a/b/c", "/home/u/a/b", "/home/u/a", "/home/u"), walk(n))
    }

    @Test fun jumpInsideFilesKeepsOnlyTheOriginWithItsAnchor() {
        val n = NavStack()
        for (i in 1..12) n.push("/srv/d$i", n.current())
        n.jump("/etc/nginx", NavStack.Frame("/srv/d12", "/srv/d12/x.conf", 37))
        assertEquals(2, n.depth)
        val back = n.pop()!!
        assertEquals(NavStack.Frame("/srv/d12", "/srv/d12/x.conf", 37), back) // lands where he was, same scroll
        assertNull(n.pop()) // then Back leaves Files (Hosts)
    }

    @Test fun showInFilesFromOutsideKeepsOnlyTheTarget() {
        val n = NavStack()
        for (i in 1..20) n.push("/var/log/d$i", n.current())
        n.jump("/etc/consolu-samples", n.current(), keepOrigin = false)
        assertEquals(1, n.depth)
        assertNull(n.pop())
        assertEquals("/etc/consolu-samples", n.current()!!.path)
    }

    @Test fun foldersOpenedAfterAJumpBackNormally() {
        val n = NavStack()
        for (i in 1..10) n.push("/a$i", n.current())
        n.jump("/etc", n.current())
        n.push("/etc/nginx", n.current()); n.push("/etc/nginx/sites", n.current())
        assertEquals(listOf("/etc/nginx/sites", "/etc/nginx", "/etc", "/a10"), walk(n))
    }

    @Test fun jumpToTheCurrentFolderChangesNothing() {
        val n = NavStack()
        n.push("/a"); n.push("/b", n.current())
        n.jump("/b", NavStack.Frame("/b", "/b/f", 5))
        assertEquals(2, n.depth)
        assertEquals(NavStack.Frame("/b", "/b/f", 5), n.current())
    }

    @Test fun jumpOnAnEmptyHistory() {
        val n = NavStack()
        n.jump("/etc", null)
        assertEquals(1, n.depth)
        n.jump("/var/log", null, keepOrigin = true)
        assertEquals(listOf("/var/log", "/etc"), walk(n))
    }

    @Test fun encodeRestoreKeepsTheCollapsedHistory() {
        val n = NavStack()
        for (i in 1..5) n.push("/x$i", n.current())
        n.jump("/etc", NavStack.Frame("/x5", "/x5/a=b", 3))
        val m = NavStack(); m.restore(n.encode())
        assertEquals(2, m.depth)
        assertEquals(NavStack.Frame("/x5", "/x5/a=b", 3), m.pop())
    }
}
