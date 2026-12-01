package garbanzo.transit;

import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;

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
        // SideKit-style text field: a 104-high rounded tile in place of the title.
        input = new EditText(this);
        input.setHint("Stop name or number");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(Sk.BODY_SMALL));
        input.setTypeface(Sk.regular(this));
        input.setTextColor(Sk.WHITE);
        input.setHintTextColor(Sk.SURFACE_A6);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setBackground(Sk.round(Sk.SURFACE_A3, px(Sk.ITEM_RADIUS)));
        input.setForeground(feedback(Sk.ITEM_RADIUS));
        input.setPadding(px(Sk.ITEM_PADDING), 0, px(Sk.ITEM_PADDING), 0);
        Drawable icon = getDrawable(R.drawable.ic_search).mutate();
        icon.setTint(Sk.SURFACE_A6);
        icon.setBounds(0, 0, px(Sk.ICON), px(Sk.ICON));
        input.setCompoundDrawablesRelative(icon, null, null, null);
        input.setCompoundDrawablePadding(px(Sk.ITEM_CONTENT_GAP));
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(px(Sk.PAGE_PADDING), px(Sk.compact(this) ? 10 : 24), px(Sk.PAGE_PADDING), px(Sk.PAGE_PADDING));
        wrap.addView(input, new FrameLayout.LayoutParams(-1, px(Sk.ITEM_HEIGHT)));
        setCustomHeader(wrap);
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
            if (dbs.isEmpty()) {
                Catalog.ensureAll(this);
                rows.add(Row.info(Catalog.anyBusy() ? "Stop lists are still downloading. Try again in a moment."
                    : "No stop lists yet. Check your connection."));
                return rows;
            }
            for (Db db : dbs) {
                List<Db.Stop> stops = db.searchStops(q, dbs.size() > 3 ? 12 : 40);
                if (stops.isEmpty()) continue;
                if (dbs.size() > 1) rows.add(Row.section(db.agency.label()));
                for (Db.Stop s : stops) rows.add(stopRow(this, db, s, null, false));
            }
            return rows;
        }, "No matching stops.");
    }

    /** Shared row for a stop: name, then stop number and routes served; optional agency and distance. */
    static Row stopRow(BaseActivity a, Db db, Db.Stop s, String distance, boolean showAgency) {
        StringBuilder sub = new StringBuilder();
        if (showAgency) sub.append(db.agency.shortName);
        if (!s.code.isEmpty()) sub.append(sub.length() > 0 ? " · " : "").append("Stop ").append(s.code);
        List<Db.Route> rs = db.routesAtStop(s.id);
        for (int i = 0; i < rs.size(); i++) {
            sub.append(i == 0 ? (sub.length() > 0 ? " · " : "") : ", ").append(rs.get(i).badge());
        }
        Row r = new Row();
        r.title = s.name;
        r.subtitle = sub.toString();
        r.right = distance;
        r.onClick = () -> a.startActivity(StopActivity.intent(a, db.agency, s.id, -1));
        return r;
    }
}
