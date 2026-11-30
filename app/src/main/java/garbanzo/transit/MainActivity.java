package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Home: saved stops with live countdowns, then routes by agency, schedules and settings. */
public class MainActivity extends BaseActivity {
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
            rows.add(Row.info("Download schedules for RTA, LA Metro, Omnitrans or Foothill Transit to get started."));
            rows.add(Row.link("Schedules", "Download", R.drawable.ic_download,
                () -> startActivity(new Intent(this, DataActivity.class))));
            rows.add(Row.link("Settings", null, R.drawable.ic_settings,
                () -> startActivity(new Intent(this, SettingsActivity.class))));
            return rows;
        }

        List<Favorites.Fav> favs = Favorites.all(this);
        if (!favs.isEmpty()) {
            rows.add(Row.section("Saved stops"));
            for (Favorites.Fav f : favs) rows.add(favoriteRow(f, now));
        }

        rows.add(Row.section("Routes"));
        for (Db db : dbs) {
            Row r = Row.link(db.agency.label(), null, db.agency.id.equals("metro") ? R.drawable.ic_train
                : R.drawable.ic_directions_bus, () -> startActivity(
                new Intent(this, RoutesActivity.class).putExtra("agency", db.agency.id)));
            rows.add(r);
        }

        rows.add(Row.section("More"));
        String warn = null;
        int soon = Db.ymd(LocalDate.now().plusDays(7));
        for (Db db : dbs) {
            long until = db.metaLong("valid_until");
            if (until > 0 && until < soon) warn = db.agency.shortName + " ends soon";
        }
        Row data = Row.link("Schedules", warn == null ? "Update" : warn, R.drawable.ic_download,
            () -> startActivity(new Intent(this, DataActivity.class)));
        if (warn != null) data.tone = TONE_EMPHASIS;
        rows.add(data);
        rows.add(Row.link("Settings", null, R.drawable.ic_settings,
            () -> startActivity(new Intent(this, SettingsActivity.class))));
        return rows;
    }

    private Row favoriteRow(Favorites.Fav f, long now) {
        Agency a = Agency.byId(f.agency);
        Db db = a == null ? null : Db.get(this, a);
        Db.Stop stop = db == null ? null : db.stopByGid(f.stopGid);
        Db.Route route = db == null || f.routeGid.isEmpty() ? null : db.routeByGid(f.routeGid);
        Row r = new Row();
        r.onLongClick = () -> confirmRemove(f, stop == null ? "this stop" : stop.name);
        if (stop == null || (!f.routeGid.isEmpty() && route == null)) {
            r.title = "Unavailable stop";
            r.subtitle = "Not in current " + (a == null ? "" : a.shortName) + " schedules. Hold OK to remove.";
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

        List<Db.Departure> deps = db.departures(stop.id, route == null ? -1 : route.id, -1, now, 3);
        if (deps.isEmpty()) {
            r.subtitle = "No departures in the next 24 h";
            return r;
        }
        Db.Departure first = deps.get(0);
        r.right = until(first.time, now);
        r.rightStrong = true;
        StringBuilder sb = new StringBuilder();
        if (route == null) sb.append(first.route.badge()).append(" · ");
        sb.append(towards(first.headsign));
        for (int i = 1; i < deps.size(); i++) {
            sb.append(i == 1 ? " · then " : ", ").append(clock(this, deps.get(i).time, db.zone));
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
