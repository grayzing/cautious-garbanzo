package garbanzo.transit;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Optional offline schedules. Live times work without them; a download adds later departures,
 * times along every trip, route stop lists, and use without a connection.
 */
public class DataActivity extends BaseActivity implements ImportService.Listener, Catalog.Listener {
    /** Approximate on-phone size of each full schedule, to help people decide. */
    private static String approxSize(Agency a) {
        switch (a.id) {
            case "rta": return "about 17 MB";
            case "metro": return "about 88 MB";
            case "omni": return "about 7 MB";
            case "foothill": return "about 22 MB";
            case "mts": return "about 40 MB";
            default: return "";
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Offline schedules");
        setActions(back(), new Action("Update", R.drawable.ic_refresh, false, () -> {
            int n = 0;
            for (Agency a : Agency.ALL) {
                if (!a.autoSchedule && Db.file(this, a).exists()) {
                    ImportService.enqueue(this, a);
                    n++;
                }
            }
            if (n == 0) toast("No offline schedules yet");
        }));
        ImportService.addListener(this);
        Catalog.addListener(this);
    }

    @Override
    protected void onDestroy() {
        ImportService.removeListener(this);
        Catalog.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onImportChanged() {
        refresh();
    }

    @Override
    public void onCatalogChanged() {
        refresh();
    }

    @Override
    protected void refresh() {
        ArrayList<Row> rows = new ArrayList<>();
        rows.add(Row.info("Live times work without these. Download an agency's schedule for later departures, "
            + "arrival times along every trip, stops along routes, and use without a connection. "
            + "Rail timetables (Metrolink, Amtrak, Coaster & Sprinter) are small and always included."));
        for (String region : Agency.REGIONS) {
            List<Row> group = new ArrayList<>();
            for (Agency a : Agency.enabled(this, region)) if (!a.autoSchedule) group.add(row(a));
            if (group.isEmpty()) continue;
            rows.add(Row.section(region));
            rows.addAll(group);
        }
        setRows(rows, "");
    }

    private Row row(Agency a) {
        Row r = new Row();
        r.title = a.label();
        r.icon = a.id.equals("metro") ? R.drawable.ic_train : R.drawable.ic_directions_bus;
        boolean installed = Db.file(this, a).exists();
        Db db = Db.get(this, a);
        boolean full = db != null && db.isFull();

        if (ImportService.isRunning(a)) {
            int pct = ImportService.percent();
            String msg = ImportService.message();
            r.subtitle = msg + (pct >= 0 && !msg.contains("%") ? " · " + pct + "%" : "");
            r.progress = Math.max(0, pct);
        } else if (ImportService.isQueued(a)) {
            r.subtitle = "Waiting…";
        } else if (ImportService.error(a) != null) {
            r.subtitle = "Failed: " + ImportService.error(a) + ". Press to retry.";
        } else if (full) {
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat(android.text.format.DateFormat
                .getBestDateTimePattern(java.util.Locale.getDefault(), "MMMd"), java.util.Locale.getDefault());
            long until = db.metaLong("valid_until");
            r.subtitle = "Downloaded " + df.format(new Date(db.metaLong("imported")))
                + (until > 0 ? " · runs to " + df.format(Date.from(Db.fromYmd((int) until)
                    .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant())) : "");
            r.right = (Db.file(this, a).length() >> 20) + " MB";
        } else if (installed) {
            r.subtitle = "Needs re-download after the app update";
        } else {
            r.subtitle = "Live only · download " + approxSize(a);
            r.icon = R.drawable.ic_download;
        }
        r.onClick = () -> menu(a, installed);
        return r;
    }

    private void menu(Agency a, boolean installed) {
        if (ImportService.isRunning(a) || ImportService.isQueued(a)) {
            toast("Already downloading");
            return;
        }
        if (!installed) {
            ImportService.enqueue(this, a);
            return;
        }
        List<Row> rows = new ArrayList<>();
        Row update = Row.link("Update now", null, R.drawable.ic_refresh, () -> {
            ImportService.enqueue(this, a);
            closePage();
        });
        update.arrow = false;
        Row delete = Row.link("Delete", "Frees " + (Db.file(this, a).length() >> 20) + " MB", 0, () -> {
            Db.delete(this, a);
            Catalog.ensureAll(this); // fall back to the live stop list
            closePage();
            refresh();
        });
        delete.arrow = false;
        delete.tone = TONE_DANGER;
        rows.add(Row.info("Live times keep working after deleting."));
        rows.add(update);
        rows.add(delete);
        showPage(a.label(), rows);
    }
}
