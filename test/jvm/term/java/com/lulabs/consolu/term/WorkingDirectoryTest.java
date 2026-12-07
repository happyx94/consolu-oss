package com.lulabs.consolu.term;

import junit.framework.TestCase;

public class WorkingDirectoryTest extends TestCase {

    public void testFileUriWithHost() {
        assertEquals("/home/consolu/my dir", WorkingDirectory.pathFromUri("file://web-1/home/consolu/my%20dir"));
        assertEquals("web-1", WorkingDirectory.hostFromUri("file://web-1/home/consolu"));
    }

    public void testFileUriWithoutHost() {
        assertEquals("/etc/nginx", WorkingDirectory.pathFromUri("file:///etc/nginx"));
        assertEquals("", WorkingDirectory.hostFromUri("file:///etc/nginx"));
    }

    public void testUtf8PercentEncoding() {
        // "/srv/文件" percent-encoded by a shell prompt (zh-TW folder names).
        assertEquals("/srv/文件", WorkingDirectory.pathFromUri("file://h/srv/%E6%96%87%E4%BB%B6"));
        assertEquals("/srv/文件", WorkingDirectory.pathFromUri("file://h/srv/文件"));
    }

    public void testBareAbsolutePathAndJunk() {
        assertEquals("/tmp", WorkingDirectory.pathFromUri("/tmp"));
        assertNull(WorkingDirectory.pathFromUri(null));
        assertNull(WorkingDirectory.pathFromUri(""));
        assertNull(WorkingDirectory.pathFromUri("http://example.com/x"));
        assertNull(WorkingDirectory.pathFromUri("file://hostonly"));
        assertEquals("/a%zz", WorkingDirectory.pathFromUri("file:///a%zz")); // bad escape kept literally
    }
}
