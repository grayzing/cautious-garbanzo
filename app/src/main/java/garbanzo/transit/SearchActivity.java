package garbanzo.transit;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/** Find stops by name words ("univ canyon") or stop number across all downloaded agencies. */
public class SearchActivity extends BaseActivity {
    private EditText input;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable search = this::refresh;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHeader("Search stops", null);
        input = new EditText(this);
        input.setHint("Stop name or number");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, dp(8), dp(4));
        root.addView(input, 1, lp);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                handler.removeCallbacks(search);
                handler.postDelayed(search, 250);
            }
        });
        input.requestFocus();
    }

    @Override
    protected void refresh() {
        String q = input.getText().toString().trim();
        if (q.length() < 2) {
            setRows(new ArrayList<>(), "Type at least 2 letters, or a stop number.");
            return;
        }
        load(() -> {
            ArrayList<Row> rows = new ArrayList<>();
            List<Db> dbs = Db.installed(this);
            for (Db db : dbs) {
                List<Db.Stop> stops = db.searchStops(q, 40);
                if (stops.isEmpty()) continue;
                if (dbs.size() > 1) rows.add(Row.section(db.agency.name));
                for (Db.Stop s : stops) rows.add(stopRow(this, db, s, null));
            }
            return rows;
        }, "No matching stops.");
    }

    /** Shared row for a stop: name, stop number, routes served, optional distance. */
    static Row stopRow(BaseActivity a, Db db, Db.Stop s, String prefix) {
        StringBuilder sub = new StringBuilder();
        if (prefix != null) sub.append(prefix).append(" · ");
        if (!s.code.isEmpty()) sub.append("Stop ").append(s.code).append(" · ");
        List<Db.Route> rs = db.routesAtStop(s.id);
        for (int i = 0; i < rs.size(); i++) sub.append(i > 0 ? ", " : "").append(rs.get(i).badge());
        Row r = Row.of(s.name, sub.toString(), () -> a.startActivity(StopActivity.intent(a, db.agency, s.id, -1)));
        r.badge = db.agency.shortName.substring(0, Math.min(4, db.agency.shortName.length()));
        r.badgeColor = 0xFF607D8B;
        return r;
    }
}
