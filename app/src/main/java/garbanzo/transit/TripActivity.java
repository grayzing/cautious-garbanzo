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
import java.util.List;

/**
 * One trip's full timetable: departure from the boarding stop and arrival times at every later
 * stop. Pick a later stop to make it your destination; "Track" puts a countdown in the
 * notification shade.
 */
public class TripActivity extends BaseActivity {
    private static final String TRACK_CHANNEL = "track";
    private static final int TRACK_ID = 2;

    private Agency agency;
    private int trip, serviceDate, boardSeq, destSeq = -1;
    private boolean firstLoad = true;

    static Intent intent(Context c, Agency a, int trip, int serviceDate, int boardSeq) {
        return new Intent(c, TripActivity.class).putExtra("agency", a.id).putExtra("trip", trip)
            .putExtra("date", serviceDate).putExtra("board", boardSeq);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = getIntent();
        agency = Agency.byId(i.getStringExtra("agency"));
        trip = i.getIntExtra("trip", -1);
        serviceDate = i.getIntExtra("date", 0);
        boardSeq = i.getIntExtra("board", -1);
        destSeq = savedInstanceState != null ? savedInstanceState.getInt("dest", -1) : i.getIntExtra("dest", -1);
        if (agency == null) {
            finish();
            return;
        }
        setHeader("Trip");
        setActions(back(), new Action("Track", R.drawable.ic_notifications, false, this::track));
        refreshIntervalMs = 20_000;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("dest", destSeq);
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
        load(this::buildRows, "This trip is no longer in the schedule.");
    }

    private List<Row> buildRows() {
        ArrayList<Row> rows = new ArrayList<>();
        Db db = Db.get(this, agency);
        Object[] info = db == null ? null : db.tripInfo(trip);
        if (info == null) return rows;
        Db.Route route = db.route((Integer) info[0]);
        String headsign = (String) info[1];
        List<Db.TripStop> stops = db.tripStops(trip, serviceDate);
        long now = now();

        Db.TripStop board = null, dest = null;
        for (Db.TripStop s : stops) {
            if (s.seq == boardSeq) board = s;
            if (s.seq == destSeq) dest = s;
        }
        if (board == null && !stops.isEmpty()) board = stops.get(0);
        Db.TripStop b = board, d = dest;
        int boardIndex = 0, destIndex = stops.size(), nextIndex = -1;
        for (int i = 0; i < stops.size(); i++) {
            Db.TripStop s = stops.get(i);
            if (s == b) boardIndex = i;
            if (s == d) destIndex = i;
            if (nextIndex < 0 && s.dep >= now) nextIndex = i;
        }

        // Summary card: route, direction, and the ride you've picked.
        Row head = new Row();
        head.tone = TONE_MUTED;
        if (route != null) {
            head.badge = route.badge();
            head.badgeColor = MainActivity.routeColor(route);
        }
        head.title = towards(headsign);
        head.titleLines = 2;
        if (b != null && d != null) {
            head.subtitle = clock(this, b.dep, db.zone) + " → " + clock(this, d.arr, db.zone)
                + " · " + (d.arr - b.dep) / 60 + " min ride";
        } else {
            head.subtitle = "Pick the stop where you get off";
        }
        rows.add(head);

        for (int i = 0; i < stops.size(); i++) {
            Db.TripStop s = stops.get(i);
            boolean isBoard = s == b, isDest = s == d, after = i > boardIndex;
            long t = isBoard ? s.dep : s.arr;
            Row r = new Row();
            r.title = s.stop.name;
            r.right = clock(this, t, db.zone);
            if (isBoard || isDest) {
                r.tone = TONE_EMPHASIS;
                r.subtitle = isBoard
                    ? "Board · " + (t >= now + 60 ? "departs in " + until(t, now) : t >= now - 60 ? "departs now" : "departed")
                    : "Get off · " + (t >= now + 60 ? "arrives in " + until(t, now) : t >= now - 60 ? "arriving now" : "arrived");
                r.rightStrong = true;
            } else if (i == nextIndex) {
                r.subtitle = "Next stop";
            } else {
                r.kind = COMPACT;
            }
            if (i == nextIndex && !isBoard && !isDest) r.icon = R.drawable.ic_near_me;
            r.dim = i < boardIndex || i > destIndex || t < now - 60;
            r.onClick = after
                ? () -> { destSeq = s.seq; refresh(); }
                : () -> startActivity(StopActivity.intent(this, agency, s.stop.id, route == null ? -1 : route.id));
            r.onLongClick = () -> startActivity(StopActivity.intent(this, agency, s.stop.id, -1));
            rows.add(r);
        }
        int focus = boardIndex + 1; // +1 for the summary card
        runOnUiThread(() -> {
            setHeader(route == null ? "Trip" : RouteActivity.routeName(route));
            if (firstLoad) {
                firstLoad = false;
                list.post(() -> list.setSelectionFromTop(focus, px(Sk.ITEM_HEIGHT + Sk.ITEM_GAP)));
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
            Object[] info = db == null ? null : db.tripInfo(trip);
            if (info == null) return;
            Db.Route route = db.route((Integer) info[0]);
            Db.TripStop board = null, dest = null;
            List<Db.TripStop> stops = db.tripStops(trip, serviceDate);
            for (Db.TripStop s : stops) {
                if (s.seq == boardSeq) board = s;
                if (s.seq == destSeq) dest = s;
            }
            if (board == null || stops.isEmpty()) return;
            if (dest == null) dest = stops.get(stops.size() - 1);
            long now = now();
            boolean departed = board.dep < now;
            String title = (route == null ? "" : route.badge() + " ") + "to " + info[1];
            String text = departed
                ? "Arrives " + dest.stop.name + " " + clock(this, dest.arr, db.zone)
                : "Leaves " + board.stop.name + " " + clock(this, board.dep, db.zone)
                    + " · arrives " + dest.stop.name + " " + clock(this, dest.arr, db.zone);
            long target = departed ? dest.arr : board.dep;

            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(TRACK_CHANNEL, "Trip countdown",
                NotificationManager.IMPORTANCE_LOW));
            Intent open = intent(this, agency, trip, serviceDate, boardSeq).putExtra("dest", dest.seq)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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
