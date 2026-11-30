package garbanzo.transit;

/** A transit agency and the static GTFS feed(s) that describe it. */
final class Agency {
    final String id;
    final String name;
    final String shortName;
    final String[] feedUrls;

    private Agency(String id, String name, String shortName, String... feedUrls) {
        this.id = id;
        this.name = name;
        this.shortName = shortName;
        this.feedUrls = feedUrls;
    }

    static final Agency[] ALL = {
        new Agency("rta", "Riverside Transit Agency", "RTA",
            "https://www.riversidetransit.com/google_transit.zip"),
        // LA Metro publishes bus and rail as two separate feeds; they are merged into one database.
        new Agency("metro", "LA Metro", "Metro",
            "https://gitlab.com/LACMTA/gtfs_bus/-/raw/master/gtfs_bus.zip",
            "https://gitlab.com/LACMTA/gtfs_rail/-/raw/master/gtfs_rail.zip"),
        new Agency("omni", "Omnitrans", "Omnitrans",
            "https://www.omnitrans.org/google/google_transit.zip"),
        new Agency("foothill", "Foothill Transit", "Foothill",
            "https://foothilltransit.rideralerts.com/myStop/GTFS-Zip.ashx"),
    };

    /** Name short enough for a list row on the 2.8" screen. */
    String label() {
        return id.equals("rta") ? "Riverside Transit" : name;
    }

    static Agency byId(String id) {
        for (Agency a : ALL) if (a.id.equals(id)) return a;
        return null;
    }
}
