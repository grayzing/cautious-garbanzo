package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

/** Every line, one level up: agencies grouped by region (Los Angeles, Inland Empire, San Diego, rail). */
public class BrowseActivity extends BaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Lines");
        setActions(back(), new Action("Search", R.drawable.ic_search, false,
            () -> startActivity(new Intent(this, SearchActivity.class))));
    }

    @Override
    protected void refresh() {
        load(() -> {
            List<Row> rows = new ArrayList<>();
            for (String region : Agency.REGIONS) {
                List<Row> group = new ArrayList<>();
                for (Agency a : Agency.enabled(this, region)) {
                    Db db = Db.get(this, a);
                    Row r = Row.link(a.label(), null, a.rail ? R.drawable.ic_train : R.drawable.ic_directions_bus,
                        () -> startActivity(new Intent(this, RoutesActivity.class).putExtra("agency", a.id)));
                    if (db == null) {
                        r.subtitle = Catalog.isBusy(a) ? "Loading…" : "Not loaded";
                        r.dim = true;
                    } else {
                        int n = db.routes().size();
                        r.subtitle = n + (n == 1 ? " line" : " lines");
                    }
                    group.add(r);
                }
                if (group.isEmpty()) continue;
                rows.add(Row.section(region));
                rows.addAll(group);
            }
            if (rows.isEmpty()) rows.add(Row.info("All agencies are turned off. Turn some on in Settings › Agencies."));
            return rows;
        }, "");
    }
}
