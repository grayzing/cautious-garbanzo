package garbanzo.transit;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Enter a Swiftly API key for LA Metro live times. Metro's real-time data is only available from
 * Swiftly with a personal key, so it lives on the phone (never in the app's source).
 */
public class KeyActivity extends BaseActivity {
    private EditText input;
    private String status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        input = new EditText(this);
        input.setHint("Paste Swiftly API key");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(Sk.LABEL));
        input.setTypeface(Sk.regular(this));
        input.setTextColor(Sk.WHITE);
        input.setHintTextColor(Sk.SURFACE_A6);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setBackground(Sk.round(Sk.SURFACE_A3, px(Sk.ITEM_RADIUS)));
        input.setForeground(feedback(Sk.ITEM_RADIUS));
        input.setPadding(px(Sk.ITEM_PADDING), 0, px(Sk.ITEM_PADDING), 0);
        Drawable icon = getDrawable(R.drawable.ic_train).mutate();
        icon.setTint(Sk.SURFACE_A6);
        icon.setBounds(0, 0, px(Sk.ICON), px(Sk.ICON));
        input.setCompoundDrawablesRelative(icon, null, null, null);
        input.setCompoundDrawablePadding(px(Sk.ITEM_CONTENT_GAP));
        input.setText(Live.metroKey(this));
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(px(Sk.PAGE_PADDING), px(Sk.compact(this) ? 10 : 24), px(Sk.PAGE_PADDING), px(Sk.PAGE_PADDING));
        wrap.addView(input, new FrameLayout.LayoutParams(-1, px(Sk.ITEM_HEIGHT)));
        setCustomHeader(wrap);
        setActions(back(), new Action("Save", R.drawable.ic_bookmark, false, this::save));
    }

    @Override
    protected void refresh() {
        List<Row> rows = new ArrayList<>();
        if (status != null) {
            Row s = Row.info(status);
            s.tone = status.startsWith("Key works") ? TONE_EMPHASIS : TONE_MUTED;
            rows.add(s);
        }
        rows.add(Row.info("LA Metro's live arrivals come from Swiftly, which asks each app user for a free API key. "
            + "Request one with Swiftly's form, then paste it above and Save. The key stays on this phone."));
        Row form = Row.link("Open the request form", null, 0, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Live.SWIFTLY_KEY_FORM)));
            } catch (ActivityNotFoundException e) {
                toast("No web browser installed");
            }
        });
        rows.add(form);
        rows.add(Row.info("Without a key, Metro still works with its offline schedule (Settings › Offline schedules)."));
        setRows(rows, "");
    }

    private void save() {
        String key = input.getText().toString().trim();
        Sk.prefs(this).edit().putString("metro_key", key).apply();
        if (key.isEmpty()) {
            status = "Key removed.";
            refresh();
            return;
        }
        status = "Checking key…";
        refresh();
        BG.execute(() -> {
            String result;
            try {
                // Western / Wilshire, a busy Metro bus stop.
                Http.get(Live.SWIFTLY + "lametro/predictions?stop=5775", Map.of("Authorization", key));
                result = "Key works. Metro times are now live.";
            } catch (Http.Status e) {
                result = e.code == 401 || e.code == 403 ? "Swiftly rejected this key (" + e.code + ")."
                    : "Saved, but Swiftly answered " + e.code + ". Try again later.";
            } catch (Exception e) {
                result = "Saved. Couldn't check it now (no connection?).";
            }
            String r = result;
            runOnUiThread(() -> {
                status = r;
                refresh();
            });
        });
    }
}
