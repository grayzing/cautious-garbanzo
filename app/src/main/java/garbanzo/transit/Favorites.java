package garbanzo.transit;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Saved stops, optionally limited to one route. Stored by GTFS id plus the public stop number, so
 * they survive schedule updates and switching between live mode and the offline schedule (whose
 * internal stop ids can differ, e.g. Foothill).
 */
final class Favorites {
    static final class Fav {
        final String agency, stopGid, routeGid, code; // routeGid is "" for all routes

        Fav(String agency, String stopGid, String routeGid, String code) {
            this.agency = agency;
            this.stopGid = stopGid;
            this.routeGid = routeGid;
            this.code = code == null ? "" : code;
        }

        static Fav of(Agency a, Db.Stop stop, Db.Route route) {
            return new Fav(a.id, stop.gid, route == null ? "" : route.gid, stop.code);
        }

        String key() {
            return agency + "|" + stopGid + "|" + routeGid + "|" + code;
        }

        boolean same(Fav o) {
            return agency.equals(o.agency) && routeGid.equals(o.routeGid)
                && (stopGid.equals(o.stopGid) || (!code.isEmpty() && code.equals(o.code)));
        }

        /** The saved stop in the agency's current data (by id, else by stop number). */
        Db.Stop resolve(Db db) {
            Db.Stop s = db.stopByGid(stopGid);
            return s != null ? s : db.stopByCode(code);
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
            if (p.length >= 3) out.add(new Fav(p[0], p[1], p[2], p.length > 3 ? p[3] : ""));
        }
        return out;
    }

    static boolean contains(Context c, Fav f) {
        for (Fav x : all(c)) if (x.same(f)) return true;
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
        list.removeIf(x -> x.same(f));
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
