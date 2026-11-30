package garbanzo.transit;

import android.os.Bundle;
import android.widget.Button;

import java.util.ArrayList;
import java.util.List;

/** Stops along one route in one direction, each with the route's next departure there. */
public class RouteActivity extends BaseActivity {
    private Agency agency;
    private int routeId, dirIndex;
    private List<Db.Direction> dirs = new ArrayList<>();
    private Button switchButton;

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
        switchButton = addAction("⇄ Other direction", () -> {
            if (dirs.size() < 2) return;
            dirIndex = (dirIndex + 1) % dirs.size();
            refresh();
            list.setSelection(0);
        });
        switchButton.setEnabled(false);
        refreshIntervalMs = 60_000;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("dir", dirIndex);
    }

    @Override
    protected void refresh() {
        int dirIdx = dirIndex;
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            Db.Route route = db == null ? null : db.route(routeId);
            if (route == null) return rows;
            List<Db.Direction> ds = db.directions(routeId);
            if (ds.isEmpty()) return rows;
            Db.Direction dir = ds.get(Math.min(dirIdx, ds.size() - 1));
            runOnUiThread(() -> {
                dirs = ds;
                switchButton.setEnabled(ds.size() > 1);
                setHeader(route.badge() + " · " + route.title(), "To " + dir.headsign);
            });
            long now = now();
            for (Db.Stop s : db.routeStops(routeId, dir.dir)) {
                Row r = Row.of(s.name, s.code.isEmpty() ? null : "Stop " + s.code,
                    () -> startActivity(StopActivity.intent(this, agency, s.id, routeId)));
                List<Db.Departure> next = db.departures(s.id, routeId, dir.dir, now, 1);
                r.right = next.isEmpty() ? "–" : clock(this, next.get(0).time, db.zone);
                rows.add(r);
            }
            return rows;
        }, "No stops found for this route.");
    }
}
