package garbanzo.transit;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Live mode's stop list: each agency's routes and stops (names, numbers, locations) without the
 * timetable, so Nearby, Search and saved stops work without downloading schedules.
 *
 * About 1 MB for all four agencies, refreshed weekly:
 * RTA, LA Metro and Omnitrans read routes.txt / stops.txt / trips.txt straight out of their GTFS
 * zips with HTTP range requests; Foothill's zip server doesn't allow that, so its list comes
 * from the Foothill tracker API.
 */
final class Catalog {
    interface Listener {
        void onCatalogChanged();
    }

    static final long MAX_AGE_MS = 7L * 24 * 3600 * 1000;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LinkedHashSet<String> BUSY = new LinkedHashSet<>();
    private static final HashMap<String, String> ERRORS = new HashMap<>();
    private static final List<Listener> LISTENERS = new ArrayList<>();

    private Catalog() {}

    static void addListener(Listener l) {
        LISTENERS.add(l);
    }

    static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    private static void fire() {
        MAIN.post(() -> {
            for (Listener l : new ArrayList<>(LISTENERS)) l.onCatalogChanged();
        });
    }

    static synchronized boolean isBusy(Agency a) {
        return BUSY.contains(a.id);
    }

    static synchronized boolean anyBusy() {
        return !BUSY.isEmpty();
    }

    static synchronized String error(Agency a) {
        return ERRORS.get(a.id);
    }

    /** Starts background refreshes for enabled agencies whose data is missing or a week old. */
    static void ensureAll(Context ctx) {
        Context app = ctx.getApplicationContext();
        for (Agency a : Agency.ALL) if (a.enabled(app) && needsRefresh(app, a)) refresh(app, a);
    }

    static boolean needsRefresh(Context c, Agency a) {
        Db d = Db.get(c, a);
        if (a.autoSchedule) { // small rail timetables: kept fresh automatically
            return d == null || !d.isFull() || System.currentTimeMillis() - d.metaLong("imported") > MAX_AGE_MS;
        }
        if (d != null && d.isFull()) return false; // a downloaded schedule already has every stop
        if (d == null) return true;
        return System.currentTimeMillis() - d.metaLong("imported") > MAX_AGE_MS;
    }

    static void refresh(Context ctx, Agency a) {
        Context app = ctx.getApplicationContext();
        synchronized (Catalog.class) {
            if (!BUSY.add(a.id)) return;
            ERRORS.remove(a.id);
        }
        fire();
        WORKER.execute(() -> {
            try {
                build(app, a);
            } catch (Throwable t) {
                String msg = t instanceof java.net.UnknownHostException ? "No internet connection"
                    : t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                synchronized (Catalog.class) {
                    ERRORS.put(a.id, msg);
                }
            } finally {
                synchronized (Catalog.class) {
                    BUSY.remove(a.id);
                }
                fire();
            }
        });
    }

    /**
     * Builds and installs one agency's live data (blocking; call off the main thread): the whole
     * timetable for small rail feeds, otherwise the stop list.
     */
    static void build(Context ctx, Agency a) throws Exception {
        if (a.live == Agency.Live.AVAILTEC) {
            Db.installCatalog(ctx, a, buildAvailtec(ctx, a));
            return;
        }
        Importer.FeedSource[] sources = new Importer.FeedSource[a.feedUrls.length];
        for (int i = 0; i < sources.length; i++) sources[i] = new ZipRange(a.feedUrls[i]);
        if (a.autoSchedule) Importer.buildSchedule(ctx, a, sources, (m, p) -> { });
        else Db.installCatalog(ctx, a, Importer.buildCatalog(ctx, a, sources, (m, p) -> { }));
    }

    /**
     * Availtec tracker API (Foothill): visible routes and all stops. Used because Foothill's zip
     * server doesn't allow range reads. StopId is the GTFS stop_code.
     */
    private static File buildAvailtec(Context ctx, Agency a) throws Exception {
        JSONArray routes = new JSONArray(Http.text(a.liveUrl + "/Routes/GetVisibleRoutes"));
        JSONArray stops = new JSONArray(Http.text(a.liveUrl + "/Stops/GetAllStops"));
        File tmp = ctx.getDatabasePath(a.id + ".catalog.import.db");
        SQLiteDatabase db = Importer.createEmpty(tmp);
        boolean ok = false;
        try {
            db.beginTransaction();
            for (int i = 0; i < routes.length(); i++) {
                JSONObject r = routes.getJSONObject(i);
                ContentValues v = new ContentValues();
                v.put("id", i + 1);
                v.put("gid", "0:" + r.optLong("RouteId"));
                v.put("short", r.optString("ShortName", ""));
                String desc = r.optString("GoogleDescription", "");
                v.put("long", desc.isEmpty() || desc.equals("null") ? r.optString("LongName", "") : desc);
                v.put("descr", "");
                v.put("type", 3);
                v.put("color", parseColor(r.optString("Color", "")));
                v.put("sort", r.optInt("SortOrder", i));
                db.insertOrThrow("routes", null, v);
            }
            HashSet<Long> seen = new HashSet<>();
            int id = 0;
            for (int i = 0; i < stops.length(); i++) {
                JSONObject s = stops.getJSONObject(i);
                long stopId = s.optLong("StopId");
                if (!seen.add(stopId)) continue;
                ContentValues v = new ContentValues();
                v.put("id", ++id);
                v.put("gid", "avail:" + stopId);
                v.put("code", String.valueOf(stopId));
                v.put("name", s.optString("Name", ""));
                v.put("lat", s.optDouble("Latitude"));
                v.put("lon", s.optDouble("Longitude"));
                db.insertOrThrow("stops", null, v);
            }
            putMeta(db, "timezone", "America/Los_Angeles");
            putMeta(db, "schema", String.valueOf(Importer.SCHEMA_VERSION));
            putMeta(db, "kind", "catalog");
            putMeta(db, "imported", String.valueOf(System.currentTimeMillis()));
            putMeta(db, "valid_until", "0");
            db.setTransactionSuccessful();
            ok = true;
        } finally {
            if (db.inTransaction()) db.endTransaction();
            db.close();
            if (!ok) SQLiteDatabase.deleteDatabase(tmp);
        }
        return tmp;
    }

    private static void putMeta(SQLiteDatabase db, String k, String v) {
        db.execSQL("INSERT OR REPLACE INTO meta VALUES(?, ?)", new Object[] {k, v});
    }

    private static int parseColor(String hex) {
        if (hex.length() != 6) return 0;
        try {
            return 0xFF000000 | Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
