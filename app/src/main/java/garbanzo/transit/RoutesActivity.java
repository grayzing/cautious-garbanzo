package garbanzo.transit;

import android.content.Intent;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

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
        setHeader(agency.name, "Routes");
    }

    @Override
    protected void refresh() {
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            Db db = Db.get(this, agency);
            if (db == null) return rows;
            List<Db.Route> routes = db.routes();
            for (Db.Route r : routes) {
                Row row = Row.of(r.title(), r.subtitle(), () -> startActivity(
                    new Intent(this, RouteActivity.class).putExtra("agency", agency.id).putExtra("route", r.id)));
                row.badge = r.badge();
                row.badgeColor = MainActivity.routeColor(r);
                rows.add(row);
            }
            return rows;
        }, "No routes. Download this agency's schedules first.");
    }
}
