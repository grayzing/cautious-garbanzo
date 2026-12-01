package garbanzo.transit;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Read-only access to one agency's imported schedule database. */
final class Db {
    static final class Route {
        int id, order;
        String gid, shortName, longName, desc;
        int color;

        String badge() {
            return shortName.isEmpty() ? "•" : shortName;
        }

        String title() {
            if (!longName.isEmpty() && !longName.equals(shortName)) return longName;
            return desc.isEmpty() ? "Route " + shortName : desc;
        }

        /** Secondary line for route lists, e.g. "Metro Rapid Line". */
        String subtitle() {
            return desc.isEmpty() || desc.equals(title()) ? null : desc;
        }
    }

    static final class Stop {
        int id;
        String gid, code, name;
        double lat, lon;
        double distanceM; // filled by nearby()
    }

    static final class Departure {
        int trip, seq, serviceDate;
        String tripShort = "";
        Route route;
        String headsign;
        long time; // epoch seconds
    }

    static final class TripStop {
        int seq;
        Stop stop;
        long arr, dep; // epoch seconds
    }

    static final class Direction {
        int dir;
        String headsign;
    }

    final Agency agency;
    final ZoneId zone;
    private final boolean full;
    private final SQLiteDatabase sql;
    private final HashMap<Integer, Set<Integer>> serviceCache = new HashMap<>();
    private HashMap<Integer, Route> routes;

    private static final HashMap<String, Db> OPEN = new HashMap<>();

    private Db(Agency agency, SQLiteDatabase sql) {
        this.agency = agency;
        this.sql = sql;
        ZoneId z;
        try {
            z = ZoneId.of(meta("timezone"));
        } catch (Exception e) {
            z = ZoneId.of("America/Los_Angeles");
        }
        this.zone = z;
        this.full = "full".equals(meta("kind"));
    }

    // ---------------------------------------------------------------- lifecycle

    /** The full offline schedule (optional download). */
    static File file(Context c, Agency a) {
        return c.getDatabasePath(a.id + ".db");
    }

    /** The small live-mode catalog: routes, stops and trips without stop times. */
    static File catalogFile(Context c, Agency a) {
        return c.getDatabasePath(a.id + ".catalog.db");
    }

    /**
     * The agency's database: the full schedule when downloaded, otherwise the live catalog, or null
     * if neither is available yet.
     */
    static synchronized Db get(Context c, Agency a) {
        Db d = OPEN.get(a.id);
        if (d != null) return d;
        for (File f : new File[] {file(c, a), catalogFile(c, a)}) {
            d = open(a, f);
            if (d != null) {
                OPEN.put(a.id, d);
                return d;
            }
        }
        return null;
    }

    private static Db open(Agency a, File f) {
        if (!f.exists()) return null;
        try {
            SQLiteDatabase s = SQLiteDatabase.openDatabase(f.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            Db d = new Db(a, s);
            if (!String.valueOf(Importer.SCHEMA_VERSION).equals(d.meta("schema"))) {
                s.close();
                return null;
            }
            return d;
        } catch (SQLiteException e) {
            return null;
        }
    }

    /** True when the full offline schedule is installed (not just the live catalog). */
    final boolean isFull() {
        return full;
    }

    /** Whether a usable full schedule exists on disk (current schema). */
    static boolean hasSchedule(Context c, Agency a) {
        Db d = get(c, a);
        return d != null && d.isFull();
    }

    /** Databases of the agencies the user has turned on. */
    static List<Db> installed(Context c) {
        ArrayList<Db> out = new ArrayList<>();
        for (Agency a : Agency.ALL) {
            if (!a.enabled(c)) continue;
            Db d = get(c, a);
            if (d != null) out.add(d);
        }
        return out;
    }

    /** Replaces the agency's database with a freshly imported file. */
    static synchronized void install(Context c, Agency a, File imported) throws java.io.IOException {
        closeLocked(a);
        File f = file(c, a);
        SQLiteDatabase.deleteDatabase(f);
        if (!imported.renameTo(f)) throw new java.io.IOException("Could not save database");
    }

    /** Replaces the agency's live catalog. */
    static synchronized void installCatalog(Context c, Agency a, File built) throws java.io.IOException {
        Db d = OPEN.get(a.id);
        if (d != null && !d.isFull()) closeLocked(a);
        File f = catalogFile(c, a);
        SQLiteDatabase.deleteDatabase(f);
        if (!built.renameTo(f)) throw new java.io.IOException("Could not save stop list");
    }

    /** Deletes the offline schedule; the app falls back to the live catalog. */
    static synchronized void delete(Context c, Agency a) {
        closeLocked(a);
        SQLiteDatabase.deleteDatabase(file(c, a));
    }

    private static void closeLocked(Agency a) {
        Db d = OPEN.remove(a.id);
        if (d != null) d.sql.close();
    }

    String meta(String key) {
        try (Cursor c = sql.rawQuery("SELECT v FROM meta WHERE k = ?", new String[] {key})) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    long metaLong(String key) {
        try {
            return Long.parseLong(meta(key));
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- service calendar

    static int ymd(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    static LocalDate fromYmd(int v) {
        return LocalDate.of(v / 10000, v / 100 % 100, v % 100);
    }

    /** GTFS times count from "noon minus 12 h" of the service day (correct across DST changes). */
    long dayStart(LocalDate d) {
        return ZonedDateTime.of(d, LocalTime.NOON, zone).minusHours(12).toEpochSecond();
    }

    LocalDate today(long nowEpoch) {
        return Instant.ofEpochSecond(nowEpoch).atZone(zone).toLocalDate();
    }

    /** Service ids running on the given date (calendar.txt + calendar_dates.txt exceptions). */
    synchronized Set<Integer> services(LocalDate d) {
        int key = ymd(d);
        Set<Integer> s = serviceCache.get(key);
        if (s != null) return s;
        s = new HashSet<>();
        int bit = 1 << (d.getDayOfWeek().getValue() - 1);
        try (Cursor c = sql.rawQuery("SELECT service FROM calendar WHERE start_date <= " + key
            + " AND end_date >= " + key + " AND (days & " + bit + ") != 0", null)) {
            while (c.moveToNext()) s.add(c.getInt(0));
        }
        try (Cursor c = sql.rawQuery("SELECT service, type FROM cal_dates WHERE date = " + key, null)) {
            while (c.moveToNext()) {
                if (c.getInt(1) == 1) s.add(c.getInt(0)); else s.remove(c.getInt(0));
            }
        }
        serviceCache.put(key, s);
        return s;
    }

    // ---------------------------------------------------------------- routes & stops

    synchronized HashMap<Integer, Route> routeMap() {
        if (routes == null) {
            HashMap<Integer, Route> m = new HashMap<>();
            for (Route r : routes()) m.put(r.id, r);
            routes = m;
        }
        return routes;
    }

    Route route(int id) {
        return routeMap().get(id);
    }

    List<Route> routes() {
        ArrayList<Route> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT id, gid, short, long, descr, color FROM routes"
            + " ORDER BY sort, length(short), short, long", null)) {
            while (c.moveToNext()) {
                Route r = new Route();
                r.id = c.getInt(0);
                r.gid = c.getString(1);
                r.shortName = c.getString(2);
                r.longName = c.getString(3);
                r.desc = c.getString(4);
                r.color = c.getInt(5);
                r.order = out.size();
                out.add(r);
            }
        }
        return out;
    }

    /** Route by its long name, e.g. Amtrak's "Pacific Surfliner". */
    Route routeByLongName(String longName) {
        if (longName == null || longName.isEmpty()) return null;
        for (Route r : routeMap().values()) if (r.longName.equalsIgnoreCase(longName)) return r;
        return null;
    }

    Route routeByShort(String shortName) {
        if (shortName == null || shortName.isEmpty()) return null;
        for (Route r : routeMap().values()) if (r.shortName.equalsIgnoreCase(shortName)) return r;
        return null;
    }

    Route routeByGid(String gid) {
        for (Route r : routeMap().values()) if (r.gid.equals(gid)) return r;
        return null;
    }

    List<Route> routesAtStop(int stop) {
        ArrayList<Route> out = new ArrayList<>();
        HashMap<Integer, Route> m = routeMap();
        try (Cursor c = sql.rawQuery("SELECT route FROM stop_routes WHERE stop = " + stop, null)) {
            while (c.moveToNext()) {
                Route r = m.get(c.getInt(0));
                if (r != null) out.add(r);
            }
        }
        out.sort((a, b) -> Integer.compare(a.order, b.order));
        return out;
    }

    List<Direction> directions(int route) {
        ArrayList<Direction> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT dir, headsign FROM route_dirs WHERE route = " + route
            + " ORDER BY dir", null)) {
            while (c.moveToNext()) {
                Direction d = new Direction();
                d.dir = c.getInt(0);
                d.headsign = c.getString(1);
                out.add(d);
            }
        }
        return out;
    }

    private static final String STOP_COLS = "s.id, s.gid, s.code, s.name, s.lat, s.lon";

    private static Stop readStop(Cursor c, int i) {
        Stop s = new Stop();
        s.id = c.getInt(i);
        s.gid = c.getString(i + 1);
        s.code = c.getString(i + 2);
        s.name = c.getString(i + 3);
        s.lat = c.getDouble(i + 4);
        s.lon = c.getDouble(i + 5);
        return s;
    }

    List<Stop> routeStops(int route, int dir) {
        ArrayList<Stop> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM route_stops rs JOIN stops s ON s.id = rs.stop"
            + " WHERE rs.route = " + route + " AND rs.dir = " + dir + " ORDER BY rs.ord", null)) {
            while (c.moveToNext()) out.add(readStop(c, 0));
        }
        return out;
    }

    Stop stop(int id) {
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM stops s WHERE s.id = " + id, null)) {
            return c.moveToFirst() ? readStop(c, 0) : null;
        }
    }

    /** Stop by its public stop number (what live APIs such as Umo IQ and Availtec use). */
    Stop stopByCode(String code) {
        if (code == null || code.isEmpty()) return null;
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM stops s WHERE s.code = ? LIMIT 1", new String[] {code})) {
            return c.moveToFirst() ? readStop(c, 0) : null;
        }
    }

    /** [trip id, headsign] for a GTFS trip id (exact, or as a prefix: Foothill appends "-v4B-a1"). */
    Object[] tripByGid(String gid, boolean prefix) {
        String q = "SELECT id, headsign FROM trips WHERE gid " + (prefix ? ">= ? AND gid < ?" : "= ?") + " LIMIT 1";
        String[] args = prefix ? new String[] {gid + "-", gid + "-\uffff"} : new String[] {gid};
        try (Cursor c = sql.rawQuery(q, args)) {
            return c.moveToFirst() ? new Object[] {c.getInt(0), c.getString(1)} : null;
        }
    }

    /** A trip's trip_short_name (Amtrak's train number), or null. */
    String tripShort(int trip) {
        try (Cursor c = sql.rawQuery("SELECT short FROM trips WHERE id = " + trip, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    /** A trip's GTFS id ("0:1212020"), or null. */
    String tripGid(int trip) {
        try (Cursor c = sql.rawQuery("SELECT gid FROM trips WHERE id = " + trip, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    /** The stop_sequence of a stop within a trip, or -1. */
    int seqAt(int trip, int stop) {
        try (Cursor c = sql.rawQuery("SELECT seq FROM stop_times WHERE trip = " + trip + " AND stop = " + stop
            + " LIMIT 1", null)) {
            return c.moveToFirst() ? c.getInt(0) : -1;
        }
    }

    /** True when the catalog knows which stops a route serves (always with a full schedule). */
    boolean hasRouteStops(int route) {
        try (Cursor c = sql.rawQuery("SELECT 1 FROM route_stops WHERE route = " + route + " LIMIT 1", null)) {
            return c.moveToFirst();
        }
    }

    Stop stopByGid(String gid) {
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM stops s WHERE s.gid = ?", new String[] {gid})) {
            return c.moveToFirst() ? readStop(c, 0) : null;
        }
    }

    /** Stops whose name contains every word of the query, or whose stop code equals it. */
    List<Stop> searchStops(String query, int limit) {
        ArrayList<Stop> out = new ArrayList<>();
        String[] words = query.trim().split("\\s+");
        if (words.length == 0 || words[0].isEmpty()) return out;
        StringBuilder where = new StringBuilder();
        String[] args = new String[words.length + 2];
        for (int i = 0; i < words.length; i++) {
            if (i > 0) where.append(" AND ");
            where.append("s.name LIKE ? ESCAPE '\\'");
            args[i] = "%" + words[i].replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        }
        args[words.length] = query.trim();
        args[words.length + 1] = query.trim();
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM stops s WHERE (" + where + ") OR s.code = ?"
            + " ORDER BY s.code = ? DESC, s.name LIMIT " + limit, args)) {
            while (c.moveToNext()) out.add(readStop(c, 0));
        }
        return out;
    }

    /** Stops within {@code radiusM} metres, nearest first. */
    List<Stop> nearby(double lat, double lon, double radiusM, int limit) {
        double dLat = radiusM / 111_320.0;
        double dLon = radiusM / (111_320.0 * Math.cos(Math.toRadians(lat)));
        ArrayList<Stop> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT " + STOP_COLS + " FROM stops s WHERE s.lat BETWEEN "
            + (lat - dLat) + " AND " + (lat + dLat) + " AND s.lon BETWEEN " + (lon - dLon) + " AND " + (lon + dLon),
            null)) {
            while (c.moveToNext()) {
                Stop s = readStop(c, 0);
                s.distanceM = distance(lat, lon, s.lat, s.lon);
                if (s.distanceM <= radiusM) out.add(s);
            }
        }
        out.sort((a, b) -> Double.compare(a.distanceM, b.distanceM));
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    static double distance(double lat1, double lon1, double lat2, double lon2) {
        double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = Math.toRadians(lat2 - lat1);
        return Math.sqrt(x * x + y * y) * 6_371_000;
    }

    // ---------------------------------------------------------------- schedules

    /**
     * Upcoming departures from a stop within the next 24 hours, soonest first.
     *
     * @param route only this route, or -1 for all
     * @param dir   only this direction, or -1 for both
     */
    List<Departure> departures(int stop, int route, int dir, long now, int max) {
        ArrayList<Departure> out = new ArrayList<>();
        HashMap<Integer, Route> rm = routeMap();
        LocalDate today = today(now);
        // Yesterday's service covers after-midnight trips (times like 25:10:00).
        for (int k = -1; k <= 1; k++) {
            LocalDate day = today.plusDays(k);
            Set<Integer> svc = services(day);
            if (svc.isEmpty()) continue;
            long base = dayStart(day);
            long from = now - base - 30, to = now - base + 24 * 3600;
            if (to < 0) continue;
            String q = "SELECT st.trip, st.seq, st.dep, t.route, t.service, t.headsign, t.last_seq, t.short"
                + " FROM stop_times st JOIN trips t ON t.id = st.trip"
                + " WHERE st.stop = " + stop + " AND st.dep >= " + Math.max(0, from) + " AND st.dep < " + to
                + (route >= 0 ? " AND t.route = " + route : "")
                + (dir >= 0 ? " AND t.dir = " + dir : "")
                + " ORDER BY st.dep LIMIT " + (max * 12 + 50);
            try (Cursor c = sql.rawQuery(q, null)) {
                while (c.moveToNext()) {
                    if (!svc.contains(c.getInt(4))) continue;
                    if (c.getInt(1) == c.getInt(6)) continue; // last stop: trip ends here, can't board
                    Departure d = new Departure();
                    d.trip = c.getInt(0);
                    d.seq = c.getInt(1);
                    d.time = base + c.getInt(2);
                    d.route = rm.get(c.getInt(3));
                    d.headsign = c.getString(5);
                    d.serviceDate = ymd(day);
                    d.tripShort = c.isNull(7) ? "" : c.getString(7);
                    if (d.route != null) out.add(d);
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.time, b.time));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** All stops of a trip with absolute times for the given service date. */
    List<TripStop> tripStops(int trip, int serviceDate) {
        long base = dayStart(fromYmd(serviceDate));
        ArrayList<TripStop> out = new ArrayList<>();
        try (Cursor c = sql.rawQuery("SELECT st.seq, st.arr, st.dep, " + STOP_COLS
            + " FROM stop_times st JOIN stops s ON s.id = st.stop WHERE st.trip = " + trip + " ORDER BY st.seq",
            null)) {
            while (c.moveToNext()) {
                TripStop ts = new TripStop();
                ts.seq = c.getInt(0);
                ts.arr = base + c.getInt(1);
                ts.dep = base + c.getInt(2);
                ts.stop = readStop(c, 3);
                out.add(ts);
            }
        }
        return out;
    }

    /** [route id, headsign] of a trip, or null. */
    Object[] tripInfo(int trip) {
        try (Cursor c = sql.rawQuery("SELECT route, headsign FROM trips WHERE id = " + trip, null)) {
            return c.moveToFirst() ? new Object[] {c.getInt(0), c.getString(1)} : null;
        }
    }
}
