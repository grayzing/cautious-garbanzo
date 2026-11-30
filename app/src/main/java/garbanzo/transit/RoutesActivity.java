package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.util.ArrayList;

/** All routes of one agency. */
public class RoutesActivity extends BaseActivity {
    private Agency agency;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        agency = Agency.byId(getIntent().getStringExtra("agency"));
        if (agency == null) {
            finish();
            return;
        }
        setHeader(agency.shortName.equals("RTA") ? "RTA" : agency.label());
        setActions(back(), new Action("Search", R.drawable.ic_search, false,
            () -> startActivity(new Intent(this, SearchActivity.class))));
    }

    @Override
    protected void refresh() {
        if (agency == null) return;
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            if (db == null) return rows;
            for (Db.Route r : db.routes()) {
                Row row = new Row();
                row.title = r.title();
                row.subtitle = r.subtitle();
                row.badge = r.badge();
                row.badgeColor = MainActivity.routeColor(r);
                row.onClick = () -> startActivity(
                    new Intent(this, RouteActivity.class).putExtra("agency", agency.id).putExtra("route", r.id));
                rows.add(row);
            }
            return rows;
        }, "No routes. Download this agency's schedules first.");
    }
}
