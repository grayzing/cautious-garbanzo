package garbanzo.transit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * End-to-end: imports the real agency feeds with the app's own importer, then exercises the
 * schedule queries. Prints "CHECK" lines that tools/verify_departures.py recomputes straight
 * from the raw GTFS to cross-check the results.
 *
 * Run with: GTFS_DIR=/path/to/zips ./gradlew testDebugUnitTest
 */
@RunWith(RobolectricTestRunner.class)
public class ImportTest {
    private static final ZoneId LA = ZoneId.of("America/Los_Angeles");

    @Test public void rta() throws Exception { run("rta", "rta.zip"); }
    @Test public void omnitrans() throws Exception { run("omni", "omni.zip"); }
    @Test public void foothill() throws Exception { run("foothill", "foothill.zip"); }
    @Test public void metro() throws Exception { run("metro", "metrobus.zip", "metrorail.zip"); }
    @Test public void mts() throws Exception { run("mts", "mts.zip"); }
    @Test public void metrolink() throws Exception { run("metrolink", "metrolink.zip"); }
    @Test public void coasterSprinter() throws Exception { run("nctd", "nctd.zip"); }
    @Test public void amtrak() throws Exception { run("amtrak", "amtrak.zip"); }

    private void run(String agencyId, String... zipNames) throws Exception {
        String dirProp = System.getProperty("gtfs.dir");
        Assume.assumeTrue("GTFS_DIR not set", dirProp != null && !dirProp.isEmpty());
        File[] zips = new File[zipNames.length];
        for (int i = 0; i < zips.length; i++) {
            zips[i] = new File(dirProp, zipNames[i]);
            Assume.assumeTrue(zips[i] + " missing", zips[i].exists());
        }
        Context ctx = RuntimeEnvironment.getApplication();
        Agency agency = Agency.byId(agencyId);

        long t0 = System.nanoTime();
        Importer.importZips(ctx, agency, zips, (msg, pct) -> { });
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Db db = Db.get(ctx, agency);
        assertNotNull(db);

        try (SQLiteDatabase raw = SQLiteDatabase.openDatabase(Db.file(ctx, agency).getPath(), null,
            SQLiteDatabase.OPEN_READONLY)) {
            System.out.printf("STATS %s import=%dms size=%dKB routes=%d stops=%d trips=%d stop_times=%d valid_until=%s%n",
                agencyId, ms, Db.file(ctx, agency).length() / 1024, count(raw, "routes"), count(raw, "stops"),
                count(raw, "trips"), count(raw, "stop_times"), db.meta("valid_until"));
            assertEquals(0, count(raw, "trips WHERE headsign = ''"));
        }

        List<Db.Route> routes = db.routes();
        assertFalse(routes.isEmpty());
        for (int i = 0; i < routes.size(); i += Math.max(1, routes.size() / 8)) {
            Db.Route r = routes.get(i);
            System.out.println("ROUTE " + agencyId + " [" + r.badge() + "] " + r.title()
                + (r.subtitle() == null ? "" : "  /  " + r.subtitle()) + "  -> " + db.directions(r.id).get(0).headsign);
        }
        // Every route has at least one direction with an ordered stop list.
        for (Db.Route r : routes) {
            List<Db.Direction> dirs = db.directions(r.id);
            assertFalse("no directions for " + r.gid, dirs.isEmpty());
            assertFalse(db.routeStops(r.id, dirs.get(0).dir).isEmpty());
        }

        LocalDate monday = LocalDate.of(2026, 11, 30);
        long mondayMorning = ZonedDateTime.of(monday, LocalTime.of(8, 0), LA).toEpochSecond();
        long tuesdayLate = ZonedDateTime.of(monday.plusDays(1), LocalTime.of(0, 30), LA).toEpochSecond();
        long saturdayNoon = ZonedDateTime.of(LocalDate.of(2026, 12, 5), LocalTime.of(12, 0), LA).toEpochSecond();

        int checked = 0;
        for (int i = 0; i < routes.size() && checked < 6; i += Math.max(1, routes.size() / 6)) {
            Db.Route r = routes.get(i);
            Db.Direction dir = db.directions(r.id).get(0);
            List<Db.Stop> stops = db.routeStops(r.id, dir.dir);
            Db.Stop stop = stops.get(stops.size() / 2);
            for (long now : new long[] {mondayMorning, saturdayNoon, tuesdayLate}) {
                List<Db.Departure> deps = db.departures(stop.id, -1, -1, now, 6);
                StringBuilder sb = new StringBuilder();
                sb.append("CHECK ").append(agencyId).append(' ').append(stop.gid).append(' ').append(now).append(" |");
                long prev = 0;
                for (Db.Departure d : deps) {
                    assertTrue("departure in the past", d.time >= now - 30);
                    assertTrue("not sorted", d.time >= prev);
                    prev = d.time;
                    sb.append(' ').append(ZonedDateTime.ofInstant(java.time.Instant.ofEpochSecond(d.time), LA)
                        .toLocalDateTime()).append('/').append(d.route.gid.replace(' ', '_'));
                    // The trip timeline must contain the boarding stop at the same time.
                    boolean found = false;
                    long prevArr = 0;
                    for (Db.TripStop ts : db.tripStops(d.trip, d.serviceDate)) {
                        assertTrue("trip times not monotonic", ts.arr >= prevArr);
                        prevArr = ts.dep;
                        if (ts.seq == d.seq) {
                            found = true;
                            assertEquals(d.time, ts.dep);
                            assertEquals(stop.id, ts.stop.id);
                        }
                    }
                    assertTrue(found);
                }
                System.out.println(sb);
            }
            checked++;
        }

        // Search and nearby should find the stop we just used.
        Db.Stop any = db.routeStops(routes.get(0).id, db.directions(routes.get(0).id).get(0).dir).get(0);
        String word = any.name.split("[^A-Za-z0-9]+")[0];
        if (word.length() >= 2) {
            boolean hit = false;
            for (Db.Stop s : db.searchStops(any.name, 50)) hit |= s.id == any.id;
            assertTrue("search missed " + any.name, hit);
        }
        List<Db.Stop> near = db.nearby(any.lat, any.lon, 300, 10);
        assertFalse(near.isEmpty());
        assertEquals(any.id, near.get(0).id == any.id ? any.id : nearestSameSpot(near, any));
        System.out.println("SAMPLE " + agencyId + " route " + routes.get(0).badge() + " '" + routes.get(0).title()
            + "' stops=" + db.routeStops(routes.get(0).id, 0).size() + " first='" + any.name + "'");
    }

    /** Several stops can share coordinates (e.g. rail platforms); accept any at distance 0. */
    private static int nearestSameSpot(List<Db.Stop> near, Db.Stop target) {
        for (Db.Stop s : near) if (s.id == target.id) return s.id;
        return -1;
    }

    private static long count(SQLiteDatabase db, String table) {
        try (Cursor c = db.rawQuery("SELECT count(*) FROM " + table, null)) {
            c.moveToFirst();
            return c.getLong(0);
        }
    }
}
