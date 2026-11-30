package garbanzo.transit;

import android.Manifest;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.CancellationSignal;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Stops near the phone's location. Uses the platform LocationManager directly
 * (Sidephone has GPS but no Google Play Services).
 */
public class NearbyActivity extends BaseActivity {
    private static final int MAX_AGE_MS = 2 * 60 * 1000;
    private Location location;
    private CancellationSignal pending;
    private String status = "Finding your location…";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Nearby");
        setActions(back(), new Action("Locate", R.drawable.ic_near_me, false, this::requestFix));
        if (!hasPermission()) {
            requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        } else {
            requestFix();
        }
    }

    @Override
    protected void onDestroy() {
        if (pending != null) pending.cancel();
        super.onDestroy();
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (hasPermission()) {
            requestFix();
        } else {
            setStatus("Location permission is needed to find nearby stops.");
        }
    }

    private void setStatus(String s) {
        status = s;
        if (location == null) {
            ArrayList<Row> rows = new ArrayList<>();
            rows.add(Row.info(s));
            setRows(rows, "");
        }
    }

    @SuppressWarnings("MissingPermission")
    private void requestFix() {
        if (!hasPermission()) return;
        LocationManager lm = getSystemService(LocationManager.class);
        // Show the freshest cached fix immediately, then refine.
        for (String p : lm.getProviders(true)) {
            Location l = lm.getLastKnownLocation(p);
            if (l != null && (location == null || l.getTime() > location.getTime())) location = l;
        }
        if (location != null && System.currentTimeMillis() - location.getTime() < MAX_AGE_MS) refresh();

        String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER
            : lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : null;
        if (provider == null) {
            setStatus("Turn on Location in Settings.");
            return;
        }
        setStatus("Getting a GPS fix…");
        if (pending != null) pending.cancel();
        pending = new CancellationSignal();
        lm.getCurrentLocation(provider, pending, getMainExecutor(), l -> {
            if (l != null) {
                location = l;
                status = null;
                refresh();
            } else if (location == null) {
                setStatus("Couldn't get a location fix. Try outdoors.");
            }
        });
    }

    @Override
    protected void refresh() {
        Location loc = location;
        if (loc == null) {
            setStatus(status);
            return;
        }
        long ageMin = (System.currentTimeMillis() - loc.getTime()) / 60_000;
        String accuracy = String.format(Locale.US, "Within %s%s", distance(loc.getAccuracy()),
            ageMin > 0 ? " · " + ageMin + " min ago" : "");
        load(() -> {
            ArrayList<Stop> all = new ArrayList<>();
            for (double radius : new double[] {800, 2000, 5000}) {
                all.clear();
                for (Db db : Db.installed(this)) {
                    for (Db.Stop s : db.nearby(loc.getLatitude(), loc.getLongitude(), radius, 25)) {
                        all.add(new Stop(db, s));
                    }
                }
                if (all.size() >= 6) break;
            }
            all.sort((a, b) -> Double.compare(a.stop.distanceM, b.stop.distanceM));
            boolean several = Db.installed(this).size() > 1;
            ArrayList<Row> rows = new ArrayList<>();
            Row head = Row.info(accuracy);
            head.kind = COMPACT;
            rows.add(head);
            for (int i = 0; i < Math.min(30, all.size()); i++) {
                Stop s = all.get(i);
                rows.add(SearchActivity.stopRow(this, s.db, s.stop, distance(s.stop.distanceM), several));
            }
            if (rows.size() == 1) {
                Catalog.ensureAll(this);
                rows.add(Row.info(Catalog.anyBusy() ? "Stop lists are still downloading. Try again in a moment."
                    : "No RTA, Metro, Omnitrans or Foothill stops within 3 miles."));
            }
            return rows;
        }, "");
    }

    /** US riders: feet under ~0.1 mi, otherwise miles. */
    static String distance(double m) {
        double ft = m * 3.28084;
        if (ft < 528) return Math.round(ft / 10) * 10 + " ft";
        return String.format(Locale.US, "%.1f mi", ft / 5280);
    }

    private static final class Stop {
        final Db db;
        final Db.Stop stop;

        Stop(Db db, Db.Stop stop) {
            this.db = db;
            this.stop = stop;
        }
    }
}
