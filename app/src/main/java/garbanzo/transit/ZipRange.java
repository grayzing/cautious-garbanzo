package garbanzo.transit;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Reads individual files out of a remote zip with HTTP range requests, so the app can fetch a
 * GTFS feed's stops.txt (40-200 KB) without downloading the whole 4-22 MB archive.
 */
final class ZipRange implements Importer.FeedSource {
    private static final int EOCD_SIG = 0x06054b50, CEN_SIG = 0x02014b50, LOC_SIG = 0x04034b50;

    private static final class Entry {
        long offset, compressed, size;
        int method;
    }

    private final String url;
    private final HashMap<String, Entry> entries = new HashMap<>();
    long bytesFetched;

    ZipRange(String url) throws IOException {
        this.url = url;
        // The end-of-central-directory record is in the last 22 bytes + up to 64 KB of comment.
        Http.Response tail = Http.range(url, "-65557");
        bytesFetched += tail.body.length;
        long total = totalSize(tail.contentRange);
        long tailStart = total - tail.body.length;
        ByteBuffer t = ByteBuffer.wrap(tail.body).order(ByteOrder.LITTLE_ENDIAN);
        int eocd = -1;
        for (int i = tail.body.length - 22; i >= 0; i--) {
            if (t.getInt(i) == EOCD_SIG) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) throw new IOException("Not a zip file: " + Http.host(url));
        long cenSize = t.getInt(eocd + 12) & 0xFFFFFFFFL;
        long cenOffset = t.getInt(eocd + 16) & 0xFFFFFFFFL;
        ByteBuffer cen;
        if (cenOffset >= tailStart) {
            cen = ByteBuffer.wrap(tail.body, (int) (cenOffset - tailStart), (int) cenSize).slice();
        } else {
            Http.Response r = Http.range(url, cenOffset + "-" + (cenOffset + cenSize - 1));
            bytesFetched += r.body.length;
            cen = ByteBuffer.wrap(r.body);
        }
        cen.order(ByteOrder.LITTLE_ENDIAN);
        int p = 0;
        while (p + 46 <= cen.limit() && cen.getInt(p) == CEN_SIG) {
            Entry e = new Entry();
            e.method = cen.getShort(p + 10) & 0xFFFF;
            e.compressed = cen.getInt(p + 20) & 0xFFFFFFFFL;
            e.size = cen.getInt(p + 24) & 0xFFFFFFFFL;
            int nameLen = cen.getShort(p + 28) & 0xFFFF, extra = cen.getShort(p + 30) & 0xFFFF;
            int comment = cen.getShort(p + 32) & 0xFFFF;
            e.offset = cen.getInt(p + 42) & 0xFFFFFFFFL;
            byte[] name = new byte[nameLen];
            cen.position(p + 46);
            cen.get(name);
            String n = new String(name, StandardCharsets.UTF_8);
            int slash = n.lastIndexOf('/');
            entries.put(slash >= 0 ? n.substring(slash + 1) : n, e);
            p += 46 + nameLen + extra + comment;
        }
    }

    private static long totalSize(String contentRange) throws IOException {
        // "bytes 4335374-4335473/4335474"
        int slash = contentRange == null ? -1 : contentRange.lastIndexOf('/');
        if (slash < 0) throw new IOException("Missing Content-Range");
        return Long.parseLong(contentRange.substring(slash + 1).trim());
    }

    @Override
    public InputStream open(String name) throws IOException {
        Entry e = entries.get(name);
        if (e == null) return null;
        // Local header (30 bytes + name + extra) precedes the data; extra lengths can differ from the
        // central directory's, so over-fetch a little and read the real lengths.
        long end = e.offset + 30 + 1024 + e.compressed;
        Http.Response r = Http.range(url, e.offset + "-" + end);
        bytesFetched += r.body.length;
        ByteBuffer b = ByteBuffer.wrap(r.body).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt(0) != LOC_SIG) throw new IOException("Corrupt zip entry " + name);
        int start = 30 + (b.getShort(26) & 0xFFFF) + (b.getShort(28) & 0xFFFF);
        if (start + e.compressed > r.body.length) throw new IOException("Short read for " + name);
        InputStream raw = new ByteArrayInputStream(r.body, start, (int) e.compressed);
        if (e.method == 0) return raw;
        if (e.method == 8) return new InflaterInputStream(raw, new Inflater(true), 32 * 1024);
        throw new IOException("Unsupported zip compression " + e.method);
    }

    @Override
    public long size(String name) {
        Entry e = entries.get(name);
        return e == null ? -1 : e.size;
    }
}
