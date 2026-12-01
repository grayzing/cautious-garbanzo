package garbanzo.transit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Upcoming arrivals at one stop, live where available, refreshed every 30 s.
 *
 * Busy stops serve many lines, so by default each line + direction gets one row with its next few
 * times ("By line"); pressing it opens that line's full list. "By time" shows one chronological
 * list instead.
 */
public class StopActivity extends BaseActivity {
    private static final int LINE_TIMES = 3;

    private Agency agency;
    private int stopId, routeId;
    private Db.Stop stop;
    private boolean byTime;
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
        routeId = getIntent().getIntExtra("route", -1);
        byTime = savedInstanceState != null ? savedInstanceState.getBoolean("byTime") : Sk.prefs(this).getBoolean("by_time", false);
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
        out.putBoolean("byTime", byTime);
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
        Action save = new Action(saved ? "Saved" : "Save", saved ? R.drawable.ic_bookmark : R.drawable.ic_bookmark_border,
            false, this::toggleSave);
        if (routeId >= 0) {
            setActions(back(), save);
        } else {
            setActions(save, new Action(byTime ? "By line" : "By time",
                byTime ? R.drawable.ic_directions_bus : R.drawable.ic_schedule, false, () -> {
                    byTime = !byTime;
                    Sk.prefs(this).edit().putBoolean("by_time", byTime).apply();
                    updateActions(true);
                    refresh();
                    list.setSelection(0);
                }));
        }
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
        int route = routeId;
        boolean grouped = route < 0 && !byTime;
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            Db.Stop s = db == null ? null : db.stop(stopId);
            if (s == null) return rows;
            long now = now();
            Live.Board board = Live.board(this, db, s, route, now, grouped ? 80 : 40);
            Db.Route only = route >= 0 ? db.route(route) : null;
            runOnUiThread(() -> {
                stop = s;
                setHeader(s.name);
                updateActions(false);
            });

            rows.add(statusRow(db, s, only, board));
            int today = Db.ymd(java.time.LocalDate.now());
            if (grouped) rows.addAll(lineRows(db, s, board, now));
            else for (Live.Arrival a : board.items) rows.add(arrivalRow(this, db, s, a, now, today));
            if (board.items.isEmpty()) {
                rows.add(Row.info(board.live || db.isFull()
                    ? (db.isFull() ? "No departures in the next 24 hours." : "Nothing due in the next hour or so.")
                    : "No times to show right now."));
            }
            return rows;
        }, "This stop isn't in the current stop list.");
    }

    /** One row per line + direction: "720 · To Santa Monica · Live · 3, 12, 25 min". */
    private List<Row> lineRows(Db db, Db.Stop s, Live.Board board, long now) {
        LinkedHashMap<String, List<Live.Arrival>> lines = new LinkedHashMap<>();
        for (Live.Arrival a : board.items) {
            String key = (a.route != null ? "r" + a.route.id : "l" + a.routeLabel) + "|" + a.headsign;
            lines.computeIfAbsent(key, k -> new ArrayList<>()).add(a); // items are in time order
        }
        List<Row> rows = new ArrayList<>();
        for (List<Live.Arrival> group : lines.values()) {
            Live.Arrival first = group.get(0);
            Row r = new Row();
            r.badge = first.routeLabel.isEmpty() ? "•" : first.routeLabel;
            r.badgeColor = first.route != null ? MainActivity.routeColor(first.route) : Sk.SURFACE_A4;
            r.title = towards(first.headsign.isEmpty() && first.route != null ? first.route.title() : first.headsign);
            r.titleLines = 2;
            r.subtitle = (first.live ? "Live · " : "Scheduled · ") + nextTimes(db, group, now);
            r.right = until(first.time, now);
            r.rightStrong = true;
            if (first.live) r.rightColor = Sk.live(this);
            if (first.route != null) {
                Db.Route route = first.route;
                r.onClick = () -> startActivity(intent(this, agency, s.id, route.id));
            } else {
                r.onClick = arrivalRow(this, db, s, first, now, Db.ymd(db.today(now))).onClick;
            }
            rows.add(r);
        }
        return rows;
    }

    /** "now, 12, 25 min" for the next departures within 90 minutes, else the first clock time. */
    private String nextTimes(Db db, List<Live.Arrival> group, long now) {
        List<String> mins = new ArrayList<>();
        for (int i = 0; i < Math.min(LINE_TIMES, group.size()); i++) {
            long min = Math.max(0, (group.get(i).time - now) / 60);
            if (min >= 90) break;
            mins.add(min == 0 ? "now" : String.valueOf(min));
        }
        // One departure: its countdown is already on the right, so show the clock time instead.
        if (mins.isEmpty() || mins.size() == 1) return clock(this, group.get(0).time);
        String joined = String.join(", ", mins);
        return mins.size() == 1 && mins.get(0).equals("now") ? "now" : joined + " min";
    }

    /** "Stop 1391 · Live" plus anything missing, such as an internet connection. */
    private Row statusRow(Db db, Db.Stop s, Db.Route only, Live.Board board) {
        StringBuilder info = new StringBuilder();
        if (!s.code.isEmpty() && !agency.rail) info.append("Stop ").append(s.code);
        if (only != null) info.append(info.length() > 0 ? " · " : "").append(only.badge()).append(" only");
        String mode = board.live ? (db.isFull() ? "Live + timetable" : "Live")
            : db.isFull() ? "Timetable" : null;
        if (mode != null) info.append(info.length() > 0 ? " · " : "").append(mode);
        Row head = Row.info(info.length() > 0 ? info.toString() : agency.label());
        head.kind = COMPACT;
        if (board.problem != null) {
            head.kind = STANDARD;
            head.subtitle = board.problem + (board.noKey || db.isFull() ? ""
                : ". Download the schedule to use offline.");
        }
        return head;
    }

    /** A departure row shared with other screens: route badge, headsign, time, countdown. */
    static Row arrivalRow(BaseActivity act, Db db, Db.Stop at, Live.Arrival a, long now, int today) {
        Row r = new Row();
        r.badge = a.routeLabel.isEmpty() ? "•" : a.routeLabel;
        r.badgeColor = a.route != null ? MainActivity.routeColor(a.route) : Sk.SURFACE_A4;
        r.title = a.headsign.isEmpty() && a.route != null ? a.route.title() : towards(a.headsign);
        r.titleLines = 2;
        String when = clock(act, a.time);
        LocalDate day = java.time.Instant.ofEpochSecond(a.time).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        if (Db.ymd(day) != today) {
            when += " · " + day.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault());
        }
        if (!a.tripShort.isEmpty()) when += " · Train " + a.tripShort;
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
