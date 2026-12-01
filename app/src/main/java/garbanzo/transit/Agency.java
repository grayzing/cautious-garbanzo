package garbanzo.transit;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** A transit agency: its GTFS feed(s), where its live times come from, and how it's grouped. */
final class Agency {
    /** Where live arrivals come from. */
    enum Live {
        GTFS_RT,   // a GTFS-Realtime TripUpdates feed (RTA, MTS, Metrolink, NCTD)
        AVAILTEC,  // Foothill's tracker
        UMO,       // Umo IQ / NextBus (Omnitrans)
        SWIFTLY,   // Swiftly per-stop predictions (LA Metro)
        AMTRAKER,  // Amtraker, a community API over Amtrak's train tracker
    }

    /** Which built-in key a live source needs (keys are injected at build time, see Keys). */
    enum Key { NONE, SWIFTLY, METROLINK, MTS }

    static final String LOS_ANGELES = "Los Angeles", INLAND_EMPIRE = "Inland Empire",
        SAN_DIEGO = "San Diego", RAIL = "Regional rail";
    static final String[] REGIONS = {LOS_ANGELES, INLAND_EMPIRE, SAN_DIEGO, RAIL};

    final String id, name, shortName, region;
    final String[] feedUrls;
    final Live live;
    final String liveUrl;
    final Key key;
    /** Small rail feeds: the whole timetable downloads automatically instead of just a stop list. */
    final boolean autoSchedule;
    /** Keep only these routes (Amtrak's national feed, NCTD's bus routes), or null for all. */
    final RouteFilter routes;
    final boolean rail;

    interface RouteFilter {
        boolean keep(String routeId, String shortName, String longName, int type);
    }

    private Agency(Builder b) {
        id = b.id;
        name = b.name;
        shortName = b.shortName;
        region = b.region;
        feedUrls = b.feeds;
        live = b.live;
        liveUrl = b.liveUrl;
        key = b.key;
        autoSchedule = b.autoSchedule;
        routes = b.routes;
        rail = b.rail;
    }

    private static final class Builder {
        String id, name, shortName, region, liveUrl;
        String[] feeds;
        Live live;
        Key key = Key.NONE;
        boolean autoSchedule, rail;
        RouteFilter routes;

        Builder(String id, String name, String shortName, String region) {
            this.id = id;
            this.name = name;
            this.shortName = shortName;
            this.region = region;
        }

        Builder feeds(String... urls) { feeds = urls; return this; }
        Builder live(Live l, String url, Key k) { live = l; liveUrl = url; key = k; return this; }
        Builder auto() { autoSchedule = true; return this; }
        Builder rail() { rail = true; return this; }
        Builder routes(RouteFilter f) { routes = f; return this; }
        Agency build() { return new Agency(this); }
    }

    static final Agency[] ALL = {
        new Builder("metro", "LA Metro", "Metro", LOS_ANGELES)
            // Bus and rail are separate feeds, merged into one agency.
            .feeds("https://gitlab.com/LACMTA/gtfs_bus/-/raw/master/gtfs_bus.zip",
                "https://gitlab.com/LACMTA/gtfs_rail/-/raw/master/gtfs_rail.zip")
            .live(Live.SWIFTLY, "https://api.goswift.ly/real-time/", Key.SWIFTLY).build(),
        new Builder("foothill", "Foothill Transit", "Foothill", LOS_ANGELES)
            .feeds("https://foothilltransit.rideralerts.com/myStop/GTFS-Zip.ashx")
            .live(Live.AVAILTEC, "https://foothilltransit.rideralerts.com/myStop/rest", Key.NONE).build(),
        new Builder("rta", "Riverside Transit Agency", "RTA", INLAND_EMPIRE)
            .feeds("https://www.riversidetransit.com/google_transit.zip")
            .live(Live.GTFS_RT, "https://rtabus.com/gtfsrt/trips", Key.NONE).build(),
        new Builder("omni", "Omnitrans", "Omnitrans", INLAND_EMPIRE)
            .feeds("https://www.omnitrans.org/google/google_transit.zip")
            .live(Live.UMO, "https://webservices.umoiq.com/service/publicJSONFeed", Key.NONE).build(),
        new Builder("mts", "San Diego MTS", "MTS", SAN_DIEGO)
            .feeds("https://www.sdmts.com/google_transit_files/google_transit.zip")
            .live(Live.GTFS_RT, "https://realtime.sdmts.com/api/api/gtfs_realtime/trip-updates-for-agency/MTS.pb",
                Key.MTS).build(),
        new Builder("nctd", "Coaster & Sprinter", "NCTD", SAN_DIEGO)
            .feeds("https://lfportal.nctd.org/staticGTFS/google_transit.zip")
            .routes((id, s, l, type) -> type != 3) // rail only; NCTD's BREEZE buses are left out
            .live(Live.GTFS_RT, "https://api.goswift.ly/real-time/nctd/gtfs-rt-trip-updates", Key.SWIFTLY)
            .auto().rail().build(),
        new Builder("metrolink", "Metrolink", "Metrolink", RAIL)
            .feeds("https://metrolinktrains.com/globalassets/about/gtfs/gtfs.zip")
            .live(Live.GTFS_RT, "https://metrolink-gtfsrt.gbsdigital.us/feed/gtfsrt-trips", Key.METROLINK)
            .auto().rail().build(),
        new Builder("amtrak", "Amtrak", "Amtrak", RAIL)
            .feeds("https://content.amtrak.com/content/gtfs/GTFS.zip")
            .routes((id, s, l, type) -> l.equals("Pacific Surfliner") || l.equals("Coast Starlight"))
            .live(Live.AMTRAKER, "https://api-v3.amtraker.com/v3", Key.NONE)
            .auto().rail().build(),
    };

    /** Name short enough for a list row on the 2.8" screen. */
    String label() {
        switch (id) {
            case "rta": return "Riverside Transit";
            case "amtrak": return "Amtrak Surfliner & Starlight";
            default: return name;
        }
    }

    static Agency byId(String id) {
        for (Agency a : ALL) if (a.id.equals(id)) return a;
        return null;
    }

    // ---------------------------------------------------------------- which agencies the user wants

    boolean enabled(Context c) {
        return !Sk.prefs(c).getBoolean("off_" + id, false);
    }

    void setEnabled(Context c, boolean on) {
        Sk.prefs(c).edit().putBoolean("off_" + id, !on).apply();
    }

    static List<Agency> enabled(Context c, String region) {
        List<Agency> out = new ArrayList<>();
        for (Agency a : ALL) if (a.enabled(c) && (region == null || a.region.equals(region))) out.add(a);
        return out;
    }
}
