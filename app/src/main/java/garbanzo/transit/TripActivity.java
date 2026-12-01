package garbanzo.transit;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * One trip's times at every stop: when you board and when you'd arrive anywhere further along.
 * Pick a later stop to make it your destination; "Track" puts a countdown in the notification shade.
 *
 * Two sources:
 * - the offline schedule (trip id given), with live predictions laid over it for RTA and Foothill
 * - live only (no schedule downloaded): the trip's GTFS-Realtime predictions, RTA and Foothill
 */
public class TripActivity extends BaseActivity {
    private static final String TRACK_CHANNEL = "track";
    private static final int TRACK_ID = 2;

    private Agency agency;
    private int trip, serviceDate, boardSeq, routeId;
    private String rtTrip, headsignExtra, boardKey, destKey;
    private boolean firstLoad = true;

    /** One stop on the timeline. */
    private static final class Point {
        String key, name;
        Db.Stop stop;
        long arr, dep;
        boolean live;
    }

    private static final class Timeline {
        Db.Route route;
        String headsign = "";
        final List<Point> points = new ArrayList<>();
        int board = 0;
        boolean live;
    }

    static Intent intent(Context c, Agency a, int trip, int serviceDate, int boardSeq) {
        return new Intent(c, TripActivity.class).putExtra("agency", a.id).putExtra("trip", trip)
            .putExtra("date", serviceDate).putExtra("board", boardSeq);
    }

    /** A trip known only from live data (no offline schedule). */
    static Intent liveIntent(Context c, Agency a, String rtTrip, String headsign, int route, Db.Stop board) {
        return new Intent(c, TripActivity.class).putExtra("agency", a.id).putExtra("trip", -1)
            .putExtra("rt", rtTrip).putExtra("headsign", headsign).putExtra("route", route)
            .putExtra("boardKey", board == null ? "" : liveKey(a, board));
    }

    /** How live trip data names a stop: Foothill uses the stop number, the others the GTFS stop_id. */
    private static String liveKey(Agency a, Db.Stop s) {
        return a.live == Agency.Live.AVAILTEC ? s.code : Live.rawId(s.gid);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = getIntent();
        agency = Agency.byId(i.getStringExtra("agency"));
        trip = i.getIntExtra("trip", -1);
        serviceDate = i.getIntExtra("date", 0);
        boardSeq = i.getIntExtra("board", -1);
        routeId = i.getIntExtra("route", -1);
        rtTrip = i.getStringExtra("rt");
        headsignExtra = i.getStringExtra("headsign");
        boardKey = i.getStringExtra("boardKey");
        destKey = savedInstanceState != null ? savedInstanceState.getString("dest") : i.getStringExtra("dest");
        if (agency == null) {
            finish();
            return;
        }
        setHeader("Trip");
        setActions(back(), new Action("Track", R.drawable.ic_notifications, false, this::track));
        // Foothill's live feed is ~450 KB, so refresh it less often.
        refreshIntervalMs = agency.live == Agency.Live.AVAILTEC ? 60_000 : 20_000;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("dest", destKey);
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
        load(this::buildRows, trip < 0 ? "This trip isn't being tracked right now." : "This trip is no longer in the schedule.");
    }

    /** Builds the timeline from the schedule and/or live data (blocking). */
    private Timeline timeline() {
        Db db = Db.get(this, agency);
        if (db == null) return null;
        Timeline t = new Timeline();
        Gtfsrt.TripUpdate tu = null;
        String rt = rtTrip;
        if (Live.hasLiveTrips(agency)) {
            if ((rt == null || rt.isEmpty()) && trip >= 0 && agency.live == Agency.Live.AMTRAKER) {
                // Amtraker names a run by train number and the day of the month it started.
                String num = db.tripShort(trip);
                if (num != null && !num.isEmpty()) rt = num + "-" + (serviceDate % 100);
            } else if ((rt == null || rt.isEmpty()) && trip >= 0) {
                String gid = db.tripGid(trip);
                if (gid != null) {
                    rt = Live.rawId(gid);
                    // Foothill's live ids drop the schedule's "-v4B-a1" style suffix.
                    if (agency.id.equals("foothill") && rt.matches(".*-v[^-]+-a\\d+$")) rt = rt.replaceAll("-v[^-]+-a\\d+$", "");
                }
            }
            try {
                tu = Live.trip(agency, rt);
            } catch (Exception ignored) {
                // offline: schedule only
            }
        }
        HashMap<String, Gtfsrt.StopUpdate> live = new HashMap<>();
        if (tu != null) for (Gtfsrt.StopUpdate su : tu.stops) if (!su.skipped && su.time() > 0) live.put(su.stopId, su);

        if (trip >= 0) {
            Object[] info = db.tripInfo(trip);
            if (info == null) return null;
            t.route = db.route((Integer) info[0]);
            t.headsign = (String) info[1];
            for (Db.TripStop s : db.tripStops(trip, serviceDate)) {
                Point p = new Point();
                p.key = String.valueOf(s.seq);
                p.stop = s.stop;
                p.name = s.stop.name;
                p.arr = s.arr;
                p.dep = s.dep;
                Gtfsrt.StopUpdate su = live.get(liveKey(agency, s.stop));
                if (su != null) {
                    p.arr = su.arrival > 0 ? su.arrival : su.time();
                    p.dep = su.departure > 0 ? su.departure : su.time();
                    p.live = true;
                    t.live = true;
                }
                if (s.seq == boardSeq) t.board = t.points.size();
                t.points.add(p);
            }
        } else {
            if (tu == null) return null;
            t.route = routeId >= 0 ? db.route(routeId) : db.routeByGid("0:" + tu.routeId);
            t.headsign = headsignExtra == null ? "" : headsignExtra;
            t.live = true;
            for (Gtfsrt.StopUpdate su : tu.stops) {
                if (su.skipped || su.time() == 0) continue;
                Point p = new Point();
                p.key = su.stopId;
                p.stop = agency.live == Agency.Live.AVAILTEC ? db.stopByCode(su.stopId) : db.stopByGid("0:" + su.stopId);
                p.name = p.stop != null ? p.stop.name : "Stop " + su.stopId;
                p.arr = su.arrival > 0 ? su.arrival : su.time();
                p.dep = su.departure > 0 ? su.departure : su.time();
                p.live = true;
                if (su.stopId.equals(boardKey)) t.board = t.points.size();
                t.points.add(p);
            }
        }
        if (t.headsign.isEmpty() && t.route != null) t.headsign = t.route.title();
        return t;
    }

    private List<Row> buildRows() {
        ArrayList<Row> rows = new ArrayList<>();
        Db db = Db.get(this, agency);
        Timeline t = timeline();
        if (db == null || t == null || t.points.isEmpty()) return rows;
        long now = now();
        int liveColor = Sk.live(this);

        int destIndex = -1, nextIndex = -1;
        for (int i = 0; i < t.points.size(); i++) {
            Point p = t.points.get(i);
            if (i > t.board && p.key.equals(destKey)) destIndex = i;
            if (nextIndex < 0 && p.dep >= now) nextIndex = i;
        }
        Point b = t.points.get(t.board), d = destIndex >= 0 ? t.points.get(destIndex) : null;

        // Summary card: route, direction, and the ride you've picked.
        Row head = new Row();
        head.tone = TONE_MUTED;
        if (t.route != null) {
            head.badge = t.route.badge();
            head.badgeColor = MainActivity.routeColor(t.route);
        }
        head.title = towards(t.headsign);
        head.titleLines = 2;
        String source = t.live ? (trip >= 0 ? "Live + schedule" : "Live") : "Scheduled";
        head.subtitle = d != null
            ? clock(this, b.dep) + " → " + clock(this, d.arr) + " · " + (d.arr - b.dep) / 60 + " min · " + source
            : source + " · pick the stop where you get off";
        rows.add(head);

        for (int i = 0; i < t.points.size(); i++) {
            Point p = t.points.get(i);
            boolean isBoard = i == t.board, isDest = i == destIndex, after = i > t.board;
            long time = isBoard ? p.dep : p.arr;
            Row r = new Row();
            r.title = p.name;
            r.right = clock(this, time);
            if (p.live) r.rightColor = liveColor;
            if (isBoard || isDest) {
                r.tone = TONE_EMPHASIS;
                r.rightColor = 0;
                r.subtitle = (isBoard ? "Board · " : "Get off · ")
                    + (time >= now + 60 ? (isBoard ? "departs in " : "arrives in ") + until(time, now)
                    : time >= now - 60 ? (isBoard ? "departs now" : "arriving now") : (isBoard ? "departed" : "arrived"))
                    + (p.live ? " · live" : "");
                r.rightStrong = true;
            } else if (i == nextIndex) {
                r.subtitle = "Next stop";
                r.icon = R.drawable.ic_near_me;
            } else {
                r.kind = COMPACT;
            }
            r.dim = i < t.board || (destIndex >= 0 && i > destIndex) || time < now - 60;
            String key = p.key;
            Db.Stop stop = p.stop;
            Db.Route route = t.route;
            if (after) r.onClick = () -> { destKey = key; refresh(); };
            else if (stop != null) r.onClick = () -> startActivity(StopActivity.intent(this, agency, stop.id, route == null ? -1 : route.id));
            if (stop != null) r.onLongClick = () -> startActivity(StopActivity.intent(this, agency, stop.id, -1));
            rows.add(r);
        }
        int focus = t.board + 1; // +1 for the summary card
        String title = t.route == null ? "Trip" : RouteActivity.routeName(t.route);
        runOnUiThread(() -> {
            setHeader(title);
            if (firstLoad) {
                firstLoad = false;
                focusAfterLoad(focus, px(Sk.ITEM_HEIGHT + Sk.ITEM_GAP));
            }
        });
        return rows;
    }

    // ---------------------------------------------------------------- notification countdown

    private void track() {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
            return;
        }
        BG.execute(() -> {
            Db db = Db.get(this, agency);
            Timeline t = timeline();
            if (db == null || t == null || t.points.isEmpty()) return;
            Point board = t.points.get(t.board), dest = t.points.get(t.points.size() - 1);
            for (int i = t.board + 1; i < t.points.size(); i++) if (t.points.get(i).key.equals(destKey)) dest = t.points.get(i);
            long now = now();
            boolean departed = board.dep < now;
            String title = (t.route == null ? "" : t.route.badge() + " ") + towards(t.headsign);
            String text = departed
                ? "Arrives " + dest.name + " " + clock(this, dest.arr)
                : "Leaves " + board.name + " " + clock(this, board.dep)
                    + " · arrives " + dest.name + " " + clock(this, dest.arr);
            long target = departed ? dest.arr : board.dep;

            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(TRACK_CHANNEL, "Trip countdown",
                NotificationManager.IMPORTANCE_LOW));
            Intent open = new Intent(getIntent()).putExtra("dest", dest.key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Notification n = new Notification.Builder(this, TRACK_CHANNEL)
                .setSmallIcon(R.drawable.ic_directions_bus)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setWhen(target * 1000)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(Math.max(60_000, (dest.arr - now + 300) * 1000))
                .setContentIntent(PendingIntent.getActivity(this, 1, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
            nm.notify(TRACK_ID, n);
            runOnUiThread(() -> toast(departed ? "Counting down to arrival" : "Counting down to departure"));
        });
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) track();
    }
}
