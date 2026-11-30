package garbanzo.transit;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;

/**
 * Runs schedule downloads/imports one at a time in the foreground, so a long LA Metro import
 * keeps going if the user leaves the app or the screen turns off.
 */
public class ImportService extends Service {
    interface Listener {
        void onImportChanged();
    }

    private static final String CHANNEL = "import";
    private static final int NOTIFICATION_ID = 1;
    private static final Object LOCK = new Object();
    private static final LinkedHashSet<String> QUEUE = new LinkedHashSet<>();
    private static final ArrayList<Listener> LISTENERS = new ArrayList<>();
    private static final HashMap<String, String> ERRORS = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile String current;
    private static volatile String currentMessage = "";
    private static volatile int currentPercent = -1;
    private static boolean running;
    private static int lastStartId;

    private long lastNotify;

    // ---------------------------------------------------------------- static API for activities

    static void enqueue(Context c, Agency a) {
        synchronized (LOCK) {
            if (a.id.equals(current)) return;
            QUEUE.add(a.id);
            ERRORS.remove(a.id);
        }
        c.startForegroundService(new Intent(c, ImportService.class));
        fire();
    }

    static boolean isQueued(Agency a) {
        synchronized (LOCK) {
            return QUEUE.contains(a.id);
        }
    }

    static boolean isRunning(Agency a) {
        return a.id.equals(current);
    }

    static String message() {
        return currentMessage;
    }

    static int percent() {
        return currentPercent;
    }

    static String error(Agency a) {
        synchronized (LOCK) {
            return ERRORS.get(a.id);
        }
    }

    static void addListener(Listener l) {
        LISTENERS.add(l);
    }

    static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    private static void fire() {
        MAIN.post(() -> {
            for (Listener l : new ArrayList<>(LISTENERS)) l.onImportChanged();
        });
    }

    // ---------------------------------------------------------------- service

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Schedule downloads",
            NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, notification("Preparing…", -1),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        synchronized (LOCK) {
            lastStartId = startId;
            if (!running) {
                running = true;
                new Thread(this::work, "gtfs-import").start();
            }
        }
        return START_NOT_STICKY;
    }

    private void work() {
        PowerManager.WakeLock wake = getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SideTransit:import");
        wake.acquire(60 * 60 * 1000L);
        try {
            while (true) {
                Agency agency;
                synchronized (LOCK) {
                    String id = QUEUE.isEmpty() ? null : QUEUE.iterator().next();
                    if (id == null) {
                        running = false;
                        current = null;
                        int stopId = lastStartId;
                        MAIN.post(() -> stopSelfResult(stopId));
                        break;
                    }
                    QUEUE.remove(id);
                    current = id;
                    agency = Agency.byId(id);
                }
                currentMessage = "Starting…";
                currentPercent = -1;
                fire();
                try {
                    Importer.run(this, agency, (msg, pct) -> {
                        currentMessage = msg;
                        currentPercent = pct;
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastNotify > 400) {
                            lastNotify = now;
                            getSystemService(NotificationManager.class)
                                .notify(NOTIFICATION_ID, notification(agency.name + ": " + msg, pct));
                            fire();
                        }
                    });
                } catch (Throwable t) {
                    String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    if (t instanceof java.net.UnknownHostException) msg = "No internet connection";
                    synchronized (LOCK) {
                        ERRORS.put(agency.id, msg);
                    }
                }
                current = null;
                fire();
            }
        } finally {
            if (wake.isHeld()) wake.release();
            fire();
        }
    }

    private Notification notification(String text, int pct) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, DataActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Updating schedules")
            .setContentText(text)
            .setProgress(100, Math.max(pct, 0), pct < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
