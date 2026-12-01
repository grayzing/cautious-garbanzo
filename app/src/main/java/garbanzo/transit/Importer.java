package garbanzo.transit;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads an agency's GTFS zip(s) and converts them into a compact SQLite database.
 *
 * Everything is streamed so memory stays low even for LA Metro (~2M stop_times rows).
 * String GTFS ids are mapped to small integers; the original ids are kept only for routes
 * and stops (as "gid", prefixed with the feed index) so favorites survive re-imports.
 */
final class Importer {
    /** Where GTFS files come from: a downloaded zip, or a remote zip read by HTTP range. */
    interface FeedSource {
        /** The file's contents, or null if the feed doesn't have it. */
        InputStream open(String name) throws IOException;

        /** Uncompressed size, or -1 if unknown/missing. */
        long size(String name);
    }

    static FeedSource zipSource(ZipFile zip) {
        return new ZipFileSource(zip);
    }

    private static final class ZipFileSource implements FeedSource {
        private final ZipFile zip;

        ZipFileSource(ZipFile zip) {
            this.zip = zip;
        }

        @Override
        public InputStream open(String name) throws IOException {
            ZipEntry e = entry(zip, name);
            return e == null ? null : zip.getInputStream(e);
        }

        @Override
        public long size(String name) {
            ZipEntry e = entry(zip, name);
            return e == null ? -1 : e.getSize();
        }
    }

    interface Progress {
        /** percent is 0..100, or -1 when unknown. */
        void update(String message, int percent);
    }

    static final int SCHEMA_VERSION = 4;

    private static final String[] SCHEMA = {
        "CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)",
        "CREATE TABLE routes(id INTEGER PRIMARY KEY, gid TEXT, short TEXT, long TEXT, descr TEXT, type INT, color INT, sort INT)",
        "CREATE TABLE stops(id INTEGER PRIMARY KEY, gid TEXT, code TEXT, name TEXT, lat REAL, lon REAL)",
        "CREATE TABLE calendar(service INT, days INT, start_date INT, end_date INT)",
        "CREATE TABLE cal_dates(service INT, date INT, type INT)",
        "CREATE TABLE trips(id INTEGER PRIMARY KEY, route INT, service INT, dir INT, headsign TEXT, last_seq INT, gid TEXT, short TEXT)",
        "CREATE TABLE stop_times(trip INT, seq INT, stop INT, arr INT, dep INT, PRIMARY KEY(trip, seq)) WITHOUT ROWID",
        "CREATE TABLE route_dirs(route INT, dir INT, headsign TEXT, PRIMARY KEY(route, dir)) WITHOUT ROWID",
        "CREATE TABLE route_stops(route INT, dir INT, ord INT, stop INT, PRIMARY KEY(route, dir, ord)) WITHOUT ROWID",
        "CREATE TABLE stop_routes(stop INT, route INT, PRIMARY KEY(stop, route)) WITHOUT ROWID",
    };

    private static final String[] INDEXES = {
        // Covering index for "departures at stop X after time T" (WITHOUT ROWID adds trip, seq).
        "CREATE INDEX st_stop ON stop_times(stop, dep)",
        "CREATE INDEX trips_route ON trips(route, dir)",
        "CREATE UNIQUE INDEX stops_gid ON stops(gid)",
        "CREATE UNIQUE INDEX routes_gid ON routes(gid)",
        "CREATE INDEX stops_lat ON stops(lat)",
        "CREATE INDEX stops_code ON stops(code)",
        // Matches live predictions (which carry GTFS trip ids) to scheduled trips.
        "CREATE INDEX trips_gid ON trips(gid)",
    };

    private static final Pattern LINE_LETTER = Pattern.compile("\\b([A-Z])\\s+Line\\b");

    private final SQLiteDatabase db;
    private final Progress progress;
    private String timezone;
    /** Last service date of the feed that runs out first (LA Metro bus and rail expire separately). */
    private int validUntil = Integer.MAX_VALUE;
    private int feedLastDate;

    private final HashMap<String, Integer> routeIds = new HashMap<>();
    private final ArrayList<String> routeShort = new ArrayList<>(); // index = id - 1
    private final HashMap<String, Integer> serviceIds = new HashMap<>();
    private final HashMap<String, Integer> stopIds = new HashMap<>();
    private final HashSet<Long> stopRoutes = new HashSet<>();

    // Trips are held in memory until stop_times have been read, so headsigns can be filled in.
    private final HashMap<String, Integer> tripIds = new HashMap<>();
    private final IntList tRoute = new IntList(), tService = new IntList(), tDir = new IntList();
    private final IntList tLastSeq = new IntList(), tCount = new IntList(), tFirstSeq = new IntList();
    /** Hash of each trip's stop sequence, to find a route's most common stopping pattern. */
    private final IntList tPattern = new IntList();
    private final ArrayList<String> tHeadsign = new ArrayList<>(), tStopHeadsign = new ArrayList<>(), tGid = new ArrayList<>();
    /** trip_short_name: Amtrak's train number, used to match live trains to the timetable. */
    private final ArrayList<String> tShort = new ArrayList<>();
    private final Agency.RouteFilter routeFilter;
    /** Catalog mode: routes, stops and trips only (no stop times), for live-only use. */
    private final boolean catalog;

    private Importer(SQLiteDatabase db, Progress progress, boolean catalog, Agency.RouteFilter routeFilter) {
        this.db = db;
        this.progress = progress;
        this.catalog = catalog;
        this.routeFilter = routeFilter;
    }

    /** Downloads, imports and atomically installs the database for {@code agency}. */
    static void run(Context ctx, Agency agency, Progress progress) throws IOException {
        File cacheDir = new File(ctx.getCacheDir(), "gtfs");
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();
        int feeds = agency.feedUrls.length;
        File[] zips = new File[feeds];
        try {
            for (int i = 0; i < feeds; i++) {
                zips[i] = new File(cacheDir, agency.id + "-" + i + ".zip");
                String label = "Downloading" + (feeds > 1 ? " feed " + (i + 1) + "/" + feeds : "");
                download(agency.feedUrls[i], zips[i], label, progress);
            }
            importZips(ctx, agency, zips, progress);
        } finally {
            for (File z : zips) {
                //noinspection ResultOfMethodCallIgnored
                if (z != null) z.delete();
            }
        }
    }

    /** Imports already-downloaded GTFS zips (one per entry in {@code agency.feedUrls}) and installs the result. */
    static void importZips(Context ctx, Agency agency, File[] zips, Progress progress) throws IOException {
        ZipFile[] open = new ZipFile[zips.length];
        try {
            FeedSource[] sources = new FeedSource[zips.length];
            for (int i = 0; i < zips.length; i++) sources[i] = new ZipFileSource(open[i] = new ZipFile(zips[i]));
            File db = build(ctx, agency.id + ".import.db", sources, progress, false, agency.routes);
            Db.install(ctx, agency, db);
        } finally {
            for (ZipFile z : open) if (z != null) z.close();
        }
    }

    /**
     * Builds a catalog database (routes, stops, trips; no stop times) from the given sources and
     * returns the file. Used for live mode, where only stop names and locations are needed.
     */
    static File buildCatalog(Context ctx, Agency agency, FeedSource[] sources, Progress progress) throws IOException {
        return build(ctx, agency.id + ".catalog.import.db", sources, progress, true, agency.routes);
    }

    /** Full timetable from any sources (e.g. remote zips read by range), installed as the agency's schedule. */
    static void buildSchedule(Context ctx, Agency agency, FeedSource[] sources, Progress progress) throws IOException {
        Db.install(ctx, agency, build(ctx, agency.id + ".import.db", sources, progress, false, agency.routes));
    }

    private static File build(Context ctx, String name, FeedSource[] sources, Progress progress, boolean catalog,
        Agency.RouteFilter routeFilter) throws IOException {
        int feeds = sources.length;
        File tmp = ctx.getDatabasePath(name);
        //noinspection ResultOfMethodCallIgnored
        tmp.getParentFile().mkdirs();
        SQLiteDatabase.deleteDatabase(tmp);
        SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(tmp, null);
        boolean ok = false;
        try {
            pragma(db, "PRAGMA journal_mode=OFF");
            pragma(db, "PRAGMA synchronous=OFF");
            pragma(db, "PRAGMA cache_size=-16000");
            for (String s : SCHEMA) db.execSQL(s);
            Importer im = new Importer(db, progress, catalog, routeFilter);
            for (int i = 0; i < feeds; i++) im.importFeed(sources[i], i, feeds);
            im.finish();
            ok = true;
        } finally {
            db.close();
            if (!ok) SQLiteDatabase.deleteDatabase(tmp);
        }
        return tmp;
    }

    /** Creates an empty database with the app's schema (for catalogs built from non-GTFS APIs). */
    static SQLiteDatabase createEmpty(File file) {
        SQLiteDatabase.deleteDatabase(file);
        //noinspection ResultOfMethodCallIgnored
        file.getParentFile().mkdirs();
        SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null);
        for (String s : SCHEMA) db.execSQL(s);
        for (String s : INDEXES) db.execSQL(s);
        return db;
    }

    private static void pragma(SQLiteDatabase db, String sql) {
        try (Cursor c = db.rawQuery(sql, null)) {
            c.moveToFirst();
        }
    }

    private static void download(String url, File dest, String label, Progress progress) throws IOException {
        progress.update(label + "…", -1);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(20_000);
        conn.setReadTimeout(60_000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "SideTransit/1.0 (Android GTFS reader)");
        try {
            int code = conn.getResponseCode();
            if (code / 100 != 2) throw new IOException("Server returned HTTP " + code + " for " + url);
            long total = conn.getContentLengthLong();
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int lastPct = -2, n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    int pct = total > 0 ? (int) (done * 100 / total) : -1;
                    if (pct != lastPct) {
                        lastPct = pct;
                        progress.update(label + "… " + (done >> 20) + " MB", pct);
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    // ---------------------------------------------------------------- per-feed import

    private void importFeed(FeedSource zip, int feed, int feeds) throws IOException {
        String px = feed + ":";
        String suffix = feeds > 1 ? " (" + (feed + 1) + "/" + feeds + ")" : "";
        progress.update("Reading routes & stops" + suffix, -1);
        db.beginTransaction();
        try {
            readAgency(zip);
            readRoutes(zip, px);
            feedLastDate = 0;
            readCalendar(zip, px);
            if (feedLastDate > 0) validUntil = Math.min(validUntil, feedLastDate);
            readStops(zip, px);
            readTrips(zip, px);
            if (!catalog) readStopTimes(zip, px, "Importing schedules" + suffix);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static Csv open(FeedSource src, String name) throws IOException {
        InputStream in = src.open(name);
        return in == null ? null : new Csv(in);
    }

    private static ZipEntry entry(ZipFile zip, String name) {
        ZipEntry e = zip.getEntry(name);
        if (e != null) return e;
        // Some publishers nest the files inside a folder.
        for (Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
            ZipEntry x = en.nextElement();
            if (x.getName().endsWith("/" + name)) return x;
        }
        return null;
    }

    private void readAgency(FeedSource zip) throws IOException {
        try (Csv c = open(zip, "agency.txt")) {
            if (c != null && c.next() && timezone == null) {
                String tz = c.get(c.col("agency_timezone"));
                if (!tz.isEmpty()) timezone = tz;
            }
        }
    }

    private void readRoutes(FeedSource zip, String px) throws IOException {
        try (Csv c = open(zip, "routes.txt")) {
            if (c == null) throw new IOException("Feed has no routes.txt");
            int cId = c.col("route_id"), cShort = c.col("route_short_name"), cLong = c.col("route_long_name");
            int cDesc = c.col("route_desc"), cType = c.col("route_type"), cColor = c.col("route_color");
            int cSort = c.col("route_sort_order");
            SQLiteStatement ins = db.compileStatement("INSERT OR IGNORE INTO routes VALUES(?,?,?,?,?,?,?,?)");
            while (c.next()) {
                String gid = px + c.get(cId);
                if (routeIds.containsKey(gid)) continue;
                String shortName = c.get(cShort), longName = c.get(cLong), desc = c.get(cDesc);
                if (routeFilter != null && !routeFilter.keep(c.get(cId), shortName, longName, c.getInt(cType, 3))) continue;
                if (shortName.isEmpty()) {
                    // e.g. LA Metro rail: "Metro A Line" -> "A"; Omnitrans "sbX Green Line" -> "sbX"
                    shortName = badgeFor(longName);
                }
                int id = routeIds.size() + 1;
                routeIds.put(gid, id);
                routeShort.add(shortName);
                int sort = c.getInt(cSort, -1);
                if (sort < 0) sort = leadingNumber(shortName);
                ins.bindLong(1, id);
                ins.bindString(2, gid);
                ins.bindString(3, shortName);
                ins.bindString(4, longName);
                ins.bindString(5, desc.equals(longName) ? "" : desc);
                ins.bindLong(6, c.getInt(cType, 3));
                ins.bindLong(7, parseColor(c.get(cColor)));
                ins.bindLong(8, sort);
                ins.executeInsert();
            }
            ins.close();
        }
    }

    /**
     * A short badge for routes without route_short_name: "Metro A Line" → "A", "sbX Green Line" →
     * "sbX", "COASTER" → "Coaster", "Pacific Surfliner" → "PS".
     */
    static String badgeFor(String longName) {
        Matcher m = LINE_LETTER.matcher(longName);
        if (m.find()) return m.group(1);
        String[] words = longName.trim().split("\\s+");
        if (words.length == 0 || words[0].isEmpty()) return "";
        if (words[0].length() <= 4) return words[0];
        if (words.length == 1) {
            String w = words[0];
            return w.length() <= 8 ? w.charAt(0) + w.substring(1).toLowerCase(java.util.Locale.US) : w.substring(0, 1);
        }
        StringBuilder sb = new StringBuilder();
        for (String w : words) if (!w.isEmpty() && sb.length() < 3) sb.append(Character.toUpperCase(w.charAt(0)));
        return sb.toString();
    }

    private static int leadingNumber(String s) {
        int v = 0, i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i)) && i < 6) v = v * 10 + (s.charAt(i++) - '0');
        return i == 0 ? 1_000_000 : v;
    }

    private static int parseColor(String hex) {
        if (hex.length() != 6) return 0;
        try {
            return 0xFF000000 | Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private int service(String gid) {
        Integer id = serviceIds.get(gid);
        if (id == null) {
            id = serviceIds.size() + 1;
            serviceIds.put(gid, id);
        }
        return id;
    }

    private void readCalendar(FeedSource zip, String px) throws IOException {
        String[] days = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};
        try (Csv c = open(zip, "calendar.txt")) {
            if (c != null) {
                int cId = c.col("service_id"), cStart = c.col("start_date"), cEnd = c.col("end_date");
                int[] cDays = new int[7];
                for (int i = 0; i < 7; i++) cDays[i] = c.col(days[i]);
                SQLiteStatement ins = db.compileStatement("INSERT INTO calendar VALUES(?,?,?,?)");
                while (c.next()) {
                    int mask = 0;
                    for (int i = 0; i < 7; i++) if (c.getInt(cDays[i], 0) == 1) mask |= 1 << i;
                    ins.bindLong(1, service(px + c.get(cId)));
                    ins.bindLong(2, mask);
                    ins.bindLong(3, c.getInt(cStart, 0));
                    ins.bindLong(4, c.getInt(cEnd, 0));
                    if (mask != 0) feedLastDate = Math.max(feedLastDate, c.getInt(cEnd, 0));
                    ins.executeInsert();
                }
                ins.close();
            }
        }
        try (Csv c = open(zip, "calendar_dates.txt")) {
            if (c != null) {
                int cId = c.col("service_id"), cDate = c.col("date"), cType = c.col("exception_type");
                SQLiteStatement ins = db.compileStatement("INSERT INTO cal_dates VALUES(?,?,?)");
                while (c.next()) {
                    ins.bindLong(1, service(px + c.get(cId)));
                    ins.bindLong(2, c.getInt(cDate, 0));
                    ins.bindLong(3, c.getInt(cType, 0));
                    ins.executeInsert();
                    if (c.getInt(cType, 0) == 1) feedLastDate = Math.max(feedLastDate, c.getInt(cDate, 0));
                }
                ins.close();
            }
        }
    }

    private void readStops(FeedSource zip, String px) throws IOException {
        try (Csv c = open(zip, "stops.txt")) {
            if (c == null) throw new IOException("Feed has no stops.txt");
            int cId = c.col("stop_id"), cCode = c.col("stop_code"), cName = c.col("stop_name");
            int cLat = c.col("stop_lat"), cLon = c.col("stop_lon"), cType = c.col("location_type");
            SQLiteStatement ins = db.compileStatement("INSERT OR IGNORE INTO stops VALUES(?,?,?,?,?,?)");
            while (c.next()) {
                // Only boardable stops/platforms; skip stations, entrances, nodes, boarding areas.
                if (c.getInt(cType, 0) != 0) continue;
                String gid = px + c.get(cId);
                if (stopIds.containsKey(gid)) continue;
                int id = stopIds.size() + 1;
                stopIds.put(gid, id);
                ins.bindLong(1, id);
                ins.bindString(2, gid);
                ins.bindString(3, c.get(cCode));
                ins.bindString(4, c.get(cName));
                ins.bindDouble(5, c.getDouble(cLat, 0));
                ins.bindDouble(6, c.getDouble(cLon, 0));
                ins.executeInsert();
            }
            ins.close();
        }
    }

    private void readTrips(FeedSource zip, String px) throws IOException {
        try (Csv c = open(zip, "trips.txt")) {
            if (c == null) throw new IOException("Feed has no trips.txt");
            int cId = c.col("trip_id"), cRoute = c.col("route_id"), cSvc = c.col("service_id");
            int cHs = c.col("trip_headsign"), cDir = c.col("direction_id"), cShortName = c.col("trip_short_name");
            while (c.next()) {
                Integer route = routeIds.get(px + c.get(cRoute));
                String gid = px + c.get(cId);
                if (route == null || tripIds.containsKey(gid)) continue;
                tripIds.put(gid, tRoute.size());
                tRoute.add(route);
                tService.add(service(px + c.get(cSvc)));
                tDir.add(c.getInt(cDir, 0) == 1 ? 1 : 0);
                tHeadsign.add(c.get(cHs));
                tGid.add(gid);
                tShort.add(c.get(cShortName));
                tStopHeadsign.add(null);
                tLastSeq.add(Integer.MIN_VALUE);
                tFirstSeq.add(Integer.MAX_VALUE);
                tCount.add(0);
                tPattern.add(0);
            }
        }
    }

    private void readStopTimes(FeedSource zip, String px, String label) throws IOException {
        InputStream in = zip.open("stop_times.txt");
        if (in == null) throw new IOException("Feed has no stop_times.txt");
        long total = Math.max(1, zip.size("stop_times.txt"));
        CountingStream counter = new CountingStream(in);
        SQLiteStatement ins = db.compileStatement("INSERT OR REPLACE INTO stop_times VALUES(?,?,?,?,?)");
        try (Csv c = new Csv(counter)) {
            int cTrip = c.col("trip_id"), cArr = c.col("arrival_time"), cDep = c.col("departure_time");
            int cStop = c.col("stop_id"), cSeq = c.col("stop_sequence"), cHs = c.col("stop_headsign");
            TripBuffer buf = new TripBuffer();
            String lastTrip = null;
            int rows = 0;
            while (c.next()) {
                String tripGid = c.get(cTrip);
                if (!tripGid.equals(lastTrip)) {
                    flush(buf, ins);
                    lastTrip = tripGid;
                    Integer t = tripIds.get(px + tripGid);
                    buf.trip = t == null ? -1 : t;
                }
                if (buf.trip < 0) continue;
                Integer stop = stopIds.get(px + c.get(cStop));
                if (stop == null) continue;
                int seq = c.getInt(cSeq, buf.n);
                buf.add(seq, stop, c.getTime(cArr), c.getTime(cDep));
                if (seq < tFirstSeq.get(buf.trip) && cHs >= 0) {
                    tFirstSeq.set(buf.trip, seq);
                    tStopHeadsign.set(buf.trip, c.get(cHs));
                }
                if (++rows % 20000 == 0) {
                    progress.update(label + "… " + rows / 1000 + "k stop times",
                        (int) Math.min(99, counter.count * 100 / total));
                }
            }
            flush(buf, ins);
        } finally {
            ins.close();
        }
    }

    private void flush(TripBuffer b, SQLiteStatement ins) {
        if (b.trip < 0 || b.n == 0) {
            b.n = 0;
            return;
        }
        b.fillMissingTimes();
        int trip = b.trip, route = tRoute.get(trip);
        int last = tLastSeq.get(trip);
        for (int i = 0; i < b.n; i++) {
            ins.bindLong(1, trip + 1);
            ins.bindLong(2, b.seq[i]);
            ins.bindLong(3, b.stop[i]);
            ins.bindLong(4, b.arr[i]);
            ins.bindLong(5, b.dep[i]);
            ins.executeInsert();
            if (b.seq[i] > last) last = b.seq[i];
            stopRoutes.add(((long) b.stop[i] << 32) | route);
        }
        tLastSeq.set(trip, last);
        tCount.set(trip, tCount.get(trip) + b.n);
        int h = tPattern.get(trip);
        for (int i = 0; i < b.n; i++) h = 31 * h + b.stop[i];
        tPattern.set(trip, h);
        b.n = 0;
    }

    // ---------------------------------------------------------------- post-processing

    private void finish() {
        progress.update("Building indexes…", -1);
        db.beginTransaction();
        try {
            SQLiteStatement ins = db.compileStatement("INSERT INTO trips VALUES(?,?,?,?,?,?,?,?)");
            for (int t = 0; t < tRoute.size(); t++) {
                if (tCount.get(t) == 0 && !catalog) continue; // trip without any stop times
                ins.bindLong(1, t + 1);
                ins.bindLong(2, tRoute.get(t));
                ins.bindLong(3, tService.get(t));
                ins.bindLong(4, tDir.get(t));
                ins.bindString(5, headsign(t));
                ins.bindLong(6, tLastSeq.get(t));
                ins.bindString(7, tGid.get(t));
                ins.bindString(8, tShort.get(t));
                ins.executeInsert();
            }
            ins.close();

            ins = db.compileStatement("INSERT INTO stop_routes VALUES(?,?)");
            for (long pair : stopRoutes) {
                ins.bindLong(1, pair >>> 32);
                ins.bindLong(2, pair & 0xFFFFFFFFL);
                ins.executeInsert();
            }
            ins.close();

            for (String s : INDEXES) db.execSQL(s);

            // Trips without any headsign: use the name of the last stop.
            if (!catalog) {
                db.execSQL("UPDATE trips SET headsign = (SELECT s.name FROM stop_times st JOIN stops s ON s.id = st.stop"
                    + " WHERE st.trip = trips.id AND st.seq = trips.last_seq) WHERE headsign = ''");
            }

            buildRoutePatterns();
            improveRouteNames();

            if (!catalog) db.execSQL("DELETE FROM stops WHERE id NOT IN (SELECT stop FROM stop_routes)");
            db.execSQL("DELETE FROM routes WHERE id NOT IN (SELECT route FROM route_dirs)");

            putMeta("timezone", timezone == null ? "America/Los_Angeles" : timezone);
            putMeta("schema", String.valueOf(SCHEMA_VERSION));
            putMeta("kind", catalog ? "catalog" : "full");
            putMeta("imported", String.valueOf(System.currentTimeMillis()));
            putMeta("valid_until", String.valueOf(validUntil == Integer.MAX_VALUE ? 0 : validUntil));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        progress.update("Optimizing…", -1);
        db.execSQL("ANALYZE");
    }

    private String headsign(int t) {
        String hs = tHeadsign.get(t);
        if (hs.isEmpty() && tStopHeadsign.get(t) != null) hs = tStopHeadsign.get(t);
        // LA Metro bus writes "206 - Vermont / Athens Station"; drop the redundant route prefix.
        String prefix = routeShort.get(tRoute.get(t) - 1) + " - ";
        if (prefix.length() > 3 && hs.startsWith(prefix)) hs = hs.substring(prefix.length());
        return hs;
    }

    /**
     * For each route + direction: the most common headsign, and the stop list of its most common
     * stopping pattern (ties go to the longer one). The longest trip alone can be a rare variant,
     * e.g. RTA Route 1's three weekend trips that start three stops earlier.
     */
    private void buildRoutePatterns() {
        HashMap<Long, Integer> repTrip = new HashMap<>();
        HashMap<Long, HashMap<String, Integer>> headsigns = new HashMap<>();
        HashMap<Long, HashMap<Integer, Integer>> patterns = new HashMap<>();
        HashMap<Long, Integer> bestCount = new HashMap<>();
        try (Cursor c = db.rawQuery("SELECT id, route, dir, headsign FROM trips", null)) {
            while (c.moveToNext()) {
                int trip = c.getInt(0);
                long key = ((long) c.getInt(1) << 1) | c.getInt(2);
                HashMap<Integer, Integer> pc = patterns.get(key);
                if (pc == null) patterns.put(key, pc = new HashMap<>());
                int n = pc.merge(tPattern.get(trip - 1), 1, Integer::sum);
                Integer best = repTrip.get(key);
                int bc = bestCount.getOrDefault(key, 0);
                if (best == null || n > bc || (n == bc && tCount.get(trip - 1) > tCount.get(best - 1))) {
                    repTrip.put(key, trip);
                    bestCount.put(key, n);
                }
                HashMap<String, Integer> counts = headsigns.get(key);
                if (counts == null) headsigns.put(key, counts = new HashMap<>());
                counts.merge(c.getString(3), 1, Integer::sum);
            }
        }
        SQLiteStatement dirs = db.compileStatement("INSERT INTO route_dirs VALUES(?,?,?)");
        SQLiteStatement stops = db.compileStatement(
            "INSERT INTO route_stops SELECT ?, ?, seq, stop FROM stop_times WHERE trip = ?");
        for (Map.Entry<Long, Integer> e : repTrip.entrySet()) {
            long key = e.getKey();
            String hs = "";
            int max = 0;
            for (Map.Entry<String, Integer> h : headsigns.get(key).entrySet()) {
                if (h.getValue() > max) {
                    max = h.getValue();
                    hs = h.getKey();
                }
            }
            dirs.bindLong(1, key >> 1);
            dirs.bindLong(2, key & 1);
            dirs.bindString(3, hs);
            dirs.executeInsert();
            stops.bindLong(1, key >> 1);
            stops.bindLong(2, key & 1);
            stops.bindLong(3, e.getValue());
            stops.executeInsert();
        }
        dirs.close();
        stops.close();
    }

    /**
     * LA Metro names 97 bus routes "Metro Local Line" and puts the useful text in route_desc,
     * in capitals. When a long name is shared by 3+ routes, show the description instead.
     */
    private void improveRouteNames() {
        HashMap<String, Integer> uses = new HashMap<>();
        ArrayList<Object[]> all = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT id, long, descr FROM routes", null)) {
            while (c.moveToNext()) {
                all.add(new Object[] {c.getInt(0), c.getString(1), c.getString(2)});
                uses.merge(c.getString(1), 1, Integer::sum);
            }
        }
        SQLiteStatement upd = db.compileStatement("UPDATE routes SET long = ?, descr = ? WHERE id = ?");
        for (Object[] r : all) {
            String longName = (String) r[1], desc = (String) r[2];
            String newLong = longName, newDesc = desc;
            if (!desc.isEmpty() && uses.get(longName) >= 3) {
                newLong = desc;
                newDesc = longName;
            }
            newLong = prettyCaps(newLong);
            if (newLong.equals(longName) && newDesc.equals(desc)) continue;
            upd.bindString(1, newLong);
            upd.bindString(2, newDesc);
            upd.bindLong(3, (Integer) r[0]);
            upd.executeUpdateDelete();
        }
        upd.close();
    }

    private static final java.util.Set<String> KEEP_CAPS = new HashSet<>(java.util.Arrays.asList(
        "LA", "DTLA", "DTWN", "UCLA", "USC", "LAX", "CSUN", "VA", "UC", "UCR", "CSULA", "LAC", "SR", "I", "II",
        "N", "S", "E", "W", "NE", "NW", "SE", "SW"));

    /** "DOWNTOWN LA - SANTA MONICA VIA WILSHIRE BL" -> "Downtown LA - Santa Monica via Wilshire Bl". */
    static String prettyCaps(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLowerCase(s.charAt(i))) return s;
        StringBuilder out = new StringBuilder(s.length());
        Matcher m = Pattern.compile("[A-Z']+|[^A-Z']+").matcher(s);
        while (m.find()) {
            String w = m.group();
            if (!Character.isLetter(w.charAt(0)) || KEEP_CAPS.contains(w)) out.append(w);
            else if (w.equals("VIA")) out.append("via");
            else out.append(w.charAt(0)).append(w.substring(1).toLowerCase(java.util.Locale.US));
        }
        return out.toString();
    }

    private void putMeta(String k, String v) {
        db.execSQL("INSERT OR REPLACE INTO meta VALUES(?, ?)", new Object[] {k, v});
    }

    // ---------------------------------------------------------------- helpers

    /** Rows of one trip, collected so blank (non-timepoint) times can be interpolated. */
    private static final class TripBuffer {
        int trip = -1, n;
        int[] seq = new int[128], stop = new int[128], arr = new int[128], dep = new int[128];

        void add(int sq, int st, int a, int d) {
            if (n == seq.length) {
                seq = java.util.Arrays.copyOf(seq, n * 2);
                stop = java.util.Arrays.copyOf(stop, n * 2);
                arr = java.util.Arrays.copyOf(arr, n * 2);
                dep = java.util.Arrays.copyOf(dep, n * 2);
            }
            seq[n] = sq;
            stop[n] = st;
            arr[n] = a;
            dep[n] = d;
            n++;
        }

        void fillMissingTimes() {
            // Feeds are almost always sorted by stop_sequence; insertion-sort just in case.
            for (int i = 1; i < n; i++) {
                for (int j = i; j > 0 && seq[j - 1] > seq[j]; j--) {
                    swap(seq, j); swap(stop, j); swap(arr, j); swap(dep, j);
                }
            }
            for (int i = 0; i < n; i++) {
                if (arr[i] < 0) arr[i] = dep[i];
                if (dep[i] < 0) dep[i] = arr[i];
            }
            // Linear interpolation between known times for stops with neither.
            int prev = -1;
            for (int i = 0; i < n; i++) {
                if (dep[i] < 0) continue;
                if (prev >= 0 && i - prev > 1) {
                    for (int k = prev + 1; k < i; k++) {
                        int t = dep[prev];
                        int v = t + (arr[i] - t) * (k - prev) / (i - prev);
                        arr[k] = dep[k] = v;
                    }
                }
                prev = i;
            }
            // Leading/trailing gaps: copy nearest known time.
            for (int i = 0; i < n; i++) {
                if (dep[i] >= 0) continue;
                int near = i > 0 ? dep[i - 1] : -1;
                for (int k = i + 1; near < 0 && k < n; k++) if (dep[k] >= 0) near = arr[k];
                arr[i] = dep[i] = Math.max(near, 0);
            }
        }

        private static void swap(int[] a, int j) {
            int t = a[j];
            a[j] = a[j - 1];
            a[j - 1] = t;
        }
    }

    private static final class IntList {
        private int[] a = new int[1024];
        private int n;

        void add(int v) {
            if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }

        int get(int i) { return a[i]; }

        void set(int i, int v) { a[i] = v; }

        int size() { return n; }
    }

    private static final class CountingStream extends FilterInputStream {
        long count;

        CountingStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }
    }
}
