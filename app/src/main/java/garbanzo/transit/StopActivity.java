package garbanzo.transit;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Upcoming departures from one stop, for all routes or a single route. */
public class StopActivity extends BaseActivity {
    private Agency agency;
    private int stopId, routeId;
    private Db.Stop stop;
    private Button saveButton, routeButton;
    private List<Db.Route> stopRoutes = new ArrayList<>();

    static Intent intent(Context c, Agency a, int stop, int route) {
        return new Intent(c, StopActivity.class).putExtra("agency", a.id).putExtra("stop", stop)
            .putExtra("route", route);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        agency = Agency.byId(getIntent().getStringExtra("agency"));
        stopId = getIntent().getIntExtra("stop", -1);
        routeId = savedInstanceState != null ? savedInstanceState.getInt("route")
            : getIntent().getIntExtra("route", -1);
        if (agency == null) {
            finish();
            return;
        }
        saveButton = addAction("☆ Save", this::toggleSave);
        routeButton = addAction("Route: all", this::pickRoute);
        refreshIntervalMs = 30_000;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("route", routeId);
    }

    private Favorites.Fav currentFav() {
        Db db = Db.get(this, agency);
        Db.Route r = db == null || routeId < 0 ? null : db.route(routeId);
        return stop == null ? null : new Favorites.Fav(agency.id, stop.gid, r == null ? "" : r.gid);
    }

    private void toggleSave() {
        Favorites.Fav f = currentFav();
        if (f == null) return;
        if (Favorites.contains(this, f)) {
            Favorites.remove(this, f);
            toast("Removed from home");
        } else {
            Favorites.add(this, f);
            toast("Saved to home");
        }
        updateButtons();
    }

    private void pickRoute() {
        if (stopRoutes.size() < 2) return;
        String[] items = new String[stopRoutes.size() + 1];
        items[0] = "All routes";
        for (int i = 0; i < stopRoutes.size(); i++) {
            Db.Route r = stopRoutes.get(i);
            items[i + 1] = r.badge() + " · " + r.title();
        }
        new AlertDialog.Builder(this)
            .setTitle("Show departures for")
            .setItems(items, (d, which) -> {
                routeId = which == 0 ? -1 : stopRoutes.get(which - 1).id;
                refresh();
            })
            .show();
    }

    private void updateButtons() {
        Favorites.Fav f = currentFav();
        saveButton.setText(f != null && Favorites.contains(this, f) ? "★ Saved" : "☆ Save");
        Db db = Db.get(this, agency);
        Db.Route r = db == null || routeId < 0 ? null : db.route(routeId);
        routeButton.setText(r == null ? "Route: all ▾" : "Route: " + r.badge() + " ▾");
        routeButton.setEnabled(stopRoutes.size() > 1);
    }

    @Override
    protected void refresh() {
        int route = routeId;
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            Db.Stop s = db == null ? null : db.stop(stopId);
            if (s == null) return rows;
            List<Db.Route> rs = db.routesAtStop(stopId);
            long now = now();
            int today = Db.ymd(db.today(now));
            runOnUiThread(() -> {
                stop = s;
                stopRoutes = rs;
                StringBuilder sub = new StringBuilder(agency.shortName);
                if (!s.code.isEmpty()) sub.append(" · Stop ").append(s.code);
                if (!rs.isEmpty()) {
                    sub.append(" · ");
                    for (int i = 0; i < rs.size(); i++) sub.append(i > 0 ? ", " : "").append(rs.get(i).badge());
                }
                setHeader(s.name, sub.toString());
                updateButtons();
            });
            for (Db.Departure d : db.departures(stopId, route, -1, now, 40)) {
                Row r = new Row();
                r.badge = d.route.badge();
                r.badgeColor = MainActivity.routeColor(d.route);
                r.title = "To " + d.headsign;
                String when = clock(this, d.time, db.zone);
                LocalDate day = db.today(d.time);
                if (Db.ymd(day) != today) {
                    when += " · " + day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT,
                        java.util.Locale.getDefault());
                }
                r.subtitle = when;
                r.right = until(d.time, now);
                r.onClick = () -> startActivity(TripActivity.intent(this, agency, d.trip, d.serviceDate, d.seq));
                rows.add(r);
            }
            return rows;
        }, "No departures in the next 24 hours.");
    }
}
