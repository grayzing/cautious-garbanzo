package garbanzo.transit;

import android.os.Bundle;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Download, update and delete each agency's offline schedules. */
public class DataActivity extends BaseActivity implements ImportService.Listener {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Schedules");
        setActions(back(), new Action("Update", R.drawable.ic_refresh, false, () -> {
            int n = 0;
            for (Agency a : Agency.ALL) {
                if (Db.file(this, a).exists()) {
                    ImportService.enqueue(this, a);
                    n++;
                }
            }
            if (n == 0) toast("Download an agency first");
        }));
        ImportService.addListener(this);
    }

    @Override
    protected void onDestroy() {
        ImportService.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onImportChanged() {
        refresh();
    }

    @Override
    protected void refresh() {
        ArrayList<Row> rows = new ArrayList<>();
        rows.add(Row.info("Stored on the phone, so times work offline. Update when agencies change service."));
        for (Agency a : Agency.ALL) rows.add(row(a));
        setRows(rows, "");
    }

    private Row row(Agency a) {
        Row r = new Row();
        r.title = a.label();
        r.icon = a.id.equals("metro") ? R.drawable.ic_train : R.drawable.ic_directions_bus;
        boolean installed = Db.file(this, a).exists();
        Db db = installed ? Db.get(this, a) : null;

        if (ImportService.isRunning(a)) {
            int pct = ImportService.percent();
            String msg = ImportService.message();
            r.subtitle = msg + (pct >= 0 && !msg.contains("%") ? " · " + pct + "%" : "");
            r.progress = Math.max(0, pct);
        } else if (ImportService.isQueued(a)) {
            r.subtitle = "Waiting…";
        } else if (ImportService.error(a) != null) {
            r.subtitle = "Failed: " + ImportService.error(a) + ". Press to retry.";
        } else if (db != null) {
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat(android.text.format.DateFormat
                .getBestDateTimePattern(java.util.Locale.getDefault(), "MMMd"), java.util.Locale.getDefault());
            long until = db.metaLong("valid_until");
            r.subtitle = "Updated " + df.format(new Date(db.metaLong("imported")))
                + (until > 0 ? " · runs to " + df.format(Date.from(Db.fromYmd((int) until)
                    .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant())) : "");
            r.right = (Db.file(this, a).length() >> 20) + " MB";
        } else if (installed) {
            r.subtitle = "Needs re-download after the app update";
        } else {
            r.subtitle = "Not downloaded" + (a.feedUrls.length > 1 ? " · bus + rail, largest" : "");
            r.icon = R.drawable.ic_download;
        }
        r.onClick = () -> menu(a, installed);
        return r;
    }

    private void menu(Agency a, boolean installed) {
        if (ImportService.isRunning(a) || ImportService.isQueued(a)) {
            toast("Already updating");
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
            closePage();
            refresh();
        });
        delete.arrow = false;
        delete.tone = TONE_DANGER;
        rows.add(update);
        rows.add(delete);
        showPage(a.label(), rows);
    }
}
