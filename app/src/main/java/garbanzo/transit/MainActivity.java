package garbanzo.transit;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.CancellationSignal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Home, built to answer "when's my next ride?" without digging through agencies:
 * saved stops, then live departures at the stops nearest to you, then one way into every line.
 */
public class MainActivity extends BaseActivity implements Catalog.Listener {
    private static final int NEAR_STOPS = 3;
    private static final double NEAR_RADIUS_M = 800;
    private static final long FIX_MAX_AGE_MS = 15 * 60 * 1000;

    private volatile Location location;
    private CancellationSignal pendingFix;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader(getString(R.string.app_name));
        setActions(
            new Action("Nearby", R.drawable.ic_near_me, false,
                () -> startActivity(new Intent(this, NearbyActivity.class))),
            new Action("Search", R.drawable.ic_search, false,
                () -> startActivity(new Intent(this, SearchActivity.class))));
        refreshIntervalMs = 30_000;
        Catalog.addListener(this);
    }

    @Override
    protected void onResume() {
        Catalog.ensureAll(this);
        updateLocation();
        super.onResume();
    }

    @Override
    protected void onDestroy() {
        Catalog.removeListener(this);
        if (pendingFix != null) pendingFix.cancel();
        super.onDestroy();
    }

    @Override
    public void onCatalogChanged() {
        refresh();
    }

    @Override
    protected void refresh() {
        load(this::buildRows, "");
    }

    // ---------------------------------------------------------------- location

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Uses the last known fix right away; asks for a fresh one if it's old. */
    @SuppressWarnings("MissingPermission")
    private void updateLocation() {
        if (!hasLocationPermission()) return;
        LocationManager lm = getSystemService(LocationManager.class);
        for (String p : lm.getProviders(true)) {
            Location l = lm.getLastKnownLocation(p);
            if (l != null && (location == null || l.getTime() > location.getTime())) location = l;
        }
        if (location != null && System.currentTimeMillis() - location.getTime() < FIX_MAX_AGE_MS) return;
        String provider = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER
            : lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER : null;
        if (provider == null) return;
        if (pendingFix != null) pendingFix.cancel();
        pendingFix = new CancellationSignal();
        lm.getCurrentLocation(provider, pendingFix, getMainExecutor(), l -> {
            if (l != null) {
                location = l;
                refresh();
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        updateLocation();
        refresh();
    }

    // ---------------------------------------------------------------- rows

    private List<Row> buildRows() {
        ArrayList<Row> rows = new ArrayList<>();
        List<Db> dbs = Db.installed(this);
        long now = now();

        // Data still arriving (first launch) or failing.
        List<String> waiting = new ArrayList<>(), failed = new ArrayList<>();
        for (Agency a : Agency.enabled(this, null)) {
            if (Db.get(this, a) != null) continue;
            if (Catalog.isBusy(a)) waiting.add(a.shortName);
            else if (Catalog.error(a) != null) failed.add(a.shortName + ": " + Catalog.error(a));
        }
        if (!waiting.isEmpty()) {
            rows.add(Row.info("Getting stop lists for " + String.join(", ", waiting) + "… (once a week)"));
        }
        if (!failed.isEmpty()) {
            Row r = Row.link("Couldn't get stop lists", String.join(" · ", failed), R.drawable.ic_refresh, () -> {
                for (Agency a : Agency.enabled(this, null)) if (Db.get(this, a) == null) Catalog.refresh(this, a);
            });
            r.arrow = false;
            rows.add(r);
        }

        List<Favorites.Fav> favs = new ArrayList<>();
        for (Favorites.Fav f : Favorites.all(this)) {
            Agency a = Agency.byId(f.agency);
            if (a != null && a.enabled(this)) favs.add(f);
        }
        if (!favs.isEmpty()) {
            rows.add(Row.section("Saved stops"));
            for (Favorites.Fav f : favs) rows.add(favoriteRow(f, now));
        }

        if (!dbs.isEmpty()) {
            rows.add(Row.section("Near you"));
            rows.addAll(nearRows(dbs, now));
        }

        rows.add(Row.section("More"));
        if (!dbs.isEmpty()) {
            rows.add(Row.link("Browse lines", dbs.size() + " agencies", R.drawable.ic_directions_bus,
                () -> startActivity(new Intent(this, BrowseActivity.class))));
        }
        String warn = null;
        int soon = Db.ymd(LocalDate.now().plusDays(7));
        for (Db db : dbs) {
            long until = db.metaLong("valid_until");
            if (db.isFull() && !db.agency.autoSchedule && until > 0 && until < soon) warn = db.agency.shortName + " ends soon";
        }
        Row data = Row.link("Offline schedules", warn == null ? "Optional" : warn, R.drawable.ic_download,
            () -> startActivity(new Intent(this, DataActivity.class)));
        if (warn != null) data.tone = TONE_EMPHASIS;
        rows.add(data);
        rows.add(Row.link("Settings", null, R.drawable.ic_settings,
            () -> startActivity(new Intent(this, SettingsActivity.class))));
        return rows;
    }

    /** Live departures at the nearest few stops, across every enabled agency. */
    private List<Row> nearRows(List<Db> dbs, long now) {
        List<Row> rows = new ArrayList<>();
        if (!hasLocationPermission()) {
            Row r = Row.link("Show departures near you", "Allow location", R.drawable.ic_near_me, () ->
                requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 1));
            rows.add(r);
            return rows;
        }
        Location loc = location;
        if (loc == null) {
            rows.add(Row.info("Finding your location…"));
            return rows;
        }
        List<Object[]> near = new ArrayList<>(); // {Db, Stop}
        for (Db db : dbs) {
            for (Db.Stop s : db.nearby(loc.getLatitude(), loc.getLongitude(), NEAR_RADIUS_M, NEAR_STOPS)) {
                near.add(new Object[] {db, s});
            }
        }
        near.sort((x, y) -> Double.compare(((Db.Stop) x[1]).distanceM, ((Db.Stop) y[1]).distanceM));
        if (near.isEmpty()) {
            rows.add(Row.info("No stops within half a mile. Use Search or Browse lines."));
            return rows;
        }
        for (int i = 0; i < Math.min(NEAR_STOPS, near.size()); i++) {
            Db db = (Db) near.get(i)[0];
            Db.Stop s = (Db.Stop) near.get(i)[1];
            Row r = new Row();
            r.title = s.name;
            r.icon = db.agency.rail ? R.drawable.ic_train : R.drawable.ic_directions_bus;
            r.onClick = () -> startActivity(StopActivity.intent(this, db.agency, s.id, -1));
            Live.Board b = Live.board(this, db, s, -1, now, 2);
            String dist = NearbyActivity.distance(s.distanceM);
            if (b.items.isEmpty()) {
                r.subtitle = dist + " · " + (b.problem != null ? b.problem : "nothing due soon");
            } else {
                Live.Arrival a = b.items.get(0);
                r.subtitle = dist + " · " + a.routeLabel + " " + towards(a.headsign);
                r.right = until(a.time, now);
                r.rightStrong = true;
                if (a.live) r.rightColor = Sk.live(this);
            }
            rows.add(r);
        }
        return rows;
    }

    private Row favoriteRow(Favorites.Fav f, long now) {
        Agency a = Agency.byId(f.agency);
        Db db = a == null ? null : Db.get(this, a);
        Db.Stop stop = db == null ? null : f.resolve(db);
        Db.Route route = db == null || f.routeGid.isEmpty() ? null : db.routeByGid(f.routeGid);
        Row r = new Row();
        r.onLongClick = () -> confirmRemove(f, stop == null ? "this stop" : stop.name);
        if (db == null) {
            r.title = "Saved stop";
            r.subtitle = "Getting " + (a == null ? "" : a.shortName) + " stops…";
            r.dim = true;
            return r;
        }
        if (stop == null || (!f.routeGid.isEmpty() && route == null)) {
            r.title = "Unavailable stop";
            r.subtitle = "No longer in " + a.shortName + "'s stop list. Hold OK to remove.";
            r.dim = true;
            return r;
        }
        r.title = stop.name;
        if (route != null) {
            r.badge = route.badge();
            r.badgeColor = routeColor(route);
        } else {
            r.icon = R.drawable.ic_bookmark;
        }
        r.onClick = () -> startActivity(StopActivity.intent(this, a, stop.id, route == null ? -1 : route.id));

        Live.Board b = Live.board(this, db, stop, route == null ? -1 : route.id, now, 3);
        if (b.items.isEmpty()) {
            r.subtitle = b.problem != null ? b.problem : "Nothing due right now";
            return r;
        }
        Live.Arrival first = b.items.get(0);
        r.right = until(first.time, now);
        r.rightStrong = true;
        if (first.live) r.rightColor = Sk.live(this);
        StringBuilder sb = new StringBuilder();
        if (route == null) sb.append(first.routeLabel).append(" · ");
        sb.append(towards(first.headsign));
        for (int i = 1; i < b.items.size(); i++) {
            sb.append(i == 1 ? " · then " : ", ").append(clock(this, b.items.get(i).time));
        }
        r.subtitle = sb.toString();
        return r;
    }

    private void confirmRemove(Favorites.Fav f, String name) {
        Row remove = Row.link("Remove", null, 0, () -> {
            Favorites.remove(this, f);
            closePage();
            refresh();
        });
        remove.arrow = false;
        remove.tone = TONE_DANGER;
        Row keep = Row.link("Keep", null, 0, this::closePage);
        keep.arrow = false;
        List<Row> rows = new ArrayList<>();
        rows.add(Row.info("Remove " + name + " from your saved stops?"));
        rows.add(remove);
        rows.add(keep);
        showPage("Remove stop", rows);
    }

    static int routeColor(Db.Route r) {
        return Sk.routeColor(r.color);
    }
}
