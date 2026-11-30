# cautious-garbanzo — SideTransit

A lightweight transit app for the [Sidephone](https://www.sidephone.com): next departures and
arrival times from GTFS schedules, stored on the phone and usable offline.

Agencies: **Riverside Transit Agency**, **LA Metro** (bus + rail), **Omnitrans**, **Foothill Transit**.

- ~160 KB APK, no third-party libraries, no Google Play Services (Sidephone is de-Googled AOSP)
- Looks like [SideKit](https://github.com/HarlenPostill/Sidekit) apps: same colour, spacing and type
  tokens, list fade, pill action bar and keypad focus ring, rebuilt on plain Android views
- Built for the 2.8" 480×640 screen; every screen is one list, so the keypad D-pad works everywhere
- Android 12+ (Sidephone ships Android 12)

| Home | Stop | Trip | Keypad focus |
| --- | --- | --- | --- |
| ![Home](app/screenshots/home.png) | ![Stop](app/screenshots/stop.png) | ![Trip](app/screenshots/trip.png) | ![Keypad focus](app/screenshots/home_keypad_focus.png) |
| **Route** | **Nearby** | **Search** | **Settings** |
| ![Route](app/screenshots/route.png) | ![Nearby](app/screenshots/nearby.png) | ![Search](app/screenshots/search.png) | ![Settings](app/screenshots/settings.png) |

## Features

- **Home**: saved stops with live countdowns (refreshes every 30 s)
- **Nearby stops**: platform GPS, no Google location services
- **Search stops**: by name words (`univ canyon`) or stop number
- **Routes**: per agency, by direction, with each stop's next departure
- **Stop**: next 24 h of departures, filter by route, save to home
- **Trip**: full timetable; tap a later stop to see your arrival time and ride length;
  **Track** puts a departure/arrival countdown in the notification shade
- **Settings**: case colour (SideKit's default blue plus the six Sidephone case colours) and a
  compact layout, matching SideKit's own options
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

`ScreenshotTest` renders every screen at 480×640 with real data into `app/screenshots/`:

```sh
GTFS_DIR=/tmp/gtfs SCREENSHOT_DIR=$PWD/app/screenshots ./gradlew testDebugUnitTest --tests '*ScreenshotTest*'
```

## Licences

- Inter Display font: SIL Open Font License 1.1 ([licenses/Inter-OFL.txt](licenses/Inter-OFL.txt)),
  subset to Latin
- Icons: Material Symbols Rounded, Apache 2.0
- Design tokens follow SideKit (MIT)

## Design

The UI follows SideKit's design system, using its tokens directly
([`Sk.java`](app/src/main/java/garbanzo/transit/Sk.java)). Sizes are in canvas units, where
1 unit is 1 px of the 480×640 screen.

- `#121212` canvas; 104-unit rounded tiles (radius 36) in `#3F3F3F`, 3 units apart, with grey
  secondary text
- Inter Display type: titles 50, items 36/32, captions 28
- Rows fade 1.0 → 0.8 → 0.6 … down the screen; the row with keypad focus never fades and gets a
  5-unit white ring
- One or two pill buttons (radius 48) float at the bottom in the accent colour
- Menus and confirmations open as full-screen pages (Back closes them) instead of dialogs

SideKit only shares its theme with apps signed by its trusted certificates, so this app keeps its
own case-colour setting, as SideKit recommends for apps used without the launcher.

## How it works

| File | Role |
| --- | --- |
| `Agency.java` | The four agencies and their GTFS feed URLs |
| `Importer.java` | Streams GTFS zips into a compact SQLite DB (integer ids, times in seconds, a covering index for "departures at stop after T") |
| `Db.java` | Queries: service calendar (incl. after-midnight trips), departures, trip timelines, search, nearby |
| `ImportService.java` | Foreground download/import queue |
| `Sk.java`, `BaseActivity.java` | SideKit tokens; the shared screen scaffold (header, tile list, action bar, overlay pages) |
| `*Activity.java` | Screens |

Times are scheduled times from static GTFS, not real-time predictions.
