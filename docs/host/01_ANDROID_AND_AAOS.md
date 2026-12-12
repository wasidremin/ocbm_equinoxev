# Android / AAOS host

> **STATUS:** CURRENT · single owner for this topic. Consolidated 2026-08-31 from pre-consolidation docs 59; the originals are in git history and in the 2026-08-31 backup. Correct this file in place — do not add a sibling.

The Android projection app and the AAOS integration points.

## GM app top bar — vehicle failure diagnosed, revised emulator verification (2026-10-03)

The 2026-10-03 upload (sessions `20261003-124244` and `20261003-124326`)
confirms the adapter settle fix: rejected length 40113 recovered to 945 within the
same request. First video was 14.468 s (3.242 s USB permission), then 10.440 s;
the longer seam rendered 4,673 frames with zero dropped AUs. These logs do not
prove binary MD5 provenance or every adapter feature, but show the new settle
code executing and successful projection.

The top-bar failure was geometric: live decor was **2629×967**, while metrics
reported 2914×1134. Subtracting a hardcoded 960 produced a **7 px bar**; its icons
and text scaled down with it. Do not use that layout-time "freed space" scheme.
The revised adapter path reserves an even ~8.3% strip BEFORE SUBSCRIBE using the
laid-out window. At 2629×967 it reserves 80 px and uses an 886 px video height;
layout, advertisement and touch share the negotiated snapshot. Wired static
advertisement is unchanged. Geometry diagnostics log changes rather than every
layout. Preview is hardware-free and sends no input commands.

The sidebar now has five controls: Home, Settings, Siri, Play/Pause, and one
Answer/End button. Rail width is 128 dp, circles up to 96 dp (adapted to available
height). Reset, Previous, Next and the separate Back/phone-home buttons are gone.
The phone button consumes existing per-call metadata: ringing takes Answer
priority, active/held/outgoing calls select End, no call disables it; session
teardown clears state. Adapter config explicitly advertises telephony HID.
Actual answer/hang-up behavior still requires the owner's phone and dongle.

Verification: API-32 APK compilation; Tier-0 receiver/pairing/protocol checks;
154 hardware-free app checks passed. All ten scale/sidebar combinations passed
actual preview bounds at the **2629×967 vehicle-sized emulator window**. This
proves layout, not GM compositor behavior or live phone commands.
Published by owner request to `automotive:internal`, COMPLETED, versionCode
**91**, versionName **4.0+topbar-sidebar-fix**. Upload and Play edit commit succeeded.

### Follow-up: reclaim the former GM status-bar region (source-only, 2026-10-03)

Version 91 made the custom bar visible, but the owner reports it occupies video
space rather than the old GM bar's empty region. Latest upload at 13:34 UTC,
session `20261003-133233`, confirms version `4.0+topbar-sidebar-fix`: decor stays
2629×967 versus 2914×1134 metrics, with an 80 px strip and 2468×886 video.
Those numbers alone do not establish the window's screen origin or the cause.

The sister app's `applyDisplayMode` sets `layoutInDisplayCutoutMode=ALWAYS` for
hidden-bar modes BEFORE measuring. GM CCPA had left that at DEFAULT and only
hidden the bars/set decor-fits false. The revised shared `DisplayPrefs.applyWindow`
applies the cutout policy to BOTH launcher (pre-SUBSCRIBE measurement) and picture
activity; it retains the existing edge-to-edge layout flags. Hidden status-bar
height now comes from stable status/cutout top insets, with the fraction only a
fallback when the platform provides neither. No metrics-derived expansion,
negative offsets, privileged overlay or runtime renegotiation is used.

New diagnostics include root screen origin, cutout policy/description and stable
status insets. **Cutout avoidance is a candidate vehicle cause, not established
by the uploaded logs.** On the AAOS emulator with a synthetic top/right cutout,
DEFAULT produces a 949×678 window at (0,90); ALWAYS exposes 1024×768 at (0,0),
with the custom strip using the measured 90 px top region.

Re-verified 2026-10-03 with a synthetic **top+left** cutout (safe insets 90/90):
FULLSCREEN and STATUS_HIDDEN both latch `strip=(90,cutout)`, put the bar at y=0,
and lay the video at `[0,90,1024,672]` (bar 90, video 582, bottom inset 96 above
the nav bar); all four screen-mode previews report `preview layout PASS`.
Four surface-corner taps normalize to `(0.003,0.009)`, `(0.996,0.009)`,
`(0.003,0.993)`, `(0.996,0.993)` within the video rectangle and send no command;
bar taps emit button callbacks only. A live display resize logs one
`topbar geometry mismatch root=1180x900 latched=1024x768` and centers the block;
a transient status bar logs `GM status bar reappeared — hiding custom bar without
moving video` and leaves the latched rectangle unchanged, then restores the bar.
Overlay disabled and resolution restored to 1024×768 (density 160) afterwards.
All four screen-mode preview checks pass; 155 hardware-free self-tests pass after
preventing live launcher measurements from racing the synthetic geometry tests.
API-32 APK build, diff whitespace check and documentation budget pass.

Published by owner request on 2026-10-03 to `automotive:internal`, COMPLETED,
versionCode **92**, versionName **4.0+topbar-space**; upload and Play edit commit
succeeded (the AAB was re-checked in place: its dex carries the new
`topbar geometry mismatch` / `display_geometry` symbols). Actual GM-region
recovery on the vehicle remains unverified — the emulator proves layout, not GM
compositor behavior.

### Follow-up: non-rectangular panel fitment (2026-10-18, vehicle-evidence)

The 2026-10-18 drive (v203 `4.0+insights-np-logs`, FULLSCREEN, custom bar on) settled what
the emulator could not: the 17.7" panel is not a rectangle. The window reports 2914×1134
with cutout bounding rects `Rect(0,0-2629,167)` + `Rect(2629,0-2932,1134)` — safe insets
0/167/285/0, stableStatus 166. The top edge slopes down left-to-right and the right side
is cut away, so the visible glass is effectively 2629×967 at offset (0,167).

The full-window capture proved the failure: the bar's right cluster is drawn right-aligned
to the 2914 window edge, putting the clock + outside temperature (the rightmost items)
at x 2700–2850 — on missing glass. The owner saw the left icons but no temp/time. Fix:
the bar background still spans the full window, but the cluster now starts left by the live
`displayCutout.safeInsetRight` (`GmTopBarView.rightInsetPx`, re-applied every layout from
`CarPlayActivity.placeTopBar`), and the right-cluster text/icons run larger (0.33–0.34h vs
0.30h) since the slope leaves less usable height at the right end. Temperature and clock
needed no new reads — VHAL temp (44° on the drive) and the system 12/24h clock were already
wired; they were clipped, not missing.

Settings ceilings raised to match the measured 285 px cutout: the "Right margin" stops go
(0,24,48,72,96) → (0,48,96,160,240,320) with nearest-stop mapping for saved 24/72 values,
and the "Right inset (dp)" slider caps at 320 (`DisplayPrefs.RIGHT_DP_MAX`) instead of 160.
Below these ceilings CarPlay's own right-edge UI and the video surface both stayed under
the cutout. Verified hardware-free: 7 new `TopBarFitTest` checks (cluster edge math,
nearest-stop mapping incl. retired values, ceilings ≥ 285) plus the full
`:app:testPlayReleaseUnitTest` suite green. On-car confirmation of the new cluster position
is pending the next drive.

### Earlier top-bar release (2026-10-02)

`wasidremin.gmccpa` has an opt-in Display → Top bar setting (default off,
next connection). The supplied `GmTopBarView.kt` drawing class is unchanged.
Only the adapter's app-pushed YAML path reserves the strip: measured panel height
× `HEIGHT_FRACTION` rounded even, then the remaining video height is UI-scaled.
At 2400×960 this is an 80 px strip, an 880 px video view, and 704 advertised pixels
at 125%. Wired static advertisement reserves nothing. Touch uses the video view's
own origin, not the top strip. Active negotiated geometry stays fixed until reconnect.

Before SUBSCRIBE, the actual bound activity must report zero status-bar insets
following full-screen application. Unknown/visible/timed-out insets reserve nothing.
The CarPlay window checks again before showing custom chrome; if a reserved strip
cannot safely be shown there, it returns to settings rather than draw duplicate bars
or silently alter negotiated geometry. A failed guard is not a perpetual
“next connection” setting change.

Clock uses the system 12/24-hour format. Profile initial comes from the saved phone
name (blank if absent). Outside temperature is read through CarPropertyManager with
vehicle display units; the read-only, `normal` `READ_CAR_DISPLAY_UNITS` permission is
declared, not climate-control permission. Denied/unavailable/invalid values hide the
field. Cellular signal remains omitted without requesting phone-state permission.
All seven button callbacks are wired: Home uses the existing navigation command;
Maps/Phone/Music requests log pending box support and do not invent opcodes.

Verification: API-32 compile, signed x86_64 APK, and **99/99 hardware-free app
self-tests passed** initially on the AAOS 14 emulator, user 10; the expanded
scale/sidebar/safe-area and screen-mode matrix now passes **153/153**. Real emulator window 1024×768
reported zero status-bar insets; preview reserved 64 px, view 1024×704, advertisement
820×564 at 125%. All seven taps emitted the expected callbacks; outside temperature
read **77°** using the emulator's vehicle units after the permission fix. Off preview
reserved zero. At an emulator display override of **2400×960**, all ten UI-scale /
sidebar combinations passed actual view-bound assertions: video `[0,80,2400,960]`
without rail and `[108,80,2400,960]` with the 160-dpi rail. Full-panel 125% advertises
1920×704; the rail version advertises 1834×704. Top-edge and bottom-right taps normalized
to approximately `(0.333,0.001)` and `(0.999,0.998)`; bar taps only emitted button
callbacks. Repeated Back/relaunch and Home/new-preview passed; that latter path exposed
old-task geometry reuse, fixed by closing only the previous preview before relaunch.
No CarPlaySessionService was present in preview. The small size-change trial did not
prove Activity recreation, and no leak audit is claimed. Emulator resolution restored
to 1024×768, top bar/sidebar off, scale 125%, safe-right 48 px after testing.
Preview creates no session, audio, renderer, or USB claim, and refuses a live session. No real phone projection, GM-window hideability, or visual photo
comparison is claimed. **Published by owner request on 2026-10-02** to
`automotive:internal`, COMPLETED, versionCode **86**, versionName
`4.0+7532873-topbar-test`; upload and Play edit commit both succeeded.

APK: `host/gm_ccpa/apk/gmccpa-debug-7532873-dirty.apk` (versionCode 85).
Hardware-free preview: `adb -s emulator-5554 shell am start --user 10 -n
wasidremin.gmccpa/.MainActivity --es run topbar_preview --ez enabled true`.

## GM vehicle telemetry: from capability probe to EV Insights

> **Corrected 2026-11-12: this is no longer temporary, and the car's results are in.** The probe
> below became EV Insights. It records on the car whenever the app runs, and with "EV Insights
> auto-upload" on (the default) it sends slim, thinned segments under a monthly data limit; the
> receiver holds about 7,000 of the car's reports since 2026-10-13, which is the evidence for what
> the Equinox exposes (`host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §13.1). The same recorder feeds a
> permanent drive log on the head unit (§13.4), the Insights tabs, and the Drive card on the driver
> display (§13.6); uploads are metered (§13.5). The "Removal" paragraph at the end of this section
> no longer applies: `telemetry/` is part of the app. `host/CarlinkAndroid`, named below, was
> removed from the fork on 2026-10-27. The rest of the section is the probe's original design
> record (2026-10).

**Real Equinox EV results (original text, superseded above): PENDING.** Nothing here establishes that a property or
permission works on the Chevrolet Equinox EV / Bosch VCUNH1 / `burmese_orange`
AAOS 14. Emulator observations are bench evidence only.

### Repository discovery and shipping identity

The current internal-track product is **`host/gm_ccpa/netprobe_app/:app`**, package
**`wasidremin.gmccpa`**, **`playRelease`**, `automotive:internal` / COMPLETED.
The owner approved this location after discovery: `host/CarlinkAndroid/:app` is
`zeno.carlink.ocbm`, sideload-only (`sideloadDebug`/`sideloadRelease`), not the
current Play product. Neither identity, signing configuration nor publishing
contract is changed. The rejected `:projection`/CarProjectionManager route is
not used. Existing launcher, USB attach, OCBM, projection, media and top-bar code
is unchanged apart from the settings launch action.

Shipping build: compile/target SDK 35, min SDK 26; optional manifest
`android.car` library with API-35 compile-only platform stubs, no packaged car
classes. Main manifest owns all components; distribution flavors do not replace
the launcher. `host/CarlinkAndroid` instead uses compile SDK 37, target 36, min 32
and `useLibrary("android.car")`. The GM app uses Views/native
`requestPermissions`, not Compose activity-result launchers. Existing settings
Capture actions export logs through SAF/removable storage/Downloads; telemetry
uses the same local-first SAF/removable-storage approach, separately from logs.
No existing FileProvider is present in the GM shipping app; no backend is added.

This is a **temporary diagnostic exception** to the historical "zero car
permissions" description below, not a privileged integration. The shipping GM
app already had CAR_POWERTRAIN, CAR_EXTERIOR_ENVIRONMENT,
READ_CAR_DISPLAY_UNITS and fine/coarse location. The probe adds only read/test
car declarations: CAR_INFO, CAR_SPEED, CAR_ENERGY, CAR_ENERGY_PORTS, CAR_TIRES,
CAR_DYNAMICS_STATE, READ_CAR_STEERING, CAR_MILEAGE, CAR_DRIVING_STATE,
CAR_IDENTIFICATION (each under `android.car.permission`). No HVAC or vehicle
control permission is requested, and no vehicle property setter exists.
A separate dataSync FGS permission/type covers local diagnostic recording only.

API-35 public `Car` constants contain INFO, SPEED, ENERGY, ENERGY_PORTS,
POWERTRAIN, EXTERIOR_ENVIRONMENT, READ_DISPLAY_UNITS, READ_STEERING_STATE and
IDENTIFICATION permission strings. TIRES, DYNAMICS_STATE, MILEAGE and
DRIVING_STATE are not public `Car` constants in that jar; literal names keep
compilation independent of their existence. All 23 requested headline property
constants are present in that compile jar. PermissionManager on the vehicle,
not compile availability, establishes platform existence and protection level.

### Run on the Equinox EV (no vehicle ADB)

1. Install **94 / `4.0+vehicle-telemetry`** through the existing Play internal-test
   listing. Published by owner request on 2026-10-09 to `automotive:internal`,
   COMPLETED; upload and Play edit commit succeeded. Version 93 was rejected
   because Play had already used it, so the existing `AAB_VERSION_CODE` override
   was raised to 94 without changing telemetry source. Confirm the installed
   version in the report; future uploads require a code above the Play high-water mark.
2. Park safely. Open **Settings → Logs → Capture → Vehicle Telemetry Probe**. It is
   a separate, non-exported, non-distraction-optimized Activity; it never opens
   automatically during projection/startup. Connection and census run only here.
3. Use **Request eligible runtime permissions once**, then review/refresh the
   census. Only defined, manifest-declared, denied dangerous permissions are
   requested. Fine location is paired with coarse as Android 12+ requires.
   Denials are recorded, never retried automatically. Signature permissions are
   inspected but cannot be acquired by ordinary runtime requests. OS dialog
   presentation is not observable: reports distinguish API request submission
   from an unknown actual displayed dialog. Previously submitted requests persist
   across reopening/restart; system app permissions can be changed manually.
4. First run **Start 60-second capture** parked; it stops automatically.
   For moving observations, start **Drive Capture** while parked, leave the
   detailed screen and drive normally, then return while parked and **Stop capture**.
   No overlays, audio focus or projection listeners are added. Current/changed
   UX restrictions are recorded separately, never labeled exact driving state.
   Unknown/restricted UX disables detailed actions. A manually started dataSync
   foreground service may continue recording while the Activity is hidden.
5. GPS collection is **off by default**. To test independent GPS, explicitly enable
   the raw-location checkbox before capture. It exposes precise coordinates/route
   in JSON/CSV/NDJSON exports; Markdown omits raw location events. Verify provider
   enabled state, permission grants and actual fixes, not just registration.
6. Export while parked. **Export latest report ZIP** opens the system document
   picker; select USB/storage destination and Save. If no picker exists, insert
   a removable USB stick and retry: the fallback writes
   `Android/data/wasidremin.gmccpa/files/vehicle-telemetry-<timestamp>.zip` on it.
   Read that folder on a computer after removing the stick. If neither is
   available, the exact local path is shown with a copy button; no external
   retrieval is claimed in that case. Cancelling the picker retains local data.
   **Clear probe data** confirms and deletes only telemetry files.

### Report interpretation and limits

Local directory: app-specific external `files/telemetry/<timestamp>/`, internal
files fallback if external storage is unavailable. Each capture gets a new
folder. `report.md`, typed `report.json` (including streamed raw live events),
timestamped `events-<timestamp>.csv` and raw `events.ndjson` contain device/build provenance, permissions,
full per-area read census, headline states, subscription attempts/statistics,
exact read exceptions, confirmed facts and inconclusive items. CSV includes
wall/elapsed timestamps, property timestamp, ID, area, status and value.
Unknown vendor properties are retained. Group bits: SYSTEM `0x1`, VENDOR `0x2`,
BACKPORTED `0x3`, OTHER otherwise. HVAC census access is not proof of control.

The public list may be **permission-filtered**: absence means not visible to this
UID, not proof GM's VHAL lacks it. Compile constant, platform permission existence,
manifest declaration, runtime grant, list exposure, initial read, registration
and real updates are separate facts. Null/non-AVAILABLE/status errors and
SecurityException are expected. SUBSCRIBABLE requires an available callback,
not merely accepted registration. Per-area stats include counts/frequency,
first/last, scalar or per-array-element extrema and distinct values. Distinct
sets cap at 10,000 and explicitly become lower bounds. Rates target 1 Hz,
clamped to supported ranges; configs demanding >5 Hz are skipped and recorded.
Every changing read-accessible returned config is considered, including unknown
vendor configs, without guessing or brute-forcing absent IDs.

Drive recording stops manually, at service teardown/disconnection/failure, OS
FGS timeout, or a protective 50 MiB raw-event / 100 MiB-free-space threshold;
resource/OS termination is not a completed drive test. Property and GPS listeners
are removed on stop; UX listener is removed at diagnostic service teardown.
Closing an active capture's screen deliberately leaves the started service alive;
closing an idle screen destroys its bound service. Process kill may leave flushed
raw files but an incomplete summary; no restart/resume is automatic.

Speed is m/s, range m, odometer km, battery level Wh (not percent), charge rate
mW (declared; it reads 0 throughout on the Equinox EV, `host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §13.1), temperature Celsius, tire pressure kPa, dimensions mm. WHEEL_TICK's Android
contract is cumulative signed counts `[reset, FL, FR, RR, RL]`; config `[wheel mask,
micrometers/tick FL, FR, RR, RL]`. Changed reset counts invalidate comparisons,
and user-start reset is specified, not vehicle-proven. Observe forward/reverse,
restarts, config scales and GPS accuracy before preferring wheel distance,
speed integration or GPS. No automated distance-source recommendation is made
without a physical-vehicle report and known moving/stopped intervals.

### Bench validation (not Equinox EV evidence)

The signed `playRelease` 93 / `4.0+vehicle-telemetry` AAB was bench-tested with
 the existing upload key; the same source was rebuilt and published as **94**
 after Play rejected the already-used code 93. Eleven telemetry JVM tests pass;
existing on-emulator self-tests pass 155/155; Tier-0 receiver/pairing/JNI,
docs and protocol checks pass. Normal launcher does not create ProbeService.
Runtime location/car denials cause no crash or automatic re-prompt. AAOS 14
bench capture verifies automatic 60-second stop, background drive recording,
manual parked stop, and UX callbacks transitioning false → restricted → false.
The final-source document-picker ZIP was retrieved and parsed: typed JSON,
23 headlines, 15 permission entries, timestamped CSV matching raw-event count,
and exact `playRelease` provenance. No physical-vehicle claims follow from it.

Full `lintPlayRelease` **fails** with 29 existing errors in unchanged
CarPlayActivity/MainActivity inset APIs versus minSdk 26 and USB receiver flags.
The probe's GPS MissingPermission error was repaired with explicit checking and
SecurityException handling; final lint has no telemetry errors. Existing lint
checks were not disabled or baselined. Temporary probe warnings include literal
English UI text, resource-name lookup (needed by the existing Gradle-free build)
and conservative usable-space checking. Real-car permission grants, moving
speed/wheel behavior, GPS fixes, removable-stick fallback, missing-car-library
startup and OS timeout execution still require separate verification.

Removal: delete the `telemetry/` production/test packages, VEHICLE_PROBE enum/row
and launcher case, two manifest components, ten temporary car declarations and
FOREGROUND_SERVICE_DATA_SYNC, plus the Gradle telemetry variant resource. **Retain** pre-existing powertrain/environment/units
and fine/coarse location declarations. Remove test dependencies only if no other
tests use them; update this section with collected evidence, not a dated sibling.

## The Android app is a THIRD-PARTY app, by decision (verified 2026-09-18)

`host/CarlinkAndroid` is two Gradle modules, and today's session settled which one is the AAOS
integration route:

- **`:app`** — applicationId `zeno.carlink.ocbm`. Owns the USB/OCBM transport to the CCPA adapter
  (`ocbm/UsbBulkTransport.kt`, `ocbm/OcbmClient.kt`). **This is the product for adapter-bridged
  CarPlay on AAOS**, and integrates as an ORDINARY third-party app — it declares zero car
  permissions.
- **`:projection`** (`com.carlink.projection`) — consumes a loopback TCP seam
  (`SeamListener.kt:78`, a `ServerSocket` on `SeamContract.LOOPBACK`), not the adapter, and its AAOS
  layer is built on `android.car.CarProjectionManager`. **That route is now rejected** — see below —
  so `:projection`'s AAOS layer does not have a path to ship as-is.
- `minSdk = 32`. The real target is a GM gminfo head unit on Android 12L; the AAOS emulator (API 35)
  used for the verification below is a bench, not the target.

**Verified on a running AAOS 15 image with `pm list permissions -f`:** `android.car.permission.
CAR_PROJECTION`, `ACCESS_CAR_PROJECTION_STATUS`, `CAR_NAVIGATION_MANAGER`,
`CAR_UX_RESTRICTIONS_CONFIGURATION`, and `CAR_DRIVING_STATE` are all `signature|privileged` —
unobtainable by a third-party app on a locked unit (the same `/system` write / signature barrier
recorded below for `MANAGE_USB`). `CAR_INFO` is the one exception, `normal`. Separately,
`CarUxRestrictionsManager` listening and `CarAppFocusManager` focus claims need NO permission at
all. The public SDK jar (`~/Library/Android/sdk/platforms/android-35/optional/android.car.jar`)
exposes 55 classes and contains neither `CarProjectionManager` nor `ClusterHomeManager` — both are
`@SystemApi`, which is why `car-system-stubs/` exists as a compile-only shim for `:projection` and
was never a route to a runtime grant.

**Consequence: `android.car.CarProjectionManager` / `ProjectionStatus` is REJECTED as the
integration route for `:app`.** The 3P substitutes actually shipped, all hardware- or
box-verified (see `host/CarlinkAndroid/OCBMANDROID.md` "3P native shell" for the wire-level detail):
an active `MediaSession` (drives the AAOS media card, cluster now-playing, and steering-wheel media
keys) in place of `updateProjectionStatus`; `Notification.CallStyle` for calls; `CarAppFocusManager`
for nav focus; `CarUxRestrictionsManager` listening for drive state (already this doc's own
"Drive state" pattern in `OCBMANDROID.md`, of reading a UX-restrictions signal instead of a gated
one). **Cluster video through `ClusterHomeManager` is out of reach for a third-party app** — do not
re-plan it against that API. **Corrected 2026-11-08:** that is not the only route. openautolink
(mossyhub, "driver-display maps", 0.1.575) shows CarPlay's cluster video on a 2024 Blazer EV
(GM VCU on AAOS 12L, `aegean_orange` VCUSR5-163, 2000x810 driver display) by opening an ordinary
Activity on the driver display, which GM exposes there as
a public Android display (`ActivityOptions.setLaunchDisplayId` after
`isActivityStartAllowedOnDisplay`; no privilege). The GM app does the same since 2026-11-08
(`nav/DriverDisplay`, Settings ▸ Navigation ▸ CarPlay map on the driver display, off by default),
decoding `CH_ALT_VIDEO`. The Equinox's VCU on AAOS 14 (`burmese_orange` VCUUL-13.1) exposes its
driver display that way too: display 2, 2000x810, 220 dpi, flags `0x4083`, start allowed, and the
first map frames rendered there on 2026-11-08 (`docs/ops/04_OPEN_ITEMS.md`). Every connect logs the
displays Android shows the app (`[cluster] display …` lines). Since Play 237 the map stays up through
whole routes; GM's page events reach the app through a service in GM's cluster category
(`nav/GmClusterPageService`, Play 238), so the map comes back when its page is picked again. CarPlay's
cluster stream carries the map only, so the app draws its own cards over the window: the turn (with
lanes, the turn after and route signs), now playing or a call, and the Drive card (Play 241–247,
Settings ▸ Driver display; `host/gm_ccpa/docs/SETTINGS_AUDIT.md`).

This finding is orthogonal to, and does not upgrade, the USB-handler squat below: squatting as
`android.car.usb.handler` buys silent USB device-permission arbitration only (confirmed narrow in
the "workaround" section), never a signature|privileged `android.car` grant. The two mechanisms
guard different resources and neither substitutes for the other.

### The steering-wheel call key never reaches a Play app (verified 2026-11-06; on the car 2026-11-21)

**The wheel** (2026 Equinox EV owner manual, "Steering Wheel Controls", read 2026-11-21):
- *A phone toggle.* Up answers a ringing call. Down declines a ringing call, ends a live one, or,
  with no call, mutes or unmutes the infotainment system.
- *The voice button.* Held, it starts a Bluetooth phone's assistant. Pressed and released while a
  call rings, it answers the call; during a call, it answers a second, waiting one.
- *The favourite switch,* on the back: next or previous track.

"No call" there means none on the car's Bluetooth: the iPhone's CarPlay calls are never on it.

If GM hands the toggle's up to Android as `KEYCODE_CALL`, it cannot answer a CarPlay call, because of
where stock AAOS 14 sends that key. On the car the toggle reaches no app at all (2026-11-21, below).
`CarInputService.dispatchKeyEventForDriver` (android14-release) handles `KEYCODE_CALL` itself,
ahead of every app. `handleCallKey`, on key up:

1. answers a ringing call that Android's Telecom knows about (`acceptCallIfRinging`);
2. ends a call if the car sets `config_callButtonEndsOngoingCall`;
3. hands the key to a projection app registered through `CarProjectionManager`, which needs the
   signature|privileged `CAR_PROJECTION` (above);
4. otherwise opens the car's dialer with `ACTION_DIAL`.

A long press does the same, ending in "dial the last number". The owner keeps the iPhone off the car's
Bluetooth, so Telecom knows of no call, and a press during a CarPlay ring opens the car's dialer.
AAOS 14 emulator: `cmd car_service inject-key 5` logged `CAR.INPUT: call key, launch dialer intent`, and
`com.android.car.dialer/.ui.TelecomActivity` came to the front.

**Closed, do not retry: registering the CarPlay call with Telecom as a self-managed call.** It would
make step 1 see a ringing call, but `TelecomServiceImpl.acceptRingingCallInternal` drops an accept for a
self-managed call ("self-mgd accept ignored"), so `Connection.onAnswer` never runs. The press is then
swallowed with nothing done. Telecom would also take ring audio focus and set `MODE_RINGTONE` for the
call (`Ringer.getRingerAttributes`: a self-managed call acquires focus). A managed `CALL_PROVIDER`
account needs the driver to enable it in a Settings screen AAOS does not have, and would put the call
in the car's own phone UI.

What the app does instead (`av/WheelCall.kt`, versionCode 233):

- **The voice button is the call's one button.** It reaches the app as the digital assistant (T14).
  While a CarPlay call rings it sends Answer instead of Siri, the way GM's push-to-talk answers a
  Bluetooth call (233; on the car 2026-11-21). During a live or dialling call it sends End (263, owner
  2026-11-21), because the toggle cannot. A waiting call takes the press ahead of the live one, so it
  is answered, as the manual says the button does. With no call the press is Siri. The rule is
  `WheelCall.oneButtonAction`, the same as a headset's button. Emulator: `inject-key 231` reached the
  assistant session; the self-test answers, ends, and leaves Siri alone with no call.
- **A phone key that reaches a window or the media session acts on the call.** `CALL` or
  `HEADSETHOOK` answers a ringing call; `ENDCALL` declines or hangs up. This covers GM if it routes the
  rocker differently from AOSP: GM sends wheel media keys through its own `com.gm.rhmi` (uid 1000)
  rather than `CarInputService`'s media-key path. `input keyevent KEYCODE_CALL` reached the window on
  the emulator; `KEYCODE_ENDCALL` never reaches an app.
- **`HEADSETHOOK` during a live call ends it** (Play 261, 2026-11-21; issue #4 on
  wasidremin/ocbm_equinoxev). That is what Android's Telecom does with a headset's button
  (`CallsManager.onMediaButton`, short press). Before, the press went on to the media session's
  play/pause and reached the iPhone as a media key in the middle of the call. Unit test
  (`WheelCallTest`) and the emulator self-test; GM has never sent this key.
- **Logging.** Every key the app's windows or media session receive is logged as `[call ] key …`, and
  the CarPlay screen losing focus during a call is logged too. If GM keeps AOSP's routing, a toggle press
  during a ring shows as `CarPlay screen lost window focus while a call rings`, followed by the car's
  dialer.

**The car, 2026-11-07 to 11-18 (233–260; the uploaded logs, read 2026-11-21).**
- *The adapter's half works.* The call pill's (removed 2026-12-03, T41) Answer and End reached the iPhone every time it was
  used: `telephony idx=1` or `idx=3 sent=true`, then iOS opened or closed the call's audio (2026-10-20,
  10-27, 11-03, 11-06, 11-12). On 11-12 the call audio started 0.3 s after Answer.
- *No wheel phone key has been seen.* Three calls rang (11-08, 11-09, 11-12) and four were placed.
  No `CALL`, `ENDCALL` or `HEADSETHOOK` reached a window or the media session. The voice button was not
  pressed during a ring, and the CarPlay screen did not lose the foreground while a call rang. So
  either the toggle was not used, or it did nothing the app can see. The 11-08 and 11-09 calls were
  answered 4.6 and 4.8 s into the ring with nothing from the app or the adapter: on the iPhone.
- *During a live call* the CarPlay screen lost the foreground on 11-09 and on 11-12 (for 31 s, 4 s
  after the pill answered). What took it is not logged: an app cannot name another app's activity.
- *What GM does deliver:* the voice button, as the assistant (`flags=0x23`, 14 presses since
  2026-10-27), and the favourite switch. For a track skip `com.gm.rhmi` (uid 1201000) sends
  `KEYCODE_F7` to the focused window, then skip-next on the media session 5–19 ms later (all 9
  presses, 2026-11-08 to 11-14).

**The car, 2026-11-21 (262; the drive test, the uploaded log read the same day).** Two calls, one
placed through Siri and one that rang.
- *The voice button answers.* Pressed 6 s into the ring, it logged `voice button (wheel button
  (assistant session, flags=0x23)) while a call rings -> answer sent=true`; `telephony idx=1` reached
  the iPhone, which set up the call's audio 0.6 s after the press, and it played at 1.3 s.
- *The toggle does nothing.* The owner tried it during the calls, following the drive test: "the
  call buttons did nothing". No key reached a window, the settings screen or the media session (no
  `[call ] key` line in the whole log), and the CarPlay screen kept focus through the ring, so the
  car's phone screen did not open. GM keeps the toggle below every app and, with no Bluetooth phone,
  does nothing with it. The one focus change during a call, 131 ms at 10:35:50 local, is not explained.
- *The voice button during a call reached iOS as Siri, and iOS ignored it.* The owner pressed it four
  times in the first call and once in the second, to see whether it would show: each logged `Siri
  press sent=true` and `requestSiri` went out, but iOS opened no Siri audio and changed no mode. That
  dead press is what 263 turns into End.
- The first call was ended with the pill (`phone button 3`); the second from the phone's side.

So the toggle is out of reach for this app, and the voice button carries the call: answer while it
rings, end while it is up. Not yet on the car: the End press (263) and a waiting call.

### The steering-wheel voice button starts Siri (T14: raised 2026-10-26, works on the car since 2026-10-27)

> Moved here from `docs/ops/08_FUTURE_TASKS.md` T14 on 2026-11-12, when the task was done. References
> to "T14" elsewhere mean this section.

**Why.** The owner keeps the iPhone off the car's own Bluetooth, because the car then takes the
calls. On AAOS the wheel's push-to-talk is routed by `CarInputService`:
- A short press goes to the selected digital assistant.
- A long press goes to projection receivers (system-only), then a Bluetooth phone, then the
  assistant (source.android.com automotive voice "Integration flows").

With no Bluetooth phone, both presses end at the assistant, which is Google Assistant.

**State.** The app declares itself an assistant candidate (`voice/SiriAssistant.kt`, ported from
`host/CarlinkAndroid/.../voice/`, emulator-proven there). It is inert until the driver picks it under
Settings ▸ Apps ▸ Default apps. Selected, a press reaches `SiriAssistantSession.onShow`, which sends
the same Siri press/release pair as the sidebar button. Settings ▸ Voice shows the state and a Choose
button when the car has a picker.

At every start the app logs
`voice: assistant role available=… heldByUs=… current=… picker=…`. That line answers whether GM
exposes the choice at all; the VCU has no adb to set it otherwise. Cost of selecting: Google
Assistant ("Hey Google", car voice commands) is off, and the default `SpeechRecognizer` is a stub
that refuses.

**Car result (2026-10-27, versionCode 220).**
- **The picker exists.** The log shows
  `picker=com.android.car.settings/…AssistantAndVoiceSettingsActivity`, `current=com.google.android.carassistant`.
- **Selection works.** At 11:05:21 the app logged "selected as the car's assistant".
- **The button works.** Four wheel presses each logged `wheel button (assistant session,
  flags=0x23) -> Siri press sent=true`. Each time, iOS opened the `speechRecognition` input stream
  and Siri spoke.
- **Siri heard nothing.** Holding the role makes Android silence the app's `VOICE_COMMUNICATION`
  mic: zeros, with no error. See `host/gm_ccpa/docs/13_AUDIO_ROUTING.md` §4.

The fix records with `VOICE_RECOGNITION` while the role is held.

**Car result (2026-10-27 evening, versionCode 221).** Siri heard the driver. The 21:28:50 Siri turn
logged `capture #2 heard: VOICE_RECOGNITION peak 5746 (-15 dBFS), 5/266 chunks all-zero,
silenced=false`, and placed the call that followed. The two calls also captured real speech
(`peak 9541 (-11 dBFS)` and `peak 12633 (-8 dBFS)`). The owner confirms the far end heard them on
the first call.

**Done means.** The `voice:` line shows a picker, GM CCPA can be selected, and a wheel press during
CarPlay logs `voice: wheel button … -> Siri press sent=true` and brings up Siri. Siri hears the
request: `capture #N heard: VOICE_RECOGNITION …` shows a real peak, with no all-zero `E`. All of it
was met on 2026-10-27. One question remains open: whether calls echo for the far end while the role
is held (`host/gm_ccpa/docs/13_AUDIO_ROUTING.md` §4). No echo was reported on that drive.

**Calls (233, 2026-11-06; 263, 2026-11-21).** The wheel's phone toggle never reaches a Play app
("The steering-wheel call key" above). So while a CarPlay call rings, this button answers it instead
of starting Siri (`voice button (…) while a call rings -> answer sent=true`), as the 2026 owner
manual says it does for a Bluetooth phone's call: seen on the car on 2026-11-21. From 263 a press
during a live call ends it (`… while a call is up -> end sent=true`); iOS ignored a Siri press during
a call five times out of five that day, so nothing is lost. Not yet on the car.

## GM AAOS USB permission handler

<!-- absorbed: ../host/01_ANDROID_AND_AAOS.md -->

### The symptom

On a GM AAOS head unit (2024 Silverado ICE, `gminfo37`, build `W231E-Y181.3.2`, Android 12L / SDK 32)
the USB permission dialog for the OCBM adapter (`0x1314:0x2d00`) **reappears on every connect and after
every power cycle**; the "always allow / remember" checkbox never sticks, and the device is treated as
new each time. This is a **head-unit-side** problem, not an adapter-firmware one — but it gates the
whole seamless-connect experience for any third-party OCBM host app, so it lives here.

Evidence base: two independent static analyses of the Y181 `86331654` partition images — all six USB
framework classes decompiled and confirmed **byte-equivalent to stock AOSP 12** (GM changed no USB
Java). Full write-up and file/line citations are in the resources repo,
`gminfo_resources/analysis/platform_faq.md` §2 (+ the 2026-08-17 corrections). This doc is the
CCPA-project-facing summary and the action item.

### Root cause — a dangling resource, not a missing app

`framework-res.apk` `res/values/strings.xml:497`:

```xml
<string name="config_UsbDeviceConnectionHandling_component">android.car.usb.handler/android.car.usb.handler.UsbHostManagementActivity</string>
```

`UsbHostManager.usbDeviceAdded()` branches on that:

```java
if (getUsbDeviceConnectionHandler() == null) getCurrentUserSettings().deviceAttached(newDevice);          // stock path — consults the "always" map, issues implicit grants
else                                         getCurrentUserSettings().deviceAttachedForFixedHandler(...);  // ALWAYS taken here
```

The component is set but the package `android.car.usb.handler` is **stripped from the image** (verified
four ways incl. a raw dex-descriptor grep across all three partitions). So `deviceAttached()` — the path
that reads the default-app map the "always" checkbox writes and issues the implicit grant — is **never
reached for any USB host device.** `deviceAttachedForFixedHandler` instead throws `NameNotFoundException`
and returns. Separately, the genuinely-persistent store `usb_permissions.xml` (written only by
`setDevicePersistentPermission`) has **zero callers image-wide**, so it is never populated either. The
in-memory grant map is keyed on `/dev/bus/usb/BBB/DDD`, which changes on every enumeration — hence
"prompt every time," including on a hot replug within one boot.

**Precise scope — the dead-end is NARROW (this corrects an earlier overstatement).** It kills only the
*implicit-grant + resolver-launch for an untrusted third-party app, for a host-mode device*. It does NOT
break native projection or storage, because:

- The `UsbDevice` is still created (`mDevices.put`, line 292) and the `USB_DEVICE_ATTACHED` broadcast
  still fires (line 660) before the throw — `getDeviceList()` still returns the device.
- **System / privileged apps skip the resolver:** `hasPermission` line 122 short-circuits
  `uid == 1000 → true`, and any `MANAGE_USB` holder opens devices directly. GM's own
  `com.gm.lcm` / `com.gm.hmi.connection` / `com.gm.hmi.settings`, Google's apps, SystemUI and
  CarSettings all hold `MANAGE_USB`.
- **Wired CarPlay** = `/system/app/GMCarPlaySrc/GMCarPlay.apk` (system app, Cinemo receiver).
  **Wired Android Auto** = AOA **accessory** mode → `accessoryAttached()`, a separate ungated path;
  `/system/app/GMGALSrc/GMGAL.apk` is a system app too.
- **USB storage** never uses `UsbManager` permissions — kernel `usb-storage` → vold →
  StorageManager/DocumentsProvider.

So the only thing that dead-ends is **exactly our case**: a sideloaded third-party app claiming a
host-mode vendor device (`0x1314:0x2d00`) with no kernel driver and no privileged system claimant. It is
also why GM never noticed — everything GM ships is privileged and routes around the broken handler.

**Equinox EV (`burmese_orange`, Android 14 / SDK 34) is not this unit.** Corrected 2026-09-15 from
Play-app logs (`wasidremin.gmccpa` v=4.0+usb-inventory, user 12): `FEATURE_USB_HOST=true` but
`UsbManager.getDeviceList()` contains **only** the SoC xHCI roots and a Microchip USB24915P /
USB249XX NCM/IAP bridge (`0424:4915`, `0424:49a0`, `0424:4911`). `0x1314:0x2d00` never appears, so
`USB_DEVICE_ATTACHED` never fires and there is no Allow dialog. The Silverado claim that
`mDevices.put` still exposes the adapter to third-party apps **does not hold here** — that data port
is GM’s iPhone CarPlay jack, not a generic USB host. Full account:
`host/gm_ccpa/docs/14_LESSONS_LEARNED.md`. Do not apply the squat, the “always allow” persistence
work, or a new APK to this vehicle until `deviceList` actually lists `1314:2d00`.

**That "never appears / no Allow dialog" sentence was the pre-composite state and is now superseded.**
With the `accessory,mass_storage` composite (uDisk, §E1 / `14_LESSONS_LEARNED.md` §5), `1314:2d00`
*does* enumerate on the Equinox, `USB_DEVICE_ATTACHED` *does* reach `UsbAttachActivity`, and the
app's own `requestPermission()` *does* raise an Allow dialog. Device-confirmed in the 2026-10-22 car
capture: `deviceList` lists `0x1314:0x2d06 Auto Box (announce)` → `0x2d00`, `[usbdiag] ATTACH is the
OCBM adapter, permission held=false`, then `usb permission granted +38912ms after attach (via
broadcast)` — the 39 s is the driver physically tapping, not a system delay.

### VERDICT (2026-10-23): the per-drive Allow popup CANNOT be made persistent by a Play app on a stock Equinox EV

This is the definitive answer to the recurring "why must I tap Allow every startup" question, so it
is not re-investigated. The popup is a **GM VCU platform defect**, not an app fault. Android persists
a USB device grant by exactly two mechanisms, and VCUUM-274.4 has broken both:

1. **"Always" → default-handler map.** The implicit-grant path (`UsbHostManager.usbDeviceAdded` →
   `deviceAttached()` → `grantDevicePermission`) only runs when
   `config_UsbDeviceConnectionHandling_component` is empty; when it names a component, the
   fixed-handler branch runs instead and the "Always" choice is never read. On the Equinox the
   package `android.car.usb.handler` is **absent**. (Corrected 2026-11-06: the log line
   `Unknown package: android.car.usb.handler` this used to cite is GM CCPA's own
   `getApplicationEnabledSetting` probe failing, not the platform's. It shows the package is missing,
   not what the config names.) That the config names it is inferred from the attaches: from
   2026-09-30 to 11-02 the car delivered about 600 `USB_DEVICE_ATTACHED` broadcasts for the adapter
   and never once started `UsbAttachActivity`, whose device filter matches it. That is the
   fixed-handler branch with its package missing (broadcast, failed lookup, return), not the resolver.
   From the USB bridge build on, the app logs the value
   (`usb: config_UsbDeviceConnectionHandling_component = …`). There is nothing for an "Always"
   checkbox to write to.
2. **`setDevicePersistentPermission` → `usb_permissions.xml`.** That store has **zero callers
   image-wide**, and a `/data` app writing it directly is a SELinux `neverallow`
   (`plat_sepolicy.cil:6707`).

So the dialog the driver taps is SystemUI's **one-shot** permission prompt. Its grant is keyed to the
device's `/dev/bus/usb/BBB/DDD` node, which is re-assigned on every enumeration — new node each boot
→ fresh prompt each boot, by construction.

**Closed, do not retry (all device- or decompile-confirmed):**
- Package-name squat as `android.car.usb.handler` *in the Play app* — not Play-shippable (reserved
  `android.*` id). This line used to add "dead on the EV (handler component absent)"; that was wrong
  (2026-11-06): an absent package is the gap the squat fills. As a separate sideloaded app it is
  open, and built: "The USB bridge (2026-11-06)" below.
- Pre-seeding / writing `usb_permissions.xml` from the app — SELinux `neverallow`.
- `pm grant … MANAGE_USB` over adb — `MANAGE_USB` is `signature|privileged` with no `development`
  flag; `pm grant` returns "not a changeable permission type". No `appops` or `cmd usb` grant verb
  exists either.

**The only path to a true zero-tap grant for the Play app alone** is to stop being a `/data` app: a
`/system/priv-app` install holding `MANAGE_USB`, or a platform-signed app. (The other path is a
sideloaded app under the handler's name, which needs the car to let an app be installed: "The USB
bridge (2026-11-06)".) Both require writing the system partition,
which the locked VCU does not permit without an unlocked unit / root route that has not been shown to
exist on this vehicle. Short of that privilege level, **one Allow tap per drive is the floor on a
stock car.**

What the app already does to minimise it (so there is no further in-app win here): on a cold attach it
skips the futile 8 s system-dispatch wait and self-requests immediately; it defers the dialog while
the display is off (warm-up) and re-raises it on the next 250 ms claim-loop poll once the screen wakes
(`UsbBulkTransport.dialogDeferredForDisplay`); and
`MainActivity.maybeRelinkOnResume` re-claims when the app is opened with a failed claim and the
adapter on the bus. **Since 2026-12-12 the claim loop's ten minutes count only time with the screen
on** (`ocbm/LitClock.kt`; the loop logs `screen off — the wait for the adapter stops counting` and
`screen on — the wait for the adapter counts again (Ns of 10 min used)`). On 2026-12-11 (Play 279)
the car powered the USB port at 04:16 with the screens dark (the adapter's `uptime_s` at the
connect), the wait gave up in the dark, and at 05:42 the car started with the hidden cluster screen
in front instead of the main screen, so the resume relink did not run either; CarPlay came 52 s
later, when the driver left that screen (`docs/host/02_GM_AAOS_FIELD_REFERENCE.md`, the Car App
Library bullet). Now a dark wait is still running when the screen comes on and raises the dialog
then. Emulator, 2026-12-12: 36 s with the screen on were counted and 28 s asleep were not. Not yet
on the car. The tap is surfaced as early as the platform allows; it cannot be eliminated or
auto-dismissed.

Until 2026-10-27 the "re-raises once the screen wakes" step did not exist. Nothing re-checked the
display after a deferral, so the dialog waited for the claim loop's 30 s re-raise
(`REQUEST_INTERVAL_MS`). The car wakes with the adapter enumerating about 8 s later and the screen still
dark, so every such start lost roughly 30 s. The startup lines (`[startup] startup: permission +N`)
show it: +31.5 s on 2026-10-27 21:25, +38.9 s on 2026-10-22, +34.9 s and +31.8 s on 2026-10-23. Starts
with the screen already lit took 1.7-2.1 s. In the 2026-10-27 start the dialog appeared at +30 s and
was accepted 1.4 s later.

**Log-confirmed unique (POTATO capture, 2026-08-17).** A sweep of ~4.9 GB of real `adb logcat` from this
unit (43 boots, `/Volumes/POTATO/logcat`) found `Default USB handling package (android.car.usb.handler)
not found` **1,176 times and it is the ONLY variant** of the "handling package (X) not found" grant
signature — no sibling handler is broken this way. 148 packages log as "allowlisted but not present," but
that set is inert for squatting (test apps, RRO theme overlays, stripped stock apps — nothing consumes
them via a grant-by-name path); the two config pointers whose targets are also absent
(`config_carrierAppInstallDialogComponent`→`com.android.simappdialog`,
`config_overrideComponentUiPackage`→`com.android.stk`) show **0 live launch/resolve refs** (dead
SIM/carrier flows that never fire on this vehicle). A separate, murkier surface exists — service-bind
failures for GM/Google components (`com.gm.permissionproxy/.PlatformPermissionService`,
`com.gm.vmsplugin/.VMSClusterService`, …) — but those are mostly present-but-failing, not absent, and are
not the same ungated grant primitive. A rigorous per-`config_*`-pointer exploitability sweep (present vs
absent × consumer signature-gate) is in progress to confirm the USB handler is the sole EXPLOITABLE
instance; update this line with its verdict.

### The USB bridge (2026-11-06): the squat as a separate sideloaded app

Adapted from enigy's Carlink bridge ([enigy/carlink](https://github.com/enigy/carlink) `bridge/`,
Unlicense), which serves their Play app `com.enigy.carlink3` on 2024+ Silverado/Sierra (GM Info 3.7).
It is integration (B) of the pending task below, except that the bridge relays the bulk stream
instead of handing over the usbfs fd, so the app keeps its Java USB path's framing and needs no
libusb.

- **What it is.** `host/gm_ccpa/netprobe_app/bridge` builds `android.car.usb.handler` with no
  activity and an exported `BridgeService`, signed with the upload key
  (`gradle :bridge:assembleRelease`). It never goes to Play. It serves only `wasidremin.gmccpa`
  signed by the Play app-signing or upload certificate, or installed by Play (`CallerCheck`). The
  binder contract is `netprobe_app/bridgeapi/.../BridgeProtocol.kt`, which both builds compile;
  it is hand-written because `tools/build_apk.sh` is kotlinc-only.
- **How the app uses it.** `ocbm/UsbBridge.kt` binds it; `UsbBulkTransport` asks it whenever the
  app's own UID lacks the grant. When the bridge holds it, the claim goes through the bridge: bulk IN
  arrives on a socket, writes are binder calls, and the transfer sizes and timeouts are a direct
  claim's. When the bridge holds none, the app claims directly with its own dialog, as before. That
  happens when the adapter attaches while another Android user is in front: enigy's truck log
  2026-10-09 shows an attach during boot, under the headless system user, never granted to the
  driver's copy.
- **Why it may cover most starts here (unverified).** The head unit sleeps rather than reboots
  between drives (2026-09-21: the app process was up from 17:24 to 01:02 across a drive), so user 12
  is in front when the adapter enumerates, about 30 s after power.
- **The install is the open risk.** The car has no adb. The route is a USB drive and the hidden Files
  app (Settings ▸ Advanced ▸ USB bridge ▸ Open Files). On the AAOS 14 emulator, Files
  (`com.android.car.documentsui`, opened with `ACTION_VIEW_DOWNLOADS`) hands the APK to the installer,
  which stops at "not allowed to install unknown apps from this source". Its Settings button lands on
  `com.android.car.frameworkpackagestubs/.Stubs$ManageExternalSourcesActivityStub`, which only toasts
  "Manage Unknown App Sources is not supported on this device". If the Equinox resolves the same stub,
  the bridge cannot be installed without adb, unless the car already allows Files. The app reports
  which screen answers `ACTION_MANAGE_UNKNOWN_APP_SOURCES` and any install-blocking user restriction,
  in the USB bridge row and in the log (`usb bridge: …`). enigy's install steps were proven on Android
  12, not 14.
- **Other owners report no working install on current Equinox EV software (searched 2026-11-06).**
  - JTech Forums, "Sideloading apps on the Chevy Equinox EV" (2026-05-17), on an Equinox EV after
    GM's update put YouTube and Chrome in the Play Store. An APK on a USB drive, opened from Chrome's
    file picker, was refused as "unknown sources blocked", and the 2025 route "doesn't work
    anymore". That route was a Silverado EV Forum guide, which says it also worked on the Equinox
    EV: Amaze File Manager, published through a personal Play account, opened the built-in file
    manager. One later post (2026-10-19) says "they now have something for the Chevy", with no
    detail, and was questioned at once.
  - The 2025 guide's author found no "install unknown apps" switch on the car. Equinox EV Forum
    threads from 2025 are titled for running apps "without SQBR6 update". They say GM "buttoned down
    the hatches on side loading APKs" and left out the Files app. Only search excerpts were read; the
    forum blocks automated reading.
  - adb is closed. XDA's "General Motors Google Built-In – Tinkering" thread reports adb restricted
    to GM's own secured client. A JTech member's Android 14 GM car switched USB debugging back off at
    once.
  - OpenAutoLink is a wireless Android Auto app for AAOS, developed on a Blazer EV. The droidfeats
    writeup of it (2026-09-13) says "GM production head units do not allow ADB installation or APK
    sideloading", so it ships only through Play. It also hits the USB permission prompt on every
    connection, even with Always allow ticked, which is the floor in "VERDICT (2026-10-23)" above.
  - The JTech refusal had Chrome as the installing app, not Files, so the Files route itself is
    unreported on the Equinox. It needs the same unknown-sources consent, so it stops at the same
    place unless Settings has the switch or GM already granted it to Files. The USB bridge row
    reads which applies on the car.
  - Expect the install to be refused, and one Allow tap per drive to stay the floor.
- **Verified so far (emulator, 2026-11-06),** with the debug build `android.car.usb.handler.debug`,
  which installs beside the emulator's own handler: binding, the caller check, the status line, Open
  Files, and the installer's refusal above. The USB relay itself is untested, because the emulator has
  no adapter.

### The workaround — "package-name squat" (CONFIRMED by decompile, NOT device-tested)

`deviceAttachedForFixedHandler` (`UsbProfileGroupSettingsManager.java:658`):

```java
Intent intent = createDeviceAttachedIntent(device);
mContext.sendBroadcastAsUser(intent, UserHandle.of(ActivityManager.getCurrentUser()));
try {
    ApplicationInfo appInfo = mPackageManager.getApplicationInfoAsUser(component.getPackageName(), 0, mParentUser /* =10 */);
    mUsbService.getPermissionsForUser(UserHandle.getUserId(appInfo.uid)).grantDevicePermission(device, appInfo.uid);  // ← SILENT, per attach
    Intent activityIntent = new Intent(intent).setComponent(component);
    try { mContext.startActivityAsUser(activityIntent, mParentUser); }
    catch (ActivityNotFoundException e) { /* logged; grant already happened */ }
} catch (PackageManager.NameNotFoundException e2) { /* the current dead-end */ }
```

If a third-party app is installed **under the package name `android.car.usb.handler`, in the foreground
user (user 10)**, the framework resolves *that app* and grants it device permission **silently on every
USB attach** — no dialog, no root, no persistence needed (re-granted each attach, which is behaviourally
"always allow").

**What the name buys, and what it does NOT.** It grants exactly one power: **USB device-permission
arbitration for host-mode devices.** It is not a privilege escalation. A `/data` install is
`untrusted_app` regardless of name — no platform signature, no system UID, no `MANAGE_USB`, no access to
`/data/system/users/*` (that write is a SELinux `neverallow`, `plat_sepolicy.cil:6707`, so the
"pre-seed `usb_permissions.xml`" idea is **refuted** for any third-party app). The tradeoff: the
squatting app becomes the fixed handler for **every** USB device on the vehicle — filter hard on
`0x1314:0x2d00`, ignore everything else, and provide a no-display `UsbHostManagementActivity` that
`finish()`es immediately.

**REFUTED — `adb pm grant MANAGE_USB` cannot upgrade the squat into a third-party arbiter.** The
tempting shortcut ("grant the handler `MANAGE_USB` over adb, then it can `grantPermission(device,
zeno.carlink.ocbm)` for a SEPARATE app, exactly like the real car-usb-handler") does not work on this
image. `MANAGE_USB` is `signature|privileged` with **no `development` flag** (Y181,
`gminfo_resources/analysis/platform_faq.md:157`), and `pm grant` only mutates runtime/`dangerous` perms
or signature perms carrying `development` (that is why `WRITE_SECURE_SETTINGS` is adb-grantable and this
is not). `pm grant android.car.usb.handler android.permission.MANAGE_USB` returns **"not a changeable
permission type"** — the SAME result GM's own research got testing signature-level
`gm.permission.ACCESS_ONSTAR` / `ACCESS_IPC_HUD` (`gminfo_resources/research/security/
SHELL_ACCESS_ESCALATION_Jun2026.md:38`). Even if it were changeable, `privileged` means it is only
grantable on the `/system/priv-app` path, which needs `/system` write (root / verified-boot off) the
locked GM does not give. There is no `appops` for USB management either. So on a `/data` sideload the
squat's grant lands on **its own UID only** — the "system app blesses our separate app" mechanism
requires a PRIV-APP install (fine on the Pi, unavailable on the locked truck). This is what forces
integration option (A) below: the claiming app must itself carry the `android.car.usb.handler` name.

**Verified installability (this build):** `ParsingPackageUtils.validateName` has no `android.*` prefix
reservation; PMS reserves only the literal `"android"` and `android.uid.*`; the `privapp-permissions` /
`install-in-user-type` config entries for the name do not reject a `/data` install. **Must be user 10,
not user 0** — a user-0 install resolves in the wrong `UsbUserPermissionManager` and does nothing; the
`UserHandle{0}`/`UserHandle{10}` log pair is the "app absent in that user" signature.

**Install route caveats (unverified on this build):** `adb install` accepts the name, but getting adb on
the locked unit is its own problem (ADB is OTG-only on the center-console Type-C, CAN-gated). A 3P
installer / AltStore-style route calls the same `PackageInstaller` API — the name is not the blocker,
the unknown-sources / `REQUEST_INSTALL_PACKAGES` policy is, and that is untested. Not Play-shippable
(reserved `android.*` namespace). A future GM OTA shipping a real `CarUsbHandler.apk` would collide with
the `/data` package.

### PENDING TASK — build + on-vehicle test of a handler-squat proof app

**Goal:** confirm on the actual head unit that the silent grant fires, before committing a real app to
the name.

> **STEP 1 DONE (2026-08-17): the proof app is built.** Module `host/CarlinkAndroid/usbhandler`
> (`:usbhandler` in the Gradle build), package `android.car.usb.handler`, `assembleDebug` green. It is a
> SEPARATE module so the daily-driver `:app` (`zeno.carlink.ocbm`) is untouched. The merged manifest was
> verified to emit package `android.car.usb.handler` + activity
> `android.car.usb.handler.UsbHostManagementActivity` — byte-identical to GM's
> `config_UsbDeviceConnectionHandling_component` string. Structure mirrors AOSP
> `packages/services/Car/car-usb-handler` (same package + `.UsbHostManagementActivity`, the
> `USB_DEVICE_ATTACHED` intent-filter + `usb_device_filter` meta-data); two deliberate divergences:
> **NoDisplay** instead of the Dialog picker, and **no `MANAGE_USB`** (signature|privileged; a `/data`
> install can never hold it — SELinux — and does not need it: the framework grants *to* us). The device
> filter is a catch-all `<usb-device/>` on purpose — the fixed handler sees every device, so this is also
> how an unknown adapter (a C2Air) gets its VID/PID logged the first time it is plugged in;
> `UsbGrantProbe` does the CCPA-vs-other classification in code and only OPENS the CCPA-OCBM
> (`0x1314:0x2d00`), releasing and closing immediately so it never blocks the real host app's claim.
> **STEPS 2–4 DONE (2026-08-17, on-vehicle) — PASS.** Log `~/Downloads/log.txt` (2024 Silverado
> `gminfo37` Y181), one boot, A/B in ~2 min:
> - **Squat present, user 10:** two CCPA-OCBM attaches (`/dev/bus/usb/001/009`, then `…/010` on replug),
>   framework launched `android.car.usb.handler/.UsbHostManagementActivity` **from uid 1000** (the
>   fixed-handler path), and both times `hasPermission=TRUE … no dialog`, `open OK: claimIf0=true`. The
>   `Default USB handling package (android.car.usb.handler) not found` line stops once we are present.
> - **Control (squat uninstalled, OCBM app alone):** on the next attach the OCBM app
>   (`zeno.carlink.ocbm`) triggered `com.android.systemui/.usb.UsbPermissionActivity` — the ordinary
>   prompt reappears. Same unit, same adapter, ~1 min later. This is the causal proof: the squat, and
>   only the squat, removes the prompt.
> - **Endpoints, measured live:** interface 0 class `0xFF`, **bulk IN `0x81` / OUT `0x01`**, mps 512 —
>   read identically by the proof app AND the OCBM app's own transport. This differs from docs/carplay/00_ARCHITECTURE.md's
>   `0x83`/`0x02`; both host apps enumerate endpoints dynamically so it is cosmetic, but docs/carplay/00_ARCHITECTURE.md is
>   stale for this unit (corrected there).
> Build/install/watch harness: `usbhandler/test_squat.sh` (installs to **user 10**, tails the probe
> lines + the framework's dead-end line).

1. **Minimal proof APK** — nothing but:
   - `applicationId = "android.car.usb.handler"`, installed into **user 10**.
   - `<activity android:name="android.car.usb.handler.UsbHostManagementActivity">` with a no-display
     theme (`@android:style/Theme.NoDisplay`) that `finish()`es in `onCreate`.
   - a `USB_DEVICE_ATTACHED` receiver (+ `res/xml/device_filter.xml` on `0x1314:0x2d00`) that logs the
     device and calls `UsbManager.hasPermission()` / `openDevice()` **without** calling
     `requestPermission()` — the whole point is that permission is already held.
2. **Instrument the grant.** On attach, log `hasPermission(device)` immediately; expect `true` with **no
   dialog**. Cross-check `adb shell dumpsys usb` (if adb is reachable) — `default_usb_host_connection_handler`
   and the in-memory permission map. Watch for the `NameNotFoundException` line to **disappear** once the
   app is present in user 10.
3. **Install-route reality check.** Determine what actually installs on this unit: `adb install` (if adb
   is obtainable), a 3P installer, or AltStore-equivalent — and whether user-10 targeting is possible via
   `pm install --user 10`. This is the real risk, not the framework behaviour.
4. **Coexistence + collision checks.** Confirm the squat app does not break native CarPlay/AA/storage
   (it shouldn't — those route around the handler), and note the OTA-collision hazard in the app's own
   docs.
5. **Decide integration — and mind the per-UID grant.** The grant is
   `grantDevicePermission(device, appInfo.uid)` where `appInfo` is **the `android.car.usb.handler`
   package** (§ "The workaround", `:88`). USB device-permission is **per-UID**, so the grant helps
   *only the app that IS `android.car.usb.handler`* — a separate claiming app (different package →
   different UID) still gets the dialog. There is no `/data`-legal way to re-grant to another package
   (`UsbManager.grantPermission` is signature-gated; `sharedUserId` is deprecated and cannot pair a
   fresh `/data` app with an arbitrary sibling). So "our apps claim without a prompt" resolves ONE of
   two ways, and this is the real integration fork:
     - **(A) Unified — recommended.** The app that opens the CCPA-OCBM over USB IS
       `android.car.usb.handler`. For the softAP/wireless CarPlay path that is the OCBM host currently
       named `zeno.carlink.ocbm` (`:app`). Adopting the handler identity there is the clean single-UID
       answer; cost is losing the side-by-side-with-`zeno.carlink` A/B property (CLAUDE.md build note)
       and an OTA-collision hazard if GM ever ships a real `CarUsbHandler.apk`. Because it is one app
       serving both adapters, "our apps" (plural) collapses to one — the CCPA-OCBM today, the C2Air-OCBM
       (another session's in-flight conversion) once its VID/PID is known.
     - **(B) Handler + FD hand-off.** Keep a thin `android.car.usb.handler` that holds the grant, opens
       the device, and passes the raw usbfs fd (`UsbDeviceConnection.getFileDescriptor()`, dup'd into a
       `ParcelFileDescriptor`) to the real app over a bound service. Heavier: the receiver must drive the
       pipe via libusb/usbfs on the fd because there is **no public API to rebuild a `UsbDeviceConnection`
       from a bare fd**. Only worth it if the claiming app genuinely cannot adopt the handler name.
   The adapter side needs no change either way — entirely head-unit-app work. Cross-ref
   `../carplay/00_ARCHITECTURE.md` (the `0x2d00` PID is what the `device_filter.xml` must match).

**Adapter-side note:** none of this requires a firmware change. The `0x1314:0x2d00` identity and its
stable placeholder `iSerial` are already correct; iSerial is **not** a lever here (the build's
`DeviceFilter.hashCode()` omits the serial). See `../carplay/00_ARCHITECTURE.md`.
