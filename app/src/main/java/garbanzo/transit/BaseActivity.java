package garbanzo.transit;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.AlphaAnimation;
import android.view.animation.AnimationSet;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LayoutAnimationController;
import android.view.animation.TranslateAnimation;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A SideKit-style screen: a large title, a list of rounded tiles that fade as they go down, and up
 * to two pill buttons floating at the bottom. Everything is reachable from the keypad D-pad (a
 * white focus ring shows where OK will go) as well as by touch.
 *
 * Menus and confirmations open as an overlay page on the same screen (Back closes it) instead of
 * dialogs, the way SideKit apps move between pages.
 */
abstract class BaseActivity extends Activity {
    static final ExecutorService BG = Executors.newFixedThreadPool(2);
    /** Row entrance animation; screenshot tests switch it off to capture the settled frame. */
    static boolean animations = true;
    /** Loads in flight, so tests can wait for screens to settle. */
    static final java.util.concurrent.atomic.AtomicInteger PENDING = new java.util.concurrent.atomic.AtomicInteger();

    // ---------------------------------------------------------------- model

    static final int STANDARD = 0, COMPACT = 1, CARD = 2, SECTION = 3;
    static final int TONE_PRIMARY = 0, TONE_MUTED = 1, TONE_EMPHASIS = 2, TONE_DANGER = 3;

    /** One list row. */
    static final class Row {
        int kind = STANDARD, tone = TONE_PRIMARY;
        String title, inline, subtitle, right, badge;
        int badgeColor = Sk.SURFACE_A4, icon;
        boolean rightStrong, arrow, dim;
        /** Overrides the trailing text colour (live countdowns are green). */
        int rightColor;
        /** Lines for the title when there is a subtitle (headsigns need 2). */
        int titleLines = 1;
        int progress = -1; // 0..100 draws a progress fill behind the row
        Runnable onClick, onLongClick;

        static Row section(String title) {
            Row r = new Row();
            r.kind = SECTION;
            r.title = title;
            return r;
        }

        /** A row that opens another page: title, optional grey inline value, trailing arrow. */
        static Row link(String title, String inline, int icon, Runnable onClick) {
            Row r = new Row();
            r.title = title;
            r.inline = inline;
            r.icon = icon;
            r.arrow = true;
            r.onClick = onClick;
            return r;
        }

        /** A non-interactive muted card for context ("Stop 1391 · Routes 1, 12"). */
        static Row info(String text) {
            Row r = new Row();
            r.kind = CARD;
            r.tone = TONE_MUTED;
            r.title = text;
            return r;
        }
    }

    /** A pill button in the bottom action bar. */
    static final class Action {
        final String label;
        final int icon;
        final boolean iconAfter;
        final Runnable run;

        Action(String label, int icon, boolean iconAfter, Runnable run) {
            this.label = label;
            this.icon = icon;
            this.iconAfter = iconAfter;
            this.run = run;
        }
    }

    private static final class Page {
        String title = "";
        View customHeader;
        List<Row> rows = new ArrayList<>();
        String empty = "";
        List<Action> actions = new ArrayList<>();
    }

    // ---------------------------------------------------------------- views & state

    protected float u;
    private FrameLayout root;
    private FrameLayout headerSlot;
    private TextView titleView, emptyView;
    protected ListView list;
    private LinearLayout actionBar;
    private final RowAdapter adapter = new RowAdapter();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Page main = new Page();
    private Page overlay;
    private int savedPos, savedTop;
    private boolean resumed, destroyed, animateNext = true;
    private int loadGeneration, bottomInset;
    private int accent;
    /** Row to select (and its offset from the top) once the next rows arrive, or -1. */
    private int pendingFocus = -1, pendingFocusTop;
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
        u = Sk.u(this);
        accent = Sk.accent(this);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        root = new FrameLayout(this);
        root.setBackgroundColor(Sk.SURFACE_A1);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));

        headerSlot = new FrameLayout(this);
        column.addView(headerSlot, new LinearLayout.LayoutParams(-1, -2));
        titleView = text(Sk.TITLE, Sk.WHITE, false);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setAutoSizeTextTypeUniformWithConfiguration(px(34), px(Sk.TITLE), Math.max(1, px(2)),
            TypedValue.COMPLEX_UNIT_PX);
        titleView.setGravity(Gravity.BOTTOM);

        FrameLayout body = new FrameLayout(this);
        column.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        list = new ListView(this);
        list.setAdapter(adapter);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(px(Sk.ITEM_GAP));
        list.setClipToPadding(false);
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setItemsCanFocus(false);
        list.setDrawSelectorOnTop(true);
        list.setSelector(feedback(Sk.ITEM_RADIUS));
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
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {}
            @Override public void onScroll(AbsListView v, int first, int count, int total) {
                applyFade();
            }
        });
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                keepFocusNearTop(pos, v);
                applyFade();
            }
            @Override public void onNothingSelected(AdapterView<?> p) {
                applyFade();
            }
        });
        list.setOnFocusChangeListener((v, has) -> applyFade());
        AnimationSet rise = new AnimationSet(true);
        rise.addAnimation(new AlphaAnimation(0f, 1f));
        rise.addAnimation(new TranslateAnimation(0, 0, px(28), 0));
        rise.setDuration(220);
        rise.setInterpolator(new DecelerateInterpolator());
        if (animations) list.setLayoutAnimation(new LayoutAnimationController(rise, 0.12f));
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));

        emptyView = text(Sk.LABEL, Sk.SURFACE_A6, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(px(40), px(40), px(40), px(140));
        emptyView.setVisibility(View.GONE);
        body.addView(emptyView, new FrameLayout.LayoutParams(-1, -1));

        actionBar = new LinearLayout(this);
        actionBar.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams ab = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(actionBar, ab);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            v.setPadding(bars.left, bars.top, bars.right, 0);
            bottomInset = Math.max(bars.bottom, ime);
            layoutChrome();
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        layoutChrome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        int a = Sk.accent(this);
        if (a != accent) {
            accent = a;
            renderActions(current());
        }
        layoutChrome();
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

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (overlay != null) closePage();
        else super.onBackPressed();
    }

    /** Reload the screen's rows. Called on resume and on the refresh interval. */
    protected abstract void refresh();

    // ---------------------------------------------------------------- API for screens

    protected void setHeader(String title) {
        main.title = title == null ? "" : title;
        if (overlay == null) renderHeader(main);
    }

    /** Replaces the title with a custom view (e.g. the search field). */
    protected void setCustomHeader(View v) {
        main.customHeader = v;
        if (overlay == null) renderHeader(main);
    }

    protected void setActions(Action... actions) {
        main.actions = new ArrayList<>(Arrays.asList(actions));
        if (overlay == null) renderActions(main);
    }

    protected void setRows(List<Row> rows, String emptyText) {
        main.rows = rows;
        main.empty = emptyText;
        if (overlay == null) renderRows(main);
    }

    /** Opens a page over this screen (a menu, picker or confirmation). Back closes it. */
    protected void showPage(String title, List<Row> rows, Action... actions) {
        if (overlay == null) {
            savedPos = list.getFirstVisiblePosition();
            View first = list.getChildAt(0);
            savedTop = first == null ? 0 : first.getTop() - list.getPaddingTop();
        }
        Page p = new Page();
        p.title = title;
        p.rows = rows;
        p.actions = new ArrayList<>(Arrays.asList(actions));
        if (p.actions.isEmpty()) p.actions.add(new Action("Back", R.drawable.ic_arrow_left_alt, false, this::closePage));
        overlay = p;
        animateNext = true;
        renderAll(p);
        list.setSelection(0);
    }

    protected void closePage() {
        if (overlay == null) return;
        overlay = null;
        animateNext = true;
        renderAll(main);
        list.setSelectionFromTop(savedPos, savedTop);
    }

    protected boolean pageOpen() {
        return overlay != null;
    }

    /** Selects {@code position} (offset {@code topPx} from the top) when the next rows are shown. */
    protected void focusAfterLoad(int position, int topPx) {
        pendingFocus = position;
        pendingFocusTop = topPx;
    }

    Action back() {
        return new Action("Back", R.drawable.ic_arrow_left_alt, false, this::finish);
    }

    /** Runs {@code work} off the main thread, then shows its rows (ignoring stale results). */
    protected void load(Callable<List<Row>> work, String emptyText) {
        int gen = ++loadGeneration;
        PENDING.incrementAndGet();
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
                PENDING.decrementAndGet();
                if (!destroyed && gen == loadGeneration) setRows(r, et);
            });
        });
    }

    protected void toast(String msg) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- rendering

    private Page current() {
        return overlay != null ? overlay : main;
    }

    private void renderAll(Page p) {
        renderHeader(p);
        renderActions(p);
        renderRows(p);
    }

    private void layoutChrome() {
        boolean compact = Sk.compact(this);
        int top = compact ? 14 : 30, height = compact ? 75 : 103;
        titleView.setPadding(px(Sk.ITEM_PADDING), 0, px(Sk.ITEM_PADDING), px(height - top - 61));
        ViewGroup.LayoutParams lp = titleView.getLayoutParams();
        if (lp != null) lp.height = px(height);
        int barHeight = compact ? 100 : 112;
        actionBar.setPadding(px(Sk.PAGE_PADDING), 0, px(Sk.PAGE_PADDING), px(Sk.PAGE_PADDING) + bottomInset);
        FrameLayout.LayoutParams ab = (FrameLayout.LayoutParams) actionBar.getLayoutParams();
        ab.height = px(barHeight) + bottomInset;
        actionBar.setLayoutParams(ab);
        boolean bar = actionBar.getChildCount() > 0;
        list.setPadding(px(Sk.PAGE_PADDING), 0, px(Sk.PAGE_PADDING),
            (bar ? px(barHeight) : px(Sk.PAGE_PADDING)) + bottomInset);
        emptyView.setPadding(px(40), px(20), px(40), (bar ? px(barHeight) : 0) + bottomInset);
    }

    private void renderHeader(Page p) {
        headerSlot.removeAllViews();
        if (p.customHeader != null && p == main) {
            if (p.customHeader.getParent() != null) ((ViewGroup) p.customHeader.getParent()).removeView(p.customHeader);
            headerSlot.addView(p.customHeader);
            return;
        }
        titleView.setText(p.title);
        boolean compact = Sk.compact(this);
        headerSlot.addView(titleView, new FrameLayout.LayoutParams(-1, px(compact ? 75 : 103)));
        layoutChrome();
    }

    private void renderActions(Page p) {
        actionBar.removeAllViews();
        for (int i = 0; i < p.actions.size(); i++) {
            Action a = p.actions.get(i);
            // Icon and label centred together inside the pill, as in SideKit's action buttons.
            LinearLayout b = new LinearLayout(this);
            b.setGravity(Gravity.CENTER);
            b.setBackground(Sk.round(accent, px(Sk.ACTION_RADIUS)));
            b.setForeground(feedback(Sk.ACTION_RADIUS));
            b.setFocusable(true);
            b.setClickable(true);
            b.setPadding(px(16), 0, px(16), 0);
            b.setContentDescription(a.label);
            int fg = Sk.on(accent);
            TextView label = text(Sk.BODY, fg, false);
            label.setText(a.label);
            label.setMaxLines(1);
            // Two buttons share 460 units: step the label down rather than clip it.
            float avail = (p.actions.size() > 1 ? 225 : 460) - 32 - (a.icon != 0 ? Sk.ICON + Sk.ITEM_CONTENT_GAP : 0);
            float size = Sk.BODY;
            while (size > 24 && label.getPaint().measureText(a.label) > px(avail)) {
                size -= 2;
                label.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
            }
            ImageView icon = new ImageView(this);
            if (a.icon != 0) {
                icon.setImageResource(a.icon);
                icon.setImageTintList(android.content.res.ColorStateList.valueOf(fg));
            }
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(px(Sk.ICON), px(Sk.ICON));
            if (a.iconAfter) ilp.setMarginStart(px(Sk.ITEM_CONTENT_GAP));
            else ilp.setMarginEnd(px(Sk.ITEM_CONTENT_GAP));
            if (a.icon != 0 && !a.iconAfter) b.addView(icon, ilp);
            b.addView(label);
            if (a.icon != 0 && a.iconAfter) b.addView(icon, ilp);
            b.setOnClickListener(v -> a.run.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0) lp.setMarginStart(px(10));
            lp.topMargin = 0;
            actionBar.addView(b, lp);
        }
        actionBar.setVisibility(p.actions.isEmpty() ? View.GONE : View.VISIBLE);
        layoutChrome();
    }

    private void renderRows(Page p) {
        boolean empty = p.rows.isEmpty();
        emptyView.setText(p.empty);
        emptyView.setVisibility(empty && p.empty != null && !p.empty.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        adapter.rows = p.rows;
        adapter.notifyDataSetChanged();
        if (animateNext && !empty && animations) {
            animateNext = false;
            list.scheduleLayoutAnimation();
        }
        if (pendingFocus >= 0 && pendingFocus < p.rows.size() && p == main) {
            list.setSelectionFromTop(pendingFocus, pendingFocusTop);
            pendingFocus = -1;
        }
        list.post(this::applyFade);
    }

    /**
     * SideKit's list fade: each row down the viewport steps opacity 1.0, 0.8, 0.6 ... (min 0.2), so
     * lower rows recede behind the action bar. The row with keypad focus is always fully visible.
     */
    private void applyFade() {
        int pitch = px(Sk.ITEM_HEIGHT + Sk.ITEM_GAP);
        int first = list.getFirstVisiblePosition();
        boolean keypad = list.hasFocus() && !list.isInTouchMode();
        int selected = list.getSelectedItemPosition();
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            int pos = first + i;
            float offset = child.getTop() - list.getPaddingTop();
            float a = offset <= 0 ? 1f : Math.max(0.2f, 1f - 0.2f * offset / pitch);
            if (keypad && pos == selected) a = 1f;
            Row r = pos < adapter.rows.size() ? adapter.rows.get(pos) : null;
            if (r != null && r.dim) a *= 0.5f;
            child.setAlpha(a);
        }
    }

    /** D-pad: keep the focused row in the top two slots, scrolling a row at a time like a wheel. */
    private void keepFocusNearTop(int pos, View v) {
        if (list.isInTouchMode() || v == null) return;
        int band = px(Sk.ITEM_HEIGHT + Sk.ITEM_GAP);
        if (v.getTop() - list.getPaddingTop() > band) {
            list.smoothScrollToPositionFromTop(pos, band, 120);
        }
    }

    /** Pressed veil + keypad focus ring (white 5-unit ring and a soft 10% lift). */
    Drawable feedback(int radius) {
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(px(radius));
        ring.setColor(0x1AFFFFFF);
        ring.setStroke(px(Sk.FOCUS_RING), Sk.WHITE);
        GradientDrawable pressed = Sk.round(0x1FFFFFFF, px(radius));
        StateListDrawable s = new StateListDrawable();
        s.setEnterFadeDuration(120);
        s.setExitFadeDuration(120);
        s.addState(new int[] {android.R.attr.state_pressed}, pressed);
        s.addState(new int[] {android.R.attr.state_focused}, ring);
        s.addState(new int[] {android.R.attr.state_selected}, ring);
        s.addState(new int[0], new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        return s;
    }

    // ---------------------------------------------------------------- helpers

    int px(float canvasUnits) {
        return Math.round(canvasUnits * u);
    }

    TextView text(float sizeUnits, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizeUnits * u);
        t.setTypeface(medium ? Sk.medium(this) : Sk.regular(this));
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    /**
     * Clock time in the phone's time zone. (GTFS times are relative to the agency's zone, which for
     * Amtrak is New York, so timetable math uses Db.zone but display never does.)
     */
    static String clock(Context c, long epochSec) {
        java.text.DateFormat f = android.text.format.DateFormat.getTimeFormat(c);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(epochSec * 1000));
    }

    /** "Now", "7 min", "1 h 05". */
    static String until(long epochSec, long nowSec) {
        long min = (epochSec - nowSec) / 60;
        if (min <= 0) return "Now";
        if (min < 60) return min + " min";
        return min / 60 + " h " + String.format(java.util.Locale.US, "%02d", min % 60);
    }

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    /** "To Downtown LA", but leave "West to Corona" / "East: Montclair" as published. */
    static String towards(String headsign) {
        if (headsign == null || headsign.isEmpty()) return "";
        String h = headsign.toLowerCase(java.util.Locale.US);
        if (h.matches("^(north|south|east|west|nb|sb|eb|wb|clockwise|counter|cclkws|clkws|loop)\\b.*")
            || h.startsWith("to ")) return headsign;
        return "To " + headsign;
    }

    // ---------------------------------------------------------------- adapter

    private final class RowAdapter extends BaseAdapter {
        List<Row> rows = new ArrayList<>();

        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i).kind == SECTION ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }

        @Override
        public boolean isEnabled(int i) {
            Row r = rows.get(i);
            return r.kind != SECTION && (r.onClick != null || r.onLongClick != null);
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Row r = rows.get(i);
            if (r.kind == SECTION) {
                TextView t = v instanceof TextView ? (TextView) v : text(Sk.SMALL, Sk.SURFACE_A6, false);
                t.setAllCaps(true);
                t.setLetterSpacing(0.02f);
                t.setPadding(px(14), px(i == 0 ? 4 : 16), px(14), px(6));
                t.setText(r.title);
                return t;
            }
            Holder h = v == null ? new Holder() : (Holder) v.getTag();
            h.bind(r);
            return h.tile;
        }
    }

    private final class Holder {
        final LinearLayout tile = new LinearLayout(BaseActivity.this);
        final FrameLayout leading = new FrameLayout(BaseActivity.this);
        final TextView badge = text(Sk.LABEL, Sk.WHITE, true);
        final ImageView icon = new ImageView(BaseActivity.this);
        final TextView title = text(Sk.BODY, Sk.WHITE, false);
        final TextView subtitle = text(Sk.CAPTION, Sk.SURFACE_A6, false);
        final TextView right = text(Sk.LABEL, Sk.SURFACE_A6, false);
        final ImageView arrow = new ImageView(BaseActivity.this);

        Holder() {
            tile.setTag(this);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setLayoutParams(new AbsListView.LayoutParams(-1, -2));

            badge.setGravity(Gravity.CENTER);
            badge.setMaxLines(1);
            badge.setAutoSizeTextTypeUniformWithConfiguration(px(16), px(Sk.LABEL), 1, TypedValue.COMPLEX_UNIT_PX);
            badge.setPadding(px(6), 0, px(6), 0);
            leading.addView(badge, new FrameLayout.LayoutParams(px(Sk.ARTWORK), px(Sk.ARTWORK), Gravity.CENTER));
            leading.addView(icon, new FrameLayout.LayoutParams(px(Sk.ICON), px(Sk.ICON), Gravity.CENTER));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
            llp.setMarginEnd(px(Sk.ITEM_CONTENT_GAP));
            tile.addView(leading, llp);

            LinearLayout mid = new LinearLayout(BaseActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            title.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setMaxLines(2);
            mid.addView(title);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.topMargin = px(4);
            mid.addView(subtitle, slp);
            tile.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));

            right.setGravity(Gravity.END);
            right.setSingleLine(true);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
            rlp.setMarginStart(px(Sk.ITEM_CONTENT_GAP));
            tile.addView(right, rlp);

            arrow.setImageResource(R.drawable.ic_arrow_right_alt);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(px(Sk.ICON), px(Sk.ICON));
            alp.setMarginStart(px(Sk.ITEM_CONTENT_GAP));
            tile.addView(arrow, alp);
        }

        void bind(Row r) {
            int bg = r.tone == TONE_MUTED ? Sk.SURFACE_A2
                : r.tone == TONE_EMPHASIS ? Sk.emphasis(BaseActivity.this)
                : r.tone == TONE_DANGER ? Sk.DANGER_A2 : Sk.SURFACE_A3;
            int fg = Sk.on(bg);
            int fg2 = r.tone == TONE_PRIMARY || r.tone == TONE_MUTED ? Sk.SURFACE_A6 : (fg & 0x00FFFFFF) | 0xD0000000;
            Drawable fill = Sk.round(bg, px(Sk.ITEM_RADIUS));
            if (r.progress >= 0) {
                ClipDrawable bar = new ClipDrawable(Sk.round(Sk.emphasis(BaseActivity.this), px(Sk.ITEM_RADIUS)),
                    Gravity.START, ClipDrawable.HORIZONTAL);
                bar.setLevel(Math.max(400, r.progress * 100));
                bar.setAlpha(150);
                fill = new LayerDrawable(new Drawable[] {fill, bar});
            }
            tile.setBackground(fill);

            boolean compact = r.kind == COMPACT;
            boolean card = r.kind == CARD;
            boolean hasLeading = r.badge != null || r.icon != 0;
            int vpad = card ? 24 : compact ? 8 : 14;
            tile.setPadding(px(r.badge != null ? (compact ? 12 : 18) : Sk.ITEM_PADDING), px(vpad),
                px(Sk.ITEM_PADDING), px(vpad));
            tile.setMinimumHeight(px(card ? Sk.COMPACT_HEIGHT : compact ? Sk.COMPACT_HEIGHT : Sk.ITEM_HEIGHT));

            leading.setVisibility(hasLeading ? View.VISIBLE : View.GONE);
            badge.setVisibility(r.badge != null ? View.VISIBLE : View.GONE);
            icon.setVisibility(r.badge == null && r.icon != 0 ? View.VISIBLE : View.GONE);
            if (r.badge != null) {
                int size = px(compact ? 50 : Sk.ARTWORK);
                ViewGroup.LayoutParams lp = badge.getLayoutParams();
                lp.width = size;
                lp.height = size;
                badge.setLayoutParams(lp);
                badge.setText(r.badge);
                badge.setBackground(Sk.round(r.badgeColor, px(compact ? 18 : Sk.ARTWORK_RADIUS)));
                badge.setTextColor(Sk.on(r.badgeColor));
            } else if (r.icon != 0) {
                icon.setImageResource(r.icon);
                icon.setImageTintList(android.content.res.ColorStateList.valueOf(fg));
            }

            // Title, with SideKit's grey inline secondary text ("Wi-Fi  Network").
            boolean twoLine = r.subtitle != null && !r.subtitle.isEmpty();
            float size = card ? Sk.LABEL : compact ? Sk.LABEL : twoLine ? Sk.BODY_SMALL : Sk.BODY;
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
            title.setMaxLines(card ? 60 : compact ? 1 : twoLine ? r.titleLines : 2);
            SpannableStringBuilder sb = new SpannableStringBuilder(r.title == null ? "" : r.title);
            if (r.inline != null && !r.inline.isEmpty()) {
                int start = sb.length();
                sb.append("  ").append(r.inline);
                sb.setSpan(new ForegroundColorSpan(fg2), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            title.setText(sb);
            title.setTextColor(card ? (r.tone == TONE_MUTED ? 0xFFD0D0D0 : fg) : fg);

            subtitle.setVisibility(twoLine ? View.VISIBLE : View.GONE);
            subtitle.setText(r.subtitle);
            subtitle.setTextColor(fg2);

            right.setVisibility(r.right == null ? View.GONE : View.VISIBLE);
            right.setText(r.right);
            right.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(r.rightStrong ? Sk.BODY_SMALL : compact ? Sk.SMALL : Sk.LABEL));
            right.setTypeface(r.rightStrong ? Sk.medium(BaseActivity.this) : Sk.regular(BaseActivity.this));
            right.setTextColor(r.rightColor != 0 ? r.rightColor : r.rightStrong ? fg : fg2);

            arrow.setVisibility(r.arrow ? View.VISIBLE : View.GONE);
            arrow.setImageTintList(android.content.res.ColorStateList.valueOf(fg));
        }
    }
}
