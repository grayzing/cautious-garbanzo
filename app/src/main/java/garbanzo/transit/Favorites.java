package garbanzo.transit;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Saved stops, optionally limited to one route. Stored by GTFS id (not the database's internal
 * integer ids) so they survive schedule updates.
 */
final class Favorites {
    static final class Fav {
        final String agency, stopGid, routeGid; // routeGid is "" for all routes

        Fav(String agency, String stopGid, String routeGid) {
            this.agency = agency;
            this.stopGid = stopGid;
            this.routeGid = routeGid;
        }

        String key() {
            return agency + "|" + stopGid + "|" + routeGid;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("favorites", Context.MODE_PRIVATE);
    }

    static List<Fav> all(Context c) {
        ArrayList<Fav> out = new ArrayList<>();
        String s = prefs(c).getString("list", "");
        for (String line : s.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length == 3) out.add(new Fav(p[0], p[1], p[2]));
        }
        return out;
    }

    static boolean contains(Context c, Fav f) {
        for (Fav x : all(c)) if (x.key().equals(f.key())) return true;
        return false;
    }

    static void add(Context c, Fav f) {
        if (contains(c, f)) return;
        List<Fav> list = all(c);
        list.add(f);
        save(c, list);
    }

    static void remove(Context c, Fav f) {
        List<Fav> list = all(c);
        list.removeIf(x -> x.key().equals(f.key()));
        save(c, list);
    }

    private static void save(Context c, List<Fav> list) {
        StringBuilder sb = new StringBuilder();
        for (Fav f : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(f.key());
        }
        prefs(c).edit().putString("list", sb.toString()).apply();
    }
}
