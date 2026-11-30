package garbanzo.transit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Upcoming arrivals at one stop: live predictions, plus scheduled times when the agency's offline
 * schedule is downloaded. Refreshes every 30 s.
 */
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
        return stop == null ? null : Favorites.Fav.of(agency, stop, r);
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
        if (stopRoutes.isEmpty()) {
            toast("No routes seen at this stop yet");
            return;
        }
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
            long now = now();
            Live.Board board = Live.board(this, db, s, route, now, 40);

            // Routes for the filter: the schedule's list, or (live only) every route seen here.
            LinkedHashMap<Integer, Db.Route> routes = new LinkedHashMap<>();
            for (Db.Route r : db.routesAtStop(stopId)) routes.put(r.id, r);
            if (route < 0) for (Live.Arrival a : board.items) if (a.route != null) routes.putIfAbsent(a.route.id, a.route);
            List<Db.Route> rs = new ArrayList<>(routes.values());
            if (route >= 0 && rs.isEmpty()) rs = stopRoutes;
            List<Db.Route> finalRs = rs;
            runOnUiThread(() -> {
                stop = s;
                if (!finalRs.isEmpty()) stopRoutes = finalRs;
                setHeader(s.name);
                updateActions(false);
            });

            rows.add(statusRow(db, s, route, board));
            int today = Db.ymd(db.today(now));
            for (Live.Arrival a : board.items) rows.add(arrivalRow(this, db, s, a, now, today));
            if (board.items.isEmpty()) {
                rows.add(Row.info(board.live
                    ? (db.isFull() ? "No departures in the next 24 hours." : "Nothing due in the next hour or so.")
                    : db.isFull() ? "No departures in the next 24 hours." : "No times to show right now."));
            }
            return rows;
        }, "This stop isn't in the current stop list.");
    }

    /** "Stop 1391 · Live" plus what's missing, e.g. a Metro key or an internet connection. */
    private Row statusRow(Db db, Db.Stop s, int route, Live.Board board) {
        StringBuilder info = new StringBuilder();
        if (!s.code.isEmpty()) info.append("Stop ").append(s.code);
        Db.Route only = route >= 0 ? db.route(route) : null;
        if (only != null) info.append(info.length() > 0 ? " · " : "").append("Route ").append(only.badge()).append(" only");
        String mode = board.live ? (db.isFull() ? "Live + schedule" : "Live")
            : db.isFull() ? "Scheduled times" : null;
        if (mode != null) info.append(info.length() > 0 ? " · " : "").append(mode);
        Row head = Row.info(info.toString());
        head.kind = COMPACT;
        if (board.problem != null) {
            head.kind = STANDARD;
            head.subtitle = board.problem + (board.needsKey ? "" : db.isFull() ? "" : ". Download the schedule to use offline.");
            if (board.needsKey) {
                head.title = info.length() > 0 ? info.toString() : "LA Metro";
                head.onClick = () -> startActivity(new Intent(this, KeyActivity.class));
                head.arrow = true;
            }
        }
        return head;
    }

    /** A departure row shared with other screens: route badge, headsign, time, countdown. */
    static Row arrivalRow(BaseActivity act, Db db, Db.Stop at, Live.Arrival a, long now, int today) {
        Row r = new Row();
        r.badge = a.routeLabel.isEmpty() ? "•" : a.routeLabel;
        r.badgeColor = a.route != null ? MainActivity.routeColor(a.route) : Sk.SURFACE_A4;
        r.title = a.headsign.isEmpty() && a.route != null ? a.route.title() : a.headsign;
        r.titleLines = 2;
        String when = clock(act, a.time, db.zone);
        LocalDate day = db.today(a.time);
        if (Db.ymd(day) != today) {
            when += " · " + day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault());
        }
        r.subtitle = (a.live ? "Live · " : "Scheduled · ") + when;
        r.right = until(a.time, now);
        r.rightStrong = true;
        if (a.live) r.rightColor = Sk.live(act);
        Agency agency = db.agency;
        if (a.trip >= 0) {
            r.onClick = () -> act.startActivity(TripActivity.intent(act, agency, a.trip, a.serviceDate, a.seq)
                .putExtra("rt", a.rtTrip));
        } else if (Live.hasLiveTrips(agency) && !a.rtTrip.isEmpty()) {
            r.onClick = () -> act.startActivity(TripActivity.liveIntent(act, agency, a.rtTrip, a.headsign,
                a.route == null ? -1 : a.route.id, at));
        } else {
            r.onClick = () -> {
                List<Row> rows = new ArrayList<>();
                rows.add(Row.info("Arrival times along this trip come with " + agency.label()
                    + "'s offline schedule. Live times at each stop work without it."));
                Row dl = Row.link("Download schedule", null, R.drawable.ic_download, () -> {
                    ImportService.enqueue(act, agency);
                    act.startActivity(new Intent(act, DataActivity.class));
                    act.closePage();
                });
                rows.add(dl);
                act.showPage("Trip times", rows);
            };
        }
        return r;
    }
}
