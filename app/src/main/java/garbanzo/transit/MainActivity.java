package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Home: saved stops with live countdowns, routes by agency, offline schedules and settings.
 * Works straight away: live times need only the small stop lists, which download on first use.
 */
public class MainActivity extends BaseActivity implements Catalog.Listener {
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
        super.onResume();
    }

    @Override
    protected void onDestroy() {
        Catalog.removeListener(this);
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

    private List<Row> buildRows() {
        ArrayList<Row> rows = new ArrayList<>();
        List<Db> dbs = Db.installed(this);
        long now = now();

        // Stop lists still arriving (first launch) or failing.
        List<String> waiting = new ArrayList<>(), failed = new ArrayList<>();
        for (Agency a : Agency.ALL) {
            if (Db.get(this, a) != null) continue;
            if (Catalog.isBusy(a)) waiting.add(a.shortName);
            else if (Catalog.error(a) != null) failed.add(a.shortName + ": " + Catalog.error(a));
        }
        if (!waiting.isEmpty()) {
            rows.add(Row.info("Getting stop lists for " + String.join(", ", waiting) + "… (about 1 MB, once a week)"));
        }
        if (!failed.isEmpty()) {
            Row r = Row.link("Couldn't get stop lists", String.join(" · ", failed), R.drawable.ic_refresh, () -> {
                for (Agency a : Agency.ALL) if (Db.get(this, a) == null) Catalog.refresh(this, a);
            });
            r.arrow = false;
            rows.add(r);
        }

        List<Favorites.Fav> favs = Favorites.all(this);
        if (!favs.isEmpty()) {
            rows.add(Row.section("Saved stops"));
            for (Favorites.Fav f : favs) rows.add(favoriteRow(f, now));
        } else if (!dbs.isEmpty()) {
            rows.add(Row.info("Find a stop with Nearby or Search, then save it to see live times here."));
        }

        if (!dbs.isEmpty()) {
            rows.add(Row.section("Routes"));
            for (Db db : dbs) {
                rows.add(Row.link(db.agency.label(), null, db.agency.id.equals("metro") ? R.drawable.ic_train
                    : R.drawable.ic_directions_bus, () -> startActivity(
                    new Intent(this, RoutesActivity.class).putExtra("agency", db.agency.id))));
            }
        }

        rows.add(Row.section("More"));
        String warn = null;
        int soon = Db.ymd(LocalDate.now().plusDays(7));
        for (Db db : dbs) {
            long until = db.metaLong("valid_until");
            if (db.isFull() && until > 0 && until < soon) warn = db.agency.shortName + " ends soon";
        }
        Row data = Row.link("Offline schedules", warn == null ? "Optional" : warn, R.drawable.ic_download,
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
            sb.append(i == 1 ? " · then " : ", ").append(clock(this, b.items.get(i).time, db.zone));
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
