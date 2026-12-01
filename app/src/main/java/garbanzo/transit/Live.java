package garbanzo.transit;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Live arrivals from each agency's real-time service (see {@link Agency.Live}), merged with the
 * timetable when one is installed.
 *
 * - GTFS-Realtime trip updates: RTA (open), MTS, Metrolink, Coaster & Sprinter (built-in keys);
 *   one shared feed per agency, cached 30 s
 * - Foothill: its tracker's (Availtec) departures for a stop
 * - Omnitrans: Umo IQ (NextBus) predictions for a stop
 * - LA Metro: Swiftly predictions for a stop (built-in key)
 * - Amtrak: Amtraker, a free community API over Amtrak's own train tracker
 */
final class Live {
    static final String RTA_RT = "https://rtabus.com/gtfsrt/trips";
    /** Foothill's GTFS-Realtime feed (~450 KB): used only for its live trip view. */
    static final String FOOTHILL_RT =
        "https://foothill_3rdparty.rideralerts.com/myStop/GTFS-Realtime.ashx?&Type=TripUpdate";

    /** One upcoming bus/train at a stop. */
    static final class Arrival {
        Db.Route route;
        String routeLabel = "";
        String headsign = "";
        long time; // epoch seconds
        boolean live; // a real-time prediction (otherwise a scheduled time)
        /** The provider's trip id (GTFS trip_id for RTA, Foothill, Omnitrans and Metro). */
        String rtTrip = "";
        /** GTFS trip gid used to match the offline schedule, and whether to match it as a prefix. */
        String tripGid;
        boolean tripGidPrefix;
        /** Amtrak train number, matched against the timetable's trip_short_name. */
        String tripShort = "";
        /** Set when the trip is in the offline schedule, so its full timetable can be shown. */
        int trip = -1, seq = -1, serviceDate;
    }

    /** Departures for a stop plus a short status line for the screen. */
    static final class Board {
        final List<Arrival> items = new ArrayList<>();
        /** Live data came through. */
        boolean live;
        /** Why live data is missing (null when fine). */
        String problem;
        /** This build has no API key for the agency's live source. */
        boolean noKey;
    }

    /** The build has no API key for this agency's live source (see Keys). */
    static final class NoKey extends IOException {
        NoKey(Agency a) {
            super("No live-data key for " + a.shortName + " in this build");
        }
    }

    private Live() {}

    /** Whether a trip's live times along every stop are available (not just at one stop). */
    static boolean hasLiveTrips(Agency a) {
        return Keys.available(a) && (a.live == Agency.Live.GTFS_RT || a.live == Agency.Live.AVAILTEC
            || a.live == Agency.Live.AMTRAKER);
    }

    // ---------------------------------------------------------------- board

    /**
     * Upcoming departures from {@code stop}: live predictions, plus scheduled times from the offline
     * schedule when it is installed (live replaces the scheduled time of the same trip).
     */
    static Board board(Context c, Db db, Db.Stop stop, int routeFilter, long now, int max) {
        Board b = new Board();
        List<Arrival> live = new ArrayList<>();
        try {
            live = fetch(c, db, stop, now);
            b.live = true;
        } catch (NoKey e) {
            b.noKey = true;
            b.problem = "Live times aren't set up in this build";
        } catch (Http.Status e) {
            b.problem = e.code == 401 || e.code == 403 ? "Live service rejected the key"
                : "Live service unavailable (" + e.code + ")";
        } catch (Exception e) {
            b.problem = e instanceof java.net.UnknownHostException || e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException ? "Offline" : "Live times unavailable";
        }

        merge(b, db, stop, routeFilter, now, max, live);
        return b;
    }

    /** Merges live arrivals into the board, replacing the scheduled time of trips that are tracked. */
    static void merge(Board b, Db db, Db.Stop stop, int routeFilter, long now, int max, List<Arrival> live) {
        HashMap<Integer, Arrival> scheduled = new HashMap<>();
        HashMap<String, Arrival> byTrainNumber = new HashMap<>();
        if (db.isFull()) {
            for (Db.Departure d : db.departures(stop.id, routeFilter, -1, now, max)) {
                Arrival a = new Arrival();
                a.route = d.route;
                a.routeLabel = d.route.badge();
                a.headsign = d.headsign;
                a.time = d.time;
                a.trip = d.trip;
                a.seq = d.seq;
                a.serviceDate = d.serviceDate;
                a.tripShort = d.tripShort;
                scheduled.put(d.trip, a);
                if (!d.tripShort.isEmpty()) byTrainNumber.putIfAbsent(d.tripShort, a);
                b.items.add(a);
            }
        }
        int today = Db.ymd(db.today(now));
        for (Arrival a : live) {
            if (routeFilter >= 0 && (a.route == null || a.route.id != routeFilter)) continue;
            Arrival train = a.tripShort.isEmpty() ? null : byTrainNumber.get(a.tripShort);
            if (train != null) { // Amtrak: same train number as a scheduled departure
                train.time = a.time;
                train.live = a.live;
                train.rtTrip = a.rtTrip;
                continue;
            }
            if (db.isFull() && a.tripGid != null) {
                Object[] t = db.tripByGid(a.tripGid, a.tripGidPrefix);
                if (t != null) {
                    Arrival s = scheduled.get((Integer) t[0]);
                    if (s != null) { // same trip: show the prediction in place of the timetable
                        s.time = a.time;
                        s.live = a.live;
                        s.rtTrip = a.rtTrip;
                        continue;
                    }
                    a.trip = (Integer) t[0];
                    a.seq = db.seqAt(a.trip, stop.id);
                    a.serviceDate = today;
                    if (a.headsign.isEmpty()) a.headsign = (String) t[1];
                }
            }
            b.items.add(a);
        }
        b.items.removeIf(a -> a.time < now - 60);
        b.items.sort((x, y) -> Long.compare(x.time, y.time));
        while (b.items.size() > max) b.items.remove(b.items.size() - 1);
    }

    /** Live arrivals at a stop from the agency's real-time service. */
    static List<Arrival> fetch(Context c, Db db, Db.Stop stop, long now) throws Exception {
        Agency a = db.agency;
        if (!Keys.available(a)) throw new NoKey(a);
        switch (a.live) {
            case GTFS_RT: return fromTripUpdates(db, feed(a), rawId(stop.gid));
            case AVAILTEC: return foothill(db, stop);
            case UMO: return omnitrans(db, stop);
            case SWIFTLY: return metro(db, stop, now);
            case AMTRAKER: return amtraker(db, stop);
            default: return new ArrayList<>();
        }
    }

    // ---------------------------------------------------------------- RTA: GTFS-Realtime

    static List<Arrival> fromTripUpdates(Db db, List<Gtfsrt.TripUpdate> feed, String stopId) {
        List<Arrival> out = new ArrayList<>();
        for (Gtfsrt.TripUpdate tu : feed) {
            if (tu.canceled) continue;
            // The last update is the trip's final stop: nobody boards there.
            for (int i = 0; i < tu.stops.size() - 1; i++) {
                Gtfsrt.StopUpdate su = tu.stops.get(i);
                if (su.skipped || !su.stopId.equals(stopId) || su.time() == 0) continue;
                Arrival a = new Arrival();
                a.route = db.routeByGid("0:" + tu.routeId);
                if (a.route == null) a.route = db.routeByShort(tu.routeId);
                a.routeLabel = a.route != null ? a.route.badge() : tu.routeId;
                a.time = su.time();
                a.live = true;
                a.rtTrip = tu.tripId;
                a.tripGid = "0:" + tu.tripId;
                Object[] t = db.tripByGid(a.tripGid, false);
                a.headsign = t != null ? (String) t[1] : "";
                if (a.headsign.isEmpty() && a.route != null) a.headsign = a.route.title();
                out.add(a);
                break;
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- Foothill: Availtec tracker

    private static List<Arrival> foothill(Db db, Db.Stop stop) throws Exception {
        if (stop.code.isEmpty()) return new ArrayList<>();
        return parseFoothill(db, Http.text(db.agency.liveUrl + "/StopDepartures/Get/" + stop.code));
    }

    static List<Arrival> parseFoothill(Db db, String body) throws Exception {
        List<Arrival> out = new ArrayList<>();
        JSONArray arr = new JSONArray(body);
        for (int i = 0; i < arr.length(); i++) {
            JSONArray dirs = arr.getJSONObject(i).optJSONArray("RouteDirections");
            if (dirs == null) continue;
            for (int j = 0; j < dirs.length(); j++) {
                JSONObject rd = dirs.getJSONObject(j);
                Db.Route route = db.routeByGid("0:" + rd.optLong("RouteId"));
                JSONArray deps = rd.optJSONArray("Departures");
                if (deps == null) continue;
                for (int k = 0; k < deps.length(); k++) {
                    JSONObject d = deps.getJSONObject(k);
                    if (d.optBoolean("IsCompleted") || d.optBoolean("IsLastStopOnTrip")) continue;
                    if ("Skipped".equals(d.optString("StopStatusReportLabel"))) continue;
                    long edt = msDate(d.optString("EDT"));
                    if (edt <= 0) continue;
                    JSONObject trip = d.optJSONObject("Trip");
                    Arrival a = new Arrival();
                    a.route = route;
                    a.routeLabel = route != null ? route.badge() : String.valueOf(rd.optLong("RouteId") % 1000);
                    a.time = edt / 1000;
                    // Untracked trips repeat the timetable (deviation 00:00:00); tracked ones deviate.
                    a.live = !"00:00:00".equals(d.optString("Dev", "00:00:00"));
                    if (trip != null) {
                        a.headsign = trip.optString("InternetServiceDesc", "");
                        a.rtTrip = trip.optString("GtfsTripId", "");
                        if (!a.rtTrip.isEmpty()) {
                            a.tripGid = "0:" + a.rtTrip;
                            a.tripGidPrefix = true; // the schedule's ids add "-v4B-a1"
                        }
                    }
                    out.add(a);
                }
            }
        }
        return out;
    }

    /** "/Date(1796076993000-0800)/" → 1796076993000. */
    static long msDate(String s) {
        if (s == null) return 0;
        int start = s.indexOf('(');
        if (start < 0) return 0;
        int end = start + 1;
        if (end < s.length() && s.charAt(end) == '-') end++;
        while (end < s.length() && Character.isDigit(s.charAt(end))) end++;
        try {
            return Long.parseLong(s.substring(start + 1, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- Omnitrans: Umo IQ

    private static List<Arrival> omnitrans(Db db, Db.Stop stop) throws Exception {
        if (stop.code.isEmpty()) return new ArrayList<>();
        return parseUmo(db, Http.text(db.agency.liveUrl + "?command=predictions&a=omnitrans&stopId=" + stop.code));
    }

    static List<Arrival> parseUmo(Db db, String body) throws Exception {
        List<Arrival> out = new ArrayList<>();
        JSONObject root = new JSONObject(body);
        if (root.has("Error")) throw new IOException("Omnitrans live service error");
        for (JSONObject p : list(root.opt("predictions"))) {
            String tag = p.optString("routeTag");
            Db.Route route = db.routeByGid("0:" + tag);
            if (route == null) route = db.routeByShort(tag);
            for (JSONObject dir : list(p.opt("direction"))) {
                for (JSONObject pr : list(dir.opt("prediction"))) {
                    long ms = pr.optLong("epochTime");
                    if (ms <= 0) continue;
                    Arrival a = new Arrival();
                    a.route = route;
                    a.routeLabel = route != null ? route.badge() : tag;
                    a.headsign = dir.optString("title", "");
                    a.time = ms / 1000;
                    a.live = true;
                    a.rtTrip = pr.optString("tripTag", "");
                    if (!a.rtTrip.isEmpty()) a.tripGid = "0:" + a.rtTrip;
                    out.add(a);
                }
            }
        }
        return out;
    }

    /** Umo IQ JSON collapses one-element arrays to a bare object. */
    private static List<JSONObject> list(Object o) {
        List<JSONObject> out = new ArrayList<>();
        if (o instanceof JSONObject) {
            out.add((JSONObject) o);
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x != null) out.add(x);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- LA Metro: Swiftly

    private static List<Arrival> metro(Db db, Db.Stop stop, long now) throws Exception {
        boolean rail = stop.gid.startsWith("1:");
        String agency = rail ? "lametro-rail" : "lametro";
        String body = Http.get(db.agency.liveUrl + agency + "/predictions?stop=" + rawId(stop.gid),
            Map.of("Authorization", Keys.get(Agency.Key.SWIFTLY))).text();
        return parseSwiftly(db, body, rail ? "1:" : "0:", now);
    }

    /**
     * Swiftly predictions. Two layouts exist in Swiftly's docs, so both are accepted:
     * {data:{predictionsData:[{routeShortName, routeId, destinations:[{headsign, predictions:[{time, sec, tripId}]}]}]}}
     * and {predictions:[{route_id, route_short_name, arrival_time (ISO), arrival_seconds, trip_id}]}.
     */
    static List<Arrival> parseSwiftly(Db db, String body, String feedPrefix, long now) throws Exception {
        List<Arrival> out = new ArrayList<>();
        JSONObject root = new JSONObject(body);
        JSONObject data = root.optJSONObject("data");
        if (data != null) {
            for (JSONObject r : list(data.opt("predictionsData"))) {
                Db.Route route = metroRoute(db, feedPrefix, r.optString("routeId"), r.optString("routeShortName"));
                for (JSONObject dest : list(r.opt("destinations"))) {
                    for (JSONObject p : list(dest.opt("predictions"))) {
                        long t = p.optLong("time", 0);
                        if (t > 100_000_000_000L) t /= 1000; // milliseconds
                        if (t <= 0 && p.has("sec")) t = now + p.optLong("sec");
                        if (t <= 0) continue;
                        out.add(metroArrival(route, r.optString("routeShortName"), dest.optString("headsign", ""),
                            t, p.optString("tripId", ""), feedPrefix));
                    }
                }
            }
        }
        for (JSONObject p : list(root.opt("predictions"))) {
            Db.Route route = metroRoute(db, feedPrefix, p.optString("route_id"), p.optString("route_short_name"));
            long t = 0;
            String iso = p.optString("arrival_time", "");
            if (!iso.isEmpty()) {
                try {
                    t = Instant.parse(iso).getEpochSecond();
                } catch (Exception ignored) {
                    // fall through to arrival_seconds
                }
            }
            if (t <= 0 && p.has("arrival_seconds")) t = now + p.optLong("arrival_seconds");
            if (t <= 0) continue;
            String hs = p.optString("headsign", p.optString("trip_headsign", ""));
            out.add(metroArrival(route, p.optString("route_short_name"), hs, t, p.optString("trip_id", ""), feedPrefix));
        }
        return out;
    }

    private static Db.Route metroRoute(Db db, String prefix, String routeId, String shortName) {
        Db.Route r = routeId.isEmpty() ? null : db.routeByGid(prefix + routeId);
        if (r == null && !shortName.isEmpty()) r = db.routeByShort(shortName);
        return r;
    }

    private static Arrival metroArrival(Db.Route route, String shortName, String headsign, long time, String trip,
        String prefix) {
        Arrival a = new Arrival();
        a.route = route;
        a.routeLabel = route != null ? route.badge() : shortName;
        a.headsign = headsign.isEmpty() && route != null ? route.title() : headsign;
        a.time = time;
        a.live = true;
        a.rtTrip = trip;
        if (!trip.isEmpty()) a.tripGid = prefix + trip;
        return a;
    }

    // ---------------------------------------------------------------- GTFS-Realtime trips

    private static final HashMap<String, Object[]> FEEDS = new HashMap<>();

    /** An agency's GTFS-Realtime trip updates, with its built-in key. */
    static List<Gtfsrt.TripUpdate> feed(Agency a) throws IOException {
        String key = Keys.get(a.key);
        switch (a.key) {
            case MTS: return feed(a.liveUrl + "?key=" + key, null);
            case METROLINK: return feed(a.liveUrl, Map.of("X-Api-Key", key));
            case SWIFTLY: return feed(a.liveUrl, Map.of("Authorization", key));
            default: return feed(a.liveUrl, null);
        }
    }

    /** A GTFS-Realtime feed, cached for 30 s and shared by every stop and screen. */
    static List<Gtfsrt.TripUpdate> feed(String url) throws IOException {
        return feed(url, null);
    }

    private static List<Gtfsrt.TripUpdate> feed(String url, Map<String, String> headers) throws IOException {
        synchronized (FEEDS) {
            Object[] hit = FEEDS.get(url);
            if (hit != null && System.currentTimeMillis() - (Long) hit[0] < 30_000) {
                @SuppressWarnings("unchecked") List<Gtfsrt.TripUpdate> l = (List<Gtfsrt.TripUpdate>) hit[1];
                return l;
            }
        }
        List<Gtfsrt.TripUpdate> list = Gtfsrt.parse(Http.get(url, headers).body);
        synchronized (FEEDS) {
            FEEDS.put(url, new Object[] {System.currentTimeMillis(), list});
        }
        return list;
    }

    /** Live predictions for one trip at every stop, or null if it isn't being tracked. */
    static Gtfsrt.TripUpdate trip(Agency a, String rtTrip) throws Exception {
        if (rtTrip == null || rtTrip.isEmpty() || !Keys.available(a)) return null;
        if (a.live == Agency.Live.AMTRAKER) {
            return amtrakTrip(Http.text(a.liveUrl + "/trains/" + rtTrip));
        }
        List<Gtfsrt.TripUpdate> feed = a.live == Agency.Live.GTFS_RT ? feed(a)
            : a.live == Agency.Live.AVAILTEC ? feed(FOOTHILL_RT) : null;
        if (feed == null) return null;
        for (Gtfsrt.TripUpdate tu : feed) if (tu.tripId.equals(rtTrip)) return tu;
        return null;
    }

    // ---------------------------------------------------------------- Amtrak: Amtraker

    /** Trains due at an Amtrak station (station code = GTFS stop_id), limited to the agency's routes. */
    private static List<Arrival> amtraker(Db db, Db.Stop stop) throws Exception {
        String code = rawId(stop.gid);
        JSONObject st = new JSONObject(Http.text(db.agency.liveUrl + "/stations/" + code)).optJSONObject(code);
        List<String> trains = new ArrayList<>();
        JSONArray ids = st == null ? null : st.optJSONArray("trains");
        if (ids != null) {
            for (int i = 0; i < ids.length(); i++) {
                try {
                    trains.add(Http.text(db.agency.liveUrl + "/trains/" + ids.getString(i)));
                } catch (IOException ignored) {
                    // one train failing shouldn't hide the others
                }
            }
        }
        return parseAmtraker(db, code, trains);
    }

    /** Amtraker train JSON ({"562":[{routeName, trainNum, trainID, destName, stations:[...]}]}) → arrivals. */
    static List<Arrival> parseAmtraker(Db db, String code, List<String> trainBodies) throws Exception {
        List<Arrival> out = new ArrayList<>();
        for (String body : trainBodies) {
            JSONObject root = new JSONObject(body);
            for (java.util.Iterator<String> it = root.keys(); it.hasNext(); ) {
                JSONArray arr = root.optJSONArray(it.next());
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.getJSONObject(i);
                    Db.Route route = db.routeByLongName(t.optString("routeName"));
                    if (route == null) continue; // not a route this app covers
                    JSONArray stations = t.optJSONArray("stations");
                    if (stations == null) continue;
                    for (int k = 0; k < stations.length() - 1; k++) { // the last station is arrival-only
                        JSONObject s = stations.getJSONObject(k);
                        if (!code.equals(s.optString("code")) || "Departed".equals(s.optString("status"))) continue;
                        String dep = s.optString("dep", "");
                        long time = isoSeconds(dep.isEmpty() ? s.optString("schDep") : dep);
                        if (time <= 0) break;
                        Arrival a = new Arrival();
                        a.route = route;
                        a.routeLabel = route.badge();
                        a.headsign = t.optString("destName", "");
                        a.time = time;
                        a.live = "Active".equals(t.optString("trainState")) && !dep.isEmpty();
                        a.rtTrip = t.optString("trainID", "");
                        a.tripShort = t.optString("trainNum", "");
                        out.add(a);
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** An Amtraker train as a trip update (stop ids are station codes, like the Amtrak GTFS). */
    static Gtfsrt.TripUpdate amtrakTrip(String body) throws Exception {
        JSONObject root = new JSONObject(body);
        for (java.util.Iterator<String> it = root.keys(); it.hasNext(); ) {
            JSONArray arr = root.optJSONArray(it.next());
            if (arr == null || arr.length() == 0) continue;
            JSONObject t = arr.getJSONObject(0);
            Gtfsrt.TripUpdate tu = new Gtfsrt.TripUpdate();
            tu.tripId = t.optString("trainID", "");
            tu.routeId = t.optString("routeName", "");
            JSONArray stations = t.optJSONArray("stations");
            for (int i = 0; stations != null && i < stations.length(); i++) {
                JSONObject s = stations.getJSONObject(i);
                Gtfsrt.StopUpdate su = new Gtfsrt.StopUpdate();
                su.seq = i;
                su.stopId = s.optString("code", "");
                String arrTime = s.optString("arr", ""), depTime = s.optString("dep", "");
                su.arrival = isoSeconds(arrTime.isEmpty() ? s.optString("schArr") : arrTime);
                su.departure = isoSeconds(depTime.isEmpty() ? s.optString("schDep") : depTime);
                tu.stops.add(su);
            }
            return tu;
        }
        return null;
    }

    private static long isoSeconds(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return java.time.OffsetDateTime.parse(s).toEpochSecond();
        } catch (Exception e) {
            return 0;
        }
    }

    /** "0:1234" → "1234". */
    static String rawId(String gid) {
        int i = gid.indexOf(':');
        return i < 0 ? gid : gid.substring(i + 1);
    }
}
