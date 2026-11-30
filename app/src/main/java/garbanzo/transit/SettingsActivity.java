package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Case colour and layout density (mirroring SideKit's own settings, since SideKit only shares its
 * theme with apps it signs), the LA Metro live key, and About.
 */
public class SettingsActivity extends BaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Settings");
        setActions(back());
    }

    @Override
    protected void refresh() {
        List<Row> rows = new ArrayList<>();
        Row colour = Row.link("Case colour", Sk.CASE_NAMES[Sk.caseIndex(this)], 0, this::pickColour);
        colour.badge = "";
        colour.badgeColor = Sk.accent(this);
        rows.add(colour);
        boolean compact = Sk.compact(this);
        Row layout = Row.link("Compact layout", compact ? "On" : "Off", 0, () -> {
            Sk.prefs(this).edit().putBoolean("compact", !Sk.compact(this)).apply();
            recreate();
        });
        layout.arrow = false;
        rows.add(layout);
        rows.add(Row.link("LA Metro live key", Live.metroKey(this).isEmpty() ? "Not set" : "Set", R.drawable.ic_train,
            () -> startActivity(new Intent(this, KeyActivity.class))));
        rows.add(Row.link("Offline schedules", "Optional", R.drawable.ic_download,
            () -> startActivity(new Intent(this, DataActivity.class))));
        rows.add(Row.link("About", null, 0, this::about));
        setRows(rows, "");
    }

    private void pickColour() {
        List<Row> rows = new ArrayList<>();
        int current = Sk.caseIndex(this);
        for (int i = 0; i < Sk.CASE_COLORS.length; i++) {
            int idx = i;
            Row r = new Row();
            r.badge = "";
            r.badgeColor = Sk.CASE_COLORS[i];
            r.title = Sk.CASE_NAMES[i];
            if (i == current) r.inline = "Current";
            r.onClick = () -> {
                Sk.prefs(this).edit().putInt("case_colour", idx).apply();
                recreate();
            };
            rows.add(r);
        }
        showPage("Case colour", rows);
    }

    private void about() {
        List<Row> rows = new ArrayList<>();
        String version;
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            version = "";
        }
        rows.add(Row.info("SideTransit " + version + "\nLive times: RTA and Foothill Transit (GTFS-Realtime and the "
            + "Foothill tracker), Omnitrans (Umo IQ), LA Metro (Swiftly, with your key). "
            + "Stop lists and offline schedules come from each agency's published GTFS data."));
        rows.add(Row.info("Design follows SideKit (MIT). Icons: Material Symbols (Apache 2.0)."));
        rows.add(Row.info("Inter Display font\n" + readAsset("licenses/Inter-OFL.txt")));
        showPage("About", rows);
    }

    private String readAsset(String path) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getAssets().open(path), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        } catch (Exception e) {
            sb.append("SIL Open Font License 1.1");
        }
        return sb.toString().trim();
    }
}
