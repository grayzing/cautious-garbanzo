package garbanzo.transit;

/**
 * API keys for live data, injected at build time from local.properties or environment variables
 * (see app/build.gradle), so they never live in the repository. A build without a key still works:
 * that agency shows scheduled times instead of live ones.
 *
 * Note that anything compiled into an APK can be extracted by someone who has the APK.
 */
final class Keys {
    private Keys() {}

    static String get(Agency.Key k) {
        switch (k) {
            case SWIFTLY: return BuildConfig.SWIFTLY_API_KEY;
            case METROLINK: return BuildConfig.METROLINK_API_KEY;
            case MTS: return BuildConfig.MTS_API_KEY;
            default: return "";
        }
    }

    /** True when this agency's live source can be used in this build. */
    static boolean available(Agency a) {
        return a.key == Agency.Key.NONE || !get(a.key).isEmpty();
    }
}
