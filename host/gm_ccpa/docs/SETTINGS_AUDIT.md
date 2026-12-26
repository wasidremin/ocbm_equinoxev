# SETTINGS_AUDIT — actual controls on the v100 tree (2026-10-15)

Source of truth for the settings cleanup (v101 base, v103 deltas at the end).
Every row below was read from the named builder/function — nothing is invented
from the task prompt. Rail pages come from `Ui.kt fillSettings()` and are now
(2026-11-12): `CarPlay | Screen & Sound | Cluster | Insights | Troubleshooting |
Advanced` (see “2026-11-12 deltas”; v101's Connection/Display/Audio/Logs split
was replaced by Settings | Troubleshooting | Advanced | Insights, and v103 added
Insights). The section headings below keep the v101 page names as a record;
each row's Source column names where the control is today.

Conventions: "action only" = no persisted key. Preference files:
`carplay_screen` (DisplayPrefs), `adapter_wifi` (AdapterWifi.FILE: the adapter's access-point
passphrase and name), `audio_route` (AudioRoute.PREFS),
`capture` (CapturePrefs.FILE), `upload_center_prefs` (UploadCenter.PREFS),
`display_geometry` (VideoFrame.GEOMETRY_PREFS), `vehicle_probe_permissions`,
`usb_identity` (UsbIdentity.PREFS). Added since: `driver_display` (DriverDisplay,
ClusterLayout), `cluster_nav`, `data_meter_prefs` (DataMeter), `vehicle_telemetry_auto_prefs`
(ProbeUpload), `insights_history` (HistoryImport: when the one-time import ran and how many
records it added; not a control). Dirs (not prefs): `icon_templates/`,
`launches/`, `captures/`, `launch_evidence/` (new in v101), `insights/` under the app's external
files (the drive log `trips.ndjson` and its checkpoint `open.json`, 2026-11-11).

## Connection page (`Ui.kt buildConnection`)

| Current label | Source | Persisted key | Actual behavior | Proposed location | Verdict | Reason |
|---|---|---|---|---|---|---|
| Pairing code (big digits) | `buildConnection`, `pairRow` | action only (display) | Shows `pairingCode` from box `CT_PAIRING_CODE`; hidden when empty | Settings | keep | Status, not a preference |
| Phone / detail | `phoneRow` | `carplay_screen/last_phone_name` (display only) | Shows last phone name + session detail | Settings | keep | Status |
| Restart CarPlay | `buildConnection` restart row | action only | `onRestart()` (~15 s reconnect) | Troubleshooting | move | Support action, not a preference |
| Stop CarPlay | `buildConnection` stop row | action only | `onStop()` | Troubleshooting | move | Support action |
| Start | `startRow`, shown only when IDLE/STOPPED | action only | `onStart()` | Troubleshooting | move | Support action |
| Forget all iPhones (was "Forget pairing") | `buildAdvanced`, `confirmForget()` | action only (clears every box bond + app Ed25519 store) | Destructive, confirmed | Advanced | keep | Destructive radio/pairing op; keep confirm |
| Phones (2026-10-25) | `buildCarPlay` ▸ Phones, `setPhones()`, `PhoneBook`, `PhoneSchedule` | `phone_book/<MAC>` (name, model from `CT_PHONE_IDENT`); `phone_schedule/base_order`, `phone_schedule/window:<MAC>` (T35) | Lists the adapter's bonds from `MGMT_GET_INFO` in its connect order, marks the live one; Forget per phone sends `MGMT_FORGET_DEVICE` (box restarts wireless). App peer store untouched. With adapter firmware that reports `phone_order` (2026-11-05): ↑/↓ send `MGMT_SET_ORDER` (kept on the box's flash), Connect sends `MGMT_CONNECT_DEVICE` after a confirm; older firmware shows a note instead | Settings | keep | `docs/ops/08_FUTURE_TASKS.md` T12; built 2026-11-05, unverified on the car |

## Display page (`Ui.kt buildDisplay`)

| Current label | Source | Persisted key | Actual behavior | Proposed location | Verdict | Reason |
|---|---|---|---|---|---|---|
| Top/Bottom/Left/Right inset sliders | `buildDisplay slider()` | `carplay_screen/inset_{top,bottom,left,right}_dp` (draft until Save) | Pending preview, applied on Save & Reconnect | Advanced | move | Geometry override, not everyday |
| CarPlay UI Smaller↔Larger | `buildDisplay` (adapter-WiFi-gated) | `carplay_screen/carplay_ui_size_percent` (draft) | Physical-size calibration via `/info` | Advanced | move | Numeric override; unavailable row stays informative |
| CarPlay UI calibration (unavailable note) | `buildDisplay` else-branch | none | Explains legacy-host limitation | Advanced | move | Keep text, it is accurate |
| Video sizing | `buildDisplay` | `carplay_screen/video_fit` (draft) | Stretch vs fit | Advanced | move | Geometry override |
| Floating stats | `buildDisplay` | `carplay_screen/stats_overlay` (draft) | Pill overlay; position via drag (`stats_x/y_fraction`) | Advanced | move | Debug overlay |
| Save & Reconnect | `buildDisplay` | action (commits draft via `saveControls().commit()`) | Restarts projection session | Advanced | move | Goes with the overrides it saves |
| Legacy video resolution scale | `buildDisplay` card | `carplay_screen/ui_scale` (immediate) | Coded resolution presets | Advanced | move | Numeric/debug; separate from UI calibration |
| Right margin | `buildDisplay` card | `carplay_screen/safe_right` (immediate) | Now-Playing keep-out, next connection | Advanced | move | Numeric override |
| Screen layout | `buildScreenSound` ▸ Screen | `carplay_screen/mode` (immediate) | SYSTEM_UI/STATUS_HIDDEN/NAV_HIDDEN/FULLSCREEN | Settings | keep | Normal presentation preference |
| Sidebar | `buildScreenSound` ▸ Screen | `carplay_screen/sidebar` (immediate) | Rail beside CarPlay, restarts CarPlay | Settings | keep | Normal presentation preference |
| Custom top bar | `buildScreenSound` ▸ Screen | `carplay_screen/custom_top_bar` (immediate) | Strip in freed status area: ten CarPlay-style tiles (doc 14 §15), also shown on the settings screen | Settings | keep + relabel subtitle | Normal preference; subtitle must state consequence |
| Apply size now | `applyRow` (visible when `sizePending()`) | action | `onRestart()` | Advanced | move | Companion to legacy scale controls |
| Restart app | `buildDisplay` bottom row | action | `onRestartApp()` | Advanced | move | Support escape hatch, not a preference |

Note: `sizePending()` compares legacy `ui_scale`/`safe_right` against the latched
frame only — the new-Controls draft has its own Save row. Both stay functional
wherever the rows live; no key changes.

## Audio page (`Ui.kt buildAudio`)

| Current label | Source | Persisted key | Actual behavior | Proposed location | Verdict | Reason |
|---|---|---|---|---|---|---|
| Audio source (Adapter/Bluetooth) | `buildScreenSound` ▸ Sound, `audioRow` | `audio_route/bluetooth` (immediate) | Car plays iPhone over BT vs app audio path | Settings | keep | Useful playback preference |
| Steering-wheel voice button (2026-10-26) | `buildCarPlay` ▸ Voice, `voiceRow`, `voice/AssistantRole` | none (the car's own assistant role) | Status of the assistant role; "Choose" opens the car's assistant picker (`VOICE_INPUT_SETTINGS` / `MANAGE_DEFAULT_APPS_SETTINGS`) when one resolves. Selecting GM CCPA makes a wheel press send the Siri press/release pair and turns off Google Assistant; while a CarPlay call rings, the press answers it instead (233, `av/WheelCall`), and during a live call it ends it (263) | Settings | keep | Works on the car since 2026-10-27 (221): GM shows the picker and the wheel press brings up Siri; the press answered a ringing call on 2026-11-21; ending a call (263) is not yet on the car. `docs/host/01_ANDROID_AND_AAOS.md` "The steering-wheel voice button starts Siri" |
| Turn-by-turn in the cluster (2026-10-26) | `buildCluster` ▸ GM cluster, `navRow`, `nav/ClusterNav` | `cluster_nav/enabled` (default off) | Enables `ClusterNavService` and relays CarPlay route guidance to the cluster through the Car App Library; first route after app start flashes the hidden `CarAppActivity` for ~1 s. Subtitle reports support/bound state; "Not in this build" on a `build_apk.sh` APK. Stands down (subtitle says "Paused") while CarPlay on the driver display is on (2026-11-08, `ClusterNav.active`) | Settings | keep | Works on the car since 2026-10-27 (220). `host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §16 |
| Media pane (2026-11-07; tap strip and Over CarPlay 2026-11-08; art backdrop and chip 2026-11-11; large cover with no lyrics 2026-11-14) | `buildScreenSound` ▸ Screen, `mediaPaneRow`, `pane/SplitPane` + `pane/MediaPaneView` + `pane/PaneStrip` + `pane/ArtBackdrop` + `pane/MediaChip` | `media_pane/side`, `media_pane/percent` (default Over CarPlay), `media_pane/shown` (default hidden) | Cycles Over CarPlay / Right 30% / Right 40% / Left 30% / Left 40% / Off. The pane (art, title, progress, previous / play-pause / next, timed lyrics) shows in any gear; a song with no lyrics to show has its cover as large as the pane instead (`MediaPaneView.largeArt`). Behind it is the cover blown up, blurred and dimmed (`ArtBackdrop`: its brightness capped at luma 72 of 255, so white text keeps 7:1 or better on any cover; a new song's fades in over the last); with no cover the pane is its plain navy. A tap on the glass right of the picture (`PaneStrip`, under the top bar) shows or hides it, as does its top button; the state is kept for the next drive. Where the traced glass reaches furthest the strip draws a mark: while the pane is hidden, the driver display's round now-playing chip (`MediaChip`: the cover in a ring that fills as the song plays, a note with no cover), and while it is up, or on glass under about 52 dp wide, a faint handle. Over CarPlay: laid over the right 30% of the picture, nothing sent to the phone, Off ↔ Over applies at once. A side: at the next subscribe the config declares CarPlay's side as `viewAreas[1]` (`initial: true` when the pane was last showing) and the pane covers the strip iOS leaves black; showing and hiding send `CMD_VIEW_AREA 1`/`0`, and iOS's own dock toggle is relayed back (`requestViewArea`) | Settings | keep | Owner request: for the passenger; 2026-11-08 the owner asked for the tap strip after a drive with the pane Off |
| CarPlay on the driver display (2026-11-08; renamed from "CarPlay map on the driver display" 2026-11-14) | `buildCluster` ▸ Driver display, `driverRow`, `nav/DriverDisplay` + `nav/DriverDisplayActivity` | `driver_display/enabled` (default off) | At the next subscribe, declares the driver display (the largest non-default public display the app may open a window on) as CarPlay's cluster screen; once the picture is up, opens a window there and shows CarPlay's cluster map (`CH_ALT_VIDEO`, `CMD_NAV_START`). The window closes the moment GM hides it; a long-press on the strip right of CarPlay opens it again. Hidden within 10 s of opening with GM's map page still selected, it is opened once more 3 s later, once a connect (2026-12-09). Turned off mid-drive, nothing opens the map; turned back on during the connect that declared the display, the map opens at once (2026-12-09; before, it waited for the next connect). Selecting the driver display's map page again reopens it too (GM page events, `nav/GmClusterPageService`, from 238; needs one head-unit restart). Turn-by-turn in the cluster stands down while this is on. Subtitle says "Experimental" and whether such a display was found. Every connect logs the displays, setting on or off | Settings | keep | Owner request, porting openautolink's idea; on the car 2026-11-08 the map showed then GM's own map took the display back (`docs/ops/04_OPEN_ITEMS.md`) |
| CarPlay status bar (2026-11-13) | `buildScreenSound` ▸ Screen, `DisplayPrefs.statusBarEdge` | `carplay_screen/status_bar_edge` (`auto` default, `bottom`, `driver`) | Where CarPlay puts its clock and app strip; written as `statusBarEdge` in the subscribe document at the next connect (nothing for Auto) | Settings | keep | `08_FUTURE_TASKS.md` T22 |
| Adapter firmware (2026-11-13) | `buildAdvanced` ▸ Adapter, `firmwareRow`, `ocbm/AdapterFirmware` | none (state is on the adapter) | Check compares the adapter's files with the firmware this app carries; Update (Park only) sends what differs and the adapter reboots, keeping the update once the app sees it healthy; Roll back restores the previous files. Bench: `--es run fw_check|fw_update|fw_rollback` | Settings | keep | `08_FUTURE_TASKS.md` T20 |
| Tesla (NACS) adapter (2026-11-13) | `buildCarPlay` ▸ Apple Maps, `nacsRow`, `ev/CarPlayEv.setNacs` | `carplay_ev/nacs_adapter` (`none` default, `dc`, `dc_ac`) | Adds Tesla's connectors to the ones the car reports, so Apple Maps can offer Superchargers (DC, 150 kW) and, with the AC choice, Wall Connectors (11.5 kW). Sent with the EV identity at the next connect; needs "EV battery for Apple Maps" on | Settings | keep | `08_FUTURE_TASKS.md` T7 |
| Feed shows (2026-11-13 as "Driver display shows"; split 2026-11-14) | `buildCluster` ▸ Driver display, `feedRow`, `nav/ClusterContent.setBackground` | `driver_display/content` (`map` default, `app`; a stored `card` is read as the map with Apple's turn card) | The feed's picture: Apple Maps' map (`CMD_NAV_START`) or the bare cluster view (`CMD_NAV_APP`). While Apple's turn card is chosen (Turn card row) the feed carries that instead (`CMD_NAV_CARD`), and this comes back when it is not. Sent when the feed opens and at once on a change | Settings | keep | Owner, 2026-11-14: the feed is one decision and which turn card another. `08_FUTURE_TASKS.md` T23 |
| Directions area on the driver display (2026-11-08) | `buildCluster` ▸ Driver display, `directionsAreaCard`, `nav/DriverDisplay.Margins` | `driver_display/directions_margins` (`l,t,r,b` percent; default none = whole display) | Four edge sliders (0–35%), GM layout (28/9/15/17%, openautolink's Blazer default) and Reset. Declared as the cluster stream's `safeArea` at the next subscribe; the map still fills the display. Each change outlines the area on the driver display for 30 s while the map window is open | Settings | keep | openautolink's "Directions area" idea, our code; unverified on the car (`docs/ops/04_OPEN_ITEMS.md`) |
| Driver display ▸ Turn card (2026-11-09; redrawn 2026-11-10; Off / This app's / Apple's 2026-11-14) | `driverLayoutCards` (Cluster ▸ Cards), `turnRow`, `nav/TurnCard`, `ClusterContent.setTurn`, `DriverDisplay.turnCard` | `driver_display/turn_card` (default on), `driver_display/apples_turn_card` (default off; on from a stored `content=card`) | Off, this app's card, or Apple's own (the feed shows Apple's card in place of its picture: one or the other, never both). This app's card: during a route, drawn by the app over CarPlay's map from the route guidance the phone already sends; no GM navigation, so GM's map page stays reachable. A small pill (glyph, distance, road) while the turn is far; inside 800 m a full card with a bar that fills as the turn nears, a green EXIT sign when the phone names one, and a "Then" tab when the turn after follows within 400 m. No arrival time: Apple's map draws its own. Day and night follow the car (`CarNight`). A sample shows during the 30 s preview. Road names are never logged | Settings | keep | emulator-checked on a simulated 1600x600 display, day and night; unverified on the car (`docs/ops/04_OPEN_ITEMS.md`) |
| Driver display ▸ layout editor and Size (2026-11-10) | `driverLayoutCards` (Cluster ▸ Layout / Cards), `nav/ClusterLayoutEditor`, `ClusterLayout.place` / `rect` | `driver_display/slot_turn`, `slot_media`, `slot_drive` (`x,y,scale` percent; defaults 2,6,100, 70,30,100 and 68,54,100, the Drive card moving to 2,6 while the turn card is docked; the earlier `turn_card_area` corner is carried over) | A miniature of the driver display with the gauges and the directions area drawn in; each card is dragged to its place, and Smaller / Larger (50–200%, steps of 10) act on the card last touched; Reset puts every card back. A card and what hangs under it are kept on the display, shrunk when they cannot fit. App-drawn, so it applies at once and is never declared to CarPlay. Places are outlined in amber with the 30 s preview. Replaces the four edge sliders of Play 242 | Settings | keep | Rendering emulator-checked; the drag itself is untested (the emulator bench has no touch) |
| Driver display ▸ Bottom-right panel holds (2026-11-11 as "Dock the turn card"; any card 2026-11-14) | `driverLayoutCards` (Cluster ▸ Cards), `dockRow`, `nav/CardParts.dockPanel`, `ClusterLayout.docked` / `dockedFor` / `dockRect` / `footprint` | `driver_display/dock_off`, `dock_ours`, `dock_apple` (`slot_turn`, `slot_media`, `slot_drive`, `auto` (2026-12-23) or `none`; one per turn card choice; with none stored, the old `turn_dock` keeps this app's turn card docked), `slot_turn_dock` (`x,y,scale` of the panel's top-left corner; default 70,54,100) | Nothing, Turn, Now playing, Drive or Automatic, remembered for each turn card choice. Automatic (2026-12-23, `nav/PanelAuto`, `08_FUTURE_TASKS.md` T32) puts a call, else this app's turn card during a route, else the drive card in the panel, never changing while a turn is close; the drive card then sits at the place of the card that took the panel. The others are fixed, so with Apple's turn card the panel can hold the drive card and with this app's its turn card. Turn is refused unless the turn card is this app's. A docked card stays open. The panel sits in the bottom-right corner in the look of the Equinox's gauges on the left: black, a slanted inner edge (mirrored, 0.43 across per 1 down), white figure with a small blue-grey unit, orange countdown bar. It runs off the right and bottom edges of the window as the gauges do, so GM's mask trims it; the lanes, or else the turn after, sit inside it under the bar. Same colours day and night. The editor drags and sizes its corner, kept separately from the free card's place. The default mirrors the gauges as measured off one photo of the car | Settings | keep | emulator-checked with the preview's sample; unverified on the car |
| Driver display ▸ Now playing (2026-11-10) | `driverLayoutCards` (Cluster ▸ Layout / Cards), `nav/MediaCard`, `ClusterLayout.media` | `driver_display/media_card` (default on) | Cover, title, artist and a progress line on the right side, under the speed-limit sign Apple's map draws. With no route it stays open; during a route it opens for 8 s on a new song, then folds to a pill: the cover inside a progress ring with the title small beside it (2026-11-11; the cover alone on Play 243). No buttons: the driver display takes no touch. Titles are never logged | Settings | keep | emulator-checked with the preview's sample; unverified on the car |
| Driver display ▸ Call status (2026-11-10) | `driverLayoutCards` (Cluster ▸ Layout / Cards), `MediaCard.drawCall`, `NowPlayingState.callCard`, `ClusterLayout.call` | `driver_display/call_card` (default on) | A ringing or active call takes the now-playing card's place: the caller's name (or "Phone call"), "Incoming call" or a running timer. Callers are never logged | Settings | keep | unit-tested timer; not seen with a real call |
| Driver display ▸ Turn alert (2026-12-23) | `driverLayoutCards` (Cluster ▸ Cards), `nav/TurnAlert`, `TurnCard.pulse`, `ClusterLayout.turnAlert` | `driver_display/turn_alert` (default on) | This app's turn card pulses toward its accent once a second from 8 s before a turn (30 m when crawling), held until the turn is past, quiet while the car stands and for "continue straight". Switching it on pulses the sample for 8 s. Applies at once | Settings | keep | enigy/carlink's idea, owner 2026-12-23. `08_FUTURE_TASKS.md` T38; unit-tested and seen on the emulator, not yet on the car |
| Driver display ▸ Lane guidance (2026-11-10) | `driverLayoutCards` (Cluster ▸ Layout / Cards), `TurnCard.drawLanes`, `RouteGuidance.Lane`, `ClusterLayout.lanes` / `metadataTier` / `onSilentSession` | `driver_display/lane_guidance` (default off) | Lane arrows under the turn card, inside 800 m, where Apple Maps presents them. On means the subscribe document asks for metadata tier `extended` instead of `proven` (`0x5204` is in `extended` only), from the next connect; with a cable the tier changes only when the phone is unplugged and replugged. If a session of 90 s or more then carries no metadata record at all, the switch turns itself off so the next connect goes back to `proven`. Positive lane angles are drawn to the right; no source on disk records the sign, so `cluster` logs the maneuver type next to the highlighted angles (numbers only) once per junction to settle it | Settings | keep | Experimental: never run against the phone from this app. The sample strip is emulator-checked |
| Driver display ▸ Drive (2026-11-12; redesigned that evening and again 2026-11-14) | `driverLayoutCards` (Cluster ▸ Cards), `nav/DriveCard`, `telemetry/LivePower`, `telemetry/RollingEfficiency.trace`, `DriveOutlook.average`, `DriveLive`, `ClusterLayout.drive` | `driver_display/drive_card` (default on), place `driver_display/slot_drive`; the drive before's line is kept in the recorder's checkpoint (`tail`) | mi/kWh right now (`LivePower`, eased every frame), a smoothed line of the last 10 miles that starts with the end of the drive before in grey (a ring where this drive began), a dashed usual (this month, else lifetime), and along the bottom the battery to a tenth of a percent with the card's own range (2026-12-01, `DriveOutlook.range`, in place of a power line; no setting of its own). Opens while stopped 3 s, with no route, and 8 s when the last mile flips against the usual (at most every 3 min); folded to a pill otherwise; always open when docked. The battery on arrival rides this app's turn card, or this card when it is docked or the turn card is not this app's (`CardParts.arrival`). Log lines carry numbers only (`host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §13.6) | Settings | keep | JVM tests, the month-long replay of the power estimate, and the preview's samples on the emulator; not yet on the car |
| Driver display ▸ Drive line smoothing (2026-11-16) | `driverLayoutCards` (Cluster ▸ Cards), `ClusterLayout.driveSmoothing`, `RollingEfficiency.line(windowUnits)` | `driver_display/drive_smoothing` (`light` ½, `medium` 1 default, `heavy` 2, `heaviest` 3) | How far around each point of the Drive card's line its energy is averaged, in miles (km in metric). Before this the window was ½ and the owner found the line spiky on the car. Applies at once | Settings | keep | Owner, 2026-11-16. Unit-tested (a wider window gives a smaller spread at the same level); emulator shows the row; not yet on the car |
| Look up lyrics (2026-11-07) | `buildScreenSound` ▸ Lyrics, `lyricsRows`, `lyrics/BarLyrics` | `lyrics/lookup` (default off) | Looks each song up on lrclib.net (title, artist, album, length; `lyrics/LrcLib`, ported from enigy/carlink) for the media pane and the top bar. Found lyrics are kept on the head unit (`noBackupFilesDir/lyrics`, 100 MB, least played go first); Clear deletes them. Logs counts only, never song names | Settings | keep | Owner request |
| Lyrics package (2026-11-14) | `buildScreenSound` ▸ Lyrics, `lyricsRows`, `lyrics/LyricsPack` | none set by the user; `lyrics_pack/base`, `car`, `checked_at`, and the package in `noBackupFilesDir/lyrics_pack` (`pack.dat`, `pack.idx`, `pack.meta`) | Timed lyrics for a few thousand songs in one download, so lyrics show with no connection: each year's top 100 since 1980, the owner's listening history, and their Spotify library once signed in on the server (`host/gm_ccpa/tools/lyrics_pack.py`, weekly). Offered by the receiver at `GET <base>/lyrics?car=<id>` (the `/history` gate). Taken only on Wi-Fi or a hotspot: by itself at most once a day after an upload reaches the receiver, or with Download now. A song is found by its bare title, one word of the artist in common and a length within 3 s. Bench: `--es run lyrics_pack [--es car <id>] [--es find 'Title|Artist|seconds']` | Settings | keep | Owner request: the car's data is short. Download and lookup checked on the emulator against the real receiver; not yet on the car |
| Look up online (2026-11-14) | same, `lyricsRows`, `lyrics/LyricsOnline` | `lyrics/online` (`always` default, `wifi`, `never`) | When lrclib.net is asked about a song neither the package nor the head unit's own store has: over any connection, on Wi-Fi or a hotspot only, or never. A song that goes without is listed (`noBackupFilesDir/lyrics_wanted.ndjson`, 300 at most, names never logged) and looked up the next time the package is refreshed on Wi-Fi | Settings | keep | The default is unchanged so nothing stops working unasked; Wi-Fi only is the setting for a car short of data |
| Lyrics in the top bar (2026-11-07) | same, `lyricsRows` | `lyrics/top_bar` (default off) | The line being sung in the custom top bar's free middle, only while the gear is in Park (the top bar is in the driver's eyeline; the pane is not limited) | Settings | keep | Owner request |
| Echo test / Voice test (2026-11-07) | `buildTroubleshooting` ▸ Call tests, `calltest/CallTestsCard` | none | Parked-only (gear in Park, no CarPlay call). Echo test plays sweeps on a voice-call track and measures each mic path's echo; Voice test records the driver on each path and plays the takes back. Paths: VOICE_COMMUNICATION, VOICE_RECOGNITION (the one calls use while the assistant role is held), VOICE_RECOGNITION with Android AEC/NS/AGC, GM's call bus if listed, raw mic. Lines go to the log under `calltest` | Settings | keep | Answers `13_AUDIO_ROUTING.md` §4's open echo question |
| Album art while Maps is on screen (2026-11-04) | `buildCluster` ▸ GM cluster, `mapsArtRow`, `nav/ClusterNav.setArtWhileMaps` | `cluster_nav/art_while_maps` (default on) | While a route runs, `av/MapsWatch` reads the CarPlay screen every 2.5 s for full-screen Maps' turn card; while it is in front the cluster session ends navigation so the cluster shows the album art. Does nothing unless Turn-by-turn in the cluster is on | Settings | keep | `host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §16; in 230, works on the car 2026-11-05; misread fix in 231 |

## Logs page (`Ui.kt buildLogs`) — becomes Troubleshooting + Advanced

| Current label | Source | Persisted key | Actual behavior | Proposed location | Verdict | Reason |
|---|---|---|---|---|---|---|
| Upload logs | `buildLogs` + `MainActivity.onLogAction(UPLOAD)` | action only | Redacted batch POST to `<base>/logs` | Troubleshooting | move (as Export/share diagnostics) | User support action |
| Export logs | `buildLogs` + `exportLogs(redact=true)` | action only | SAF picker → USB volume → MediaStore → filesDir ladder | Troubleshooting | move (as Export/share diagnostics) | User support action |
| Log scope (This app/Whole car) | `scopeRow`, `onScopePicked` | `capture/scope` | WHOLE_OS gated on adb-granted READ_LOGS | Advanced | move | Probe config, not everyday |
| Log status | `logStatusRow` | action only (display) | `LogCapture.status()` snapshot | Troubleshooting | move (as connection/session status) | Status |
| USB probe | `buildLogs` | action only | `UsbDiagnostics.runProbe()` deep dump | Advanced | move | Vehicle/network probe |
| Vehicle Telemetry Probe | `buildLogs` | action only + `vehicle_probe_permissions` grants | Opens `ProbeActivity` (read-only, parked-only) | Advanced | move | Vehicle probe |
| Clear logs | `buildLogs`, `confirmClearLogs()` | action only (deletes captures, restarts) | Destructive, confirmed | Advanced | move | Keep confirm; destructive |
| Capture CarPlay Home Screen | `captureHomeRow`, CAPTURE_HOME | action only | **MISLEADING: sends AC Home, which the adapter drops when D-Pad is not advertised** (`VisionLauncher` header, §9 of doc 14). A later stable frame does not prove Home navigation | — | remove row | Task §Capture Home cleanup. Keep `CaptureButtonKind.CAPTURE_HOME` enum + protocol constants + unrelated callers untouched |
| Capture Current Screen | `captureCurrentRow`, CAPTURE_CURRENT | action only | Stable-frame capture + PNG/JSON sidecar + `/api/captures` upload, no navigation | Troubleshooting | keep + relabel "Capture current CarPlay screen" | The honest capture |
| Pending capture queue / Retry Queued | `queueStatusRow` | action only (reads `captures/*/.pending_upload`) | Count + drain | Advanced | move + relabel "Pending uploads" | Queue management |
| Test Connection | `testConnectionRow` | action only | POST probe to `<base>/logs`, then drain queue | Advanced | move (under Server connection) | Connection test |
| Upload server & state demo | `baseUrlRow` | `upload_center_prefs/base_url` (via dialog) | Endpoint config + demo dialog | Advanced | move + relabel "Server connection" | Endpoint configuration |
| Icon templates | `iconTemplateRow` → `CalibrationUi.showTemplates` | action (edits `icon_templates/`) | List/delete/self-check/calibrate-from-capture | Advanced | move + relabel "Template overrides" | Optional recognition overrides |
| Test app launch | `appLaunchRow` → `CalibrationUi.showTestLaunch` | action (writes `launches/`, POSTs `/api/launches`) | VisionLauncher strip→grid→toggle launch | Troubleshooting | move + relabel "Test app launch" | Diagnostic launch action |

`missingSummary()` ("Missing: …" / "Ready: …") is the source of the
mandatory-calibration wording: it lists glyph/strip/grid gaps against
user-only templates. v101 keeps the function for the overrides screen but the
normal launcher status must NOT call a device "uncalibrated" for having no user
overrides — built-ins are the default. Since 234 (2026-11-07) the status opens with "Maps, Now
Playing, Spotify and Phone open by command from the adapter" when the adapter reports `CAP_UI_URL`;
those tiles then need no template, and the templates still serve CarPlay Home and older adapters
(Play Spotify on connect also opens by URL since 2026-12-03, T41) (`14_LESSONS_LEARNED.md` §15).

## Advanced page (`Ui.kt buildAdvanced`)

| Current label | Source | Persisted key | Actual behavior | Proposed location | Verdict | Reason |
|---|---|---|---|---|---|---|
| Adapter info | `infoRow` | action only | `BoxAction.INFO` | Advanced | keep | Probe |
| USB bridge (2026-11-06) | `bridgeRow`, `MainActivity.refreshBridge()`, `FilesApp` | action only | Whether the sideloaded USB bridge is installed and whether the last link went through it; when absent, whether this car can let Files install an app. Open Files starts the hidden Files app | Advanced | keep | `docs/ops/08_FUTURE_TASKS.md` T15; unverified on the car |
| USB announce / Announce retries | `announceRow(s)` | box-side `/script/ocbm.conf` (display only) | Shown on `onAdvancedOpened`; disabled until linked | Advanced | keep | Probe display |
| Restart adapter Wi-Fi | `buildAdvanced`, `confirmRestartWifi()` | action only | Radio cycle, drops live session | Advanced | keep | Keep confirm |
| Reboot adapter | `buildAdvanced`, `confirmReboot()` | action only | Box reboot, drops session | Advanced | keep | Keep confirm |
| Recover | `buildAdvanced` | action only | Automatic recovery steps | Troubleshooting | move | User support action |
| Close app | `buildAdvanced` | action only | Confirmed `finishAffinity()` | Advanced | keep | Keep confirm |

## Removed rows in v101 (record)

1. `Capture CarPlay Home Screen` (`Ui.kt captureHomeRow`) — removed because the
   AC Home send is dropped without D-Pad advertisement; the row implied
   navigation it cannot perform. Implementation kept: `CaptureButtonKind`
   enum value, `sendAcHome()`, `CarPlayLauncher.launchBlocking` home step and
   all protocol constants/callers remain. No key removed (there was none).
2. Mandatory-calibration wording ("Missing: …" as launcher status) — removed
   from the normal path; `missingSummary()` itself stays for the overrides
   screen. No key removed.

Orphan sweep: no UI-only fields/functions became orphaned. `captureHomeButton`
/ `captureHomeRow` fields are deleted with the row; `triggerCalibrationCapture`
stays (serves Capture Current).

## Launch-record format and export flow (unchanged)

- `CarPlayLauncher.LaunchRecord` JSON: `{id, started, target, nx, ny,
  verifyTemplate, steps[{t, step, detail, score|null, passed|null}], outcome,
  error|null}`. `Outcome`: SUCCESS, VERIFY_FAILED, FAILED, NOT_FOUND,
  UNVERIFIED. Saved `filesDir/launches/<id>.json` win or lose
  (`saveRecord`); uploaded to `{baseUrl}/api/launches` (`uploadLaunch`).
- `VisionLauncher` reuses the same record type; its steps are
  `templates/frame0/strip/grid/tap/toggle/verify/error`. v100 log showed 6
  SUCCESS + 1 VERIFY_FAILED, all `strip=built-in`.
- Export today: `LogExport.export` (SAF → USB volume → MediaStore → filesDir
  ladder, text artifact) for logs; `UploadCenter` HTTPS POSTs for logs,
  captures, launches. No FileProvider exists in the manifest (verified in the
  source and merged release manifests) and v101 adds none — `src/main` has no
  AndroidX (the only AndroidX dependency, the Car App Library, is confined to
  `src/carapp` since 2026-10-26), so launch-diagnostics export reuses the
  MediaStore + share-sheet path instead.

## Bitmap ownership and locking (`CarPlayFrameGrabber`)

- `bitmapLock` is private; `reusableBitmap` is the single PixelCopy target.
- `captureBlocking()` returns `Success(bitmap=reusableBitmap)` — the caller
  gets a BORROWED reference valid only until the next capture. Same for
  `captureStableFrameBlocking()`. Thumbnailing and `classifyScreen()` run
  under the lock inside the grabber.
- `VisionLauncher.toGray()` reads pixels off-lock after return; safe today
  only because its single worker thread serializes capture→copy. There is NO
  snapshot API — v101 adds `copyStableFrameOwned()`-style copying INSIDE the
  grabber under `bitmapLock` (no lock exposure), and the evidence path copies
  pre-tap + verification frames while protected, recycles owned copies via
  `LaunchEvidence`, never recycles the grabber bitmap, and never holds the
  lock across PNG encode / file write / match / upload / sleep.

## v103 deltas (2026-10-18, versionCode 103 `4.0+insights-callpill-restart`)

- **Insights page** (`Ui.kt buildInsights`, `InsightsUi.kt InsightsPage`,
  `telemetry/InsightsData.kt`): fourth rail tab rendering this head unit's own
  probe segments website-style — latest-value tiles, Battery & range / Speed /
  per-segment-trend canvas charts (`InsightChartView`, dual-normalised),
  last-10 segment list. Loads off the UI thread; refreshes on tab select.
- **Strip Restart while FAILED** (`Ui.kt stripActionFor`, tested in
  `UiStripTest`): Back when live, primary Restart when FAILED, Done otherwise.
  Strip detail 1 → 2 lines (`SettingsKit.kt EqStatusStrip`) so the failure
  instruction survives. Intro failure screen gains a restart button
  (`IntroRestartButton`, bottom-right, FAILED-only via `syncIntroRestart`).
- **Pairing code 40sp → 30sp** (`Ui.kt buildTroubleshooting`): at the 1.35x
  panel scale cap 40sp rendered ~54sp and pushed the Status card's Restart
  button off screen. Only horizontal-overflow-class fix; the full four-tab
  `auditLayout` run shows zero `PAST_SAFE_RIGHT` (long pages scroll vertically
  by design).
- **Call pill** (`av/CallPillView.kt`): Answer / Hang up / Mute overlay on
  `CarPlayActivity`, draggable with persisted fractions. **Removed 2026-12-03**
  (T41): its actions are on the rail; see "2026-12-03 deltas".

## v210 deltas (2026-10-22, versionCode 210 `4.0+log-range`)

- **Upload range** (`Ui.kt buildTroubleshooting`, `logging/UploadWindow.kt`,
  `upload/UploadFeedback.kt` `UploadCenter.logWindow`): row above Upload Logs with
  an `EqSegmented` of `1 hour | 6 hours | Today | All`, default **1 hour**,
  persisted in `upload_center_prefs/log_window` (absent → default, so an older
  install gains the shorter range rather than an unbounded upload). The button's
  subtitle names the live range. Whole-OS capture is ~227 MB/h and the directory
  ceiling is 768 MB, so this is the difference between a support action and a
  700 MB hotspot upload.
- **Log upload streaming** (`logging/LogExport.kt`): the window is counted, then
  posted one 500-line batch at a time instead of accumulating every payload in a
  list first (that version's peak memory was the capture size). An upload whose
  window is empty now fails with the oldest capture's name instead of reporting
  one uploaded line.
- **Music-sync diagnostics** (`av/NowPlayingState.kt`, `av/CarPlayMediaBrowserService.kt`):
  `np: sync` 30 s beat (records/title changes/metadata rebuilds/ticks/artwork/
  nav records (since 2026-10-26)/ignored kinds), `np: sync SILENT` once per silent gap, first-record latency,
  session summary at clear, and `browser: bind #n` per `onGetRoot`. See doc 14
  §14.8.

## 2026-11-11 deltas (drive log and trip tabs; Play 246)

- **Insights tabs** are now `Last drive | Routes | Charging | Week | Diagnostics`
  (`InsightsUi.kt`, `InsightsTripsUi.kt`). The v209 views (Vehicle state,
  Sessions, Signals, Segments) are the inner control of Diagnostics. Deep link
  `open_tab --ei tab 3 --ei subtab 0..4` follows the new order.
- **New settings, all on the Charging tab** (prefs `ev_insights_ui_prefs`):
  Electricity rate (`rate_per_kwh`, blank until set — cost figures show a dash
  and say what to set), Gas price (`gas_per_gallon`, blank skips the dollar
  comparison; MPGe is always shown), Comparison car (`compare_mpg`, default 30).
  Route names from "Rename this route" are `route_name_<key>` in the same file.
- **Clear drive history** (Diagnostics → Vehicle state, destructive confirm):
  deletes `insights/trips.ndjson` and `insights/open.json`. Clearing probe
  segments does not touch them, and they are never uploaded.
- The drive log is recorded whenever the app runs and holds coordinates only
  with "Include route GPS in EV Insights" on; without GPS, drives are still
  logged but no routes are found. Detail: doc 14 §13.4.

## 2026-11-11 deltas (data budget; Play 246)

- **EV Insights auto-upload** (Advanced ▸ Upload server & EV Insights,
  `vehicle_telemetry_auto_prefs/auto_upload_enabled`, default on) now decides
  only whether telemetry leaves the car. Recording, and with it the drive log,
  runs either way. On, it sends each driven minute and a heartbeat while parked
  or charging; off, segments are marked `.skipped` and pruned.
- **Car data used this month** (new row under it, `Ui.kt dataUsedRow`,
  `upload/DataMeter.kt`, prefs `data_meter_prefs`): month-to-date bytes the app
  sent off Wi-Fi, by stream, with an `EqSegmented` limit
  `50 MB | 100 MB | 250 MB | No limit` (`limit_mb`, default 100, 0 = none).
  At the limit background telemetry pauses until next month or Wi-Fi; uploads
  the driver taps are not blocked. Wi-Fi bytes are shown but not counted.
- **Upload Logs** measures first and asks before sending when the range is
  "All" or the estimate is above 2 MB on the wire; the dialog names the size
  and the connection. Batches are gzipped. Off Wi-Fi the dialog's main button
  is **Send on Wi-Fi**: the request waits (`upload_center_prefs/deferred_log_window`,
  `deferred_log_at`; `upload/LogsOnWifi.kt`) and goes out when the car next has
  Wi-Fi; "Pending uploads" shows it. Scripted run: `--es run upload_log` (asks),
  `--ez yes true` (sends now), `--ez wifi true` (waits for Wi-Fi).
- Detail and measurements: doc 14 §13.5.

## 2026-11-12 deltas (settings tabs and driver display capture; Play 248)

- **The Settings page is three tabs.** It had grown to eight sections in one
  scroll. The rail is now `CarPlay | Screen & Sound | Cluster | Insights |
  Troubleshooting | Advanced` (`Ui.kt TAB_NAMES`; Insights stays index 3 and
  CarPlay index 0, which the CarPlay screen's bar and `--es run open_tab --ei tab`
  ask for). Nothing was added or removed in the move, and no key changed:

  | Tab | Sections (builder) |
  |---|---|
  | CarPlay | Phones (with Connect as the car starts, 2026-12-26) · Voice · Apple Maps (EV battery, car GPS) · Visual app launcher (`buildCarPlay`) |
  | Screen & Sound | Screen (layout, sidebar, top bar, media pane) · Sound (audio source, Spotify on connect) · Lyrics (`buildScreenSound`) |
  | Cluster | GM cluster (turn-by-turn, album art while Maps) · Driver display (CarPlay map, capture) · directions area · Layout (editor, size) · Cards (turn, dock, lanes, now playing, call, Drive) (`buildCluster`, `driverLayoutCards`) |
  | Troubleshooting | Status · Capture (now with the driver display) · Logs · Call tests (moved from Settings) |

  The driver-display card, eight rows deep, is split into Layout and Cards, with
  Lane guidance next to the turn card it hangs under. Advanced's "Vehicle
  Telemetry Probe" no longer calls itself temporary.
- **Capture driver display** (Cluster ▸ Driver display and Troubleshooting ▸
  Capture; `clusterCaptureRow`, `DriverDisplayActivity.capture`,
  `CarPlayFrameGrabber.saveDriverDisplayAsync`): copies the map window's surface
  (`PixelCopy`) and draws the app's cards over it at their places, then saves it
  like the other captures (`button: capture_driver_display`, the window's size
  in `windowWidth`/`windowHeight`) and uploads it to `/api/captures`, counted as
  screenshots by the data meter. GM draws its gauges above the window, so they
  are not in it. Needs the map window open; before CarPlay's first map frame it
  saves the cards on black and says so. Bench: `--es run capture_cluster`.

## 2026-11-12 deltas, evening (Drive card v2, media pane tile; Play 249)

- **Drive** (Cluster ▸ Cards) now shows rolling efficiency, and the battery on
  arrival moved to the turn card; see its row above and doc 14 §13.6.
- **Media pane** (Screen & Sound ▸ Screen): drawn as a tile with CarPlay's rounded
  corners (`MediaPaneView.CORNER_PX`), 10 dp in from the picture's edges
  (`INSET_PX`, `CarPlayActivity.placePane`); the backdrop and scrim are clipped to it.
- **Car data used this month**: unchanged by decision (owner, 2026-11-12): any Wi-Fi,
  a phone hotspot included, is not counted against the car's limit.

## 2026-11-14 deltas (cluster settings, Drive card v3, media pane cover)

- **Cluster ▸ Driver display**: "CarPlay map on the driver display" is now "CarPlay on
  the driver display", and "Driver display shows" became "Feed shows" (Map / Apple's
  view). Apple's turn card moved to the **Turn card** row (Off / This app's / Apple's),
  and "Dock the turn card" became **Bottom-right panel holds** (Nothing / Turn / Now
  playing / Drive), remembered per turn card. Stored settings carry over (`content=card`
  reads as Apple's turn card; `turn_dock` keeps the turn card docked).
- **Drive** redesigned again; see its row above and doc 14 §13.6.
- **Lyrics** (Screen & Sound): two new rows, **Lyrics package** and **Look up online**; see
  their rows above.
- **Media pane**: a song with no lyrics to show (none found, lookup off, lrclib.net out of
  reach) gets its cover as large as the pane in place of the lyrics area. Fixed with it:
  the lyrics settings were read only when Settings was built, so a CarPlay screen started
  on its own took lyrics as off (`BarLyrics.load` now runs in `CarPlayActivity.onCreate`).

## 2026-11-15 deltas (car hotspot join; Play 254–255)

- **Join the car's hotspot** (Advanced, off by default; T15 route B): the adapter joins the vehicle
  hotspot beside its own network. Tapping the row opens the hotspot name and password entry, since
  the Vehicle hotspot row is hidden while Adapter Wi-Fi is on, which it always is on the Equinox
  (owner, 2026-11-15, on 254). Stored in `hotspot_credentials` as before; the switch is `sta_uplink/enabled`.
- **2026-11-16, Play 256:** the row is now **Check the car's hotspot**, a diagnostic: the adapter
  scans once per boot for the named network and logs band, channel and security; it no longer joins.
  Only the name is sent (no password), and a change reaches a connected adapter at once.
- **Join the car's hotspot** (Advanced, 2026-11-16, Play 259): the scan row renamed; same
  switch (`sta_uplink/enabled`) and the same Vehicle hotspot name and password
  (`hotspot_credentials/ssid`, `pass`). With a usable password the adapter is now told to join;
  without one it only scans, as in 256-258.
- **Drive line smoothing** (Cluster ▸ Cards, 2026-11-16): ½ / 1 / 2 / 3 miles, default 1.
- **USB network trial** (Advanced): arms one adapter start with a USB network link beside OCBM (T15 route A).

## 2026-11-21 deltas (the Wi-Fi link; T15, from enigy's PR #2s)

- **Join the car's hotspot** (Advanced, same switch `sta_uplink/enabled`, same `hotspot_credentials`):
  now also the Wi-Fi link. No setting changed shape and no new row. With a join configured, a USB
  connect to firmware whose `MGMT_INFO` carries `"wifi_link"` gives the adapter this head unit's key,
  and from the adapter's next start the app looks for it on the hotspot before claiming USB (no Allow
  prompt when it is found). The row's text says so.
- New store `wifi_link` (`ocbm/WifiLink.kt`), not a setting: `key` (the link key, 64 hex, made once),
  `adapter_id` (the key id the adapter last reported; Wi-Fi first only while it is ours) and
  `last_peer` (the address that answered last). Cleared with the app's data; a new key is then given
  over USB at the next connect.

## 2026-11-21 deltas (route A, the phone's video while parked; T34)

- **Video from the iPhone while parked** (CarPlay ▸ Video, on by default; owner, 2026-11-21, asked for
  the feature): `route_a/enabled`. On, and with adapter firmware whose `MGMT_INFO` says `"video":true`,
  the subscribe carries `enablesVideoPlayback: true`, so the adapter offers the phone's video; the
  video plays over CarPlay only while the gear reads PARK, fetched over the iPhone's own network
  (`video/RouteA.kt`). Takes effect at the next connect. New key, nothing to carry over. Not yet on the
  car.

## 2026-11-22 deltas (the Wi-Fi link's search; T15)

- **Join the car's hotspot** (Advanced, same switch `sta_uplink/enabled`): no setting changed shape.
  The row's text now says the app looks for the adapter on the hotspot for about 30 s after the
  adapter starts, and that off is USB with the Allow prompt, as before, with the hotspot's name and
  password kept (and the `wifi_link` key on both sides), so on again uses the link from the adapter's
  next start. This switch is the Wi-Fi link's off switch; the owner asked for one on 2026-11-22
  ("I prefer the USB method … let's not remove it totally"), and a second switch for the link alone
  would leave the adapter joining the hotspot for nothing.

## 2026-11-22 deltas (which iPhone first, by schedule; T35)

- **Phones ▸ Schedule** (CarPlay ▸ Phones, per phone; shown with two or more phones and adapter firmware
  whose `MGMT_INFO` says `"order_at_start":true`): the days and hours that phone connects first. New store
  `phone_schedule`: `window:<MAC>` = `days,from,to` (days bit 0 Monday … bit 6 Sunday; minutes after
  midnight) and `base_order` (the list's order, the phones' addresses joined by ","). No window by default.
- **Phones ▸ ↑/↓**: the order is now also kept by the app (`phone_schedule/base_order`), and the list shows
  it in that order. Carried over: with none kept, the adapter's stored order is the list, as before; the
  first window saved keeps it. A forgotten phone's window goes with it.

## 2026-11-24 deltas (the after-drive summary; T28)

- **After-drive summary** (Screen & Sound ▸ Screen, on by default; owner, 2026-11-24, asked for the
  feature and chose its layout): `after_drive/enabled`. On, shifting into Park after a drive of a mile
  or more shows the drive over CarPlay for 30 s (`telemetry/AfterDrive.kt`). Off closes one that is up.
  New key, nothing to carry over. Not yet on the car.

## 2026-11-25 deltas (the Wi-Fi link removed; T15)

- **Join the car's hotspot** (Advanced) is gone, with the Wi-Fi link it switched (owner, 2026-11-25,
  after a day in the car with it on). Its stores are deleted at the app's start: `sta_uplink`
  (`enabled`) and `wifi_link` (`key`, `adapter_id`, `last_peer`). Nothing carries over: the app connects
  over USB with the Allow prompt, as it did with the switch off. On an adapter whose firmware predates the
  removal, each connect turns the adapter's join off and clears its key (`ocbm/RetiredWifiLink.kt`); the
  adapter's next update deletes those files itself.
- **Vehicle hotspot** (`hotspot_credentials/ssid`, `pass`, `chan`) stays: it predates the link and serves
  Adapter Wi-Fi off. With Adapter Wi-Fi on, which the Equinox always is, its row stays hidden as before;
  the hotspot's name and password the owner entered for the join stay stored there.

## 2026-11-26 deltas (Wi-Fi only)

- **Wi-Fi only** (Advanced ▸ Upload server & EV Insights, above Car data used this month; `Ui.kt
  wifiOnlyToggle`): `data_meter_prefs/wifi_only`, default false (owner, 2026-11-26, after OnStar kept
  asking for a bigger plan). On: no request leaves the car unless the connection is Wi-Fi
  (`upload/Net.open`); the Car data line says so. New key; nothing carries over.

## 2026-11-26 deltas (loudness by speed; T36)

- **Loudness by speed** (Screen & Sound ▸ Sound, `Ui.kt loudRow`): `sound/speed_loudness`, `off` /
  `gentle` / `strong`, default `gentle` (owner, 2026-11-26: "start moving forward with the speed volume
  trick"; on by default so it is heard without a visit to Settings). Lifts music's bass and treble with
  speed (`host/gm_ccpa/docs/13_AUDIO_ROUTING.md`, "Media shaping"). New key; nothing carries over.

## 2026-12-03 deltas (calls on the rail, Spotify to Now Playing; T41)

- **Call pill removed.** Its saved position, `gmccpa_call_pill` (`fx`, `fy`), is no longer read; the file
  stays on the head unit, unused. No setting replaces it: the rail's phone button answers (green) and
  hangs up (red), and the mic capsule mutes while a call is connected (`av/CallRail.kt`). The mute state
  is not stored; it ends with the call.
- **Driver display ▸ call status** (`ClusterLayout.call`, unchanged key): the card now shows the caller's
  initials in its green disc, the handset for a bare number.
- **Play Spotify on connect** (`AudioRoute.autoPlay`, unchanged key and default): opens Spotify by URL
  when the adapter takes one, then Now Playing once the phone plays (`av/AutoPlay.kt`); the icon tap and
  its template serve an adapter without `CAP_UI_URL`.

## 2026-12-01 deltas (loudness by speed in ten steps; T36)

- **Loudness by speed** (`Ui.kt loudRow`, an `EqStepper` − / +): the same key `sound/speed_loudness`,
  now `"0"` to `"10"` as text, default `"3"`. The old values read as steps (`SpeedLoudness.fromKey`):
  `off` 0, `gentle` 3, `strong` 6, so the stored setting and each phone's kept copy (`PhoneProfiles`)
  carry over without a migration; the next press writes the number. Each step is 1 dB of volume at
  speed; see `13_AUDIO_ROUTING.md`, "Media shaping".

## 2026-11-26 deltas (the equalizer; T37)

- **Equalizer** (Screen & Sound ▸ Sound, `Ui.kt presetControl` and `sound/EqualizerView`):
  `sound/eq_preset` (`flat` / `bass` / `vocal` / `treble` / `lively` / `custom`, default `flat`, so the
  sound is unchanged until a preset is picked) and `sound/eq_custom` (ten gains, `"0.0,…"`, ±12 dB in
  0.5 dB steps; malformed reads as flat). Owner, 2026-11-26: "after that the full fledged equalizer".
  Presets any time; dragging a band (in Park only, `CarGear.parked`) makes the curve Custom and saves it
  when the finger lifts. New keys; nothing carries over.

## 2026-11-26 deltas (the Silverado hotspot mode removed; T33)

- **Adapter Wi-Fi** (Advanced) is gone: the adapter's own access point is the only way the iPhone
  connects, as it always was on the Equinox. Its key `adapter_wifi/on` is removed at the app's start;
  `adapter_wifi/pass` and `ssid` (the access point's) stay.
- **Vehicle hotspot** (Advanced) is gone with it: the hotspot's name, password and channel
  (`hotspot_credentials`) are deleted at start (`AdapterWifi.forgetRetired`), as is the app's own
  pairing store `carplay_peers.bin`. Nothing carries over: nothing reads them.
- **CarPlay UI calibration** (Screen) always shows its slider now; its "needs adapter Wi-Fi" note went.

## 2026-11-26 deltas (settings per iPhone; T39)

- **Kept for each iPhone** (no row of its own; the Equalizer, Loudness by speed, Media pane and Screen
  layout rows say so): `phone_profiles/current` (the phone whose values are in place, its BR/EDR address)
  and `phone_profiles/p.<address>` (each phone's `sound/eq_preset`, `sound/eq_custom`,
  `sound/speed_loudness`, `media_pane/side`, `percent`, `shown`, `carplay_screen/mode`, as JSON). The
  settings themselves keep their keys; the profiles are copies taken and restored at a change of phone
  (`PhoneProfiles.kt`). Nothing to carry over: the first phone seen takes the values as they are.

## 2026-12-26 deltas (connecting ahead of the app; T25 step 2b)

- **Connect as the car starts** (CarPlay ▸ Phones, off by default until the phone is seen to stay
  connected; owner, 2026-12-26: "Let's move forward with faster connect"): `carplay_screen/connect_ahead`. On, every subscribe to an adapter whose
  `MGMT_INFO` says `"connect_ahead":true` carries `connect_ahead: 180`, and the adapter calls the phone by
  itself at the next power-on, for at most that many seconds with no app; off, it carries 0 and the adapter
  forgets. So a change shows at the start after the next connect. An older adapter is sent nothing. New
  key; nothing carries over.

## Version high-water

- `app/build.gradle`: `versionCode = AAB_VERSION_CODE env ?: 8`,
  `versionName = AAB_VERSION_NAME env ?: "4.0+…"`.
- **Doc 14 owns the running record** (its "versionCode is not
  `git rev-list --count`" bullet); read it there instead of trusting a number in
  this file, which went stale three times. Last copied here: **284
  `4.0+auto-corner`** (2026-12-23, PUBLISH_OK).
- Track: `automotive:internal`, status COMPLETED. Publishing only happens via
  `tools/build_aab.sh --publish` (`AAB_VERSION_CODE` env); nothing auto-publishes.
