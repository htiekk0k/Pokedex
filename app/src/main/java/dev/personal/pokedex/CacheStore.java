package dev.personal.pokedex;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * On-disk store for downloaded data. Plain Java (no Android classes) so it can be unit-tested.
 *
 * Each entry is ONE file, written to a temporary ".part" file and then atomically renamed into
 * place, so a reader never sees a half-written entry or a body that doesn't match its type:
 *
 *   PDX2\n
 *   {content type}\n
 *   {download time, epoch ms}\n
 *   {body bytes…}
 *
 * The file's last-modified time records the last READ, for least-recently-used eviction.
 */
final class CacheStore {
    static final String SUFFIX = ".c2";
    static final String PART = ".part";
    private static final String MAGIC = "PDX2";
    private static final long STALE_PART_MS = 10 * 60 * 1000L;

    final File dir;
    final long maxBytes;       // start evicting above this total
    final long targetBytes;    // evict down to this
    final long maxEntryBytes;  // refuse single entries larger than this

    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private final AtomicLong approxSize = new AtomicLong(-1);
    private final Object evictLock = new Object();

    static final class Entry {
        final File file;
        final String type;
        final long fetchedAt;
        final int headerLength;

        Entry(File file, String type, long fetchedAt, int headerLength) {
            this.file = file;
            this.type = type;
            this.fetchedAt = fetchedAt;
            this.headerLength = headerLength;
        }

        long bodyLength() { return Math.max(0, file.length() - headerLength); }
    }

    /** Header and body taken from ONE open file, so they always belong together. Caller closes body. */
    static final class Opened {
        final String type;
        final long fetchedAt;
        final InputStream body;

        Opened(String type, long fetchedAt, InputStream body) {
            this.type = type;
            this.fetchedAt = fetchedAt;
            this.body = body;
        }
    }

    CacheStore(File dir, long maxBytes, long targetBytes, long maxEntryBytes) {
        this.dir = dir;
        this.maxBytes = maxBytes;
        this.targetBytes = targetBytes;
        this.maxEntryBytes = maxEntryBytes;
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        purgeLegacy();
    }

    /** One lock object per key: requests for the same URL wait for each other; others run in parallel. */
    Object lockFor(String key) { return locks.computeIfAbsent(key, k -> new Object()); }

    File fileFor(String key) { return new File(dir, key + SUFFIX); }

    /** Reads an entry's header, or null if missing/corrupt. Marks it as recently used. */
    Entry read(String key) {
        File f = fileFor(key);
        if (!f.isFile()) return null;
        int[] used = {0};
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            String[] h = readHeader(in, used);
            if (h == null) return null;
            //noinspection ResultOfMethodCallIgnored
            f.setLastModified(System.currentTimeMillis());
            return new Entry(f, h[0], Long.parseLong(h[1]), used[0]);
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    /** Opens an entry for serving: header and body come from the same open file. */
    Opened open(Entry e) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(e.file));
        try {
            String[] h = readHeader(in, new int[]{0});
            if (h == null) throw new IOException("corrupt entry");
            return new Opened(h[0], Long.parseLong(h[1]), in);
        } catch (IOException | NumberFormatException ex) {
            in.close();
            throw ex instanceof IOException ? (IOException) ex : new IOException(ex);
        }
    }

    private static String[] readHeader(InputStream in, int[] used) throws IOException {
        if (!MAGIC.equals(readLine(in, used))) return null;
        String type = readLine(in, used);
        String when = readLine(in, used);
        if (type == null || when == null) return null;
        return new String[]{type, when.trim()};
    }

    /** ttlSeconds <= 0 means keep forever. */
    static boolean isFresh(Entry e, long ttlSeconds, long nowMs) {
        return e != null && (ttlSeconds <= 0 || nowMs - e.fetchedAt < ttlSeconds * 1000L);
    }

    /**
     * Stores a body atomically. Throws if the body exceeds maxEntryBytes (no partial file is left).
     * Returns the new entry.
     */
    Entry write(String key, String type, InputStream body, long fetchedAt) throws IOException {
        String cleanType = type == null ? "application/octet-stream" : type.replace('\n', ' ').replace('\r', ' ');
        byte[] header = (MAGIC + "\n" + cleanType + "\n" + fetchedAt + "\n").getBytes(StandardCharsets.UTF_8);
        File tmp = new File(dir, key + "." + UUID.randomUUID().toString().substring(0, 8) + PART);
        long written = 0;
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(header);
            byte[] buf = new byte[32768];
            int n;
            while ((n = body.read(buf)) > 0) {
                written += n;
                if (written > maxEntryBytes) throw new IOException("Too large");
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        File target = fileFor(key);
        long before = target.isFile() ? target.length() : 0;
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception atomicFailed) {
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw e;
            }
        }
        long now = approxSize.get();
        if (now >= 0) approxSize.addAndGet(target.length() - before);
        evictIfNeeded();
        return new Entry(target, cleanType, fetchedAt, header.length);
    }

    /** Total bytes on disk. */
    long size() {
        long total = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) total += f.length();
        approxSize.set(total);
        return total;
    }

    /** Deletes saved entries; leaves downloads in progress alone. Returns bytes freed. */
    long clear() {
        long freed = 0;
        long now = System.currentTimeMillis();
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) {
            boolean activePart = f.getName().endsWith(PART) && now - f.lastModified() < STALE_PART_MS;
            if (activePart) continue;
            long len = f.length();
            if (f.delete()) freed += len;
        }
        size();
        return freed;
    }

    /** Removes least-recently-used entries when the store grows past maxBytes. */
    void evictIfNeeded() {
        long known = approxSize.get();
        if (known >= 0 && known <= maxBytes) return;
        synchronized (evictLock) {
            long total = size();
            if (total <= maxBytes) return;
            File[] files = dir.listFiles((d, n) -> n.endsWith(SUFFIX));
            if (files == null) return;
            List<File> list = new ArrayList<>(Arrays.asList(files));
            list.sort(Comparator.comparingLong(File::lastModified));
            for (File f : list) {
                if (total <= targetBytes) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
            approxSize.set(total);
        }
    }

    /** Older versions stored body + ".type" files; also tidy abandoned temp files. */
    private void purgeLegacy() {
        long now = System.currentTimeMillis();
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            boolean ok = n.endsWith(SUFFIX) || (n.endsWith(PART) && now - f.lastModified() < STALE_PART_MS);
            //noinspection ResultOfMethodCallIgnored
            if (!ok) f.delete();
        }
    }

    private static String readLine(InputStream in, int[] used) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            used[0]++;
            if (c == '\n') return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            bytes.write(c);
            if (bytes.size() > 1024) return null; // not a valid header
        }
        return null; // ended before a full line
    }

    static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
