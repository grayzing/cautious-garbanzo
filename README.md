# cautious-garbanzo — SideTransit

A lightweight transit app for the [Sidephone](https://www.sidephone.com): next departures and
arrival times from GTFS schedules, stored on the phone and usable offline.

Agencies: **Riverside Transit Agency**, **LA Metro** (bus + rail), **Omnitrans**, **Foothill Transit**.

- ~80 KB APK, no third-party libraries, no Google Play Services (Sidephone is de-Googled AOSP)
- Built for the 2.8" 480×640 screen; every screen is a single list, so the keypad D-pad works everywhere
- Android 12+ (Sidephone ships Android 12)

## Features

- **Home**: saved stops with live countdowns (refreshes every 30 s)
- **Nearby stops**: platform GPS, no Google location services
- **Search stops**: by name words (`univ canyon`) or stop number
- **Routes**: per agency, by direction, with each stop's next departure
- **Stop**: next 24 h of departures, filter by route, ★ save to home
- **Trip**: full timetable; tap a later stop to see your arrival time and ride length;
  **Track** puts a departure/arrival countdown in the notification shade
- **Schedules**: download, update or delete each agency's data. Imports run in a foreground
  service, so they continue with the screen off. The home screen warns when an agency's data is
  about to run out.

## Install on a Sidephone

1. Build (below) or take `app/build/outputs/apk/release/app-release.apk`.
2. Copy it to the phone (USB, LocalSend, …) and open it from **Files**. Allow installing unknown
   apps when asked (see Sidephone's [sideloading guide](https://docs.sidephone.com/en/articles/13627263-sideloading)).
3. Open SideTransit → **Download & update** → tap each agency you want.

Data sizes on the phone: RTA ~17 MB, LA Metro ~88 MB, Omnitrans ~7 MB, Foothill ~22 MB.
LA Metro is the large one (2.2 M scheduled stops) and may take a few minutes to import.

## Build

Needs **JDK 17** (newer JDKs such as 25 break the Android Gradle plugin's lint step) and the
Android SDK (platform 35). If your default `java` is newer, point Gradle at a JDK 17, e.g. in
`~/.gradle/gradle.properties`:

```properties
org.gradle.java.home=/path/to/jdk-17
```

```sh
./gradlew assembleRelease
```

The release APK is signed with the local debug key so it can be sideloaded as-is. Use your own
signing config before distributing it.

## Tests

`ImportTest` runs the real importer and queries against downloaded feeds (Robolectric, on the
JVM), and `tools/verify_departures.py` recomputes the same departures straight from the raw GTFS
as an independent cross-check:

```sh
mkdir -p /tmp/gtfs && cd /tmp/gtfs
curl -L -o rta.zip       https://www.riversidetransit.com/google_transit.zip
curl -L -o omni.zip      https://www.omnitrans.org/google/google_transit.zip
curl -L -o foothill.zip  https://foothilltransit.rideralerts.com/myStop/GTFS-Zip.ashx
curl -L -o metrobus.zip  https://gitlab.com/LACMTA/gtfs_bus/-/raw/master/gtfs_bus.zip
curl -L -o metrorail.zip https://gitlab.com/LACMTA/gtfs_rail/-/raw/master/gtfs_rail.zip
cd -
GTFS_DIR=/tmp/gtfs ./gradlew testDebugUnitTest --rerun-tasks | tee /tmp/test.log
python3 tools/verify_departures.py /tmp/gtfs /tmp/test.log
```

## How it works

| File | Role |
| --- | --- |
| `Agency.java` | The four agencies and their GTFS feed URLs |
| `Importer.java` | Streams GTFS zips into a compact SQLite DB (integer ids, times in seconds, a covering index for "departures at stop after T") |
| `Db.java` | Queries: service calendar (incl. after-midnight trips), departures, trip timelines, search, nearby |
| `ImportService.java` | Foreground download/import queue |
| `*Activity.java` | Screens; `BaseActivity` holds the shared header + list UI |

Times are scheduled times from static GTFS, not real-time predictions.
