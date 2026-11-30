package garbanzo.transit;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Home: saved stops with live countdowns, plus entry points to find stops and routes. */
public class MainActivity extends BaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader(getString(R.string.app_name), null);
        refreshIntervalMs = 30_000;
    }

    @Override
    protected void refresh() {
        load(this::buildRows, "");
    }

    private List<Row> buildRows() {
        ArrayList<Row> rows = new ArrayList<>();
        List<Db> dbs = Db.installed(this);
        long now = now();

        if (dbs.isEmpty()) {
            rows.add(Row.section("Get started"));
            rows.add(Row.of("Download schedules",
                "Pick your agencies: RTA, LA Metro, Omnitrans, Foothill Transit",
                () -> startActivity(new Intent(this, DataActivity.class))));
            return rows;
        }

        List<Favorites.Fav> favs = Favorites.all(this);
        if (!favs.isEmpty()) {
            rows.add(Row.section("Saved"));
            for (Favorites.Fav f : favs) rows.add(favoriteRow(f, now));
        }

        rows.add(Row.section("Find"));
        rows.add(Row.of("Nearby stops", "Uses GPS", () -> startActivity(new Intent(this, NearbyActivity.class))));
        rows.add(Row.of("Search stops", "By name or stop number",
            () -> startActivity(new Intent(this, SearchActivity.class))));

        rows.add(Row.section("Routes"));
        for (Db db : dbs) {
            Row r = Row.of(db.agency.name, null, () -> startActivity(
                new Intent(this, RoutesActivity.class).putExtra("agency", db.agency.id)));
            r.badge = db.agency.shortName.substring(0, Math.min(4, db.agency.shortName.length()));
            r.badgeColor = 0xFF607D8B;
            rows.add(r);
        }

        rows.add(Row.section("Schedules"));
        String warn = null;
        int soon = Db.ymd(LocalDate.now().plusDays(7));
        for (Db db : dbs) {
            long until = db.metaLong("valid_until");
            if (until > 0 && until < soon) warn = db.agency.shortName + " schedules run out soon. Tap to update.";
        }
        rows.add(Row.of("Download & update", warn == null ? "Manage offline schedule data" : warn,
            () -> startActivity(new Intent(this, DataActivity.class))));
        return rows;
    }

    private Row favoriteRow(Favorites.Fav f, long now) {
        Agency a = Agency.byId(f.agency);
        Db db = a == null ? null : Db.get(this, a);
        Db.Stop stop = db == null ? null : db.stopByGid(f.stopGid);
        Db.Route route = db == null || f.routeGid.isEmpty() ? null : db.routeByGid(f.routeGid);
        Row r = new Row();
        r.onLongClick = () -> new AlertDialog.Builder(this)
            .setMessage("Remove this saved stop?")
            .setPositiveButton("Remove", (d, w) -> {
                Favorites.remove(this, f);
                refresh();
            })
            .setNegativeButton("Cancel", null)
            .show();
        if (stop == null || (!f.routeGid.isEmpty() && route == null)) {
            r.title = "Unavailable stop";
            r.subtitle = "Not in current " + (a == null ? "" : a.shortName) + " schedules. Long-press to remove.";
            r.dim = true;
            return r;
        }
        r.title = stop.name;
        r.badge = route == null ? "★" : route.badge();
        r.badgeColor = route == null ? ACCENT : routeColor(route);
        r.onClick = () -> startActivity(StopActivity.intent(this, a, stop.id, route == null ? -1 : route.id));

        List<Db.Departure> deps = db.departures(stop.id, route == null ? -1 : route.id, -1, now, 4);
        if (deps.isEmpty()) {
            r.subtitle = a.shortName + " · no departures in the next 24 h";
            return r;
        }
        Db.Departure first = deps.get(0);
        r.right = until(first.time, now);
        StringBuilder sb = new StringBuilder();
        sb.append(route == null ? first.route.badge() + " " : "").append("to ").append(first.headsign);
        sb.append(" · ").append(clock(this, first.time, db.zone));
        for (int i = 1; i < deps.size(); i++) {
            Db.Departure d = deps.get(i);
            sb.append(i == 1 ? " · then " : ", ");
            if (route == null) sb.append(d.route.badge()).append(' ');
            sb.append(clock(this, d.time, db.zone));
        }
        r.subtitle = sb.toString();
        return r;
    }

    static int routeColor(Db.Route r) {
        return r.color == 0 ? ACCENT : r.color;
    }
}
