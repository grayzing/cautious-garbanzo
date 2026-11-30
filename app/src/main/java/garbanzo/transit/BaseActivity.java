package garbanzo.transit;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Every screen is a header (title, subtitle, action buttons) above one list of rows.
 * Lists and buttons are focusable, so everything works from the Sidephone keypad's
 * D-pad as well as the touchscreen.
 */
abstract class BaseActivity extends Activity {
    static final ExecutorService BG = Executors.newFixedThreadPool(2);
    static final int ACCENT = 0xFF1F6F5C;

    /** One list row. */
    static final class Row {
        String badge, title, subtitle, right;
        int badgeColor = ACCENT;
        boolean section, dim, highlight;
        Runnable onClick, onLongClick;

        static Row section(String title) {
            Row r = new Row();
            r.section = true;
            r.title = title;
            return r;
        }

        static Row of(String title, String subtitle, Runnable onClick) {
            Row r = new Row();
            r.title = title;
            r.subtitle = subtitle;
            r.onClick = onClick;
            return r;
        }
    }

    protected LinearLayout root;
    protected TextView titleView, subtitleView, emptyView;
    protected LinearLayout actions;
    protected ListView list;
    private final RowAdapter adapter = new RowAdapter();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean resumed, destroyed;
    private int loadGeneration;
    /** If > 0, {@link #refresh()} runs on this interval while the screen is visible. */
    protected long refreshIntervalMs;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            refresh();
            if (refreshIntervalMs > 0) handler.postDelayed(this, refreshIntervalMs);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(12), dp(8), dp(12), dp(4));
        titleView = text(19, true);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView = text(13, false);
        subtitleView.setAlpha(0.75f);
        subtitleView.setVisibility(View.GONE);
        header.addView(titleView);
        header.addView(subtitleView);
        root.addView(header);

        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        actions = new LinearLayout(this);
        actions.setPadding(dp(4), 0, dp(4), 0);
        scroller.addView(actions);
        scroller.setVisibility(View.GONE);
        root.addView(scroller);

        View divider = new View(this);
        divider.setBackgroundColor(0x33808080);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        list = new ListView(this);
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setItemsCanFocus(false);
        list.setOnItemClickListener((p, v, pos, id) -> {
            Row r = adapter.rows.get(pos);
            if (r.onClick != null) r.onClick.run();
        });
        list.setOnItemLongClickListener((AdapterView<?> p, View v, int pos, long id) -> {
            Row r = adapter.rows.get(pos);
            if (r.onLongClick == null) return false;
            r.onLongClick.run();
            return true;
        });
        emptyView = text(15, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyView.setAlpha(0.7f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        root.addView(list, lp);
        root.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        emptyView.setVisibility(View.GONE);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        handler.removeCallbacks(tick);
        tick.run();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    /** Reload the screen's rows. Called on resume and on the refresh interval. */
    protected abstract void refresh();

    // ---------------------------------------------------------------- helpers for subclasses

    protected void setHeader(String title, String subtitle) {
        titleView.setText(title);
        subtitleView.setText(subtitle);
        subtitleView.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
    }

    protected Button addAction(String label, Runnable onClick) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setTextColor(ACCENT_TEXT(this));
        b.setOnClickListener(v -> onClick.run());
        actions.addView(b);
        ((View) actions.getParent()).setVisibility(View.VISIBLE);
        return b;
    }

    protected void setRows(List<Row> rows, String emptyText) {
        adapter.rows = rows;
        adapter.notifyDataSetChanged();
        boolean empty = rows.isEmpty();
        emptyView.setText(emptyText);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        list.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** Runs {@code work} off the main thread, then shows its rows (ignoring stale results). */
    protected void load(Callable<List<Row>> work, String emptyText) {
        int gen = ++loadGeneration;
        BG.execute(() -> {
            List<Row> rows;
            String empty = emptyText;
            try {
                rows = work.call();
            } catch (Exception e) {
                rows = new ArrayList<>();
                empty = "Couldn't load: " + e.getMessage();
            }
            List<Row> r = rows;
            String et = empty;
            runOnUiThread(() -> {
                if (!destroyed && gen == loadGeneration) setRows(r, et);
            });
        });
    }

    protected void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    TextView text(float sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static int ACCENT_TEXT(Context c) {
        boolean night = (c.getResources().getConfiguration().uiMode
            & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return night ? 0xFF7FD1BC : ACCENT;
    }

    // ---------------------------------------------------------------- time formatting

    static String clock(Context c, long epochSec, ZoneId zone) {
        java.text.DateFormat f = android.text.format.DateFormat.getTimeFormat(c);
        f.setTimeZone(TimeZone.getTimeZone(zone));
        return f.format(new Date(epochSec * 1000));
    }

    /** "now", "7 min", "1 h 05". */
    static String until(long epochSec, long nowSec) {
        long min = (epochSec - nowSec) / 60;
        if (min <= 0) return "now";
        if (min < 60) return min + " min";
        return min / 60 + " h " + String.format(java.util.Locale.US, "%02d", min % 60);
    }

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    // ---------------------------------------------------------------- adapter

    private final class RowAdapter extends BaseAdapter {
        List<Row> rows = new ArrayList<>();

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int i) {
            return rows.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int i) {
            return rows.get(i).section ? 0 : 1;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int i) {
            Row r = rows.get(i);
            return !r.section && (r.onClick != null || r.onLongClick != null);
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Row r = rows.get(i);
            if (r.section) {
                TextView t = v instanceof TextView ? (TextView) v : text(12, true);
                t.setPadding(dp(12), dp(12), dp(12), dp(2));
                t.setAllCaps(true);
                t.setTextColor(ACCENT_TEXT(BaseActivity.this));
                t.setText(r.title);
                return t;
            }
            Holder h = v == null ? new Holder() : (Holder) v.getTag();
            h.badge.setVisibility(r.badge == null ? View.GONE : View.VISIBLE);
            if (r.badge != null) {
                h.badge.setText(r.badge);
                GradientDrawable bg = (GradientDrawable) h.badge.getBackground();
                bg.setColor(r.badgeColor);
                h.badge.setTextColor(luminance(r.badgeColor) > 0.6 ? Color.BLACK : Color.WHITE);
            }
            h.title.setText(r.title);
            h.subtitle.setText(r.subtitle);
            h.subtitle.setVisibility(r.subtitle == null || r.subtitle.isEmpty() ? View.GONE : View.VISIBLE);
            h.right.setText(r.right);
            h.right.setVisibility(r.right == null ? View.GONE : View.VISIBLE);
            h.row.setAlpha(r.dim ? 0.45f : 1f);
            h.title.setTypeface(r.highlight ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            h.row.setBackgroundColor(r.highlight ? 0x221F6F5C : Color.TRANSPARENT);
            return h.row;
        }
    }

    static double luminance(int c) {
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
    }

    private final class Holder {
        final LinearLayout row = new LinearLayout(BaseActivity.this);
        final TextView badge = text(14, true), title = text(16, false), subtitle = text(13, false),
            right = text(15, true);

        Holder() {
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(7), dp(12), dp(7));
            row.setMinimumHeight(dp(52));
            row.setTag(this);

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(5));
            badge.setBackground(bg);
            badge.setGravity(Gravity.CENTER);
            badge.setMinWidth(dp(38));
            badge.setMaxWidth(dp(64));
            badge.setSingleLine(true);
            badge.setEllipsize(TextUtils.TruncateAt.END);
            badge.setPadding(dp(5), dp(3), dp(5), dp(3));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMarginEnd(dp(10));
            row.addView(badge, blp);

            LinearLayout mid = new LinearLayout(BaseActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setMaxLines(2);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setAlpha(0.7f);
            mid.addView(title);
            mid.addView(subtitle);
            row.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            right.setGravity(Gravity.END);
            right.setPadding(dp(8), 0, 0, 0);
            row.addView(right);
        }
    }
}
