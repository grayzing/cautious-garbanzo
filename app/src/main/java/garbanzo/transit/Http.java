package garbanzo.transit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Small blocking HTTP client (call off the main thread). */
final class Http {
    static final String USER_AGENT = "SideTransit/1.1 (Android transit app)";

    /** Thrown for non-2xx responses so callers can tell "rejected" from "offline". */
    static final class Status extends IOException {
        final int code;

        Status(int code, String url) {
            super("HTTP " + code + " from " + host(url));
            this.code = code;
        }
    }

    static final class Response {
        final int code;
        final byte[] body;
        final String contentRange;

        Response(int code, byte[] body, String contentRange) {
            this.code = code;
            this.body = body;
            this.contentRange = contentRange;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private Http() {}

    static Response get(String url, Map<String, String> headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setRequestProperty("Accept-Encoding", "gzip");
        if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        try {
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new Status(code, url);
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            try (InputStream s = in) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, c.getContentLength()));
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
                return new Response(code, out.toByteArray(), c.getHeaderField("Content-Range"));
            }
        } finally {
            c.disconnect();
        }
    }

    static String text(String url) throws IOException {
        return get(url, null).text();
    }

    /** Fetches a byte range; fails if the server ignores Range (we never want the whole file). */
    static Response range(String url, String range) throws IOException {
        Response r = get(url, Map.of("Range", "bytes=" + range, "Accept-Encoding", "identity"));
        if (r.code != 206) throw new IOException(host(url) + " doesn't support partial downloads");
        return r;
    }

    static String host(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }
}
