package garbanzo.transit;

import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.location.Location;
import android.location.LocationManager;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.android.controller.ActivityController;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Renders each screen at the Sidephone's 480 x 640 canvas (mdpi, so 1 canvas unit = 1 px) with
 * real imported schedules, and writes PNGs to $SCREENSHOT_DIR. Skipped unless both GTFS_DIR and
 * SCREENSHOT_DIR are set.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w480dp-h640dp-port-mdpi")
public class ScreenshotTest {
    private Context ctx;
    private File out;

    @Before
    public void setUp() throws Exception {
        String shots = System.getProperty("screenshot.dir");
        Assume.assumeTrue(shots != null && !shots.isEmpty());
        out = new File(shots);
        //noinspection ResultOfMethodCallIgnored
        out.mkdirs();
        ctx = RuntimeEnvironment.getApplication();
        BaseActivity.animations = false;
    }

    /**
     * Live mode as a visitor sees it: no schedules downloaded, live arrivals from the real
     * services. Needs network, so also requires LIVE_TESTS=1.
     */
    @Test
    public void liveScreens() throws Exception {
        Assume.assumeTrue("set LIVE_TESTS=1", "1".equals(System.getProperty("live.tests")));
        for (Agency a : Agency.ALL) {
            Db.delete(ctx, a);
            Catalog.build(ctx, a);
        }
        Db rta = Db.get(ctx, Agency.byId("rta"));
        Db foothill = Db.get(ctx, Agency.byId("foothill"));
        Db metro = Db.get(ctx, Agency.byId("metro"));
        Db.Stop vine = rta.searchStops("Vine St. Mobility Hub", 1).get(0);
        Db.Stop pomona = foothill.stopByCode("2158");
        Db.Stop wilshire = metro.stopByCode("5775");
        Favorites.add(ctx, Favorites.Fav.of(Agency.byId("rta"), vine, null));
        Favorites.add(ctx, Favorites.Fav.of(Agency.byId("foothill"), pomona, null));
        Favorites.add(ctx, Favorites.Fav.of(Agency.byId("metro"), wilshire, null));

        // Stand at LA Union Station, where Metro, Metrolink and Amtrak meet.
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        Location here = new Location(LocationManager.GPS_PROVIDER);
        here.setLatitude(34.0562);
        here.setLongitude(-118.2365);
        here.setAccuracy(15);
        here.setTime(System.currentTimeMillis());
        shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        shadowOf(lm).setLastKnownLocation(LocationManager.GPS_PROVIDER, here);
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION);

        // First launch for a visitor: nothing saved yet, so Near you leads.
        List<Favorites.Fav> saved = Favorites.all(ctx);
        for (Favorites.Fav f : saved) Favorites.remove(ctx, f);
        shoot("live_home_first_run", Robolectric.buildActivity(MainActivity.class));
        for (Favorites.Fav f : saved) Favorites.add(ctx, f);
        shoot("live_home", Robolectric.buildActivity(MainActivity.class));
        shoot("live_browse", Robolectric.buildActivity(BrowseActivity.class));
        Db amtrak = Db.get(ctx, Agency.byId("amtrak"));
        shoot("live_stop_amtrak", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("amtrak"), amtrak.stopByGid("0:LAX").id, -1)));
        Db metrolink = Db.get(ctx, Agency.byId("metrolink"));
        Db.Stop lus = metrolink.searchStops("Union", 1).get(0);
        shoot("live_stop_metrolink", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("metrolink"), lus.id, -1)));
        shoot("live_stop_rta", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("rta"), vine.id, -1)));
        shoot("live_stop_foothill", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("foothill"), pomona.id, -1)));
        shoot("live_stop_metro_no_key", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("metro"), wilshire.id, -1)));
        Live.Board b = Live.board(ctx, rta, vine, -1, BaseActivity.now(), 1);
        if (!b.items.isEmpty()) {
            Live.Arrival a = b.items.get(0);
            shoot("live_trip_rta", Robolectric.buildActivity(TripActivity.class,
                TripActivity.liveIntent(ctx, Agency.byId("rta"), a.rtTrip, a.headsign, a.route == null ? -1 : a.route.id, vine)));
        }
        shoot("live_route_no_schedule", Robolectric.buildActivity(RouteActivity.class,
            new Intent(ctx, RouteActivity.class).putExtra("agency", "rta").putExtra("route", rta.routes().get(0).id)));
        shoot("live_schedules", Robolectric.buildActivity(DataActivity.class));
    }

    @Test
    public void screens() throws Exception {
        String gtfs = System.getProperty("gtfs.dir");
        Assume.assumeTrue("GTFS_DIR not set", gtfs != null && !gtfs.isEmpty());
        Importer.importZips(ctx, Agency.byId("rta"), new File[] {new File(gtfs, "rta.zip")}, (m, p) -> { });
        Importer.importZips(ctx, Agency.byId("metro"),
            new File[] {new File(gtfs, "metrobus.zip"), new File(gtfs, "metrorail.zip")}, (m, p) -> { });
        Db rta = Db.get(ctx, Agency.byId("rta"));
        Db metro = Db.get(ctx, Agency.byId("metro"));
        Db.Stop wilshire = metro.searchStops("Wilshire / Western", 1).get(0);
        Db.Route rta1 = rta.routes().get(0);
        List<Db.Stop> onRoute1 = rta.routeStops(rta1.id, rta.directions(rta1.id).get(0).dir);
        Favorites.add(ctx, Favorites.Fav.of(Agency.byId("rta"), onRoute1.get(onRoute1.size() / 2), rta1));
        Favorites.add(ctx, Favorites.Fav.of(Agency.byId("metro"), wilshire, null));

        shoot("home", Robolectric.buildActivity(MainActivity.class));
        shoot("routes", Robolectric.buildActivity(RoutesActivity.class,
            new Intent(ctx, RoutesActivity.class).putExtra("agency", "metro")));
        shoot("route", Robolectric.buildActivity(RouteActivity.class,
            new Intent(ctx, RouteActivity.class).putExtra("agency", "rta").putExtra("route", rta1.id)));
        shoot("stop", Robolectric.buildActivity(StopActivity.class,
            StopActivity.intent(ctx, Agency.byId("metro"), wilshire.id, -1)));

        List<Db.Departure> deps = metro.departures(wilshire.id, -1, -1, BaseActivity.now(), 1);
        if (!deps.isEmpty()) {
            Db.Departure d = deps.get(0);
            List<Db.TripStop> ts = metro.tripStops(d.trip, d.serviceDate);
            int dest = ts.get(Math.min(ts.size() - 1, indexOf(ts, d.seq) + 6)).seq;
            shoot("trip", Robolectric.buildActivity(TripActivity.class,
                TripActivity.intent(ctx, Agency.byId("metro"), d.trip, d.serviceDate, d.seq).putExtra("dest", String.valueOf(dest))));
        }

        ActivityController<SearchActivity> search = Robolectric.buildActivity(SearchActivity.class).setup();
        settle();
        android.widget.EditText field = findEditText(search.get().getWindow().getDecorView());
        field.setText("Univ");
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400));
        settle();
        save("search", search.get());

        LocationManager lm = ctx.getSystemService(LocationManager.class);
        Location here = new Location(LocationManager.GPS_PROVIDER);
        here.setLatitude(wilshire.lat + 0.001);
        here.setLongitude(wilshire.lon + 0.0008);
        here.setAccuracy(12);
        here.setTime(System.currentTimeMillis());
        shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        shadowOf(lm).setLastKnownLocation(LocationManager.GPS_PROVIDER, here);
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION);
        shoot("nearby", Robolectric.buildActivity(NearbyActivity.class));

        shoot("schedules", Robolectric.buildActivity(DataActivity.class));
        ActivityController<SettingsActivity> settings = Robolectric.buildActivity(SettingsActivity.class).setup();
        settle();
        save("settings", settings.get());

        // Keypad focus ring: move focus into the list with the D-pad.
        ActivityController<MainActivity> home = Robolectric.buildActivity(MainActivity.class).setup();
        settle();
        // Leave touch mode like a real key press does on the phone, then press D-pad down.
        View decor = home.get().getWindow().getDecorView();
        Object viewRoot = decor.getParent();
        java.lang.reflect.Method ensure = viewRoot.getClass().getDeclaredMethod("ensureTouchMode", boolean.class);
        ensure.setAccessible(true);
        ensure.invoke(viewRoot, false);
        home.get().list.requestFocus();
        decor.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        decor.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
        settle();
        org.junit.Assert.assertFalse("keypad focus should leave touch mode", decor.isInTouchMode());
        org.junit.Assert.assertTrue(home.get().list.hasFocus());
        save("home_keypad_focus", home.get());

        // Case colour: lime.
        Sk.prefs(ctx).edit().putInt("case_colour", 1).apply();
        shoot("home_lime", Robolectric.buildActivity(MainActivity.class));
        Sk.prefs(ctx).edit().putInt("case_colour", 0).apply();
    }

    private static int indexOf(List<Db.TripStop> ts, int seq) {
        for (int i = 0; i < ts.size(); i++) if (ts.get(i).seq == seq) return i;
        return 0;
    }

    private <T extends Activity> void shoot(String name, ActivityController<T> c) throws Exception {
        c.setup();
        settle();
        save(name, c.get());
    }

    /** Lets background loads finish and their results post to the main thread. */
    private static void settle() throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        do {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50));
        } while (BaseActivity.PENDING.get() > 0 && System.currentTimeMillis() < deadline);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300));
    }

    private void save(String name, Activity a) throws Exception {
        View v = a.getWindow().getDecorView();
        v.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, 480, 640);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600));
        if (a instanceof BaseActivity) {
            org.junit.Assert.assertTrue(name + " has no rows", ((BaseActivity) a).list.getCount() > 0);
        }
        Bitmap bmp = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bmp));
        try (FileOutputStream f = new FileOutputStream(new File(out, name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, f);
        }
    }

    private static android.widget.EditText findEditText(View v) {
        if (v instanceof android.widget.EditText) return (android.widget.EditText) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.EditText e = findEditText(g.getChildAt(i));
                if (e != null) return e;
            }
        }
        return null;
    }
}
