package dev.personal.pokedex;

import android.content.Context;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Fetches https resources for the web UI and keeps a copy on the phone (see {@link CacheStore}),
 * so everything you've opened works offline afterwards.
 *  ttl  > 0 : refetch when the copy is older than ttl seconds (falls back to the copy offline)
 *  ttl <= 0 : keep forever
 * The store lives in files/ (not cache/) so Android doesn't silently wipe offline data, and it is
 * excluded from Google Drive backups (res/xml/backup_rules.xml, data_extraction_rules.xml).
 */
class NetCache {
    static final long MAX_TOTAL = 250L * 1024 * 1024;   // evict least-recently-used above this…
    static final long TARGET_TOTAL = 200L * 1024 * 1024; // …down to this
    static final long MAX_ENTRY = 60L * 1024 * 1024;     // largest single download kept
    static final int MAX_IMAGE_BYTES = 15 * 1024 * 1024; // largest image loaded into memory to shrink

    private final CacheStore store;

    NetCache(Context ctx) {
        store = new CacheStore(new File(ctx.getFilesDir(), "net"), MAX_TOTAL, TARGET_TOTAL, MAX_ENTRY);
    }

    WebResourceResponse fetch(String url, long ttlSeconds) { return fetch(url, ttlSeconds, 0); }

    /** width > 0: images are shrunk to that many pixels wide before saving (small, fast thumbnails). */
    WebResourceResponse fetch(String url, long ttlSeconds, int width) {
        if (url == null || !url.startsWith("https://")) return error(400, "Bad url");
        String key = CacheStore.sha1(width > 0 ? url + "#w" + width : url);

        // Same URL: one download at a time; the others then read the fresh copy.
        synchronized (store.lockFor(key)) {
            CacheStore.Entry have = store.read(key);
            if (CacheStore.isFresh(have, ttlSeconds, System.currentTimeMillis())) return serve(have);

            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(45000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "PersonalPokedexApp/1.0 (Android)");
                int code = c.getResponseCode();
                if (code != 200) {
                    if (have != null) return serve(have);
                    return error(code == 404 ? 404 : 502, "HTTP " + code);
                }
                String type = c.getContentType();
                if (type == null) type = mimeFor(url);
                long now = System.currentTimeMillis();
                CacheStore.Entry fresh;
                if (width > 0 && type.startsWith("image/")) {
                    byte[] raw;
                    try (InputStream in = c.getInputStream()) { raw = readCapped(in, MAX_IMAGE_BYTES); }
                    byte[] small = shrink(raw, width);
                    if (small != null) { raw = small; type = "image/png"; }
                    fresh = store.write(key, type, new ByteArrayInputStream(raw), now);
                } else {
                    try (InputStream in = c.getInputStream()) { fresh = store.write(key, type, in, now); }
                }
                return serve(fresh);
            } catch (IOException e) {
                if (have != null) return serve(have);
                return error(504, "Offline");
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private WebResourceResponse serve(CacheStore.Entry e) {
        try {
            CacheStore.Opened o = store.open(e);
            String type = o.type;
            String mime = type;
            String enc = null;
            int semi = type.indexOf(';');
            if (semi >= 0) {
                mime = type.substring(0, semi).trim();
                int cs = type.toLowerCase().indexOf("charset=");
                if (cs >= 0) enc = type.substring(cs + 8).trim();
            }
            if (enc == null && (mime.contains("json") || mime.startsWith("text"))) enc = "utf-8";
            Map<String, String> h = new HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, enc, 200, "OK", h, o.body);
        } catch (IOException ex) {
            return error(500, "Cache read failed");
        }
    }

    static WebResourceResponse error(int code, String msg) {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        return new WebResourceResponse("text/plain", "utf-8", code, msg.isEmpty() ? "Error" : msg, h,
                new ByteArrayInputStream(msg.getBytes(StandardCharsets.UTF_8)));
    }

    long clear() { return store.clear(); }

    long size() { return store.size(); }

    static String mimeFor(String path) {
        String p = path.toLowerCase();
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".ttf")) return "font/ttf";
        return "application/octet-stream";
    }

    /** Reads at most `limit` bytes; throws if the stream is larger (protects memory). */
    static byte[] readCapped(InputStream in, int limit) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > limit) throw new IOException("Too large");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /** Downscale an image to the given width (keeps transparency). Returns null if it can't. */
    private static byte[] shrink(byte[] raw, int width) {
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0 || o.outWidth <= width) return null;
            int sample = 1;
            while (o.outWidth / (sample * 2) >= width) sample *= 2;
            android.graphics.BitmapFactory.Options d = new android.graphics.BitmapFactory.Options();
            d.inSampleSize = sample;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, d);
            if (b == null) return null;
            int h = Math.max(1, Math.round(b.getHeight() * (width / (float) b.getWidth())));
            android.graphics.Bitmap s = android.graphics.Bitmap.createScaledBitmap(b, width, h, true);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            s.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
            if (s != b) s.recycle();
            b.recycle();
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
}
