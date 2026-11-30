package garbanzo.transit;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

/** Stops along one route in one direction, each with the route's next departure there. */
public class RouteActivity extends BaseActivity {
    private Agency agency;
    private int routeId, dirIndex;
    private int dirCount = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        agency = Agency.byId(getIntent().getStringExtra("agency"));
        routeId = getIntent().getIntExtra("route", -1);
        if (agency == null) {
            finish();
            return;
        }
        if (savedInstanceState != null) dirIndex = savedInstanceState.getInt("dir");
        setActions(back());
        refreshIntervalMs = 60_000;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("dir", dirIndex);
    }

    /** "Route 15" for numbered routes, the line name for rail ("Metro A Line"). */
    static String routeName(Db.Route r) {
        String s = r.shortName;
        if (!s.isEmpty() && Character.isDigit(s.charAt(0))) return "Route " + s;
        return r.title();
    }

    private void updateActions(int dirs) {
        if (dirs == dirCount) return;
        dirCount = dirs;
        if (dirs > 1) {
            setActions(back(), new Action("Reverse", R.drawable.ic_swap_horiz, false, () -> {
                dirIndex = (dirIndex + 1) % dirCount;
                refresh();
                list.setSelection(0);
            }));
        } else {
            setActions(back());
        }
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
        int dirIdx = dirIndex;
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            Db.Route route = db == null ? null : db.route(routeId);
            if (route == null) return rows;
            List<Db.Direction> ds = db.directions(routeId);
            if (ds.isEmpty() || !db.hasRouteStops(routeId)) {
                // Live-only: the stop list along each route comes with the offline schedule.
                runOnUiThread(() -> {
                    setHeader(routeName(route));
                    updateActions(1);
                });
                Row head = Row.info(route.title());
                head.badge = route.badge();
                head.badgeColor = MainActivity.routeColor(route);
                head.kind = STANDARD;
                rows.add(head);
                rows.add(Row.info("The stops along each route come with " + agency.label()
                    + "'s offline schedule. Live times at any stop work without it: use Nearby or Search."));
                Row dl = Row.link("Download schedule", null, R.drawable.ic_download, () -> {
                    ImportService.enqueue(this, agency);
                    startActivity(new android.content.Intent(this, DataActivity.class));
                });
                dl.arrow = false;
                rows.add(dl);
                return rows;
            }
            Db.Direction dir = ds.get(Math.min(dirIdx, ds.size() - 1));
            runOnUiThread(() -> {
                setHeader(routeName(route));
                updateActions(ds.size());
            });
            Row head = Row.info(towards(dir.headsign));
            head.titleLines = 2;
            head.badge = route.badge();
            head.badgeColor = MainActivity.routeColor(route);
            head.kind = STANDARD;
            head.subtitle = routeName(route).equals(route.title()) ? null : route.title();
            rows.add(head);
            long now = now();
            for (Db.Stop s : db.routeStops(routeId, dir.dir)) {
                Row r = new Row();
                r.kind = COMPACT;
                r.title = s.name;
                List<Db.Departure> next = db.departures(s.id, routeId, dir.dir, now, 1);
                r.right = next.isEmpty() ? "–" : clock(this, next.get(0).time, db.zone);
                r.onClick = () -> startActivity(StopActivity.intent(this, agency, s.id, routeId));
                rows.add(r);
            }
            return rows;
        }, "No stops found for this route.");
    }
}
