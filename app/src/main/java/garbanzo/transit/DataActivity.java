package garbanzo.transit;

import android.app.AlertDialog;
import android.os.Bundle;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Download, update and delete each agency's offline schedules. */
public class DataActivity extends BaseActivity implements ImportService.Listener {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Schedules", "Stored on the phone; works offline. Update when agencies change service.");
        addAction("Update all", () -> {
            int n = 0;
            for (Agency a : Agency.ALL) {
                if (Db.file(this, a).exists()) {
                    ImportService.enqueue(this, a);
                    n++;
                }
            }
            if (n == 0) toast("Nothing downloaded yet");
        });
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
        for (Agency a : Agency.ALL) rows.add(row(a));
        setRows(rows, "");
    }

    private Row row(Agency a) {
        Row r = new Row();
        r.title = a.name;
        r.badge = a.shortName.substring(0, Math.min(4, a.shortName.length()));
        r.badgeColor = 0xFF607D8B;
        boolean installed = Db.file(this, a).exists();
        Db db = installed ? Db.get(this, a) : null;
        if (installed) r.right = (Db.file(this, a).length() >> 20) + " MB";

        if (ImportService.isRunning(a)) {
            int pct = ImportService.percent();
            r.subtitle = ImportService.message() + (pct >= 0 && !ImportService.message().contains("%") ? " " + pct + "%" : "");
            r.highlight = true;
        } else if (ImportService.isQueued(a)) {
            r.subtitle = "Waiting…";
        } else if (ImportService.error(a) != null) {
            r.subtitle = "Failed: " + ImportService.error(a) + ". Tap to retry.";
        } else if (db != null) {
            DateFormat df = DateFormat.getDateInstance(DateFormat.MEDIUM);
            String s = "Updated " + df.format(new Date(db.metaLong("imported")));
            long until = db.metaLong("valid_until");
            if (until > 0) s += " · service through " + df.format(Date.from(
                Db.fromYmd((int) until).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()));
            r.subtitle = s;
        } else if (installed) {
            r.subtitle = "Needs re-download (app was updated)";
        } else {
            r.subtitle = "Not downloaded · tap to download" + (a.feedUrls.length > 1 ? " (large: bus + rail)" : "");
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
        List<String> items = new ArrayList<>();
        items.add("Update now");
        items.add("Delete");
        new AlertDialog.Builder(this)
            .setTitle(a.name)
            .setItems(items.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    ImportService.enqueue(this, a);
                } else {
                    Db.delete(this, a);
                    refresh();
                }
            })
            .show();
    }
}
