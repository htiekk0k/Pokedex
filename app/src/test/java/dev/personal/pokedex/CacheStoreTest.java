package dev.personal.pokedex;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CacheStoreTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private File dir;
    private CacheStore store;

    @Before public void setUp() throws IOException {
        dir = tmp.newFolder("net");
        store = new CacheStore(dir, 10_000, 6_000, 4_000);
    }

    private static InputStream bytes(String s) { return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)); }

    private String body(CacheStore.Entry e) throws IOException {
        CacheStore.Opened o = store.open(e);
        try (InputStream in = o.body) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    }

    @Test public void writeThenReadRoundTrip() throws IOException {
        store.write("k", "application/json; charset=utf-8", bytes("{\"a\":1}"), 1234L);
        CacheStore.Entry e = store.read("k");
        assertNotNull(e);
        assertEquals("application/json; charset=utf-8", e.type);
        assertEquals(1234L, e.fetchedAt);
        assertEquals("{\"a\":1}", body(e));
        assertEquals(7, e.bodyLength());
    }

    @Test public void missingEntryIsNull() { assertNull(store.read("nope")); }

    @Test public void freshness() {
        CacheStore.Entry e = new CacheStore.Entry(new File("x"), "t", 1_000L, 0);
        assertTrue(CacheStore.isFresh(e, 10, 5_000L));        // 4 s old, ttl 10 s
        assertFalse(CacheStore.isFresh(e, 2, 5_000L));        // 4 s old, ttl 2 s
        assertTrue(CacheStore.isFresh(e, -1, 999_999_999L));  // keep forever
        assertTrue(CacheStore.isFresh(e, 0, 999_999_999L));
        assertFalse(CacheStore.isFresh(null, -1, 0));
    }

    @Test public void overwriteReplacesBodyAndTypeTogether() throws IOException {
        store.write("k", "text/plain", bytes("old"), 1L);
        store.write("k", "image/png", bytes("new!"), 2L);
        CacheStore.Entry e = store.read("k");
        assertEquals("image/png", e.type);
        assertEquals(2L, e.fetchedAt);
        assertEquals("new!", body(e));
    }

    @Test public void tooLargeIsRejectedAndLeavesNothing() throws IOException {
        store.write("k", "text/plain", bytes("keep me"), 1L);
        char[] big = new char[5_000];
        java.util.Arrays.fill(big, 'x');
        try {
            store.write("k", "text/plain", bytes(new String(big)), 2L);
            fail("expected IOException");
        } catch (IOException expected) { /* ok */ }
        assertEquals("keep me", body(store.read("k")));          // old copy intact
        String[] parts = dir.list((d, n) -> n.endsWith(CacheStore.PART));
        assertEquals(0, parts.length);                            // no temp file left behind
    }

    @Test public void corruptFileIsIgnored() throws IOException {
        try (FileOutputStream out = new FileOutputStream(store.fileFor("bad"))) { out.write("garbage".getBytes()); }
        assertNull(store.read("bad"));
    }

    @Test public void evictsLeastRecentlyUsedFirst() throws IOException, InterruptedException {
        char[] chunk = new char[2_000];
        java.util.Arrays.fill(chunk, 'y');
        String c = new String(chunk);
        long t = System.currentTimeMillis() - 100_000;
        for (int i = 0; i < 4; i++) {
            store.write("e" + i, "text/plain", bytes(c), 1L);
            assertTrue(store.fileFor("e" + i).setLastModified(t + i * 1000));
        }
        store.read("e0");                                         // e0 used most recently
        store.write("e4", "text/plain", bytes(c), 1L);           // pushes total over 10 000
        assertTrue(store.size() <= 10_000);
        assertNotNull("recently used entry kept", store.read("e0"));
        assertNotNull("newest entry kept", store.read("e4"));
        assertNull("oldest unused entry evicted", store.read("e1"));
    }

    @Test public void clearKeepsDownloadsInProgress() throws IOException {
        store.write("a", "text/plain", bytes("aaa"), 1L);
        File part = new File(dir, "b.1234abcd" + CacheStore.PART);
        try (FileOutputStream out = new FileOutputStream(part)) { out.write(1); }
        long freed = store.clear();
        assertTrue(freed > 0);
        assertNull(store.read("a"));
        assertTrue("active .part file must survive", part.exists());
    }

    @Test public void legacyFilesArePurgedOnStart() throws IOException {
        File legacyBody = new File(dir, "abc");
        File legacyType = new File(dir, "abc.type");
        assertTrue(legacyBody.createNewFile());
        assertTrue(legacyType.createNewFile());
        store.write("keep", "text/plain", bytes("x"), 1L);
        new CacheStore(dir, 10_000, 6_000, 4_000);
        assertFalse(legacyBody.exists());
        assertFalse(legacyType.exists());
        assertTrue(store.fileFor("keep").exists());
    }

    @Test public void concurrentWritersNeverProduceAMixedEntry() throws Exception {
        int threads = 8;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> list = new ArrayList<>();
        List<Throwable> errors = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            Thread th = new Thread(() -> {
                try {
                    go.await();
                    for (int r = 0; r < 25; r++) {
                        synchronized (store.lockFor("same")) {
                            store.write("same", "type/" + n, bytes("body-" + n), n);
                        }
                        CacheStore.Entry e = store.read("same");   // read WITHOUT the lock: worst case
                        if (e != null) {
                            CacheStore.Opened o = store.open(e);
                            String b;
                            try (InputStream in = o.body) { b = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
                            assertEquals("body-" + o.fetchedAt, b);        // body always matches its header
                            assertEquals("type/" + o.fetchedAt, o.type);
                        }
                    }
                } catch (Throwable t) { synchronized (errors) { errors.add(t); } }
            });
            list.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : list) th.join();
        if (!errors.isEmpty()) throw new AssertionError(errors.get(0));
    }

    @Test public void sha1IsStableHex() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", CacheStore.sha1("abc"));
    }
}
