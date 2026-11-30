package garbanzo.transit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Against the real services: builds every agency's live catalog over the network (HTTP range
 * reads / Foothill API) and fetches live arrivals at busy stops. Opt-in, since results depend on
 * the time of day: LIVE_TESTS=1 ./gradlew testDebugUnitTest --tests '*LiveNetworkTest*'
 */
@RunWith(RobolectricTestRunner.class)
public class LiveNetworkTest {
    @Test
    public void realServices() throws Exception {
        Assume.assumeTrue("set LIVE_TESTS=1", "1".equals(System.getProperty("live.tests")));
        Context ctx = RuntimeEnvironment.getApplication();
        long now = BaseActivity.now();

        for (Agency a : Agency.ALL) {
            Db.delete(ctx, a); // a visitor's phone: no offline schedules
            long t0 = System.nanoTime();
            Catalog.build(ctx, a);
            Db db = Db.get(ctx, a);
            assertNotNull(db);
            assertFalse(db.isFull());
            System.out.printf("CATALOG %s %d ms, %d KB on disk, %d routes%n", a.id, (System.nanoTime() - t0) / 1_000_000,
                Db.catalogFile(ctx, a).length() / 1024, db.routes().size());
            assertFalse(db.routes().isEmpty());
        }

        // RTA: the stop with the most tracked buses in the live feed right now.
        Db rta = Db.get(ctx, Agency.byId("rta"));
        Map<String, Integer> seen = new HashMap<>();
        for (Gtfsrt.TripUpdate tu : Live.feed(Live.RTA_RT)) {
            for (int i = 0; i < tu.stops.size() - 1; i++) seen.merge(tu.stops.get(i).stopId, 1, Integer::sum);
        }
        String busiest = seen.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        assertNotNull("RTA live feed is empty", busiest);
        Db.Stop rtaStop = rta.stopByGid("0:" + busiest);
        assertNotNull("RTA live stop not in catalog: " + busiest, rtaStop);
        Live.Board rb = check(ctx, rta, rtaStop, now, true);
        Live.Arrival first = rb.items.get(0);
        Gtfsrt.TripUpdate tu = Live.trip(Agency.byId("rta"), first.rtTrip);
        assertNotNull("live trip view needs the trip in the feed", tu);

        check(ctx, Db.get(ctx, Agency.byId("foothill")), Db.get(ctx, Agency.byId("foothill")).stopByCode("2158"), now, true);
        Db omni = Db.get(ctx, Agency.byId("omni"));
        check(ctx, omni, omni.stopByCode("1"), now, true);

        Db metro = Db.get(ctx, Agency.byId("metro"));
        Db.Stop ww = metro.stopByCode("5775");
        assertNotNull(ww);
        Live.Board mb = Live.board(ctx, metro, ww, -1, now, 5);
        System.out.println("BOARD metro " + ww.name + ": needsKey=" + mb.needsKey + " problem=" + mb.problem);
        assertTrue("without a key Metro should ask for one", mb.needsKey);

        ZipRange zr = new ZipRange(Agency.byId("metro").feedUrls[0]);
        for (String f : new String[] {"routes.txt", "stops.txt", "trips.txt", "calendar.txt", "calendar_dates.txt", "agency.txt"}) {
            zr.open(f).close();
        }
        System.out.println("ZIPRANGE metro bus catalog needed " + zr.bytesFetched / 1024 + " KB (whole zip is ~22 MB)");
    }

    private static Live.Board check(Context ctx, Db db, Db.Stop stop, long now, boolean expectArrivals) {
        assertNotNull(db.agency.id + " stop missing", stop);
        Live.Board b = Live.board(ctx, db, stop, -1, now, 6);
        StringBuilder sb = new StringBuilder("BOARD " + db.agency.id + " " + stop.name + " (" + stop.code + "): live="
            + b.live + " problem=" + b.problem);
        int live = 0;
        for (Live.Arrival a : b.items) {
            sb.append("\n   ").append(a.routeLabel).append(" to ").append(a.headsign).append(" in ")
                .append((a.time - now) / 60).append(" min").append(a.live ? " [live]" : " [sched]");
            if (a.live) live++;
        }
        System.out.println(sb);
        assertTrue(db.agency.id + " live failed: " + b.problem, b.live);
        if (expectArrivals) {
            assertFalse(db.agency.id + " returned no arrivals", b.items.isEmpty());
            assertTrue(db.agency.id + " has no live predictions", live > 0);
        }
        List<Live.Arrival> items = b.items;
        for (int i = 1; i < items.size(); i++) assertTrue(items.get(i).time >= items.get(i - 1).time);
        return b;
    }
}
