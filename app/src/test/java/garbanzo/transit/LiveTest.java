package garbanzo.transit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/**
 * Live-data parsing and merging, checked against recorded real responses (src/test/resources/
 * fixtures). Expected values in fixtures/expected.json were computed independently: the GTFS-Realtime
 * ones with Google's official protobuf bindings, the JSON ones with a separate Python script.
 */
@RunWith(RobolectricTestRunner.class)
public class LiveTest {
    private static final ZoneId LA = ZoneId.of("America/Los_Angeles");

    private static byte[] res(String name) throws IOException {
        try (InputStream in = LiveTest.class.getClassLoader().getResourceAsStream("fixtures/" + name)) {
            assertNotNull("missing fixture " + name, in);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            in.transferTo(out);
            return out.toByteArray();
        }
    }

    private static JSONObject expected() throws Exception {
        return new JSONObject(new String(res("expected.json"), StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- GTFS-Realtime decoder

    @Test
    public void gtfsrtMatchesOfficialDecoder() throws Exception {
        JSONObject exp = expected();
        for (String k : new String[] {"rta", "foothill"}) {
            List<Gtfsrt.TripUpdate> tus = Gtfsrt.parse(res(k + "_tripupdates.pb"));
            JSONObject e = exp.getJSONObject(k);
            assertEquals(k, e.getInt("count"), tus.size());
            int stops = 0;
            for (Gtfsrt.TripUpdate tu : tus) stops += tu.stops.size();
            assertEquals(k, e.getInt("stops"), stops);

            JSONObject first = e.getJSONObject("first");
            Gtfsrt.TripUpdate tu = tus.get(0);
            assertEquals(first.getString("trip"), tu.tripId);
            assertEquals(first.getString("route"), tu.routeId);
            assertEquals(first.getString("vehicle"), tu.vehicle);
            JSONArray stus = first.getJSONArray("stus");
            for (int i = 0; i < stus.length(); i++) {
                JSONArray x = stus.getJSONArray(i);
                Gtfsrt.StopUpdate su = tu.stops.get(i);
                assertEquals(x.getInt(0), su.seq);
                assertEquals(x.getString(1), su.stopId);
                assertEquals(x.getLong(2), su.arrival);
                assertEquals(x.getLong(3), su.departure);
            }
            JSONObject last = e.getJSONObject("last");
            Gtfsrt.TripUpdate lt = tus.get(tus.size() - 1);
            assertEquals(last.getString("trip"), lt.tripId);
            assertEquals(last.getInt("nstops"), lt.stops.size());
            JSONArray ls = last.getJSONArray("lastStu");
            Gtfsrt.StopUpdate lsu = lt.stops.get(lt.stops.size() - 1);
            assertEquals(ls.getString(0), lsu.stopId);
            assertEquals(ls.getLong(1), lsu.arrival);
            assertEquals(ls.getLong(2), lsu.departure);
        }
    }

    // ---------------------------------------------------------------- per-agency parsers

    private static File gtfs(String name) {
        String dir = System.getProperty("gtfs.dir");
        Assume.assumeTrue("GTFS_DIR not set", dir != null && !dir.isEmpty());
        File f = new File(dir, name);
        Assume.assumeTrue(f + " missing", f.exists());
        return f;
    }

    /** Builds a live-mode catalog from local GTFS zips (the app reads the same files by HTTP range). */
    private static Db catalog(String agencyId, String... zips) throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        Agency a = Agency.byId(agencyId);
        Db.delete(ctx, a); // a phone without the offline schedule (also drops any cached handle)
        ZipFile[] open = new ZipFile[zips.length];
        Importer.FeedSource[] src = new Importer.FeedSource[zips.length];
        try {
            for (int i = 0; i < zips.length; i++) src[i] = Importer.zipSource(open[i] = new ZipFile(gtfs(zips[i])));
            Db.installCatalog(ctx, a, Importer.buildCatalog(ctx, a, src, (m, p) -> { }));
        } finally {
            for (ZipFile z : open) if (z != null) z.close();
        }
        Db db = Db.get(ctx, a);
        assertNotNull(db);
        assertFalse("catalog must not claim to be a full schedule", db.isFull());
        return db;
    }

    @Test
    public void foothillDepartures() throws Exception {
        JSONObject e = expected().getJSONObject("foothill_departures");
        Db db = catalog("foothill", "foothill.zip");
        List<Live.Arrival> list = Live.parseFoothill(db, new String(res("foothill_departures.json"), StandardCharsets.UTF_8));
        assertEquals(e.getInt("count"), list.size());
        int live = 0;
        Set<Long> routes = new TreeSet<>();
        for (Live.Arrival a : list) {
            if (a.live) live++;
            assertNotNull("route not resolved: " + a.routeLabel, a.route);
            routes.add(Long.parseLong(Live.rawId(a.route.gid)));
            assertFalse(a.headsign.isEmpty());
            assertTrue(a.tripGidPrefix);
        }
        assertEquals(e.getInt("live"), live);
        Set<Long> want = new TreeSet<>();
        JSONArray r = e.getJSONArray("routes");
        for (int i = 0; i < r.length(); i++) want.add(r.getLong(i));
        assertEquals(want, routes);
    }

    @Test
    public void umoPredictions() throws Exception {
        JSONObject e = expected().getJSONObject("umo");
        Db db = catalog("omni", "omni.zip");
        List<Live.Arrival> list = Live.parseUmo(db, new String(res("umo_predictions.json"), StandardCharsets.UTF_8));
        assertEquals(e.getInt("count"), list.size());
        Live.Arrival min = list.get(0);
        for (Live.Arrival a : list) {
            assertNotNull("route not resolved: " + a.routeLabel, a.route);
            assertTrue(a.live);
            if (a.time < min.time) min = a;
        }
        JSONArray first = e.getJSONArray("first");
        assertEquals(first.getLong(0), min.time);
        assertEquals(first.getString(1), min.route.shortName);
        assertEquals(first.getString(2), min.headsign);
        assertEquals("0:" + first.getString(3), min.tripGid);
    }

    @Test
    public void swiftlyBothLayouts() throws Exception {
        Db db = catalog("metro", "metrobus.zip", "metrorail.zip");
        Db.Route r720 = db.routeByShort("720");
        assertNotNull(r720);
        String routeId = Live.rawId(r720.gid);
        long now = 1_796_080_000L;
        String camel = "{\"success\":true,\"data\":{\"agencyKey\":\"lametro\",\"predictionsData\":[{"
            + "\"routeShortName\":\"720\",\"routeId\":\"" + routeId + "\",\"stopId\":\"5775\",\"destinations\":[{"
            + "\"directionId\":\"0\",\"headsign\":\"Santa Monica\",\"predictions\":["
            + "{\"time\":" + (now + 300) + ",\"sec\":300,\"min\":5,\"tripId\":\"T1\",\"vehicleId\":\"V1\"},"
            + "{\"time\":" + (now + 900) * 1000 + ",\"tripId\":\"T2\"}]}]}]}}";
        List<Live.Arrival> a = Live.parseSwiftly(db, camel, "0:", now);
        assertEquals(2, a.size());
        assertEquals(r720.id, a.get(0).route.id);
        assertEquals(now + 300, a.get(0).time);
        assertEquals(now + 900, a.get(1).time); // milliseconds normalised
        assertEquals("Santa Monica", a.get(0).headsign);
        assertEquals("0:T1", a.get(0).tripGid);

        String snake = "{\"predictions\":[{\"route_id\":\"nope\",\"route_short_name\":\"720\",\"stop_id\":\"5775\","
            + "\"arrival_time\":\"" + java.time.Instant.ofEpochSecond(now + 180) + "\",\"arrival_seconds\":180,"
            + "\"vehicle_id\":\"V9\"},{\"route_short_name\":\"720\",\"arrival_seconds\":600}]}";
        List<Live.Arrival> b = Live.parseSwiftly(db, snake, "0:", now);
        assertEquals(2, b.size());
        assertEquals(r720.id, b.get(0).route.id); // falls back to the short name
        assertEquals(now + 180, b.get(0).time);
        assertEquals(now + 600, b.get(1).time);
    }

    @Test
    public void amtrakerTrain() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        Agency amtrak = Agency.byId("amtrak");
        Importer.importZips(ctx, amtrak, new File[] {gtfs("amtrak.zip")}, (m, p) -> { });
        Db db = Db.get(ctx, amtrak);
        assertEquals("only the two covered lines", 2, db.routes().size());
        assertNotNull(db.stopByGid("0:SAN"));
        assertEquals("stations outside those lines are dropped", null, db.stopByGid("0:CHI"));

        String body = new String(res("amtraker_train.json"), StandardCharsets.UTF_8);
        JSONObject train = new JSONObject(body).getJSONArray("562").getJSONObject(0);
        // The fixture: Pacific Surfliner 562, departed LAX, due at Fullerton next.
        List<Live.Arrival> ful = Live.parseAmtraker(db, "FUL", List.of(body));
        assertEquals(1, ful.size());
        Live.Arrival a = ful.get(0);
        assertEquals("Pacific Surfliner", a.route.longName);
        assertEquals("562", a.tripShort);
        assertEquals("562-1", a.rtTrip);
        assertEquals(train.getString("destName"), a.headsign);
        assertTrue(a.live);
        JSONArray st = train.getJSONArray("stations");
        assertEquals(java.time.OffsetDateTime.parse(st.getJSONObject(1).getString("dep")).toEpochSecond(), a.time);
        assertTrue("already departed", Live.parseAmtraker(db, "LAX", List.of(body)).isEmpty());
        assertTrue("terminal is arrival-only", Live.parseAmtraker(db, "SAN", List.of(body)).isEmpty());

        Gtfsrt.TripUpdate tu = Live.amtrakTrip(body);
        assertEquals(st.length(), tu.stops.size());
        assertEquals("LAX", tu.stops.get(0).stopId);
        assertEquals("SAN", tu.stops.get(tu.stops.size() - 1).stopId);
        for (Gtfsrt.StopUpdate su : tu.stops) assertNotNull("station " + su.stopId + " in timetable", db.stopByGid("0:" + su.stopId));
    }

    // ---------------------------------------------------------------- live over schedule

    @Test
    public void liveReplacesScheduledTimeOfSameTrip() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        Agency rta = Agency.byId("rta");
        Importer.importZips(ctx, rta, new File[] {gtfs("rta.zip")}, (m, p) -> { });
        Db db = Db.get(ctx, rta);
        assertTrue(db.isFull());

        long now = ZonedDateTime.of(LocalDate.of(2026, 11, 30), LocalTime.of(8, 0), LA).toEpochSecond();
        Db.Route route = db.routes().get(0);
        List<Db.Stop> stops = db.routeStops(route.id, db.directions(route.id).get(0).dir);
        Db.Stop stop = stops.get(stops.size() / 2);
        List<Db.Departure> sched = db.departures(stop.id, -1, -1, now, 8);
        assertTrue(sched.size() >= 3);
        Db.Departure d = sched.get(1);

        Gtfsrt.TripUpdate tu = new Gtfsrt.TripUpdate();
        tu.tripId = Live.rawId(db.tripGid(d.trip));
        tu.routeId = Live.rawId(d.route.gid);
        Gtfsrt.StopUpdate here = new Gtfsrt.StopUpdate();
        here.stopId = Live.rawId(stop.gid);
        here.arrival = d.time + 240; // running 4 minutes late
        Gtfsrt.StopUpdate end = new Gtfsrt.StopUpdate();
        end.stopId = "terminal";
        end.arrival = d.time + 1200;
        tu.stops.add(here);
        tu.stops.add(end);

        List<Live.Arrival> live = Live.fromTripUpdates(db, List.of(tu), Live.rawId(stop.gid));
        assertEquals(1, live.size());
        Live.Board b = new Live.Board();
        Live.merge(b, db, stop, -1, now, 8, live);
        assertEquals("live must replace the trip, not duplicate it", sched.size(), b.items.size());
        Set<Integer> trips = new HashSet<>();
        Live.Arrival hit = null;
        for (Live.Arrival a : b.items) {
            assertTrue(trips.add(a.trip));
            if (a.trip == d.trip) hit = a;
        }
        assertNotNull(hit);
        assertTrue(hit.live);
        assertEquals(d.time + 240, hit.time);
        for (int i = 1; i < b.items.size(); i++) assertTrue(b.items.get(i).time >= b.items.get(i - 1).time);
    }

    // ---------------------------------------------------------------- remote zip by HTTP range

    @Test
    public void zipRangeReadsSingleFilesWithoutTheWholeZip() throws Exception {
        File zip = gtfs("rta.zip");
        byte[] all = Files.readAllBytes(zip.toPath());
        // Minimal HTTP/1.0 server with Range support, like the agencies' servers.
        ServerSocket server = new ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket sock = server.accept()) {
                    java.io.BufferedReader in = new java.io.BufferedReader(
                        new java.io.InputStreamReader(sock.getInputStream(), StandardCharsets.ISO_8859_1));
                    String line;
                    String range = null;
                    while ((line = in.readLine()) != null && !line.isEmpty()) {
                        if (line.toLowerCase(java.util.Locale.US).startsWith("range:")) range = line.substring(6).trim();
                    }
                    long start = 0, end = all.length - 1;
                    String head;
                    if (range != null && range.startsWith("bytes=")) {
                        String r = range.substring(6);
                        if (r.startsWith("-")) {
                            start = Math.max(0, all.length - Long.parseLong(r.substring(1)));
                        } else {
                            String[] p = r.split("-");
                            start = Long.parseLong(p[0]);
                            if (p.length > 1 && !p[1].isEmpty()) end = Math.min(end, Long.parseLong(p[1]));
                        }
                        head = "HTTP/1.0 206 Partial Content\r\nContent-Range: bytes " + start + "-" + end + "/" + all.length + "\r\n";
                    } else {
                        head = "HTTP/1.0 200 OK\r\n";
                    }
                    OutputStream o = sock.getOutputStream();
                    o.write((head + "Content-Length: " + (end - start + 1) + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                    o.write(all, (int) start, (int) (end - start + 1));
                    o.flush();
                } catch (IOException ignored) {
                    // socket closed when the test ends
                }
            }
        });
        t.setDaemon(true);
        t.start();
        try {
            ZipRange zr = new ZipRange("http://127.0.0.1:" + server.getLocalPort() + "/feed.zip");
            try (ZipFile zf = new ZipFile(zip)) {
                for (String name : new String[] {"stops.txt", "routes.txt", "trips.txt"}) {
                    byte[] want;
                    try (InputStream in = zf.getInputStream(zf.getEntry(name))) {
                        want = in.readAllBytes();
                    }
                    byte[] got;
                    try (InputStream in = zr.open(name)) {
                        got = in.readAllBytes();
                    }
                    assertTrue(name + " differs", java.util.Arrays.equals(want, got));
                    assertEquals(want.length, zr.size(name));
                }
            }
            assertEquals(null, zr.open("not_there.txt"));
            System.out.println("ZIPRANGE fetched " + zr.bytesFetched / 1024 + " KB of a " + all.length / 1024 + " KB zip");
            assertTrue("should fetch a small fraction", zr.bytesFetched < all.length / 10);
        } finally {
            server.close();
        }
    }
}
