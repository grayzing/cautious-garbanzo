package garbanzo.transit;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;

/**
 * Design tokens matching the SideKit design system (github.com/HarlenPostill/Sidekit), so the app
 * looks at home next to SideKit and Sidetrack on the Sidephone.
 *
 * Sizes are in canvas units: 1 unit = 1 px of the Sidephone's 480 x 640 screen, the same units
 * the SideKit Figma tokens use. {@link #u} scales them to the actual display.
 */
final class Sk {
    // Colours (SideKit `Color/` tokens)
    static final int SURFACE_A1 = 0xFF121212; // page background
    static final int SURFACE_A2 = 0xFF282828; // muted item
    static final int SURFACE_A3 = 0xFF3F3F3F; // item
    static final int SURFACE_A4 = 0xFF575757;
    static final int SURFACE_A6 = 0xFF8B8B8B; // secondary text
    static final int SUCCESS_A1 = 0xFF22946E;
    static final int DANGER_A2 = 0xFFD94A4A;
    static final int WHITE = 0xFFFFFFFF;

    // Spacing (canvas units)
    static final int PAGE_PADDING = 10;
    static final int ITEM_GAP = 3;
    static final int ITEM_PADDING = 30;
    static final int ITEM_CONTENT_GAP = 14;
    static final int ITEM_HEIGHT = 104;
    static final int COMPACT_HEIGHT = 74;
    static final int ITEM_RADIUS = 36;
    static final int ACTION_RADIUS = 48;
    static final int ARTWORK = 68;
    static final int ARTWORK_RADIUS = 24;
    static final int ICON = 40;
    static final int FOCUS_RING = 5;

    // Type scale (Inter Display)
    static final int TITLE = 50;
    static final int BODY = 36;
    static final int BODY_SMALL = 32;
    static final int LABEL = 30;
    static final int CAPTION = 28;
    static final int SMALL = 24;

    /** SideKit's default blue followed by the Sidephone case colours SideKit offers. */
    static final String[] CASE_NAMES = {"Sidekit blue", "Lime", "Orange", "Blue", "Pink", "Sage", "Lavender"};
    static final int[] CASE_COLORS = {0xFF2C65E0, 0xFFA2F49F, 0xFFF68A02, 0xFF82C7F3, 0xFFF575D1, 0xFF90C190, 0xFFAE99D1};

    private static Typeface regular, medium;

    private Sk() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static int caseIndex(Context c) {
        int i = prefs(c).getInt("case_colour", 0);
        return i >= 0 && i < CASE_COLORS.length ? i : 0;
    }

    /** Action colour (follows the case colour, like SideKit's primary). */
    static int accent(Context c) {
        return CASE_COLORS[caseIndex(c)];
    }

    /** Content emphasis (next stop, your boarding stop). Green, or teal when the case is green. */
    static int emphasis(Context c) {
        int i = caseIndex(c);
        return i == 1 || i == 5 ? 0xFF0E7070 : SUCCESS_A1;
    }

    /** Live-data text colour: SideKit's light success green (teal on green cases). */
    static int live(Context c) {
        int i = caseIndex(c);
        return i == 1 || i == 5 ? 0xFF6FD3D3 : 0xFF47D5A6;
    }

    static boolean compact(Context c) {
        return prefs(c).getBoolean("compact", false);
    }

    /** Black or white, whichever reads on {@code bg}. */
    static int on(int bg) {
        return Color.luminance(bg) > 0.3f ? 0xFF000000 : WHITE;
    }

    /** Pixels per canvas unit. */
    static float u(Context c) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        int w = Math.min(m.widthPixels, m.heightPixels);
        int h = Math.max(m.widthPixels, m.heightPixels);
        return Math.min(w, h * 0.75f) / 480f;
    }

    static Typeface regular(Context c) {
        if (regular == null) regular = c.getResources().getFont(R.font.inter_display_regular);
        return regular;
    }

    static Typeface medium(Context c) {
        if (medium == null) medium = c.getResources().getFont(R.font.inter_display_medium);
        return medium;
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** Route colours that would vanish on a dark tile (RTA publishes black) fall back to grey. */
    static int routeColor(int color) {
        if (color == 0 || Color.luminance(color) < 0.02f) return SURFACE_A4;
        return color;
    }
}
