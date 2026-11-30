package garbanzo.transit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Upcoming departures from one stop, for all routes or a single route. */
public class StopActivity extends BaseActivity {
    private Agency agency;
    private int stopId, routeId;
    private Db.Stop stop;
    private List<Db.Route> stopRoutes = new ArrayList<>();
    private Boolean shownSaved;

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
        setHeader("Stop");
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
        updateActions(true);
    }

    private void updateActions(boolean force) {
        Favorites.Fav f = currentFav();
        boolean saved = f != null && Favorites.contains(this, f);
        if (!force && shownSaved != null && shownSaved == saved) return;
        shownSaved = saved;
        setActions(
            new Action(saved ? "Saved" : "Save", saved ? R.drawable.ic_bookmark : R.drawable.ic_bookmark_border,
                false, this::toggleSave),
            new Action("Routes", R.drawable.ic_directions_bus, false, this::pickRoute));
    }

    private void pickRoute() {
        Db db = Db.get(this, agency);
        if (db == null) return;
        List<Row> rows = new ArrayList<>();
        Row all = Row.link("All routes", null, R.drawable.ic_directions_bus, () -> choose(-1));
        all.arrow = false;
        if (routeId < 0) all.tone = TONE_EMPHASIS;
        rows.add(all);
        for (Db.Route r : stopRoutes) {
            Row row = new Row();
            row.badge = r.badge();
            row.badgeColor = MainActivity.routeColor(r);
            row.title = r.title();
            if (r.id == routeId) row.tone = TONE_EMPHASIS;
            row.onClick = () -> choose(r.id);
            rows.add(row);
        }
        showPage("Show routes", rows);
    }

    private void choose(int route) {
        routeId = route;
        closePage();
        updateActions(true);
        refresh();
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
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
                setHeader(s.name);
                updateActions(false);
            });

            StringBuilder info = new StringBuilder();
            if (!s.code.isEmpty()) info.append("Stop ").append(s.code);
            Db.Route only = route >= 0 ? db.route(route) : null;
            if (only != null) {
                info.append(info.length() > 0 ? " · " : "").append("Route ").append(only.badge()).append(" only");
            } else if (!rs.isEmpty()) {
                info.append(info.length() > 0 ? " · " : "").append(rs.size() == 1 ? "Route " : "Routes ");
                for (int i = 0; i < rs.size(); i++) info.append(i > 0 ? ", " : "").append(rs.get(i).badge());
            }
            Row head = Row.info(info.toString());
            head.kind = COMPACT;
            rows.add(head);

            for (Db.Departure d : db.departures(stopId, route, -1, now, 40)) {
                Row r = new Row();
                r.badge = d.route.badge();
                r.badgeColor = MainActivity.routeColor(d.route);
                r.title = d.headsign;
                r.titleLines = 2;
                String when = clock(this, d.time, db.zone);
                LocalDate day = db.today(d.time);
                if (Db.ymd(day) != today) {
                    when += " · " + day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT,
                        java.util.Locale.getDefault());
                }
                r.subtitle = when;
                r.right = until(d.time, now);
                r.rightStrong = true;
                r.onClick = () -> startActivity(TripActivity.intent(this, agency, d.trip, d.serviceDate, d.seq));
                rows.add(r);
            }
            if (rows.size() == 1) rows.add(Row.info("No departures in the next 24 hours."));
            return rows;
        }, "This stop isn't in the current schedules.");
    }
}
