package garbanzo.transit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;

/** Minimal streaming reader for GTFS CSV files (RFC 4180 quoting, header row). */
final class Csv implements AutoCloseable {
    private final BufferedReader in;
    private final HashMap<String, Integer> columns = new HashMap<>();
    private final ArrayList<String> row = new ArrayList<>();
    private final StringBuilder sb = new StringBuilder();

    Csv(InputStream stream) throws IOException {
        in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8), 1 << 16);
        String header = in.readLine();
        if (header == null) return;
        if (!header.isEmpty() && header.charAt(0) == (char) 0xFEFF) header = header.substring(1);
        split(header);
        for (int i = 0; i < row.size(); i++) columns.put(row.get(i).trim(), i);
    }

    /** Column index for a header name, or -1 if the file doesn't have it. */
    int col(String name) {
        Integer i = columns.get(name);
        return i == null ? -1 : i;
    }

    /** Advances to the next non-blank row. Returns false at end of file. */
    boolean next() throws IOException {
        String line;
        do {
            line = in.readLine();
            if (line == null) return false;
        } while (line.trim().isEmpty());
        split(line);
        return true;
    }

    /** Field value (trimmed), or "" if the column is missing. */
    String get(int col) {
        return col < 0 || col >= row.size() ? "" : row.get(col);
    }

    int getInt(int col, int def) {
        String s = get(col);
        if (s.isEmpty()) return def;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    double getDouble(int col, double def) {
        String s = get(col);
        if (s.isEmpty()) return def;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Parses GTFS "H:MM:SS" / "HH:MM:SS" (hours may exceed 24) into seconds; -1 if blank. */
    int getTime(int col) {
        String s = get(col);
        int len = s.length();
        if (len == 0) return -1;
        int h = 0, m = 0, sec = 0, part = 0, val = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == ':') {
                if (part == 0) h = val; else m = val;
                part++;
                val = 0;
            } else if (c >= '0' && c <= '9') {
                val = val * 10 + (c - '0');
            }
        }
        if (part == 2) sec = val; else if (part == 1) m = val; else return -1;
        return h * 3600 + m * 60 + sec;
    }

    private void split(String line) {
        row.clear();
        int n = line.length();
        int i = 0;
        while (true) {
            sb.setLength(0);
            if (i < n && line.charAt(i) == '"') {
                i++;
                while (i < n) {
                    char c = line.charAt(i++);
                    if (c == '"') {
                        if (i < n && line.charAt(i) == '"') {
                            sb.append('"');
                            i++;
                        } else {
                            break;
                        }
                    } else {
                        sb.append(c);
                    }
                }
                while (i < n && line.charAt(i) != ',') i++;
            } else {
                while (i < n && line.charAt(i) != ',') sb.append(line.charAt(i++));
            }
            row.add(sb.toString().trim());
            if (i >= n) break;
            i++; // skip comma
        }
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
