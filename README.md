# cautious-garbanzo — SideTransit

A lightweight transit app for the [Sidephone](https://www.sidephone.com): **live** arrivals and
departures straight from each agency's real-time service, with no schedules to download first.
Full timetables can be downloaded as an option for offline use.

| Region | Agencies |
| --- | --- |
| Los Angeles | LA Metro (bus + rail), Foothill Transit |
| Inland Empire | Riverside Transit Agency, Omnitrans |
| San Diego | MTS (bus + Trolley), Coaster & Sprinter (NCTD) |
| Regional rail | Metrolink, Amtrak Pacific Surfliner & Coast Starlight |

- ~200 KB APK, no third-party libraries, no Google Play Services (Sidephone is de-Googled AOSP)
- Looks like [SideKit](https://github.com/HarlenPostill/Sidekit) apps: same colour, spacing and type
  tokens, list fade, pill action bar and keypad focus ring, rebuilt on plain Android views
- Built for the 2.8" 480×640 screen; every screen is one list, so the keypad D-pad works everywhere
- Android 12+ (Sidephone ships Android 12)

| First launch | Lines | Amtrak at LA Union Station | Metrolink |
| --- | --- | --- | --- |
| ![Home](app/screenshots/live_home_first_run.png) | ![Lines](app/screenshots/live_browse.png) | ![Amtrak](app/screenshots/live_stop_amtrak.png) | ![Metrolink](app/screenshots/live_stop_metrolink.png) |
| **RTA stop** | **Foothill stop** | **Live trip** | **Keypad focus** |
| ![RTA stop](app/screenshots/live_stop_rta.png) | ![Foothill stop](app/screenshots/live_stop_foothill.png) | ![Live trip](app/screenshots/live_trip_rta.png) | ![Keypad focus](app/screenshots/home_keypad_focus.png) |

## Finding your way with 8 agencies

- **Home** answers "when's my next ride?": saved stops, then **Near you** (live departures at the
  three closest stops, from any agency), then one **Browse lines** entry.
- **Lines** groups agencies by region instead of listing every agency on the home screen.
- **Stops are grouped by line**: one row per line + direction with its next few times
  ("Live · 3, 12, 25 min"), so a busy station stays short. Press a line for its full list, or switch
  to **By time** for one chronological list.
- **Settings › Agencies** turns off agencies you don't use: they stop downloading and leave Near
  you, Nearby, Search and Lines.

## Live data

On first launch the app fetches what each agency needs, about 1–2 MB in total, refreshed weekly:
bus agencies get a **stop list** (names, numbers, locations, read from their GTFS zips by HTTP range
instead of downloading 4–22 MB); rail agencies are small enough to get their **whole timetable**
automatically.

| Agency | Live source | Key | Without data download |
| --- | --- | --- | --- |
| Riverside Transit | Open GTFS-Realtime feed | none | stop list |
| Foothill Transit | Foothill tracker (Availtec) | none | stop list (tracker API) |
| Omnitrans | Umo IQ (NextBus) | none | stop list |
| LA Metro | Swiftly predictions | Swiftly | stop list |
| MTS | GTFS-Realtime (OneBusAway) | MTS | stop list |
| Coaster & Sprinter | Swiftly GTFS-Realtime | Swiftly | full timetable (rail only) |
| Metrolink | GTFS-Realtime | Metrolink | full timetable |
| Amtrak | [Amtraker](https://amtraker.com) (community API over Amtrak's tracker; Amtrak has no official one) | none | full timetable (Surfliner + Starlight only) |

Rows show **Live** (green countdown) or **Scheduled**. GTFS-Realtime agencies, Foothill and Amtrak
can show live times along a whole trip. With a timetable installed, live predictions replace the
scheduled time of the same trip (Amtrak trains are matched by train number).

**Offline schedules** (optional, for bus agencies) add later departures, arrival times along every
trip, stops along each route, and use without a connection.

### API keys

Keys are the developer's, not the user's: they're compiled into the APK at build time and never
stored in the repository. Add them to `local.properties` (git-ignored):

```properties
swiftly.apiKey=...     # LA Metro + Coaster & Sprinter
mts.apiKey=...         # San Diego MTS
metrolink.apiKey=...   # Metrolink
```

or set `SWIFTLY_API_KEY`, `MTS_API_KEY`, `METROLINK_API_KEY` (for example from GitHub Actions
secrets). A build without a key still works: that agency shows timetable times with a note.

| Key | Where to request | Notes |
| --- | --- | --- |
| Swiftly | [Swiftly's API key form](https://docs.google.com/forms/d/e/1FAIpQLScy9Jye91QPSTS3WVEU-13es0A1rT9Ep5JhAmXUZEiop7fmIw/viewform) | Sent as `Authorization`. Agencies can restrict access, so ask for both LA Metro and NCTD. The agency names `lametro`, `lametro-rail` and `nctd` are unconfirmed until tested with a key. |
| MTS | [MTS real-time data page](https://sdmts.com/business-center/developers/real-time-data) ("Real Time API Request"; 5–7 business days) | Sent as `?key=`. Choose "Commercial/Public Use App". |
| Metrolink | [Metrolink GTFS-RT access](https://metrolinktrains.com/about/gtfs/gtfs-rt-access) | Sent as `X-Api-Key`. **Their terms say "All users of an application shall use their own API key"**, so confirm with Metrolink that one app-wide key is acceptable before shipping it. |

Anything compiled into an APK can be extracted by whoever has the APK. That's normal for free transit
keys; if it ever matters (quota, terms), move the keys to a small proxy server instead.

## Install on a Sidephone

1. Build (below) or take `app/build/outputs/apk/release/app-release.apk`.
2. Copy it to the phone (USB, LocalSend, …) and open it from **Files**. Allow installing unknown
   apps when asked (see Sidephone's [sideloading guide](https://docs.sidephone.com/en/articles/13627263-sideloading)).
3. Open SideTransit. Live times work straight away (after a 1–2 MB first-launch fetch).

Optional offline schedules on the phone: RTA ~17 MB, LA Metro ~88 MB, Omnitrans ~7 MB, Foothill
~22 MB, MTS ~30 MB. LA Metro is the large one (2.2 M scheduled stops) and may take a few minutes to import.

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

`LiveTest` checks the live parsers against recorded real responses in
`app/src/test/resources/fixtures/` (GTFS-Realtime expectations come from Google's official protobuf
bindings), the live-over-schedule merge, and range reads from a local HTTP server.

`LiveNetworkTest` (opt-in) builds every stop list over the network and fetches real live arrivals:

```sh
LIVE_TESTS=1 ./gradlew testDebugUnitTest --tests '*LiveNetworkTest*'
```

`ScreenshotTest` renders every screen at 480×640 with real data into `app/screenshots/`
(the live-mode set also needs `LIVE_TESTS=1`):

```sh
LIVE_TESTS=1 GTFS_DIR=/tmp/gtfs SCREENSHOT_DIR=$PWD/app/screenshots ./gradlew testDebugUnitTest --tests '*ScreenshotTest*'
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
| `Agency.java` | The eight agencies: GTFS feeds, live source, key, region, route filters |
| `Keys.java` | Build-time API keys (from `local.properties` / environment) |
| `Live.java` | Live arrivals per agency, merged with the offline schedule |
| `Catalog.java`, `ZipRange.java` | Live-mode stop lists; reading single files from remote zips by HTTP range |
| `Gtfsrt.java` | GTFS-Realtime decoder (protobuf wire format, no library) |
| `Importer.java` | Streams GTFS zips into a compact SQLite DB (integer ids, times in seconds, a covering index for "departures at stop after T") |
| `Db.java` | Queries: service calendar (incl. after-midnight trips), departures, trip timelines, search, nearby |
| `ImportService.java` | Foreground download/import queue |
| `Sk.java`, `BaseActivity.java` | SideKit tokens; the shared screen scaffold (header, tile list, action bar, overlay pages) |
| `*Activity.java` | Screens |

Live times are the agencies' own predictions; rows without them are marked "Scheduled".
