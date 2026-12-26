# 14 — Lessons from the Equinox EV / Play-app bring-up (2026-09-12 … 2026-09-15)

**Pickup for this workstream.** The Silverado (`gminfo37`) proof in [`12_OBSERVED_FLOW.md`](12_OBSERVED_FLOW.md) still stands. This file is what the **Equinox EV** (`burmese_orange`, Android 14 / SDK 34, user 12) taught us when the same app and the same OCBM box were taken there. Correct this file in place; do not add a dated sibling.

Authority on conflict: [`04_SYSTEM_MODEL.md`](04_SYSTEM_MODEL.md) still describes what the system *is*. This file describes what that system *does and does not do* on this second GM image.

External evidence (XDA thread, Tachi91's repos, per-vehicle reports, stock uDisk scripts) is collected once in [`../../../docs/host/02_GM_AAOS_FIELD_REFERENCE.md`](../../../docs/host/02_GM_AAOS_FIELD_REFERENCE.md) — read that before going back to the forum.

---

## 1. Two GM head units are not one USB story

The docs in [`../../docs/host/01_ANDROID_AND_AAOS.md`](../../docs/host/01_ANDROID_AND_AAOS.md) were written against the 2024 Silverado ICE (`gminfo37`, Android 12L). On that unit:

- `UsbManager.getDeviceList()` **does** contain `0x1314:0x2d00`.
- The Allow dialog can appear.
- The broken `config_UsbDeviceConnectionHandling_component` (dangling `android.car.usb.handler`) is why “always allow” does not stick.

The Equinox EV is a different image (`gm Premium Infotainment System`, `burmese_orange-user 14 VCUUM-274.4 53 release-keys`). Play-installed `wasidremin.gmccpa` on **user 12** saw:

```text
FEATURE_USB_HOST=true
UsbManager deviceList (5):
  1d6b:0002  xHCI Host Controller
  0424:4915  USB24915P
  0424:49a0  USB2 Controller Hub
  0424:4911  USB249XX NCM/IAP Bridge
  1d6b:0003  xHCI Host Controller
```

No `1314:2d00`, `1520`, or `1521` at any point. `USB_DEVICE_ATTACHED` never reached `UsbAttachActivity`. `requestPermission()` never ran, so there is no Allow button. The toast **“USB not supported”** is GM’s stock handler, not this app.

The one “data” port on that vehicle is behind a Microchip **USB24915P** automotive CarPlay multi-host bridge (`0424:4911` is the NCM/IAP function). Do not debug Equinox USB as if it were Silverado USB.

**Refuted 2026-09-20 — the bridge is not “iPhone-only”.** The XDA carlink thread has an Equinox EV owner (Razorfin, p.24–25, Jun–Jul 2026) running the stock CFW with `riddleBoxCfg -s UdiskMode 1`: GM toasts “USB device not recognized” once, then **raises the Allow dialog and the session runs**. RWerksman documents the same on a Silverado EV, others on Sierra EV and Escalade IQ. The USB249xx passes a `1314:1520` **`accessory,mass_storage` composite** through to `UsbManager`; what it refuses to surface is a *pure* AOA/vendor gadget — which is exactly what OCBM presents by default. Tachi91 (thread p.24): “the dam UDisk EV nonsense that I can’t mess with in person” — he knows EVs need it and has no EV to test on. The GM VCU platform (Bosch VCUNH1, AAOS 14, EVs + newer ICE) is the one that needs the composite; `gminfo37` (Silverado ICE) does not. **This is §5, not a non-USB redesign.**

Remote log upload (`LogExport` → `https://wasidremin.ddnsgeek.com/cloudbridge/logs`, device `gmccpa`) is how this was learned: `READ_LOGS` is not grantable without adb, so `OWN_PROCESS` capture plus an explicit in-app upload is the Equinox instrument. Version 20 (`4.0+usb-inventory`) logs the full `deviceList` on the wait; keep that.

---

## 2. The box was not the USB fault — and a dark LED is not “no power”

On the Linux server the same dongle enumerates as `1314:2d00`, gadget `CONFIGURED`, `ocbmd` alive, OCBM `HELLO_ACK v1 caps=0x0000003f`.

Owned `init_gpio.sh` had the stock power-LED block **commented out**. Stock turns `gpio2` active-low from `init_bluetooth_wifi.sh` after Wi-Fi load. OCBM never runs that dispatcher at boot (radios on demand), so a converted box can be fully up with **no LEDs**. Dark LEDs on the Equinox therefore do not prove the port is unpowered.

The LED path is restored in `ccpa/rootfs/script/init_gpio.sh` and was pushed live (`gpio2` exported, `direction=out`, `value=0`). Linux usbfs nodes for `1314:2d00` are `root:root` unless a udev rule exists. The rule on the operator’s server is `/etc/udev/rules.d/70-ocbm-ccpa.rules`: `SUBSYSTEM=="usb", ATTR{idVendor}=="1314", ATTR{idProduct}=="2d00", GROUP="plugdev", MODE="0660", TAG+="uaccess"`. The first version was named `99-ocbm-ccpa.rules` and never worked. systemd turns the `uaccess` tag into an ACL in `73-seat-late.rules`, so a tag added by a later file is ignored. The node stayed `root:root` with no ACL, and `ocbm-host` failed with `open: Access denied (insufficient permissions)` (2026-10-28). Keep the file numbered below 73. The `plugdev` group also covers an ssh login, which has no seat for `uaccess` to grant.

---

## 3. IW416 mapped-path radio was a real box bug — and it is fixed

This unit is NXP IW416 (`SDIO 0x9159`). After NCM conversion it has the radio seam and **not** the IW416-only `wlan_on.sh`/`bt_on.sh` (those must not be installed from the overlay — [CPC200-CCPA_resources/ocbm](https://github.com/lvalen91/CPC200-CCPA_resources/tree/main/ocbm) and [`../../docs/wireless/01_BT_AND_RADIO.md`](../../docs/wireless/01_BT_AND_RADIO.md)).

Published `radio_detect.sh` still refuses NXP lines that contain `$nxpWiFiConfig`. Extraction then emitted only `insmod /tmp/mlan.ko;`, `moal` never loaded, no WLAN interface appeared, and `RADIO_BT_AFTER_WLAN=1` was a **whole-file** false positive from other chips’ wait loops. IW416’s own attach branch does **not** wait. Symptom from the emulator: `BOX_HEALTH 0x50 [btd|rootfs-ok]` with the HCI bit clear, app timeout at 45 s.

The seam now slices **this unit’s** `sdioCardID` branch, resolves that branch’s literal assignments, emits `RADIO_BT_PRELOAD_CMD`, and takes the WLAN-before-BT wait from the attach branch only. Live result on this box:

```text
RADIO_WLAN_INSMOD="insmod /tmp/mlan.ko;insmod /tmp/moal.ko mod_para=nxp/wifi_mod_para.conf;"
RADIO_BT_PRELOAD_CMD="fw_loader_linux /dev/ttymxc2 115200 1 /lib/firmware/nxp/uartiw416_bt_v0.bin 3000000"
RADIO_BT_AFTER_WLAN=0
```

`moal` loaded, `wlan0`/`sta0` appeared, `radio_hal.sh bt_on` rc=0, `hci0` UP. Through the AAOS emulator with USB passthrough, GM CCPA then got `BOX_HEALTH 0x51 [HCI|btd|rootfs-ok]` and `HCI bring-up OK`. That path is **not** blocked. The Equinox never reaches it because USB host never presents the adapter.

Do not rebuild the Android app to chase a radio failure the box logs have already named. Do not install `wlan_on.sh`/`bt_on.sh` from the overlay onto an IW416 unit that already has the seam.

Bluetooth while the dongle is on the **server** USB is allowed by the hardware and off by policy: radios stay down until `CT_SUBSCRIBE`. `ocbm-host hello` / console is not a subscribe.

---

## 4. We did not stray from the resources conversion guide on the gadget

[CPC200-CCPA_resources/ocbm](https://github.com/lvalen91/CPC200-CCPA_resources/tree/main/ocbm) is the conversion landing page; this repo is the implementation. The live box matches that guide:

| Spec | This dongle |
|---|---|
| `functions=ncm` **or** `accessory`, never both | `functions=accessory` |
| `bDeviceClass=0` (not 239 IAD) | `class=0` |
| OCBM PID `0x2d00` | `pid=2d00` `vid=1314` |
| `state=CONFIGURED` | yes |
| No `/script/ncm_only` after finalize | absent |
| IW416 `wlan_on.sh`/`bt_on.sh` not installed from overlay | absent; `radio_hal.sh` present |

Pure accessory / `2d00` **is** OCBM. The Equinox rejection is a host-port mismatch, not a failed conversion.

Where we *did* differ from the **published** resources `radio_detect.sh`: this tree’s copy is the IW416 branch-local resolution (lesson 3). The published 12 KB file would still drop `moal`. That is an improvement, not a gadget-descriptor drift.

---

## 5. Stock “uDisk mode” is the GM-EV workaround — re-implemented for OCBM, bench-proven

The sibling tree `Code/tmp_carlink_native_ivalen91_update` documents why original Carlinkit firmware got the same “USB not supported” toast until the **USB mass storage** setting was toggled.

Stock `UdiskMode=1` (web UI `Udisk`) runs `start_accessory_mass_storage.sh` (firmware dump, `custom/scripts/live_snapshot_2026-06-29/`): `enable=0`; `dd` 8 MiB → `mkfs.fat -s 128 -n APK` → `losetup /dev/loop1`; write `/dev/loop1` to **`/sys/devices/soc0/soc.N/2100000.aips-bus/2184200.usb/ci_hdrc.1/gadget/lun0/file`** (the UDC’s own node — *not* under `/sys/class/android_usb_accessory`); `echo 1 > f_mass_storage/inquiry_string`; `functions=accessory,mass_storage`; `sleep 1`; `enable=1`.

GM then sees a **USB disk + accessory** composite and enumerates it. Device-proven on Equinox EV / Silverado EV / Sierra EV / Escalade IQ by stock-firmware users (§1).

OCBM conversion **removed** that on purpose (`ocbm_boot.sh` forces `functions=accessory`; `ncm_base_install.sh` deletes the stock scripts; `riddleBoxCfg` is gone). It is now back as a **flag-gated** gadget mode that keeps everything OCBM needs:

| Piece | Role |
|---|---|
| `/script/ocbm_udisk.sh` | `status` / `on` / `off` / `prepare` / `apply`. Stock recipe byte-for-byte with `idProduct=2d00`, `bDeviceClass=0`. `on`/`off` re-exec **detached** (`setsid`, no tty) — see failure 2 below. Reverts to pure accessory and clears the flag if the composite fails or `/dev/usb_accessory` disappears. |
| `/script/ocbm_udisk` | Persistent arm flag (jffs2). |
| `ocbm_boot.sh` | With the flag: `prepare` (image + loop) **before** `insmod g_android_accessory`, then `apply` (sysfs only) right after — see failure 4. |
| Install | Shipped by `tools/ocbm_install.sh` `place`. |

**Bench result (2026-09-20, Linux host, across a cold boot):** `lsusb` `1314:2d00`, `bNumInterfaces 2` — IF0 class `0xFF` bulk `0x81/0x01` (OCBM, `HELLO_ACK caps=0x3f`), IF1 class `0x08` bulk `0x82/0x02` (mass storage; host creates `/dev/sdX`, 8 M vfat `APK`, mounts and reads the README). `/dev/usb_accessory` present, `ocbmd` up, state `CONFIGURED`. **`accessory,mass_storage` coexists with OCBM on this kernel.** Only `accessory,adb` does not ([`../../docs/carplay/00_ARCHITECTURE.md`](../../docs/carplay/00_ARCHITECTURE.md)).

**The same-day “FAILED / CLOSED” verdict was wrong. Four bugs, all ours, in order found:**

1. **Wrong LUN path.** The first script wrote to `/sys/class/android_usb_accessory/f_mass_storage/lun0/file`, which does not exist. The LUN is the UDC node above. Without a backing store `enable=1` fails and the gadget stays disabled — the “device vanished, never came back” symptom.
2. **Script killed by its own console.** `on` was run from `ocbm-host console`. `enable=0` drops the bulk link → the host disconnects → `ocbmd`’s console child gets SIGHUP mid-sequence. Any gadget re-arm from the OCBM console must detach itself first.
3. **`log()` returned 1 when detached.** `[ -t 1 ] && echo` as the last statement; `bind_lun` ended in `log`, so `arm_udisk` “failed” and the REVERT path ran with a perfectly bound LUN. Helpers whose status is branched on must `return 0` explicitly.
4. **Zero-configuration window at boot.** The legacy gadget raises D+ at `insmod` with 0 configurations and holds it until the first `enable=1`. Pure boot writes that within milliseconds. The composite boot spent ~3 s building the image in between: the Linux host logged `no configurations` ×4, `attempt power cycle` (rebooting the bus-powered box), then `unable to enumerate USB device` and stopped retrying — while the box sat fully `CONFIGURED`. Recovery without touching the box: `USBDEVFS_RESET` on the parent hub. Fix: `prepare` before `insmod`, no sleeps in the boot-time `apply`. Verified: one clean enumeration 4 s after reset. **A GM host will have the same window; keep everything slow ahead of insmod.**

Host-side consequences, fixed the same day: anything that “walks interfaces for the bulk pair” now finds **two** pairs. `ocbm-host` and `ocbm-probe` took the *last* one and spoke HELLO at the SCSI endpoints (`no HELLO_ACK`); the app’s `UsbBulkTransport` took the *first* (right by ordering luck). All three now prefer class `0xFF` and never claim class `0x08` — the kernel’s `usb-storage` owns it, and yanking it would remove the very disk GM enumerated us for.

**Equinox result (2026-09-21 01:02 UTC, first in-car try, app `4.0+usb-inventory` versionCode 20) — the composite enumerates and OCBM runs end to end on the VCU radio.** Box booted with the car (`[ocbm-boot] armed functions=accessory,mass_storage class=0 pid=2d00 state=CONFIGURED`, `uptime_s=36` at HELLO). App found `/dev/bus/usb/001/006 vid=0x1314 pid=0x2d00`, `requestPermission()` → Allow dialog → permission held after **4.0 s**, claimed **`iface=0 class=0xff IN=0x81 OUT=0x01 mps=512`** (GM orders the vendor interface first, so the first-pair build worked by the same ordering luck as on Linux), `HELLO_ACK` in 2 ms, MFi cert 945 B + RSA-1024 signature in 1.7 s, `CT_SUBSCRIBE` → `SEV_HOST_PRESENT` in 9 ms, `BOX_HEALTH 0x40 → 0x50 → 0x51 [HCI|btd|rootfs-ok]` in 10 s, `HCI bring-up OK dev=hci0 name=CarLink-6754`, discoverable, SDP serving Wireless iAPv2 / HFP / HSP. Vehicle hotspot creds (`myChevrolet 32D4`, ch 36) pushed in the SUBSCRIBE. The capture ends before any phone paired, so Bluetooth pairing → hotspot handoff → CarPlay connect on this vehicle is the next thing to prove, not USB.

Two things the same capture exposed, both ours:

1. **`USB_DEVICE_ATTACHED` still did not reach `UsbAttachActivity`** (no `attach ctx` line; session `origin=launch perm_trampoline=none`). The app had been up since 17:24 UTC, its 10 min attach wait had aborted at 20:20 (`usb-claim FAILED … last state: absent`), and when the dongle booted at 01:01:42 nothing re-linked until the driver pressed **Restart Session** at 01:02:03. Until the app re-polls `deviceList` after that abort (or GM delivers the attach intent), **every drive needs a Restart Session press** once the app has been open more than 10 min. Open item, see §7.
2. **False STALLED 45 s later.** `SEV_HOST_PRESENT` moved the phase to ARMED at +9 ms, then the command thread's `onBoxLinked()` landed 4 ms after and regressed it to BOX_LINKED; the restart deadline then reported “the adapter never confirmed the host present — no radio bring-up” against a box that was discoverable. UI showed FAILED with everything healthy. Fixed in `SessionSupervisor.onBoxLinked` (never regress a phase the box already advanced) and the ARMED verdict now says “pair (first time) or reconnect” rather than assuming a prior session. Ships in the next build (> versionCode 20).

GM did **not** toast “USB device not recognized” in this capture (no evidence either way from the app side; the driver should say). Whether the 8 MB `APK` volume shows as a USB-media source on the HU is likewise a driver observation. `ocbm_udisk.sh off` restores pure accessory.

---

## 6. Play distribution and the emulator

- Package is `wasidremin.gmccpa` (Play). The `android.car.usb.handler` squat is reverted from the app and **must not** return to it: Play will not ship that `applicationId`. The owner found in September that it did not buy a silent grant, but that try predates the uDisk composite (§5, 2026-09-20), before which GM never put the adapter in the Equinox's device list. The name now lives in a separate sideloaded app, the USB bridge (2026-11-06, `netprobe_app/bridge`; `../../../docs/host/01_ANDROID_AND_AAOS.md` "The USB bridge"), unverified on the car.
- `versionCode` is **not** `git rev-list --count HEAD` on this shallow mirror (that is 8). Play has already consumed 8-14 and 20-62, plus 82 (found live on `automotive:internal` 2026-09-30; published outside this repo record). **High-water mark: versionCode 285** (`4.0+call-ahead`, 2026-12-26, `automotive:internal`; PUBLISH_OK, commit 11e6c5c, adapter firmware 0ee1d1e5e197). The adapter calls the phone at power-on and keeps it on the line for the app (T25 step 2b), calls one that does not answer every 6 s for five minutes, and restarts by its watchdog. Before it, 284 (`4.0+auto-corner`, 2026-12-23, commit 316f8f3, adapter firmware 94932efc74bf): The driver display's corner panel can pick its own card (T32); the turn card pulses before a turn (T38); the connection screen shows the battery, range, temperature and last charge or drive (T44); drives and charges both record the pack's capacity with the temperature (T16); `--es run` commands act only in a debuggable build. Adapter firmware unchanged. Not yet on the car. Before that, **283** (`4.0+start-fixes`, 2026-12-22, commit c6c307f, adapter firmware 94932efc74bf). A start with the music already going reaches Now Playing: the app's own limited-UI message no longer passes for the driver's touch (T41); Siri and navigation start playing with 150 ms in the track, not 400 ms (`av/SpeechStart.kt`). Adapter firmware unchanged. Not yet on the car. Before that, **282** (`4.0+settings-adopt`, 2026-12-20, commit 831619b, adapter firmware 94932efc74bf). A settings screen made while a CarPlay session runs takes it as running, so opening the app brings CarPlay back and the CarPlay tiles work (2026-12-20's USB hub morning, §15); the settings screen logs why it is destroyed. Adapter firmware unchanged. Not yet on the car. Before that, **281** (`4.0+early-nowplaying`, 2026-12-17, commit a8e0de2, adapter firmware 94932efc74bf). Startup asks for Now Playing 1.5 s after the play command without waiting for the music, and again when the music starts unless the driver acted first; a phone already playing at the start gets Now Playing and no play command (2026-12-13's power-cycled morning); one autoplay per session. Adapter firmware unchanged. Not yet on the car. Before that, **280** (`4.0+morning-nowplaying`, 2026-12-13, commit 6ef49bc, adapter firmware 94932efc74bf). The wait for the adapter's claim counts only time with the screen on, and the hidden car-app screen is never left in front (2026-12-11's dark morning); startup's Now Playing waits 30 s for the phone to play and runs once per session (T41); the adapter's access-point checks know hostapd by its own name (enigy/ocbm 8d8adf0), hence the new adapter firmware. Not yet on the car. Before that, **279** (`4.0+wifi-mic`, 2026-12-10, commit c36444f, adapter firmware b1f5d94629ba). A Wi-Fi icon on the top bar for any Wi-Fi in place of the hotspot link (T42); a green microphone beside it while CarPlay has the car's mic open (T43); the driver display's map gets one more try when GM covers it within 10 s with its map page still selected, and the Settings switch works mid-drive. Adapter firmware unchanged. Not yet on the car. Before that, **278** (`4.0+hotspot-link`, 2026-12-05, commit 3e214e0, adapter firmware b1f5d94629ba). A green link in the top bar while the car's Wi-Fi is on the iPhone's Personal Hotspot (T42); the docked drive card carries the battery on arrival on the gauge's row (T40). Adapter firmware unchanged. Not yet on the car. Before that, **277** (`4.0+call-rail-gauge`, 2026-12-03, commit 23d1d2a, adapter firmware b1f5d94629ba). The in-call pill removed: the rail's phone button answers in green and hangs up in red, and the big microphone mutes during a call; the caller's initials on the driver display's call card; startup opens Spotify by URL and then Now Playing once the phone plays (T41); the drive card's range row as a fuel gauge with the range in large type (T40). Adapter firmware unchanged. Not yet on the car. Before that, **276** (`4.0+range-loudness`, 2026-12-01, commit 97bd0e0, adapter firmware b1f5d94629ba). The drive card's own range estimate and the battery to a tenth of a percent, in place of the power line (T40); loudness by speed reworked to ten steps set with − and +, turning the music up with a peak limiter in place of the soft clip (T36). Adapter firmware unchanged. Not yet on the car. Before that, **275** (`4.0+btfw-summary`, 2026-11-30, commit 69782f3, adapter firmware b1f5d94629ba). The adapter's Bluetooth firmware push bounded, checked and retried, with no attach without firmware (enigy/ocbm 2.7.1's loader fix, `docs/wireless/01_BT_AND_RADIO.md`); the after-drive summary shown again at the last Park when the drive went on a mile after a short stop (T28). Adapter firmware unchanged (9f91fb58dc51). Not yet on the car. Before that, **273** (`4.0+phones`, 2026-11-26, commit 7bc21d6). Settings per iPhone (T39: the sound, the media pane and the screen layout follow the phone that drives); pinch-to-zoom (the app sends two fingers, `av/TouchFingers`); the Silverado hotspot mode and the app's native code removed (T33). Adapter firmware unchanged (9f91fb58dc51). Not yet on the car. Before that, **272** (`4.0+sound`, 2026-11-26, commit 63c35e4). Loudness by speed (T36, on at Gentle) and the equalizer (T37, Flat until a preset is picked), both on CarPlay's media audio only (`13_AUDIO_ROUTING.md`, "Media shaping"). Adapter firmware unchanged (9f91fb58dc51). Not yet on the car. Before that, **271** (`4.0+wifi-only`, 2026-11-26, commit 4231613). Settings ▸ Advanced ▸ Wi-Fi only (§13.5): no request over the car's connection while it is on; the adapter's `MGMT_INFO` wrapped at commas so the redactor masks every address. Adapter firmware unchanged (9f91fb58dc51). Not yet on the car. Before that, **270** (`4.0+boot-preload`, 2026-11-26, commit 149aa1b). The after-drive summary (T28); the Wi-Fi link to the car's hotspot removed, and on an adapter that still has it the app turns its join off and clears its key (T15); adapter firmware 9f91fb58dc51: the driver modules unpacked whole, the supervisor's 0.1 s look and respawn-only clean-up, the radio preload's `radio_hal.sh` verb, and the kept name suffix (T25 step 2a; the boot script that starts the preload is bench-installed only). Not yet on the car. Before that, **269** (`4.0+recorder-watchdog`, 2026-11-24, commit 0eeff52). The EV Insights recorder logs an `ev-recorder` status line and its faults, and a recorder whose thread stops for 60 s is logged with its stack and replaced (`docs/ops/04_OPEN_ITEMS.md` "EV Insights recorder" (closed 2026-11-26)); the Drive card's 30 s Settings preview says SAMPLE. Adapter firmware unchanged (ee0e29addd5c). Not yet on the car. Before that, **268** (`4.0+phone-schedule`, 2026-11-22, commit fbab6ae). Which iPhone connects first can follow a schedule per phone (CarPlay ▸ Phones ▸ Schedule, offered only with this firmware), and the adapter's Bluetooth gives up paging a missing phone after 3.2 s instead of 5.12 s (T35); adapter firmware ee0e29addd5c. Not yet on the car. Before that, the same day: **267** (`4.0+hotspot-window`, commit 80acd30), the app looks for the adapter on the hotspot until 30 s after its USB device came up, firmware unchanged; **266** (`4.0+connect-stall`, commit 0b1fa5d), the keeper retries a missed hotspot at once and the startup screen names the stalled step, firmware 1b054880896f; **265** (`4.0+keeper-video`, commit 59b50da), the hotspot keeper starts at boot and a parked session tells the phone video may play, firmware cdbb0eca178b; **264** (`4.0+wifi-link`, commit 9102aec), the Wi-Fi link, firmware 44d032bbc5a5. Before that, **263** (`4.0+video-voice`, 2026-11-21, commit b2f3a5b). The steering wheel's voice button ends a live CarPlay call (issue #4), and route A plays the iPhone's video over CarPlay while parked, fetched over the iPhone's own network (T34, ported from enigy/ocbm and enigy/carlink; CarPlay ▸ Video, on by default, offered only with this firmware); the app now carries Media3 and Bouncy Castle; adapter firmware f73d4dc06785. Not yet on the car. Before that, **262** (`4.0+ap-dhcp`, 2026-11-21, commit 6713616). The adapter's access point uses BusyBox's DHCP server and waits for the old one to exit, `hostapd` logs each phone joining and leaving, and the A/V seams are re-keyed when the app re-attaches over a live session (from enigy/ocbm); adapter firmware 72c6df84d5e4. Before that, **261** (`4.0+nl80211-timeline`, 2026-11-21, commit 0bead38). The car-hotspot join uses nl80211 and logs the reason a join failed (issue #1), each wireless connect logs a `[timeline] v1` line (T25 step 1, issue #2), and a headset press ends a live CarPlay call (issue #4); adapter firmware 5e27c37415cc. Before that, **260** (`4.0+join-steps`, 2026-11-18, commit f36774d). A failed car-hotspot join logs how far it got; adapter firmware 547d0db9c8e7. Before that, **259** (`4.0+hotspot-join`, 2026-11-16, commit 8edf9c2). T15 step 1: the adapter joins the car's hotspot before starting its own (Settings ▸ Advanced ▸ Join the car's hotspot, off by default); adapter firmware af37f764c755. Before that, **258** (`4.0+scan-log`, 2026-11-16, commit eab63fc). The hotspot scan's lines go to the streamed box log; adapter firmware 1e4f2f76c137. Before that, **257** (`4.0+drive-smoothing`, 2026-11-16, commit f3db748). Drive line smoothing (½/1/2/3 mi, default 1) and the hotspot-check timing from the app's start; adapter firmware unchanged (eb1706ff1e6a). Before that, **256** (`4.0+hotspot-scan`, 2026-11-16, commit 73ac5f7). T15's join replaced by a scan-only diagnostic (Settings ▸ Advanced ▸ Check the car's hotspot, off by default); adapter firmware eb1706ff1e6a. Before that, **255** (`4.0+hotspot-entry`, 2026-11-15, commit 8a46fac). Tapping Join the car's hotspot opens the hotspot name and password entry, hidden on 254. Before that, **254** (`4.0+car-hotspot-join`, 2026-11-15, commit 035d38c). T15 route B steps 1–2: Settings ▸ Advanced ▸ Join the car's hotspot (off by default) and the adapter firmware that can do it (adds `wpa_supplicant`); the USB network trial (route A). Before that, **253** (`4.0+lyrics-package`, 2026-11-14, commit a5c6481). The lyrics package: timed lyrics for the year-end top 100s since 1980, the owner's listening history and their Spotify library, built on the home server and downloaded on Wi-Fi only, with *Look up online* Always / Wi-Fi only / Never (`docs/ops/08_FUTURE_TASKS.md` T24). Adapter firmware unchanged (f0e1f69f2bbf). Before that, **252** (`4.0+drive-card-v3`, 2026-11-14, commit 4268014). The Drive card's third design (live efficiency from `LivePower`, a smoothed 10-mile line that starts with the drive before, a power line; §13.6), the reworked Cluster settings (Feed shows; Turn card Off / This app's / Apple's; Bottom-right panel holds any card, per turn card), the media pane's large cover for songs without lyrics, and the lyrics settings loaded by the CarPlay screen itself. Adapter firmware unchanged (f0e1f69f2bbf). Before that, **251** (`4.0+adapter-update`, 2026-11-14, commit 61b4421). It updates the adapter's own firmware from the app (T20; adapter firmware f0e1f69f2bbf, needs `fw_apply.sh` installed once by hand), names the car in Apple Maps after the vehicle instead of "CarLink" (T21), offers a Tesla (NACS) adapter setting that declares Tesla's connectors, lets the CarPlay status bar sit at the bottom or driver's edge (T22), and carries the stream-103 audio format behind the bench-only buffered-audio switch (T8, off). The first publish attempt failed before uploading: the firmware staging inherited the app build's AAC library (fixed in 61b4421). Before that, **250** (`4.0+ev-routing-gps`, 2026-11-13, commit be4b645). It sends Apple Maps the battery models (T7), the car's GPS (T6, off by default) and the driver display's content choice (T23), each only to adapter firmware that says it can take them; a quiet screen no longer rebuilds the video decoder; track titles are out of the log. Before that, **249** (`4.0+walkaway-map`, 2026-11-12, commit 9e5245b). The driver display map comes back after a quick walk-away; the Drive card shows rolling efficiency and the battery on arrival moved to the turn card (§13.6 "Redesign"); the media pane is a rounded tile. Before it, 248 (`4.0+settings-tabs`, 2026-11-12, commit e832e40): settings split into CarPlay, Screen & Sound and Cluster tabs, and Capture driver display (`SETTINGS_AUDIT.md` "2026-11-12 deltas"). Before it, 247 (`4.0+drive-card`, 2026-11-12, commit 93f766a): the Drive card on the driver display and the one-time import of a month of drive history (§13.6). Before it, 246 (`4.0+data-budget`, 2026-11-11, commit ad391c3). Metered, slimmed uploads (§13.5), the EV Insights drive log (§13.4), and the lane, turn-after and route-sign changes to the turn card. The bundle was built by the owner while the navigation changes were still uncommitted, so it is named `gmccpa-play-35c2053-dirty.aab`; its contents were checked against the tree and are this commit. Before it, 245 (`4.0+pane-backdrop`, 2026-11-11, commit 9a6d6c4). The media pane draws the cover blurred and dimmed behind it; while the pane is hidden the strip right of CarPlay shows the round now-playing chip. Before it, 244 (`4.0+turn-dock`, 2026-11-11, commit eb0c8a5): Dock the turn card bottom right in the gauges' look; the folded now-playing pill keeps the title. Before it, 243 (`4.0+cluster-layout`, 2026-11-10, commit 03587cb): Settings ▸ Driver display: draggable turn and now-playing cards, call status, lane guidance (default off; the first build that can push metadata tier `extended`), day and night colours; it replaces 242's turn card area sliders. Before it, 242 (`4.0+card-area`, 2026-11-10, commit aa44568): Settings ▸ Navigation ▸ Turn card on the driver display (default on) draws the next turn, its distance, the road and the arrival time over CarPlay's map, top-left of the directions area, with no GM navigation, so the map page stays reachable. After the long-press the cluster turns stay off 20 s so GM's map page can be picked (GM offers it only while no app navigates), CarPlay's resume no longer reopens the map off the map page, and every GM page event logs its values (`docs/ops/04_OPEN_ITEMS.md`). Emulator-checked; unverified on the car. Previous high-water mark: versionCode 240 (`4.0+turns-return`, 2026-11-09, `automotive:internal` COMPLETED; PUBLISH_OK, commit 1e804cb). Turn-by-turn in the cluster stands down only while CarPlay's map holds the driver display, so the turns come back when GM takes the display for another page (on 239 they stood down all drive); GM's `ZONE3_SELECTED` no longer reopens the map, only the map page does (`docs/ops/04_OPEN_ITEMS.md`). Unverified on the car. Previous high-water mark: versionCode 239 (`4.0+directions-area`, 2026-11-09, `automotive:internal` COMPLETED; PUBLISH_OK, commit 0c21302). Settings ▸ Navigation ▸ Directions area on the driver display sets the cluster stream's safe area, so CarPlay keeps its turn card and arrival time inside it while the map fills the display; "GM layout" applies openautolink's Blazer EV area, and each change outlines the area on the driver display for 30 s. Applies at the next connect. Unverified on the car. Previous high-water mark: versionCode 238 (`4.0+page-return`, 2026-11-08, `automotive:internal` COMPLETED; PUBLISH_OK, commit 5c49f7f). GM's driver-display page events reach `nav/GmClusterPageService` (GM's cluster category, openautolink's route in our own code); each is logged, and selecting the map page again reopens CarPlay's map. Needs one head-unit restart after install. Unverified on the car. Previous high-water mark: versionCode 237 (`4.0+map-handback`, 2026-11-08, `automotive:internal` COMPLETED; PUBLISH_OK, commit 9f019bd). On 236 the CarPlay map reached the Equinox's driver display, then GM's own map took it back and the map page could not be reached again until a head-unit restart. Now the map window closes the moment GM hides it, a long-press on the strip right of CarPlay opens it again, Turn-by-turn in the cluster stands down while the map is on, and its bootstrap never starts from the driver display. The media pane's art is a thumbnail and its lyrics show nine lines. Unverified on the car. Previous high-water mark: versionCode 236 (`4.0+driver-display`, 2026-11-08, `automotive:internal` COMPLETED; PUBLISH_OK, commit 26a521d). Settings ▸ Navigation ▸ CarPlay map on the driver display (off by default) declares Apple's cluster screen at the driver display's size and shows CarPlay's cluster map in a window there, openautolink's idea in our own code (`docs/ops/04_OPEN_ITEMS.md`). Every connect logs the displays Android shows the app, setting on or off, which answers whether the Equinox's driver display is reachable at all. Emulator-checked on a simulated display; unverified on the car. Previous high-water mark: versionCode 235 (`4.0+pane-tap`, 2026-11-08, `automotive:internal` COMPLETED; PUBLISH_OK, commit df4ee52). A tap on the glass right of the CarPlay picture shows or hides the media pane, which now defaults to Over CarPlay (laid over the right 30%, nothing sent to the phone); the state is kept for the next drive (`docs/ops/04_OPEN_ITEMS.md`, the enigy ports entry). A song's length that arrives before its title goes to the new song (§14.3). Emulator-checked; unverified on the car. Previous high-water mark: versionCode 234 (`4.0+media-pane`, 2026-11-07, `automotive:internal` COMPLETED; PUBLISH_OK, commit d5ef96a). Settings ▸ Display ▸ Media pane gives CarPlay 60 or 70% of the screen and draws the song, its controls and timed lyrics beside it, in any gear (`docs/carplay/06_AV_PIPELINE.md` §3). On an adapter that reports `CAP_UI_URL`, the top bar opens Maps, Now Playing, Spotify and Phone by URL instead of through the vision launcher (§15). The cluster's road text leads with the exit label, and the app binds the cluster again if the car drops it mid-route. Settings ▸ Calls gains an Echo test and a Voice test (doc 13 §4); Settings ▸ Playback gains Look up lyrics (lrclib.net) and a Park-only lyric line in the top bar. All unverified on the car (`docs/ops/04_OPEN_ITEMS.md`, the enigy ports entry). Previous high-water mark: versionCode 233 (`4.0+away-answer`, 2026-11-07, `automotive:internal` COMPLETED; PUBLISH_OK, commit d7f9f7c). When the phone leaves Bluetooth range with CarPlay still live, or the screen comes back with no picture, the app asks the box whether its session is up and ends one the box no longer has (doc 04 §4b, the 2026-11-06 lost `PROJ_MODE NONE`). The wheel's voice button answers a ringing CarPlay call, and every phone key and call-time focus loss is logged (`docs/host/01_ANDROID_AND_AAOS.md` "The steering-wheel call key"). A phone silent 15 s after the Wi-Fi handoff gets Restart Session instead of 55 s of waiting (doc 04 §4b), and a card waits up to 1 s for its picture (`docs/ops/08_FUTURE_TASKS.md` T13). All unverified on the car. Previous high-water mark: versionCode 232 (`4.0+pick-bridge`, 2026-11-06, `automotive:internal` COMPLETED; PUBLISH_OK, commit cfe7198). Settings ▸ Phones gets ↑/↓ for the connect order and Connect to move CarPlay to another paired iPhone; both need adapter firmware with `MGMT_SET_ORDER`/`MGMT_CONNECT_DEVICE`, and until then the app shows a note (`docs/ops/08_FUTURE_TASKS.md` T12). The app side of the sideloaded USB bridge (T15): the transport claims the adapter through `android.car.usb.handler` when only the bridge holds the grant, Settings ▸ Advanced ▸ USB bridge shows its state and opens the hidden Files app, and each claim wait logs the car's `config_UsbDeviceConnectionHandling_component`, the bridge's state and which screen answers unknown sources. All unverified on the car. Previous high-water mark: versionCode 231 (`4.0+art-carry`, 2026-11-05, `automotive:internal` COMPLETED; PUBLISH_OK, commit e97b701). While full-screen Maps is in front, a lost turn card switches the cluster back to the turns only after 20 s unless something was sent to the phone, and each such read logs why the card's edges failed. A new title the phone sends without a picture keeps the previous cover (`ArtworkKeeper.CARRY_MS`). The mic status line no longer says the gate is open after a capture stops. All `docs/ops/08_FUTURE_TASKS.md` T13 except the mic (doc 13); unverified on the car. Previous high-water mark: versionCode 230 (`4.0+maps-art`, 2026-11-05, `automotive:internal` COMPLETED; PUBLISH_OK, commit d629fbd). While a route runs and full-screen Apple Maps is in front, the cluster shows the album art instead of the turns (Settings ▸ Navigation ▸ "Album art while Maps is on screen", default on; `av/MapsWatch` reads the screen every 2.5 s; `docs/ops/08_FUTURE_TASKS.md` T13). The EV status pusher runs only while the adapter link is subscribed (T7). On the car 2026-11-05 morning both top-bar launches switched the cluster at once, with three misreads, and the EV pusher no longer retried with the link down. Previous high-water mark: versionCode 229 (`4.0+fast-toggle`, 2026-11-04, `automotive:internal` COMPLETED; PUBLISH_OK, commit 7c29a4f). Toggle steps of a top-bar launch end once the tap has landed, so Now Playing from an app should take about 1.5 s instead of 3 (§9 item 4), and grid launches verify on the icon leaving Home rather than the toggle glyph. An unanswered ring no longer mutes music for 4 s (doc 13 §4). The phone is told CCS1, not CCS2 (`docs/ops/08_FUTURE_TASKS.md` T7). All unverified on the car. Previous high-water mark: versionCode 228 (`4.0+now-playing`, 2026-11-02, `automotive:internal` COMPLETED; PUBLISH_OK, commit 4bdb1f3). A Now Playing top-bar tile that opens CarPlay's Now Playing app and shows the current album art (§15), music back about 0.6 s after a call ends instead of 3 s (doc 13 §4), and album art kept when the phone re-titles an item with its byline (`docs/ops/08_FUTURE_TASKS.md` T13). All three unverified on the car. Previous high-water mark: versionCode 227 (`4.0+map-settle`, 2026-11-02, `automotive:internal` COMPLETED; PUBLISH_OK, commit a3a05e6). A top-bar launch over a moving map reads the frame as it is instead of aborting `TIMEOUT_UNSTABLE` (§9 item 4), and the CarPlay screen no longer re-lays itself out every frame (§14.9 correction). On the car 2026-11-02 afternoon the layout loop was gone; the moving-map launch has not been exercised yet. Previous high-water mark: versionCode 226 (`4.0+art-hold`, 2026-10-30, `automotive:internal` COMPLETED; PUBLISH_OK, commit 63a9653). A media card with no picture waits up to 500 ms for its art, so a track change reaches the cluster as one card with its picture (`docs/ops/08_FUTURE_TASKS.md` T13 "Recurred 2026-10-29"). On the car 2026-11-02 every title went out once, with its picture, and the owner confirms the cluster showed the art. Previous high-water mark: versionCode 225 (`4.0+icon-sizes`, 2026-10-29, `automotive:internal` COMPLETED; PUBLISH_OK, commit 6381692). Strip and glyph templates are also tried a pixel smaller and larger (strip.maps scored 0.839 at 0.851x and Maps went through Home), and a Dashboard reading after an app tap logs the glyph corner (§9 item 4). Unverified on the car. Previous high-water mark: versionCode 224 (`4.0+ui-scale`, 2026-10-28, `automotive:internal` COMPLETED; PUBLISH_OK, commit 7f1fa15). The vision launcher follows CarPlay's UI scale (top-bar launches and Spotify autoplay were NOT_FOUND at 1.276x), the toggle glyph matches at night, and the CarPlay UI slider's percentage is now the size CarPlay draws (83% had drawn 1.28x larger; §9 item 4). On the car 2026-10-29 at 85% the predicted scale was confirmed on the first frame, and Spotify, Maps and Phone all opened. Previous high-water mark: versionCode 223 (`4.0+ev-maps`, 2026-10-28, `automotive:internal` COMPLETED; PUBLISH_OK, commit 69876e4). Settings ▸ Navigation ▸ "EV battery for Apple Maps" (default off) tells CarPlay the car is electric and feeds battery, range and charging state to the adapter (`docs/ops/08_FUTURE_TASKS.md` T7). It does nothing until the adapter runs firmware with T7 (`tools/ocbm_install.sh --full`). On the car 2026-10-28 the phone accepted the EV Identify and asked for vehicle status. Previous high-water mark: versionCode 222 (`4.0+call-hold`, 2026-10-27, `automotive:internal` COMPLETED; PUBLISH_OK, commit 0e32570). Two fixes, both unverified on the car. First, the USB permission dialog held back while the screen was dark is raised as soon as the screen turns on, instead of at the next 30 s re-raise (`UsbBulkTransport.dialogDeferredForDisplay`, docs/host/01). Second, the call sink idles on the delivery clock while iOS reports a call, so a pause over 3 s no longer tears the call track down (`VoiceRouter.quietFor`, doc 13 §4). Previous high-water mark: versionCode 221 (`4.0+siri-recog`, 2026-10-27, `automotive:internal` COMPLETED; PUBLISH_OK, commit e66d89f). While GM CCPA holds the assistant role, the mic records with `VOICE_RECOGNITION`; Android silenced the assistant's `VOICE_COMMUNICATION` capture, so wheel-button Siri heard zeros (doc 13 §4). Each capture now logs its level and silenced flag. This release also carries the first app icon (CarPlay-themed, `tools/app_icon.py`). Previous high-water mark: versionCode 220 (`4.0+siri-mic`, 2026-10-26, `automotive:internal` COMPLETED; PUBLISH_OK, commit 6f4e0c3): car-mic retry when the car refuses the input at Siri start (`MicUplink`, doc 13 §4), and the steering-wheel voice button as an inert digital-assistant candidate that sends Siri once selected (Settings ▸ Voice; `docs/ops/08_FUTURE_TASKS.md` T14, unverified on the car). Previous high-water mark: versionCode 219 (`4.0+cluster-nav`, 2026-10-26, `automotive:internal` COMPLETED; PUBLISH_OK, commit 7918cc9): Settings ▸ Navigation ▸ Turn-by-turn in the cluster (default off) relays CarPlay route guidance to the cluster through the Car App Library / Templates Host, ported from lvalen91/carlink; first AndroidX dependency, confined to `src/carapp`; unverified on the car (`docs/ops/08_FUTURE_TASKS.md` T13). Previous high-water mark: versionCode 218 (`4.0+phones`, 2026-10-25, `automotive:internal` COMPLETED; PUBLISH_OK): Settings ▸ Phones lists the adapter's paired iPhones by name (`PhoneBook`, names from `CT_PHONE_IDENT`) and forgets one via `MGMT_FORGET_DEVICE`; "Forget pairing" renamed "Forget all iPhones". Connect/priority is T12 (`docs/ops/08_FUTURE_TASKS.md`). Previous high-water mark: versionCode 217 (`4.0+autoplay`, 2026-10-25, `automotive:internal` COMPLETED; PUBLISH_OK): "Play Spotify on connect": opens Spotify through the vision launcher, then one PLAY per session (§14.10). Previous high-water mark: versionCode 216 (`4.0+focus-who`, 2026-10-23, `automotive:internal` COMPLETED; PUBLISH_OK): `focus-who` media-focus instrumentation (§14.10), behaviour unchanged. Previous high-water mark: versionCode 215 (`4.0+bar-span`, 2026-10-23, `automotive:internal` COMPLETED; PUBLISH_OK): picture width re-solved from the outline for the rows under the top bar, Recognition and Launch diagnostics removed from settings, blank Adapter info row fixed (§12.2). Previous high-water mark: versionCode 214 (`4.0+bar-bottom`, 2026-10-23, `automotive:internal` COMPLETED; PUBLISH_OK): compact outline-editor controls that fade while dragging, bottom-justified top-bar clock/temp (§12.2). Previous high-water mark: versionCode 213 (`4.0+outline`, 2026-10-23, `automotive:internal` COMPLETED; PUBLISH_OK): flat top-bar layout (tiles 0.9 bar height, clock/temp flush right) and the 8-point screen-outline calibration (§12.2). Previous high-water mark: versionCode 212 (`4.0+tall-tiles`, 2026-10-23, `automotive:internal` COMPLETED; PUBLISH_OK): taller top-bar tiles, rail mic capsule fills the gap, Home/Settings dropped from the rail when the bar is on). Previous high-water mark: versionCode 211 (`4.0+bar-tiles`, 2026-10-22, `automotive:internal` COMPLETED; PUBLISH_OK; see §15 and §14.9). Nine CarPlay-style top-bar tiles, the bar on the settings screen, CarPlay-style call card, and the 2026-10-22 audit fixes. Previous high-water mark: versionCode 210 (`4.0+log-range`, 2026-10-22, `automotive:internal` COMPLETED; PUBLISH_OK). Log upload range (1 hour / 6 hours / Today / All, default 1 hour), streamed upload batches instead of whole-capture buffering, and the `np: sync` music-sync instrumentation (§14.8). Previous high-water mark: versionCode 209 (`4.0+insights-workbench`, 2026-10-20, `automotive:internal` COMPLETED; PUBLISH_OK). Insights EV telemetry workbench (§13). Previous high-water mark: versionCode 208 (`4.0+topbar-slope-glass`, 2026-10-19, `automotive:internal` COMPLETED; PUBLISH_OK). Bar content hangs from the panel-slope clearance (glass line m = 167/2629 from the vehicle cutout wedge `Rect(0,0-2629,167)`): left icons form a level row clearing the slope at the last icon, the smaller right cluster's edge is solved to where its content height fits above the bar bottom (near x 1600, not x 2540 which has 7px of glass), and the width fit-scale is the backstop. Centering had put the whole cluster on missing glass. Previous high-water mark: versionCode 207 (`4.0+topbar-right-fit`, 2026-10-19, `automotive:internal` COMPLETED; PUBLISH_OK). Top-bar right cluster runs smaller than the left icons with a 0.55h end indent (like the car's own bar) and shrinks uniformly via a measured fit scale when the slot is narrow, so it never overlaps the left icons or spills under the cutout. Previous high-water mark: versionCode 206 (`4.0+traced-rect-tick-gate`, 2026-10-18, `automotive:internal` COMPLETED; PUBLISH_OK). Traced rect sizes advertised video before latch (true visible aspect ratio, zero dp squish), top-bar right cluster honours max(safeInsetRight, traced rightPx), live solved-rect preview in the trace activity, tick fires only on elapsedMs advance, non-negative queueId, rail/top-bar play state follows seeks. Previous high-water mark: versionCode 205 (`4.0+metadata-trace`, 2026-10-18, `automotive:internal` COMPLETED; PUBLISH_OK). Tick-deduped PlaybackState (push on change/seek only), single-item queue, SEEK rate fix, rail follows ticks, art clears on id-less titles (§12.1); edge-trace calibration replaces dp sliders + margin presets (§12.2). Previous high-water mark: versionCode 204 (`4.0+topbar-fitment`, 2026-10-18, `automotive:internal` COMPLETED; PUBLISH_OK). Non-rectangular-panel fitment: top-bar clock/temp cluster starts left of the live `safeInsetRight` (285) instead of on missing glass, larger right-cluster text/icons, Right margin stops to 320 with nearest-stop mapping, Right inset (dp) slider to 320. Previous high-water mark: versionCode 203 (`4.0+insights-np-logs`, 2026-10-18, `automotive:internal` COMPLETED; PUBLISH_OK). Insights settings tab, in-call overlay pill, failure-screen restart (d2e2d5d) plus now-playing/artwork silence diagnostics (a5c6906). Previous high-water mark: versionCode 202 (`4.0+fullscreen-capture`, 2026-10-17, `automotive:internal` COMPLETED; PUBLISH_OK, commit a55576a). Whole-window Capture Full Screen (top bar + rail + video composite) alongside video-only capture; sidecar gains windowWidth/Height. NOTE: the outside-repo publisher is far ahead of this file's old record — on 2026-10-17 `automotive:internal` was already live at **201** (`4.0+startup-fix-r201`), and 100/101 were already consumed, so a blind +1 from 99 fails twice over (reuse at upload, then does-not-allow-upgrade at commit for anything ≤ live). To find the true max, open an edit with the SA key and list edit-scoped bundles/tracks (app-scoped tracks/bundles reads 404 for this SA; edits.insert works). Previous high-water mark: versionCode 99 (`4.0+vision-launch`, 2026-10-15, `automotive:internal` COMPLETED; PUBLISH_OK). Strip-first vision launcher (`ScreenModel` fixed 1/4 scale + `VisionLauncher` + `CalibrationUi`): templates cut from saved captures, strip → grid → Home-toggle-then-grid, never taps an app without a 0.85 match; top-bar NAV/MUSIC/PHONE route through it with the old behaviour as the uncalibrated fallback; 24-unit outline glyphs for car/music/nav/phone/energy. Previous high-water mark: versionCode 98 (`4.0+calib-ui`, 2026-10-15, `automotive:internal` COMPLETED; PUBLISH_OK). Icon Templates & App Launch card in the launcher calibration section operates the matcher/launcher engine: template list/delete/capture from a normalized rect of a live stable frame, tap-verify-upload app launches with records to `/api/launches`; dock-row hint (y 0.72..0.88 of 2754x966) measured from the day's HOME_GRID captures — RETIRED in v99 (that region was Spotify podcast artwork, not a dock row; see §9). Previous high-water mark: versionCode 97 (`4.0+warm-relink`, 2026-10-15, `automotive:internal` COMPLETED; PUBLISH_OK). Warm-start relink: `maybeRelinkOnResume` reclaims when the app is opened with USB_CLAIM FAILED on the board, no attempt in flight, and `1314:2d00` on the bus (remote warm-up powers USB with the display off, the dialog defers, the claim aborts, resume never re-ran); per-episode display-off-deferral flag reset; `OcbmProbe.linkAttemptInFlight` funnel flag; `Board.isFailed` reader. Previous high-water mark: versionCode 96 (`4.0+capture-launch`, 2026-10-15, `automotive:internal` COMPLETED; PUBLISH_OK). Calibration capture + launcher record uploads with matching `/api/captures` + `/api/launches` endpoints on the log receiver. Previous high-water mark: versionCode 95 (`4.0+probe-upload`, 2026-10-14, `automotive:internal` COMPLETED; PUBLISH_OK). Adds the probe report upload: `POST /probe` file endpoint on the log receiver plus an `Upload latest report to log server` button in the probe activity reusing the explicit-tap HTTPS-only contract (report.json already embeds `rawLiveEvents`, ZIP/CSV stay local). Codes 93 and 94 were found already consumed on Play (published outside this repo record). Previous high-water mark: versionCode 92 (`4.0+topbar-space`, 2026-10-03, `automotive:internal` COMPLETED; upload and Play edit commit succeeded). Reserves the custom top strip from the laid-out window's stable status / cutout top insets (fraction only as fallback) instead of from a hardcoded 960, applies the sister app's `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` policy in `DisplayPrefs.applyWindow`, persists per-mode geometry, centers on a root/latched mismatch, and hides (not moves) the bar when GM's status bar is transiently visible. Verified on the AAOS emulator with a synthetic top+left cutout: four screen-mode previews PASS, four surface corners normalize in-range, a live resize logs the mismatch, and a transient status bar does not move the video; 155 self-tests pass. Actual GM-region recovery on the vehicle is unverified. Previous high-water mark: versionCode 91 (`4.0+topbar-sidebar-fix`, 2026-10-03): reserves geometry before SUBSCRIBE and simplifies the sidebar to five metadata-driven controls. Previous high-water mark: versionCode 86 (`4.0+7532873-topbar-test`, 2026-10-02, `automotive:internal` COMPLETED; publisher confirmed upload and committed the edit). Includes the opt-in top bar, 153 passing emulator self-tests, and the current USB announce/permission fixes. Prior recorded release: 83 (`4.0+usb-defer`, 2026-09-30). Next Play upload must be **> 91**. A lower-but-unused code is refused at commit with `403` does-not-allow-upgrade (seen 2026-09-30 with 63 < live 82); a reuse is refused with `403 Version code N has already been used.`
- **Publishing is one command, no Play Console needed:** `AAB_VERSION_CODE=<n> AAB_VERSION_NAME=<name> host/gm_ccpa/tools/build_aab.sh --publish`. It builds the JNI libs, packages and signs the `playRelease` bundle, then runs Gradle Play Publisher's `:app:publishPlayReleaseBundle` against the service-account key at `<repo root>/play-service-account.json` (gitignored; override with `PLAY_SERVICE_ACCOUNT`). The `play {}` block in `netprobe_app/app/build.gradle` targets track **`automotive:internal`** with status **COMPLETED**, so the build is live for internal testers as soon as the log reads `Committing changes` / `PUBLISH_OK`. Same mechanism as the sister apps (`~/Code/tmp_carlink_native_ivalen91_update/documents/Play_Store_Upload.md` has the one-time Console setup: API enabled on the Cloud project, SA invited with release rights, dedicated AAOS form-factor track).
- Do not commit `play-service-account.json`.
- **The app icon has two halves, and publishing ships only one.** `host/gm_ccpa/tools/app_icon.py` generates both from one shape table. The launcher icon is a vector adaptive icon (`res/mipmap-anydpi-v26/ic_launcher.xml` plus `res/drawable/ic_launcher_{background,foreground}.xml`), so it rides in every APK and bundle. The Play **store-listing** icon is `netprobe_app/store/icon-512.png`, and `:app:publishPlayReleaseBundle` never uploads it. Upload it separately: Play Console ▸ Main store listing, or GPP's listing task. Edit the script, never the generated XML. The icon is CarPlay-*themed*, not Apple's CarPlay mark; keep it that way, because the listing is under our name.
- AAOS emulator with `-usb-passthrough vendorid=0x1314,productid=0x2d00,hostbus=…,hostport=…` **does** deliver the adapter to a 3rd-party app (permission dialog, then full OCBM + HCI). That is a Linux-host USB-host proof, not an Equinox proof. Keep the emulator parent attached; detached qemu dies. Stale AVD lock files from a killed qemu block the next launch.
- **2026-10-18 session publish (this workstream): versionCode 103 (`4.0+insights-callpill-restart`) went to `automotive:internal` with PUBLISH_OK (commit `d2e2d5d`).** Contents: Insights settings tab (§10.1), in-call overlay pill (§10.2), failure-screen restart (§10.3), oversize audit fixes (§10.4). This does NOT advance the versionCode high-water recorded above; it is the latest session publish, verified by full `:app:testPlayReleaseUnitTest` green (22 new tests) plus an AAOS-emulator smoke run with zero `PAST_SAFE_RIGHT` overflows on all four tabs.

---

## 7. What is proven vs what is blocked (this vehicle)

| Layer | Server / emulator | Equinox EV |
|---|---|---|
| Box enumerates `1314:2d00`, OCBM HELLO/MFi/SUBSCRIBE | yes | pure accessory: never appears in `UsbManager`. **Composite: yes (2026-09-21)** |
| `accessory,mass_storage` composite, `2d00`, HELLO + FAT volume, across reboot | yes (2026-09-20) | **yes (2026-09-21)** — `iface=0 class=0xff`, HELLO_ACK 2 ms, MFi proven |
| IW416 `hci0` after subscribe | yes (`BOX_HEALTH 0x51`) | **yes** — `0x51` 10 s after SUBSCRIBE, `CarLink-6754` discoverable |
| Allow / Always-open dialog | emulator: yes | **Allow: yes** (device-confirmed 2026-10-22, dialog via attach + `requestPermission()`). **"Always-open" CANNOT persist on this stock car — closed, see `../../../docs/host/01_ANDROID_AND_AAOS.md` "VERDICT (2026-10-23)".** For the Play app alone, one Allow tap per drive is the floor: `android.car.usb.handler` is absent (no default-handler grant) and `usb_permissions.xml` is a SELinux `neverallow` for a `/data` app. A `/system/priv-app` + `MANAGE_USB` install escapes it, which the locked VCU does not allow; so does the sideloaded USB bridge (2026-11-06), if the car lets it be installed (other Equinox EV owners report APK installs refused on current software; `../../../docs/host/01_ANDROID_AND_AAOS.md` "The USB bridge"). The adapter link over the car's hotspot avoided the tap in the car (2026-11-22 and 11-25) but reached the picture about 15 s later than a tap did, so it was removed on 2026-11-25 (`../../../docs/ops/08_FUTURE_TASKS.md` T15): skipping the tap is worth nothing if the wait it replaces is longer. Attach intent now delivered on the composite |
| BT pair → iAP2 auth → Identify → `0x5703` hotspot handoff | Silverado: proven | **yes (2026-09-21 11:05 UTC)** — Just-Works pair, cert/sign, `IdentifyAccept`, `0x5702` → `0x5703` (`myChevrolet 32D4` ch 36 WPA2/3), `carplayd` up, `BOX_HEALTH 0x59`. Box drove the reconnect itself after rung 1 (bonded phone, `RFCOMM connected OUT`) |
| Phone joins the vehicle hotspot, advertises `_carplay-ctrl._tcp` | Silverado: proven (`br0`) | **yes (12:51 UTC) — after the driver joined manually.** Root cause of the morning's misses: the app was still sending its compiled-in defaults (`Ui.kt` `ssid = "myChevrolet 32D4"`, the Silverado's hotspot), a network that does not exist in this car. With the Equinox SSID entered, `Justin's iPhone._carplay-ctrl._tcp` resolved on `ap_br_swlan0` and `GET /ctrl-int/1/connect` → `200 OK` on attempt 1 (×5). iOS still did **not** auto-join — the SSID/passphrase in the app does not yet match the HU's hotspot page exactly, or the VCU hotspot is WPA3-only |
| Phone dials back to `:7011` (pair-verify onward) | Silverado: proven — **over IPv6 link-local** | **NOT reached — diagnosed.** With auto-join fixed (12:29 UTC) 20+ accepted connect-outs across three sessions, phone resolved our `A`, never dialled. Safari from the phone to `http://gmccpa-rx.local:7011/info` **hangs to timeout**: GM's IPv4 `INPUT` default-DROP (`01_FINDINGS.md` §2). Our self-hosted advert was A-only + "no AAAA" NSEC, so iOS had only the dropped path. `MdnsResponder` now publishes the interface `fe80::` AAAA too (versionCode 21, `4.0+ipv6-advert`) |

**versionCode 21 drive (16:56 UTC) — inconclusive on AAAA, and it found the real regression.** The Play update relaunched the app, which reset the hotspot fields to the compiled Silverado default `myChevrolet 32D4`; the Equinox SSID that auto-joined at 16:29 is `myChevrolet32D4` — one space apart. Timeline: phone already on the hotspot from the prior session, connect-out `200 OK` at +0.0 s, phone resolved us (`A AAAA`, twice) — then the app's CT_SUBSCRIBE carried the reverted SSID as a config *change*, and the box did a `CLEAN bring-up of wireless stack`: hci0 down/up, `PHONE_ABSENT`, BT link to the phone gone at +5 s. The phone's ctrl port went unreachable then `ECONNREFUSED` (iOS abandoned the attempt). The restarted 16:58 session handed the phone the wrong SSID and it never joined at all. **Credentials are now persisted in SharedPreferences and ship BLANK** (versionCode 22, `4.0+persist-creds`); the probe's existing empty-SSID refusal names the missing field. Enter `myChevrolet32D4` + passphrase once after installing 22.

**versionCode 22 drive (21:00 UTC) — the clean test, and AAAA alone is NOT enough.** Blank fields refused the SUBSCRIBE twice as designed; SSID entered once → persisted → `myChevrolet32D4` pushed. Fresh BT pair → `WIFI_HANDOFF` → phone on the hotspot **1 s later** (auto-join solid). Seven `GET /ctrl-int/1/connect` → `200 OK` over 77 s, every phone browse answered `PTR SRV TXT A AAAA`, and the platform NSD advert (`gm-ccpa` → `Android_….local`) independently carried the same `fe80::` — so the phone held our IPv6 the whole time. **No inbound.** Remaining explanation: the VCU's `ip6tables` `INPUT` accept names `br0` (gminfo37's bridge) and this car's bridge is `ap_br_swlan0`, so the phone's link-local SYN is dropped exactly like the IPv4 one. versionCode 23 (`4.0+fw-dump`) reads `/system/etc/iptables.rules` + `ip6tables.rules` at RX start and logs every `INPUT` line plus a verdict (`firewall (advisory)` check: `-i ap_br_swlan0:yes/NO`, `fe80-accept:yes/NO`, `dport7011`).

**versionCode 23 (21:27 UTC): `/system/etc/iptables.rules` and `ip6tables.rules` do NOT exist on the VCU** (`exists=false`, not a permission denial). gminfo37's layout does not carry over. Session otherwise identical to 22 (phone on hotspot, connect-outs accepted over IPv6, no inbound). versionCode 24 (`4.0+fw-scan`) walks `etc/` on every partition for anything named `*iptables*`/`*firewall*`/`*netfilter*`, greps `*.rc` there for `iptables` invocations, and dumps whatever it finds.

**versionCode 24 (21:38 UTC): the VCU firewall is a DAEMON.** Scan of every partition's `etc/` found exactly one netfilter artefact: `/system/etc/init/netfilterd.rc`. No `.rules` file exists anywhere; a GM `netfilterd` service programs the tables at boot. **And the hotspot topology changed:** six sessions on `ap_br_swlan0`, this one on plain `wlan0` (`fe80::7c99:…`) — on `wlan0` our IPv6 connect-out to the phone **timed out** both times while IPv4 got `200 OK`. Same no-inbound result. versionCode 25 (`4.0+fw-scan2`) dumps the `.rc`, string-scans the `netfilterd` binary for embedded rule text, and logs the interface inventory at every RX start.

**versionCode 25 (22:26 UTC): the interface inventory explains the `wlan0` flip — and invalidates two sessions.** The VCU has BOTH `ap_br_swlan0` (`fe80::3058:10ff:fed1:fc0c`, members `swlan0`/`swlan1`) and `wlan0` (`fe80::7c99:…`) up with IPv4. `wlan0` is the STATION interface — it only holds an IPv4 when the car has joined a Wi-Fi network (the owner's home network, in the driveway). `hotspotScore` gave `ap*` and `wlan*` the same 900 and the alphabetical tie-break picked `wlan0`, so the 21:38 and 22:26 sessions advertised the home network's addresses to a phone on the hotspot (and our `%wlan0`-scoped IPv6 connect-out timed out for the same reason). Fixed: AP-role names (`ap*`, `swlan*`, `br*`) now outrank `wlan*` (versionCode 26, `4.0+ap-iface`). The six `ap_br_swlan0` sessions stand. `netfilterd.rc` says `service netfilterd /system/bin/netfilterd`, `seclabel u:r:netutils_wrapper:s0`, no args — `bin/` dirs are not listable, so 26 probes the binary by path and string-scans it, and dumps `init.gmnetwork.rc`. Also: the launcher's six log pills overran the display and **Clear Logs was the one clipped** — now two rows of three.

**versionCode 26 (23:03 UTC): interface fix CONFIRMED, daemon unreadable, session still stalls.** `hotspot bridge: ap_br_swlan0` even with `wlan0` up and holding the home-Wi-Fi addresses (v4 + two global v6 prefixes) — the ranking fix works. Phone on the hotspot at +43 s, `200 OK` × 8 over 90 s, every browse answered `A AAAA`, no inbound. `/system/bin/netfilterd` is unreadable (`size=0` — execute-only under its SELinux label); the `iptables`/`ip6tables` binaries ARE readable (494848 B) but their strings are the tool's own help text, not GM's rules. `init.gmnetwork.rc` is IPv6 sysctl + static ARP for the `vt*` VLANs, nothing about the hotspot. versionCode 27 (`4.0+fw-live`) runs `iptables -S` / `ip6tables -S` (filter, nat, mangle — read-only) and a TCP loopback probe: a socket bound to the hotspot address connects to that same address:7011, so the SYN traverses INPUT on the hotspot interface exactly as the phone's would. `[fw] loopback probe via ap_br_swlan0: RECEIVED` = the firewall admits it and the stall is the phone not dialling; `DROPPED` = the firewall is the cause and the rules above say why.

**versionCode 27 (10:59 UTC): the loopback probe is NOT an INPUT test, and the rule dump lost a lock race.** `iptables -S` / `ip6tables -S` all returned rc=4 `Another app is currently holding the xtables lock` — six calls in 80 ms, none waited. The probe reported `RECEIVED` on `ap_br_swlan0` while Safari from the phone to that same address:7011 hangs: a same-host connect is delivered via `lo` and never traverses the hotspot interface's INPUT. Session otherwise identical (phone on hotspot, 8× `200 OK`, no inbound). versionCode 28 (`4.0+fw-lock`) passes `-w` so the listing waits for the lock, dumps `nft list ruleset` if present, and relabels the probe as a listener sanity check.

**versionCode 28 (11:12 UTC): the xtables lock is held continuously.** `iptables -w 8 -S` and `ip6tables -w 8 -S` each waited the full 8 s and exited rc=4 `Stopped waiting after 8s` — not a race. No `nft` binary. Session unchanged: phone already on the hotspot, connect-outs accepted over IPv6, no inbound. versionCode 29 (`4.0+fw-holder`) identifies the lock holder from `/proc/locks` (inode + pid + cmdline) and dumps conntrack entries for port 7011 at start and at the stall, which distinguishes "the phone's SYN arrived" from "it never left the phone".

**versionCode 29 (11:41 UTC): both kernel views are denied to the app.** `/proc/locks` unreadable; `/proc/net/nf_conntrack` exists but `readable=false`. The iptables binary's own strings name the lock file `/system/etc/xtables.lock`, which the holder check never stated because it returned on the `/proc/locks` denial. The upload ended at the 5th connect-out, before the stall snapshot. Lock still held for the full wait. versionCode 30 (`4.0+tcp-table`) stats `/system/etc/xtables.lock` regardless, cuts the futile wait to 1 s, and reads `/proc/net/tcp` + `tcp6` for local port 7011 (`1B63`) at start and at the stall — a `SYN_RECV` row means the phone's SYN reached the listener.

**OS-scope capture (18:07 UTC) did not add a system view.** `requested WHOLE_OS, READ_LOGS granted=false`, so the file is still `--pid=307`. What it did add: the stall banner at 18:05:10 (six `200 OK`, no inbound), and a live lookup of the platform advert — `gm-ccpa._airplay._tcp.local` → `Android_….local` port 7011 with an IPv4 address **and** `fe80::3058:10ff:fed1:fc0c`. That is the record version 31 left in place.

**versionCode 32 (`4.0+no-nsd-advert`) drive (18:14 UTC, pid 6337): withholding the platform advert did not produce a dial-back.** `platform _airplay advert withheld`, `advert-nsd` DOWN, live lookup `no SRV answer for gm-ccpa._airplay._tcp.local`. Self-hosted responder `AAAA-only [fe80::3058:10ff:fed1:fc0c] (ap_br_swlan0)`. Six connect-outs accepted, `STALLED` at 18:15:11, no `INBOUND CONTROL CONNECTION`. The advisory lookup of `gmccpa-rx.local` printed an IPv4 beside the link-local because an A query is answered with a TTL-0 withdrawal and the inspector counts that rdata; the positive record is the AAAA. The phone-dials-the-head-unit path has no remaining advert experiment.

**versionCode 33 (`4.0+adapter-wifi`) drive (21:58 UTC, pid 22006): the adapter came up, and the phone was told the wrong network.** Subscribe was `wifi_ap: true`, channel 149, HEVC. Bluetooth completed and `0x5703` answered `ssid="ccpa"` channel 149. The beacon was `ccpa-fe01` (the radio script's name, asserted on the controller a few seconds earlier). `ccpa` is the placeholder the app sends so the channel and passphrase get written. The app had scored the new link's first health tick (`0x40`, Bluetooth not attached yet) against the previous link's `0x5b`, cycled the radios, and the second credential write put `ccpa` back into `hostapd.conf`. `wifi_ap_on` then saw `hostapd` already running and skipped the rename. No video, no audio; the phone stayed on `myChevrolet32D4`. The health mask is now cleared at each subscribe, and the box-AP credential write uses `/etc/carplay_ident` instead of the placeholder. The script half is on the dongle only after the next `ocbm_install`.

**versionCode 34 (`4.0+ap-name`) drive (22:36 UTC, pid 2214): the phone joined `ccpa-fe01` and CarPlay came up.** Health was a baseline (`0x40` not scored as a missing controller). `0x5703` answered `ssid="ccpa-fe01"` channel 149. The phone took `192.168.43.100`, pair-verify completed, and the screen stream negotiated 2400×960. The app received the video key at 22:36:41 and logged `CarPlay live`, then the process ended. No `adapter session` line, no `video epoch open`. Reopening the app at 22:39 (pid 4481) subscribed again. The dongle still has the old supervisor, so that write put `ssid=ccpa` back into `hostapd.conf` while hostapd was already running, and the next `0x5703` told the phone to join `ccpa`. No audio, no video; Stop at 22:41:34. The app now reads `/etc/carplay_ident` before an adapter subscribe and sends that name.

**versionCode 35 (`4.0+ap-ssid`) drive (22:57 UTC, pid 10548): the right SSID, then the same force-close.** Subscribe and `0x5703` both said `ccpa-fe01` channel 149. The phone joined, pair-verify completed, and the screen stream negotiated 2400×960. The last app line is the voice `modesChanged` at 22:57:30; the process was gone by 22:57:43, when a new launch (pid 11011) logged `dropped VIDEO — no session armed`. `OWN_PROCESS` capture has no `AndroidRuntime` stack: the capture thread dies with the process. The death is the activity launch that follows the video key. `CarPlaySessionService` declared only `foregroundServiceType="microphone"` and called `startForeground` with no type argument. On API 34 that requires a granted `RECORD_AUDIO`. A Play install does not grant it. The `SecurityException` is thrown on the main thread from `onStartCommand` and the system force-closes the app. The service now pins the process with `mediaPlayback|connectedDevice`, and adds `microphone` only when the permission is held. The launcher asks for the microphone once. High-water is versionCode 36 (`4.0+fgs-pin`, 2026-09-22, `automotive:internal` COMPLETED). Next upload must be greater than 36.

**versionCode 31 (`4.0+aaaa-only`) drive (18:03 UTC, pid 307): the phone was given only the link-local address and still did not dial.** Startup logged `AAAA-only [fe80::3058:10ff:fed1:fc0c] (IPv4 withheld) (ap_br_swlan0)` and `announced PTR + SRV + TXT + AAAA (A withheld)`. Handoff `0x5703` ssid `myChevrolet32D4` ch 36, phone on the hotspot ~2 s later, four `GET /ctrl-int/1/connect` → `200 OK` via `fe80::188d:2578:38bb:1b6c%ap_br_swlan0:58877` (18:04:03, :19, :32, :44). Every query answer was `PTR SRV TXT AAAA NSEC/no-A` — the phone never sent an A question (`A/0` does not appear). No `INBOUND CONTROL CONNECTION`. The upload at 18:04:55 cut the capture off before the six-dial stall banner; the shape is the same as the longer stalls. The remaining confound — `NsdManager` still publishing `gm-ccpa` on `Android.local` — is what versionCode 32 removes, and that drive stalled the same way.

**Still open on Equinox, in order:**

1. **The Silverado Bluetooth-reconnect unstick does not apply here (11:50 UTC).** BT dropped to IDLE, the phone re-authenticated 12 s later, Identify completed, `0x5703` was sent again, and connect-outs kept being accepted for another 75 s. No `INBOUND CONTROL CONNECTION` at any point in the session. Combined with versionCode 30 (`/proc/net/tcp` and `tcp6` exist, `readable=false`; lock file is `/system/etc/xtables.lock` inode 1370; `/proc/locks` denied), the head unit can neither see nor change GM's firewall, and the one recovery that cleared this exact stall on gminfo37 did not clear it on the VCU. IPv4 inbound from the phone is already proven dropped (Safari, 2026-09-21), versionCode 31 withheld that address, and versionCode 32 withheld the platform advert that still published one. Neither produced a dial-back. **Box-AP (`wifi_ap:true`) is no longer held for lack of a head-unit experiment; it is still a different program from this app** (see the 2026-09-22 analysis). lvalen91/ocbm `91d8d455` (2026-09-18, "CarlinkAndroid 3P AAOS integration") does not touch `host/gm_ccpa` or the hotspot path. It records that `CarProjectionManager` is `signature|privileged` and unavailable to a third-party app, and it keeps CarlinkAndroid on the adapter-Wi-Fi / USB-media architecture. `gminfo_resources` `30d4eac0` (2026-09-20) is Silverado 2500HD harness and Ethernet-bus documentation. Box-AP is the topology the sister Carlink app already runs (phone joins the dongle, pixels cross USB) and the one `04_SYSTEM_MODEL.md` §4a deliberately left: the phone must join the *vehicle* SoftAP so the receiver can live in this app and land audio on GM's volume groups. Flipping the flag while `CarPlayRx` is still the endpoint strands the phone on a network where `:7011` is not reachable. versionCode 33 adds that role as a switch that is **off by default** (the Silverado stays on the vehicle hotspot). On, the app does not advertise `:7011`; the adapter's AP comes up on channel 149 and the phone joins `ccpa-<4hex>` from `0x5703`. This app decrypts the USB lanes into the existing `HevcRenderer` / `AacPlayer` / `VoiceRouter` players. It is not the sister app's `0x55AA55AA` path, and it does not collapse audio onto one `USAGE_MEDIA` track.
2. Ship the Wi-Fi fields **blank** so the probe's empty-SSID refusal forces entry — the Silverado defaults cost the first three drives. Auto-join now works with the Equinox SSID entered.
2. **Auto-relink after the 10 min attach abort — resume-relink landed, car-proven 2026-11-05.** On 229 that morning the claim had already given up (`usb-claim FAILED (no claimable adapter in 10 min — last state: present-no-permission)`). When the screen came on, at 11:58:25.803, the app logged `resume with a failed claim and the adapter on the bus — reclaiming`. The permission was granted 3.4 s later, and the first video arrived at +14.2 s. The original write-up follows. 2026-10-15 pid 4683 showed the full warm-start shape: remote warm-up powers USB with the display off, so the reclaim's permission dialog is deferred (`deferring permission dialog — display off`), the claim loop aborts after 10 min (`usb-claim FAILED … last state: present-no-permission`), and opening the app only resumes MainActivity — `dispatchIntent`/`autoStart` never re-run, so it sat FAILED with the adapter on the bus. `MainActivity.maybeRelinkOnResume` now reclaims when resumed with USB_CLAIM FAILED on the board, no attempt in flight (`OcbmProbe.linkAttemptInFlight`), and `1314:2d00` in `deviceList`. An explicit Stop resets the board so it is never mistaken for a fault; the 20 s reclaim debounce still applies. The display-off deferral flag also resets per episode in `armPermissionWatch` (it had stuck since 22:17, silencing later deferrals). No background timer: re-enumeration is still covered by the usbdiag ATTACH watcher; this closes only the already-present-but-dead gap. Ships in the next build; warm-up → get-in recovery unverified on the vehicle. **2026-12-11 (279), the gap it left:** the relink runs only when the main screen resumes, and that morning the car woke at 05:42 with the hidden cluster screen in front (§16), after a wait that had given up in the dark since 04:16, so nothing reclaimed for 52 s. Since 2026-12-12 the wait counts only lit time (`ocbm/LitClock.kt`) and the hidden screen is covered by the main screen when it is in front with no bootstrap behind it (`nav/HiddenScreen.kt`); either alone would have connected that morning. `docs/host/01_ANDROID_AND_AAOS.md` has the detail. Emulator-checked, not yet on the car.
3. Ship the `UsbBulkTransport` vendor-interface preference + the `onBoxLinked` no-regress fix (versionCode > 20). GM happened to order the vendor interface first, so the shipped build worked; do not rely on it.
4. ~~Power from that jack, control over TCP~~ — **retired**: USB bulk is reachable on the VCU with the composite.

---

## 8. Storage-only USB admission trampoline (implementation, not vehicle-proven)

The owner's 2026-09-26–28 AAOS 14 captures describe `UsbHostManager` admitting a device with class/subclass/protocol `0/0/0` when its trimmed serial matches the last removed admitted USB device. The firmware change is explicitly an experiment based on those observations; it does not establish that GM admits a storage-only device with no medium.

`ccpa/rootfs/script/ocbm_boot.sh` now defaults to a mass-storage-only phase and then re-enumerates as OCBM. The announce PID is **`0x2d06`** (VID `0x1314`, class `0/0/0`), distinct from OCBM `0x2d00` and stock/NCM `0x1520`/`0x1521`. The announce PID is intentionally not in the GM app filter; only `0x2d00` speaks OCBM. Both phases use the same trimmed per-unit serial. The announce LUN is removable and defaults to an 8 MiB FAT image (`usb_announce_medium=image`). `usb_announce_medium=none` clears the backing file; that is the comparison if the image produces a USB-drive popup, a media-source switch, or the car's media indexer mounts it. No-medium admission remains unverified.

Configuration is read as key/value data from `/script/ocbm.conf`: `usb_announce=1` and `usb_announce_dwell_ms=1500` are the defaults; `usb_announce=0` skips the announce. If no unique per-unit serial source can be found, the announce is disabled rather than using the vendor-generic `0123456789FEDCBA` value. The log records each bind/release with uptime. If no OCBM `CT_HELLO` arrives, the boot watcher repeats the announce `usb_announce_retries` times (default **0**, clamped 0..3; updated 2026-10-04) at k × `usb_announce_retry_ms` after the first OCBM bind (`usb_announce_retry_ms` default 75000, clamped to 15000..300000), so explicitly enabling two retries uses 75 s and 150 s. Defaults schedule no retries: re-enumerating under the driver's open permission dialog kills the grant. The 30 s mark matches the app's permission-dialog timeout, so a retry there disconnects the device while the driver is still granting it. The retry does not look at gadget `CONFIGURED`: that state is normal while the car is refusing the device. The NCM failover watchdog ignores the ocbmd gap while that announce holds the gadget, for 15 s after it releases, and for 10 s after a retry returns, and logs `failover: ignoring ocbmd gap during announce` once per announce. `ocbmd` records the first HELLO in `/tmp/ocbm_hello_seen`; this is an internal tmpfs signal and does not change any OCBM frame. Later gadget rebinds go straight to OCBM.

The previously proven `/script/ocbm_udisk` composite (storage plus OCBM, PID `0x2d00`) is a separate mode and does not prove this storage-only trampoline works. Confirm storage-only admission, detach, and OCBM reconnect with matching serial on a GM vehicle before describing the admission strategy as proven.

---

## 9. v99 vision launcher (2026-10-15, versionCode 99 `4.0+vision-launch`)

Three findings from the day's bundle (`gmccpa-20261015.log` + three 2754x966 captures) that the new launcher is built on:

1. **Templates and search images must share one scale.** v98 matched a 32x32 canonical template against a 192x72 working image — a ~2x scale mismatch that scored 0.33 against its own source frame. v99 box-averages the full frame at 1/4 scale and cuts every template at that same scale (strip 18 px, grid 38 px, glyph 15 px); strip templates match on all three captures at 0.999–1.000 and grid templates only on the Home grid (best false score 0.547).
2. **AC Home is dropped while D-Pad isn't advertised.** The log shows `nav 0x06 dropped — D-Pad not advertised (CARPLAY_DPAD off)` for both the launcher and the top-bar NAV button, so the launcher never sends AC Home: it taps the strip's Home/Dashboard toggle instead (the only blind tap it ever sends), and the strip's bottom glyph separates Dashboard from everything else at 1.00 vs 0.29–0.33.
3. **The saturation `classifyScreen` labelled the Spotify app as HOME_GRID, so treat it as unreliable.** cap1 is the Spotify app, not the Home grid — the "dock row y 0.72–0.88" hint was podcast artwork. The classifier and the capture sidecar format are unchanged (out of scope); the launcher trusts only template matches ≥ 0.85 and the glyph surface check, and after every tap it waits for the screen to CHANGE before waiting for it to settle (a plain stable-frame wait can return the pre-tap frame).
4. **One scale is not enough: CarPlay's UI scale moves (2026-10-28).** CarPlay lays out in points, so strip icons are the same PIXEL size at any coded width (87–88 px at 2754 and 2342 wide), and finding 1 held only while the UI stayed at its default scale. The first drive with an adapter that forwards `physicalDimensions` reported 240x93 mm for 2470x960. CarPlay then drew everything 1.276x larger: strip icons were 111 px, spacing 143 instead of 112, and the toggle centre sat at (102, 860) instead of the fixed tap point (72, 878). Every top-bar launch and the Spotify autoplay came back `NOT_FOUND`, with strip scores of 0.36–0.45.
   - **How the launcher works now.** `ScreenModel.Geometry` derives every region and the toggle point from pixel constants times the UI scale, left-anchored or bottom-anchored. Templates stay stored at the default scale and are resized for the search. `VisionLauncher.resolveUi` predicts the scale from the physical size (`expectedUi`: width px / (mm × 8.066 px/mm)), confirms it against the strip icons and toggle glyph on the first frame, and only if that fails sweeps 0.5–2.0 and remembers the result per display config.
   - **Measuring the scale.** At 1/4 resolution the sweep reads within about 4% (1.33 for the 1.276 frame). The prediction passes outright: Maps scores 0.915 and Phone 0.935.
   - **The toggle glyph at night.** The glyph is drawn white on dark at night, and NCC changes sign with polarity (0.28), so glyphs are also tried inverted.
   - **First drive with it (2026-10-29, versionCode 224, slider 85% → 360x139 mm, dawn).** The predicted 0.851 was confirmed on the first frame (strip.phone 0.949), with no sweep. Spotify and Phone matched from the strip (0.912, 0.949). strip.maps scored 0.839 and Maps went the slow way: toggle, toggle, grid, 7.3 s. At this size a strip icon is about 15 px at 1/4 resolution, so rounding the template side to a whole pixel moves its scale by about 3%. Maps scores 0.84 at 15 px and 0.90 at 16, while Phone peaks at 15. So `ScreenModel.find` now also tries strip and glyph templates one pixel smaller and larger. Grid icons stay at one size.
   - **Still open: the square glyph.** iOS 27's square glyph (shown on Home and in apps) scores 0.81 against the iOS 26 `glyph.other`, day or night. Wherever the square is showing, the surface check reads UNKNOWN. The launcher treats UNKNOWN as "not Dashboard" and carries on, so only verification is weaker: the Home button logs UNVERIFIED. Re-cut the template from an iOS 27 capture in Calibration.
   - **The glyph shows where the toggle leads, not the screen (explained 2026-11-03).** On 2026-10-29 the Maps (grid) and Phone (strip) taps both changed the screen, and the owner saw both apps open, yet both read as Dashboard and logged VERIFY_FAILED. The 2026-11-03 Now Playing launch did the same: the icon was tapped from Home, the app opened, and the verify read `dashboard=0.933`. On iOS 27 the Dashboard shows the grid glyph and Home the square, and an app shows the glyph of the screen its toggle returns to. Maps opened from the Dashboard showed the square on 11-03, and an app opened from Home shows the grid, which reads as Dashboard. The 10-29 Phone tap started in that Maps (opened from Home a minute earlier). So after a toggle tap the glyph always flips, and only an app opened from Home is ambiguous. A grid tap now verifies on the icon leaving Home and ignores the glyph (there is no grace). A strip tap still checks the glyph and can misreport this way; the outcome is only logged. The `[glyph]` step (both scores plus the corner as hex, `ScreenModel.regionHex`) still logs every Dashboard reading after a strip tap.
   - **Faster toggles (229, 2026-11-04).** Now Playing from full-screen Maps needs two toggles (Maps → Dashboard → Home). On 228 each toggle waited for the whole screen to go quiet (0.6 s minimum plus 0.4 s quiet, then a stable frame), so the icon tap came at +2.83 s, and the user saw Now Playing about 3 s after pressing the tile. A toggle now also ends its wait once it has landed (`toggleLanding`, `QuietWindowTest`): the glyph has flipped and, on Home, the target's grid icon is found, in two samples running at least 0.45 s after the tap, with the icon within a pixel. The quiet window still ends the wait when no landing is seen, so a launch is never slower. Unverified on the car; expect the icon tap near +1.5 s.
   - **A moving map is not a failed launch (2026-11-02, versionCode 226).** With an Apple Maps route
     running, Maps from the strip (12:50 UTC) and Home (13:06) both tapped correctly, then aborted
     `TIMEOUT_UNSTABLE`: the map moved in every frame, so no frame ever settled. The settle step logged
     "using current frame" at its 2.5 s cap but then waited for a stable frame anyway. Now the cap
     reads the current frame, and any stable-frame wait that times out reads the frame as it is
     (`readUnsettled`, pinned by `QuietWindowTest.aMovingScreenIsReadNotAborted`). That includes the
     first frame, so a launch started over a moving map still taps. The strip and its toggle glyph,
     all the launcher reads, do not move with the map. Launches before the route started (12:32,
     12:33, 12:37) verified SUCCESS.
   - **Tests.** Pinned by `UiScaleTest` on strip-only crops (`cap4_strip_2342_default.png`, `cap5_strip_2470_ui83.png`, `cap6_strip_2470_ui85.png`). Only the left 216 px (cap6: 144, with the last 8 greyed) are kept, because the rest of a capture can show where the car is.

---

## 10. v103: Insights tab, in-call pill, failure-screen restart (2026-10-18, versionCode 103 `4.0+insights-callpill-restart`)

### 10.1 Insights tab renders the head unit's own probe segments like the evinsights website

New fourth rail tab (`Ui.kt`, `InsightsPage` in `InsightsUi.kt`, data in `telemetry/InsightsData.kt`): latest-value tiles (Battery Wh, Range km, Speed km/h, Outside °C, Odometer km, Charge ±kW — the website's units), three canvas charts (Battery & range dual-normalised, Speed, per-segment battery trend), and the last 10 segments with per-row tap details. The website plots full-fidelity event streams; here the within-segment charts are the latest segment's live-callback tail (stride-sampled, ≤2000 pts) and the trend is per-segment last values — the page subtitle says exactly that. Live callbacks win over census reads; bad-status and non-numeric samples never poison a value; malformed segments are skipped, never fatal. Multi-user trap found during verification: on this AAOS build the app runs as user 10, so `getExternalFilesDir` resolves under `/storage/emulated/10/…` while `adb push /sdcard/…` lands on user 0 — seeds pushed to `/sdcard` are invisible to the app. Unit tests: `InsightsDataTest` (5), `InsightsChartTest` (4).

### 10.2 In-call overlay pill (answer / hang up / mute), draggable, auto-hiding

`av/CallPillView.kt` on the CarPlay screen, driven by `NowPlayingState.callPhase()` (`callPhaseOf`: empty → NONE/hidden, any state-2 → RINGING, else ACTIVE). Answer is offered while RINGING only; Hang up sends `TEL_END`; Mute toggles `TEL_MUTE` (existing `Ocbm` opcode, same path as the rail phone button, which stays as the at-a-glance indicator). Dragging on pill background repositions it within the parent; the position persists as parent-relative fractions and clamps into smaller windows on restore. Unit tests: `CallPhaseTest` (10: phase mapping, clamp, first-run top-center park, stale-fraction clamp).

### 10.3 Connect-failure recovery is one tap away (the STALLED complaint)

The log case was `RxPhase.STALLED` → `LinkState.FAILED` with the only Restart buried on Troubleshooting behind the intro layer. Now: the status strip carries a primary **Restart** while FAILED on every tab (`stripActionFor`: live → Back, FAILED → Restart, else Done — unit-tested in `UiStripTest`); the strip detail allows two lines so the "press Restart Session again" instruction is never ellipsized away; and the intro failure screen gains a circular-arrow restart button bottom-right, visible only while FAILED (`syncIntroRestart`, driven from `refreshDynamic`). `setRestartBusy` refreshes the strip label too.

### 10.4 Oversize audit: one real fix, the rest retired as content-height

The audit (`auditLayout`, `PAST_SAFE_RIGHT` marker) found **zero horizontal overflows on all four tabs** — Settings/Display cards, Troubleshooting status/launch/capture/log cards, Advanced adapter/display/picture/logging/upload/recognition/app cards, and the 2705 px Insights page all end at x=988 against a 1024 safe edge (long vertical pages scroll; that is correct). One real fix: the pairing-code row at 40sp rendered ~54sp under the 1.35x panel scale cap and pushed the Status card — and its Restart button — off screen; now 30sp. Strip detail went 1 → 2 lines (see §10.3) with no width change. `SETTINGS_AUDIT.md` was stale (it still lists the v100 `Connection | Display | Audio | Logs | Advanced` rail); its rail line and page map are corrected to the shipped `Settings | Troubleshooting | Advanced | Insights` structure with a v103 deltas section — corrected in place, no new file (docs budget).

---

## 11. 2026-10-17 drive-log audit: midday song/artwork staleness was "nothing playing"

Midday sessions (12:01–12:10, four short sessions around an operator Restart) showed the
complaint verbatim: one `card: state=1 pos=0` line per session, never a `card: metadata` line,
artworkIds advancing (-1 → 128 → 129) with zero `art … accepted` transfers. Evening (21:30+)
was healthy: track changes with metadata + 300x300 art decodes, position advancing via
`source=tick`.

Evidence it is phone-side silence, not a box/app drop:

| Signal | Midday (4 sessions) | Evening (working) |
|---|---|---|
| `0x5001` msgs | 4 per session (54/22/27/9 B open burst), then silence for minutes | 50+, incl. 451× 12 B ~2 Hz elapsed ticks |
| `TX session-2 reply` | **0** — the two 10 B Setup fragments per session were never answered | 8 — Accept sent, then 65525 B + 18449 B JPEG fragments |
| Audio frames played (`aac stopping`) | **0 in every session** | normal playback ("drop dead" on the card) |
| `card: metadata` lines | 0 | every track change |

The phone sent its session-open burst, announced artworkIds for a queue it never described
(no titles → the merge correctly published nothing), never played audio (no ticks), and offered
art only as size-0 Setup probes — which the box correctly ignores without an Accept, since
answering would stall the phone waiting for data that never comes. `enablesFileTransfer: false`
in the OCBM subscribe block is a red herring: it reads false in the working evening sessions too.

Two diagnosability gaps made this cost a full audit, both now closed (no behaviour change):

1. Box `iap2-core/metadata.rs::on_session2` logged only the Accept path. Every silent ignore
   now says why on stderr: truncated datagram/setup, size-0 probe ("no image offered"),
   oversize setup, data for an unknown id, Cancel of an in-flight transfer. Rust test
   `artwork_ignores_are_silent_on_the_wire_but_decisive` pins the wire behaviour (still None,
   no residue — a later valid Setup still Accepts).
2. App `NowPlayingState.onNowPlaying` logged only artworkId transitions. Track changes now log
   a one-line summary (`np: track "…" artist=yes/no status=… artworkId=…`, consistent with the
   existing `mbs` card title logs), and title-less records naming an artworkId log once per id
   (`titlelessRecordEvent`, pure and unit-tested in `NowPlayingLogTest`). The next audit of this
   shape ends at the first grep: probes vs real offers, titled vs untitled records.

---

## 12. 2026-10-18: position/playlist publishing fixes + edge-trace calibration (v205)

### 12.1 The phone splits a track change across frames — the merge did not know

Evening 2026-10-18 logs (healthy playback, ticks at ~2 Hz, `state=3 rate=1.0`) showed every
track-change record as `status=? artworkId=?`: the title/ artist frame carries NO
PlaybackAttributes and NO artwork id; the id follows in a title-less frame ~2 ms later, then
the JPEG transfer. Four app-side defects followed from assuming one complete record:

1. **Wrong cover flash.** `ArtworkKeeper` kept the previous id across a title frame with no id,
   so each new track published once with the OLD cover (`Blank Space art=300x300`), then
   `art=none`, then the right art — three `setMetadata` rebuilds per track. A title without an
   id is now a new item with unknown art (cleared, matching the sibling `NowPlayingState`), and
   the id follow-up / adopt path restores it. Pinned by `ArtworkKeeperTest` (5).
2. **Card seconds stutter.** Every ~450 ms tick called `setPlaybackState`, re-baselining AAOS
   interpolation on jittered phone timestamps — the designed path is interpolate-between-pushes
   (the sibling Media3 `MediaSessionManager` pushes only on change/seek/duration for the same
   reason). Ticks now publish only on state/rate change or a >2 s seek deviation; explicit
   paths (status, focus, replay) always push. Tick log spam (1850 lines/window) goes with it.
3. **Seeks froze.** Rate was `status == PLAY`; SEEK_FWD/BACK publish PLAYING with rate 0.
   Rate now follows the published state.
4. **Stale rail icon.** The rail play/pause glyph refreshed only on metadata change while
   status arrives in sparse separate frames — it now refreshes on ticks too (change-gated).

Also new: a single-item `setQueue` (current track) so the car's queue UI moves with track
changes, and duration/status/queueId on the `card: metadata` line. What is NOT fixed, by
wire-protocol design: real playlist *contents* need iAP2 `MediaLibraryUpdate` (`Tier::Capability`,
`0x4C04`), which iOS refuted on the wireless tunnel with an unrecoverable `0x1D03` — and
queue/track numbers are parsed but deliberately NOT subscribed (the proven 40 B baseline;
a 2026-07-12 superset subscribe degraded to zero titles). The queue carries the current track,
never the phone's list.

### 12.2 Screen-outline calibration replaces the dp inset sliders (8 points since 2026-10-23)

Manual per-edge dp sliders cannot express this panel (straight left/bottom, top sloping down,
right swooping to the bottom), and the right-margin presets duplicated the YAML safe area.
Settings ▸ Display ▸ **Set outline** opens a full-panel activity (`ScribbleActivity` +
`OutlineView`) where the driver drags **eight dots onto the edge of the visible screen**: four
corners plus one point per side that bends the side into a shallow triangle (peak or dip).
Drags are relative (the finger never covers the dot), the last-touched dot takes 2-px arrow
nudges, and off-glass is dimmed red with the solved picture rectangle drawn live in green. The
controls are a small two-row panel in the centre that fades while a dot is dragged (the first
in-car build's full-width button row hid the side dots).
`GlassOutline` (pure, `GlassOutlineTest`) reads each side as a function (top/bottom y of x,
left/right x of y) and derives:

- **the picture**: the largest axis-aligned rectangle inside (`maxRect`), saved as the old
  per-mille `ScribbleRect`, so `VideoFrame.capture` is unchanged — it sizes the advertised
  `viewWidth`×`viewHeight` directly (presentation dp insets forced to 0, YAML safe inset 0), the
  strip above it is the top bar's space (bar auto-armed on save). Next connection.
  `maxRect` is the best picture with NO bar, and its top can sit far above the bar (owner's
  outline: rect top 73, bar 168). Once the bar and bottom margin fix the picture's rows,
  `VideoFrame.capture` re-solves the sides for exactly those rows (`GlassOutline.spanFor`), so a
  top-right corner that cuts in above the bar no longer pulls the right edge in (2026-10-23
  drive: right edge 2504 → ~2631, video 2342 → ~2470 wide). Log: `captureSource` gains
  `+outline`.
- **the top bar** (immediately): `GmTopBarView.outline` (window px, via `getLocationInWindow`).
  Tiles stay at 0.9 bar height unless the traced top dips into a tile (`topBarTiles(topClear)`);
  the clock/temperature are bottom-justified (owner, 2026-10-23) and end where their block is
  fully on glass (`blockRightEdge`): the top dips toward the right corner, so bottom rows reach
  past the picture's right edge onto the swooping side, where mid-height rows stopped short of it.
  No outline → flat layout at the picture's right edge.

**Why it replaced the finger-painting trace (v205–212).** Painting the DEAD glass was awkward, and
`ScribbleSolver` kept the INNERMOST paint per band (one stray stroke onto good glass shrank the
picture), the narrowest point of the right edge set the whole picture, a fixed 8 px fingertip
margin came off every traced side, and paint could only shrink past the OS cutout bounds — so the
top trace never moved off the cutout's 167. Separately, the bar read the top cutout
`Rect(0,0-2629,167)` as a diagonal wedge of missing glass (m = 0.0635); the owner, in the car
2026-10-23, saw the whole bar on glass. That inferred slope capped tiles at ~0.5 bar height and
pulled the clock/temp back to x ~1700; the bar no longer uses it (`slopeM` is log-only).
An old paint trace still drives the picture until replaced (the row says so); it has no outline,
so the bar lays out flat.

---

## 13. 2026-10-20: Insights becomes an in-car EV telemetry workbench (v209)

### 13.1 What the server data proved before a line of UI was written

The 494 server segments (21 `bootId` groups) settled every open derivation question. WHEEL_TICK
is a validated distance source on the Equinox EV: `configArray [15, 24145×4]` (24.145 mm/tick),
reset count stable at 0 across all 4,573 callbacks, four wheels agreeing to 34.5 km ±0.01 % in a
single boot session — so wheel distance is the primary source, speed integral second, GPS third,
odometer absent (PERF_ODOMETER is `ABSENT_FROM_PROPERTY_LIST`: CAR_MILEAGE is
signature|privileged, denied to third-party apps — five other permissions share that fate:
CAR_TIRES, CAR_DYNAMICS_STATE, READ_CAR_STEERING, CAR_DRIVING_STATE, CAR_IDENTIFICATION).
EV_BATTERY_LEVEL is energy in Wh against INFO_EV_BATTERY_CAPACITY 84,590 Wh (SoC% is derived,
never sensed); EV_BATTERY_INSTANTANEOUS_CHARGE_RATE is declared as signed mW (negative =
discharge) but **reads 0 on this car**: it was 0 in every sample of the four weeks of probe data
checked 2026-11-10 (2026-10-13 → 11-10), so nothing may be integrated from it. Power and gross
discharge/regen come from the change in EV_BATTERY_LEVEL instead (10 Wh steps; §13.4).
RANGE_REMAINING is the GOM in meters. The car reports
DISTANCE_DISPLAY_UNITS=36 (MILES), so US Imperial is the default unit system with a Metric
toggle. `report.json` already embeds `rawLiveEvents`, so the loader accepts segments with or
without `events.ndjson` — the 106-segment emulator seed set is straight server files renamed to
segment directories (no conversion step to rot).

### 13.2 Four sub-tabs, one persisted unit switch

*(2026-11-11: these four views are now the inner views of the **Diagnostics** tab — Vehicle state,
Sessions, Signals, Segments. The page's first four tabs are the trip views of §13.4.)*

Overview (SoC gauge with 80 % target tick from EV_CHARGE_PERCENT_LIMIT, live state KPIs, fleet
rollup, speed-band distribution bar, distance-source cross-validation card, SoC%/range trend),
Drives & Charging (sessions grouped by `bootId`, classified DRIVE/CHARGE/PARKED, each with
efficiency in Wh/km + mi/kWh, regen recovery %, GOM accuracy ratio, and stitched session charts
including a GPS route trace coloured by speed), Signals (all 37 VHAL properties with callbacks,
observed Hz, min/max, live value + the 15-permission census), Segments (per-chunk metrics with
upload state and tap-to-inspect high-resolution charts). Charts gained area gradients,
gridlines, and axis labels; `routeGeom` is pure and unit-tested like `chartGeom`. Unit tests:
`InsightsDataTest` (7: wheel distance, session efficiency/regen/GOM, embedded events, Metric/US
formatting), `InsightsChartTest` (5: + route projection bounds). Full Gradle suite green.

### 13.3 The emulator is a memory-limited resource — verify early, commit the evidence

This host's swap filled 100 % and QEMU died five consecutive launches with identical
"QEMU2 main loop / CPU0 thread hanging" signatures; the sixth (1 GB guest, `-no-boot-anim`)
survived 8+ minutes without producing an adb device before its qemu child also quietly died.
The proximate cause was build-daemon residue (a 1.1 GB Kotlin daemon + 600 MB Gradle daemon
from the test run); the structural cause is other tenants' dev stacks (evinsights postgres
~4 GB, immich) that are not ours to kill. Lesson: run emulator verification BEFORE the Gradle
suite (daemons linger), or `--no-daemon` the test run, and treat screenshots as perishable
evidence — this v209 went out with JVM-green tests and a clean kotlinc compile but no fresh
screenshots, which is recorded here rather than implied otherwise.

**Corrected 2026-11-12: memory is not the only killer.** The emulator also segfaults (`exit 139`)
within about a minute of the app's driver-display window opening, on an idle machine with 7 GB
free, and whenever its Wi-Fi is switched on (`svc wifi enable`). Bench checks of the
driver-display cards are collected two or three screenshots per boot, restarting it in between
(§13.6). Tracked in `docs/ops/04_OPEN_ITEMS.md` "Tests, tooling & install".

### 13.4 2026-11-11: a permanent drive log, and four tabs built on it

**Why.** The workbench of §13.2 could only describe the newest 48 one-minute segments, so it had
nothing to say about yesterday, let alone "how did today compare". It was a signal viewer, not
something to come back to.

**The log (`telemetry/TripLog.kt`).** `TripRecorder` is fed the property and GPS callbacks
`VehicleProbe` already receives and reduces each drive and each charge to one `Trip`; `TripStore`
appends it to `insights/trips.ndjson` beside (not inside) the pruned `telemetry` directory, and
keeps the drive in progress in `insights/open.json` (rewritten every 20 s, because the head unit
is usually killed minutes after parking). Four weeks of the owner's driving replay to 114 drives
and 26 charge records in 34 KB, so a year is well under 1 MB. The file is **never uploaded and
never pruned**; it holds each drive's start and end coordinates (that is how repeated routes are
found), which is why it stays on the head unit. It is written whenever the app runs — since
§13.5 the capture no longer follows "EV Insights auto-upload" — and has coordinates only with
"Include route GPS" on.

Recorder rules, all constants in `TripRecorder`: moving is |speed| > 0.3 m/s; a drive closes after
240 s still and is kept from 500 m; distance is the speed integral with steps capped at 10 s;
energy is the battery level's change, with its rises and falls summed separately as regeneration
and discharge; the opening 3 km is recorded separately (`warmM`/`warmWh`), as is energy used
standing still; a charge is a rise of at least 300 Wh in CHARGING state, or any rise of 2 kWh or
more found across a gap the head unit slept through (`gap = true`: only before and after are
known). The probe's `location` event also gained `altitudeMeters` and `bearingDegrees`; the
recorder turns altitude into climb and descent per drive.

**The analysis (`telemetry/TripStats.kt`, pure).** A route is a start place and an end place
(250 m radius) with lengths within 12%; labels are neutral ("Route A", "Route A back") and can be
renamed on the head unit. Each drive is judged against the best available baseline, in order:
this route at this temperature (a per-route Wh/km-per-°C fit), this route's median, then drives of
similar length; within 5% is "typical". Warm-up is attributed only when the rest of the drive is
at least as long as the opening stretch (`canSplitWarmUp`, i.e. from about 6 km) — on a 4.7 km
drive the first version blamed 54% of the energy on warm-up with a mile of road to compare it to.
Charge records within 20 min are joined into sessions. Cost counts 10% charger loss
(`CHARGER_EFFICIENCY`); MPGe uses 33.705 kWh per gallon.

**The page (`InsightsTripsUi.kt`, `InsightsUi.kt`).** Tabs: **Last drive** (efficiency against
typical with the baseline named, where the energy went as one split bar, recent drives, today),
**Routes** (best/typical/worst/last, a run-by-run trend, the temperature cost in plain words,
rename), **Charging** (electricity rate, gas price and comparison mpg as settings that start
blank or at 30 mpg; this month and each month; where the charge limit stops; the charge log),
**Week** (this week against the same days of last week, daily distance for four weeks, personal
bests), **Diagnostics** (§13.2, plus the log's size and "Clear drive history"). `refresh()` loads
in two phases: the log is read and the trip tabs drawn first, then the segments are scanned — the
scan took about 45 s on the emulator and the first version held the whole page behind it.

**Verified:** `TripLogTest` and `TripStatsTest` in the JVM suite, plus a replay of the four weeks
of probe data through the recorder (env `TRIP_REPLAY_TSV`/`TRIP_REPLAY_OUT`, `TRIP_STATS_LOG`;
the data stays off the repo). All five tabs were rendered on the AAOS emulator from that replayed
log. **Not verified:** anything on the car — the log there starts empty with the first drive after
the update, since the head unit installs only from Play and its history is not seeded.

### 13.5 2026-11-11: the app used the car's whole data allowance; uploads are now metered

**What happened.** The car's connection stopped mid-month and asked for a higher OnStar tier.
The cause was this app's own telemetry: the auto-upload sent one `report.json` a minute, about
147 KB each as pretty-printed, uncompressed JSON, whether or not the car was moving — roughly
1.25 GB a month. About 45% of each report was the same property catalogue as the report before,
and 71% of November's segments were recorded standing still. Nothing in the app counted any of it.

**The rule now: every byte that leaves the head unit is counted, and background traffic has a
budget.**

- **Slim telemetry (`telemetry/ProbeSlim.kt`, `ProbeUpload.uploadSync`).** A report is split into
  its static part (`permissions`, `properties`, `subscriptions`, `propertyListCaveat`,
  `wheelTickContract`, `confirmedFacts`, `notTestedOrInconclusive`) and the rest. The static part
  is named by `staticId` (first 8 bytes of its SHA-256) and sent once; later bodies carry only
  the id. Bodies are compact JSON, gzipped (`Content-Encoding: gzip`). The receiver caches the
  static part under `probe_static/<id>.json`, rebuilds the full report and stores it, so
  everything downstream (the importer, the web app) sees the same shape as before plus
  `staticId`. A receiver that does not know the id answers 409 `{"need_static": id}` and the app
  resends with the static part. Measured on the emulator: about 10 KB on the wire per segment.
- **Parked minutes are thinned (`telemetry/SegmentThinner.kt`, pure).** A segment is sent when
  the car moved, for 240 s after it stopped, when the battery changed by 300 Wh or more, and
  otherwise as a heartbeat: every 5 min while the battery is changing, every 15 min idle.
  Replaying November's car data keeps 1,367 of 2,977 segments; with the slim body that is about
  50 MB per 30 days instead of 1.25 GB.
- **The capture no longer follows the upload switch (`ProbeService`, `VehicleProbe.finishSegment`).**
  Recording always runs, because the drive log of §13.4 is fed by it; "EV Insights auto-upload"
  only decides whether segments leave the car. A segment is in exactly one state, by marker file:
  `.pending_upload`, `.uploaded`, `.skipped`, or none (being written, or orphaned by a kill).
  Only pending is sent; everything else but the live directory is prunable down to the newest 48.
- **A backlog is not replayed (`ProbeUpload.selectBacklog`).** After time offline only pending
  segments younger than 24 h, and at most the newest 60, are sent; the rest are marked skipped.
  v245 and earlier keep every rotated segment pending and send all of it on reconnect, over
  whatever network that is — including a phone hotspot.
- **The meter (`upload/DataMeter.kt`).** The app adds up its own request bodies plus 1,500 B per
  request, per calendar month, split by stream (telemetry, logs, screenshots, other) and by
  "Wi-Fi or not". It counts its own traffic and not `TrafficStats`, because the adapter's USB
  network would be counted with it. Off Wi-Fi, background telemetry stops at the limit
  (Advanced ▸ "Car data used this month": 50 / 100 default / 250 MB / No limit) and resumes next
  month or on Wi-Fi. Things the driver taps are not blocked; they say what they cost.
- **Log uploads (`logging/LogExport.kt`, `MainActivity.uploadLogs`).** Batches are gzipped
  (measured 6.2× on redacted logcat: 357 KB of the last hour went out as 58 KB). The upload is
  measured first; "All", or anything estimated above 2 MB on the wire, shows the size and which
  connection it will use and waits for a yes. The estimate's count is reused by the upload for
  two minutes so the capture directory is not read twice.
- **Logs wait for Wi-Fi by default (`upload/LogsOnWifi.kt`).** Off Wi-Fi that dialog's main button
  is "Send on Wi-Fi" ("Send now" is the quieter one). The request — range and the moment of the
  tap — is kept in `upload_center_prefs` and sent when the default network becomes validated
  Wi-Fi (home or a phone hotspot), from `ProbeService` if the app is not open. The range stays
  anchored to the tap. A second tap widens the waiting request; it is dropped after 3 days,
  because the capture it names has been pruned by then.

**Receiver.** `log_server.py` (outside this repo, `/opt/stacks/cloudbridge-log/`) accepts gzip on
`/probe` and `/logs`, merges the cached static part, and answers with `bytes` (stored) and
`wire_bytes` (received). Plain uploads from v245 and earlier still work.

**Verified:** `SegmentThinnerTest`, `ProbeSlimTest`, `DataMeterTest`, `ProbeUploadTest` in the JVM
suite (434 tests, with `LogsOnWifiTest`); on the emulator, slim uploads rebuilt on the receiver with every earlier key
present and accepted by the importer's converter, uploads stopping on a cellular default network
with the month's limit reached and the Settings row saying so, segments marked skipped with the
switch off, the log confirmation, and a log upload queued on cellular surviving a restart and
going out by itself once the app was on Wi-Fi. The emulator crashes when its Wi-Fi is switched
back on, so the live arrival of Wi-Fi (the network callback) was not exercised. **Not verified:** anything on the car, including how the
car's modem and a phone hotspot each present to Android (the meter logs
`uploads now go over <network>` once per change, so the first uploaded log answers it).

**Wi-Fi only (2026-11-26).** OnStar kept telling the owner to buy a bigger plan for this app even with
the budget above. Settings ▸ Advanced ▸ Wi-Fi only (default off) makes the app use no network unless
Android says the connection is Wi-Fi. Every internet request now goes through `upload/Net.open`
(`NetTest` fails on any other `openConnection`), which refuses with `Net.WifiOnly`, an `IOException`, so
each caller's existing failure path handles it: a capture stays queued, telemetry's `allowBackground`
pauses the queue, a tapped log upload is held by `LogsOnWifi` and goes by itself on Wi-Fi, lyrics lookups
and the history and lyrics downloads wait; the immediate retry is skipped for it. The adapter link (USB
networking, the A/V seams) never touches the modem and is not gated. *Verified:* unit tests (632), and the
AAOS emulator with its Wi-Fi off (cellular only): the capture queue held, the log upload held, and both
released when Wi-Fi came back. *Not yet:* the car. Play itself updates the app only over a connection
too: openautolink tells GM owners they need no OnStar plan if the car joins home Wi-Fi (saved in the car's
network settings) or a phone hotspot regularly; the same keeps this app current with Wi-Fi only on.

**What the car's logs then showed (2026-11-27).** Off Wi-Fi the Equinox gives this app no connection at
all: Android reports no active network, and every upload tried without Wi-Fi from 2026-11-22 to 11-27 failed
with `UnknownHostException` (every 5 minutes for three hours on 11-23); "cellular" appears once in all the
uploaded logs. So Wi-Fi only saved no car data; the OnStar prompts are the car offering a plan to an app
that has none. Three things the logs exposed, fixed that day: the data meter counted a request before
sending it, so failed attempts went on the allowance (now counted once the server answers, which
`NetTest` checks); a log upload sent by hand while one waited for Wi-Fi went twice (the hand send now
takes the waiting one, `LogsOnWifi.afterManual`); and seven taps with no connection each said only
"will wait for Wi-Fi". Settings now says what the car has (`DataMeter.linkText`: on Wi-Fi, no
connection, or the car's own connection) and redraws when it changes, and a tapped upload says why it
waits (`DataMeter.waitReason`). Lyrics are not asked of lrclib.net with no connection at all.

### 13.6 2026-11-12: the Drive card, and what a month of replayed drives said about estimating

**Why.** The drive log of §13.4 was only read after the drive, on the centre screen. The owner asked
for a third card on the driver display, in the now-playing card's size and style, showing whatever
EV Insights knows that matters to the drive under way. Of four proposals the owner took a combined
one: the battery on arrival while Apple Maps has a route, this drive against the usual otherwise.

**What the phone says about the road ahead.** Not speed. iAP2 route guidance carries, per route:
distance and time remaining about once a second (`0x5201`), and the whole maneuver list at route
start (`0x5202`; 22 to 31 entries per route in the owner's log), each with its type, the road it
leads onto and a distance. There is no speed, speed limit, traffic, elevation or geometry in the
interface. Two things can be derived. Distance remaining over time remaining is the average speed
Apple expects for the rest of the route, traffic included; the estimate uses it. And each leg's
length with its road name (which `RouteShield` already classifies) would split the route into
motorway and other, which matters because energy rises with the square of speed; that is **not
built**, because which leg a `0x5202` distance describes is still unconfirmed on this car (Play
246 logs `gap=`/`nextGap=` to settle it).

**The estimate was wrong first, and the replay is what showed it.** `HistoryReplayTest` (a tool,
run only with `DRIVE_HISTORY_PROBES` set) feeds the receiver's stored reports through the car's own
`TripRecorder`: 7,071 reports from 2026-10-13 to 11-12 gave 120 drives, 29 charges, 1,863 km. It
then scores `DriveOutlook` on every drive of 8 km or more with only earlier drives as history, the
rest of the drive's own distance and moving time standing in for the phone. The first model
(steady-speed physics scaled by a per-drive factor, blended with the drive so far) did no better
than a flat average at the start and overestimated by 26 to 37% mid-drive. The data said why:

| Finding in the replayed drives | Consequence in `DriveOutlook` |
|---|---|
| The first 3 km cost a median 232 Wh/km against 143 for the rest, warm day or cold | The warm-up is a fixed cost per drive (`WARMUP_WH`, about 230 Wh), not part of a rate |
| After it, Wh/km fits `95 + 0.138 v² + 3.55 x (degrees below 18 °C)` with a median miss of 16 against 27 for one flat figure | `cruise(v, temp)`; the speed term is the air drag a car of this shape should have |
| Mid-drive estimates stayed 18% high until the moving car's own energy was credited | `kineticWh` x `REGEN` (0.7) is subtracted from what is ahead |
| Weighting in the drive so far made every estimate worse at these lengths | It counts slowly: a quarter after 100 km past the warm-up, never more than half |

With that, forward-chained on the same drives: at the start the energy ahead is off by a median of
7.3% (0.5 points of the pack, 2.3 at worst) against 10.1% for a flat average; a quarter in, 10%
against 16%; three quarters in, 21% of the little that is left against 38%. **Limits:** the
constants were fitted on the same month they are scored on (only the per-car factor `k` is
forward-chained); only six of the drives were 40 km or longer, so a long motorway trip, where an
arrival figure matters most, is the least tested case; hills and wind are invisible. The card logs
each estimate and what the battery really was when the route ended (`drive card: route over …`), so
the car's own log will say how it does.

**The card** (`nav/DriveCard.kt`, `ClusterLayout.Slot.DRIVE`, Settings ▸ Driver display ▸ Drive,
default on). A ring where now playing has its cover, two lines and a bar; it opens for 8 s when
what it says changes (a new kind, a tone, or an arrival figure 3 points from the one last shown
open, at most every 90 s) and then folds to the ring with two words beside it.

| When | Ring | Lines | Bar |
|---|---|---|---|
| Apple Maps has a route | arrival % | "Arrive with 62%" / "9.4 kWh · 31 mi left" | the pack now, faint, and on arrival, solid |
| …and arrival is under 10% | amber, stays open | the same; at or below zero "Charge on the way" / "3.1 kWh short · 62 mi left" | |
| No route, 5 km or more driven, history exists | "+8%", "−12%" or "≈" | "3.4 mi/kWh" / "8% better than usual" (`usual` for a recognised route, `similar` for drives of that length, `average`) | worst to best for such drives, a tick at normal, a dot for now |
| Otherwise, once 500 m is driven | mi/kWh | "12 mi · 24 min" / "3.6 kWh · 3.4 mi/kWh" | none |

"Against the usual" compares `k`, not Wh/km, so a motorway day is not called worse than a town
day, nor a cold one worse than a mild one. The live figures come from the recorder
(`DriveLive`, published about once a second from the probe's worker thread); the drive log is read
off the main thread and re-read when the file grows. Default place: under now playing; in the turn
card's free corner while that card is docked bottom right.

**History import.** The car's log began with Play 245, so the card's "usual" would have been thin
for weeks. The replay's output is offered by the receiver at `GET …/history?car=<id>`
(`history/trips.ndjson`, 149 records, 27 KB, 7.5 KB gzipped) and `HistoryImport` fetches it once,
after a telemetry upload succeeds, and appends the records that overlap nothing the car recorded
itself. The receiver has no login, so the file carries **no coordinates** (imported drives count
for the Week page, charging costs and the card's normal, and stay off the Routes page) and is
served only to a caller that names the id of a static report part the receiver holds
(`ProbeSlim.staticId`, never listed), so only a car that has uploaded there can ask. A replay
with places (`DRIVE_HISTORY_PLACES=1`) found 16 repeated routes; getting those onto the car needs
a private channel and was not done.

**Verified:** 473 JVM tests (25 new: `DriveOutlookTest`, `DriveCardTest`, `HistoryImportTest`), the
replay above, and the receiver route with `curl` (404 with no id, a wrong id or a path in the id;
the file, byte for byte, with the car's). On the emulator, with the Settings preview's samples
(`--es drive_face …`): the open card in all seven faces by day and two by night, and the folded
ring at night, each with its text inside the card and matching now playing above it. The emulator
segfaults within a minute of the driver-display window opening even on an idle machine (it is not
the memory pressure §13.3 blamed), so the captures were collected two or three per boot over nine
boots; the folded ring by day and the docked placement were not captured. **Not verified:**
anything with live data (the samples are fixed text), the fetch from the car, and everything on
the car.

**Redesign the same evening (owner, after the first drive with it, Play 248).** The arrival figure
held at 46% the whole drive because the battery fell as fast as the estimate expected: correct, and
nothing to look at. So it moved to the turn card (`TurnCard.drawArrival`, `DriveCard.arrival`): a
small battery and "45% on arrival" at the right end of the row under the docked panel (the panel has
no height left under it before the glass ends), or on the row under the free card; amber under 10%,
"Charge needed" at zero. The card itself now shows something that moves:

| Part | What it is |
|---|---|
| Ring | A gauge from 0 to 5 mi/kWh (0–8 km/kWh); the arc is the last mile, green when it beats the last ten by over 5%, amber when 5% worse, blue between |
| Ticks | Folded: the last ten (text colour). Open: also this month (purple) and lifetime (grey), with a legend line |
| Bars | One per mile of the last ten, on the ring's scale, with the last ten's level drawn across |
| Folded text | "▲12% vs 10 mi", "▼8% …", "≈ 10 mi avg", "first mi…" |

The recorder notes the battery every 100 m of the drive (`RollingEfficiency.Mark`, a little over
ten miles kept, not checkpointed); the 10 Wh battery steps make a mile good to about 3%. Month and
lifetime are whole drives from the drive log over their distance (`DriveOutlook.average`). It opens
while the car stands 3 s, with no route, and for 8 s when the trend flips between better and worse
(at most every 3 minutes); folded otherwise. It logs one line per completed mile, numbers only
(`drive card: last mi …`). The vs-usual verdict went with the old faces, which also ends the
2026-11-12 flicker between "about usual" and "5% worse" at the band's edge. Fixed with it: a
reroute passes through "no route" for a moment, which the card took for the route's end (`route
over` logged 34.7 km from the end); a route now has to be gone 15 s.

**The 2026-11-12 drive (Play 248, 22:19–22:57 UTC).** The import added 119 drives and 28 charges
(`drive history: 149 records offered … 147 added`), after which the card compared against 35 drives
of similar length. Arrival 46% at route start; the upload ended before the route did, so the
estimate's error is still unmeasured. The driver display ran 41,400 frames with no hide.

**Third design, 2026-11-14 (owner, after two drives with the ring).** Three complaints: bars say less
than a line ("it can be smoothed because a jagged graph isn't worth anything"), a drive should start with
the drive before rather than an empty card, and the ring "only updates once every few seconds. It doesn't
feel connected to the driving experience." The ring could not have felt connected: it was the last whole
mile, moved only when 100 m more were driven, and changed by a few percent when it did.

*The car has no live power reading for an app.* `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE` is a constant 0 on
this car, and the battery (`EV_BATTERY_LEVEL`) comes in 10 Wh steps every 1 to 2 s, which is 18 kW per
step over two seconds. So the figure is an estimate (`telemetry/LivePower`): the fitted model of this
section (`DriveOutlook.cruise` for holding the speed, plus mass x acceleration x speed over the last 2 s,
at 0.9 accelerating and `REGEN` 0.7 slowing), corrected by the battery: the difference between what the
battery lost and what the model said, smoothed twice over 4 s. Replayed over the server's stored reports
(7,367 reports, 124 continuous runs, 159,150 s of driving; per-second speed and battery only, no
positions), against the battery's own figure over fixed windows:

| Over 30 s (the battery good to ±1.2 kW) | Median error | Above 8 kW |
|---|---|---|
| The battery alone, smoothed as steadily | 3.1 kW | 21% |
| The model alone | 5.5 kW | 37% |
| **Model + battery correction (shipped)** | **1.7 kW** | **11%** |

Over 10 s windows the shipped estimate is off by a median 3.6 kW against the battery's own ±3.6 kW
quantisation. Shifting the model later by 1 to 6 s only made the fit worse, so the battery reading is
not late. The card eases the figure toward the estimate over about 1.6 s.

*The line's averaging (2026-11-16).* Half a mile around each point read as spiky on the car, so Settings ▸ Cluster ▸ Drive line smoothing offers ½, 1, 2 and 3 miles (km in metric), default 1.

*Research behind the look* (web, 2026-11-14): Tesla's energy graph uses a fixed distance window, a rated
line and colour by which side of it the line is; its power meter is a thin line, right for power and left
in green for regeneration, and owners' main complaint is that it carries no figure or reference mark.
A Lübeck study (Moll and Franke) found drivers misjudge their average from a live reading alone, which is
why the live figure sits beside the trend and the usual; NHTSA found these displays distract, which is why
the card still folds during a route. Mazda's MX-30 marks the average on its live gauge, the same pairing.

*The card now* (`nav/DriveCard`): a word over the figure (NOW, or LAST MI / SO FAR standing still or before
the estimate settles), mi/kWh, "▲ 12% vs usual" against this month (lifetime before the month has a drive),
the line of the last 10 miles (`RollingEfficiency.line`: the energy over half a mile around each tenth,
smoothed twice on Wh/km, not on its inverse, so coasting does not spike it), the drive before in grey
filling the span with a ring where this drive began (`RollingEfficiency.trace`; the recorder keeps the
last 17 km of finished drives as `tail` in its checkpoint, so it survives the head unit being killed), a
dashed usual, a dot at now, and under the line a fuel gauge with the card's own range and the battery to
a tenth of a percent (2026-12-01, `DriveOutlook.range`, T40 in `docs/ops/08_FUTURE_TASKS.md`; it replaced
a power line with its kW, which repeated GM's gauge; the first version's thin bar and small text were hard
to read, and gave way to the gauge on 2026-12-03). Folded it is a pill with the figure, the last three
miles, the gauge and the range. Docked in the bottom-right panel it takes the gauges' look and carries the
battery on arrival at the right end of the gauge's row (2026-12-04; on a line of its own under the row it left that line empty whenever no route ran, and with no route the percentage now takes the right end, `DriveCard.dockedRow`), which otherwise rides this app's turn card, or this card's tab when the turn card is
Apple's or off (`CardParts.arrival`). **Verified:** 546 JVM tests (`LivePowerTest`, the line and tail in
`RollingEfficiencyTest`, `DriveCardTest`, the recorder's checkpoint in `TripLogTest`) and the emulator's
driver display at 2000x810, open, folded, docked, day and night, with the Settings samples. **Not
verified:** anything with live data, and everything on the car.

---

## 14. 2026-10-21: now-playing sync — what the 2026-10-20 drive (v209) actually shows

Complaint: the AAOS media card's **time remaining**, **artwork** and **play/pause glyph** do not match
the audio. The 2026-10-15 capture could not settle it because that build's card line had no
`dur=/status=` fields; `bb51175` (v209, `4.0+insights-workbench`) does. This section is that capture,
analysed field by field. Two defects are fixed by it (§14.3, §14.4); one is real, reproduced twice, and
deliberately **not** touched without hardware (§14.5).

### 14.1 Capture

Upload of 2026-10-20 (`logs.txt`, **718 MB**; this analysis used the last 60 MB, which carries four
builds end to end). Target: `pid 28313`, `v=4.0+insights-workbench build=bb51175`,
**162,451 lines, 21:28:49 → 22:29:49 UTC**. Volume is not the story: 307 × `0x5001`, of which **266
are the 12 B elapsed-only tick** and only 9 are full records. That ratio is why the merge rules matter.

| Signal | Count |
|---|---|
| `np: track "…"` (title changes) | 9 |
| `np: record without title (artworkId=…)` (id follow-ups) | 15 |
| `card: metadata` publishes | 49 — **9 of them `dur=0`** |
| `card: state=` pushes | 20 (13 `source=status`, 5 `source=tick`, 2 `source=focus`) |
| `np: art … accepted` / `card: art decode` | 11 / 11 |
| `art dropped on title change` | 6 |
| `media playing at gain 0 with no focus held` | 4 |

The card line is exactly the shape the previous build lacked:
`card: metadata "Last Night" art=300x300 dur=163854 status=1 queueId=129 (sessionUp=true)`.

### 14.2 The phone splits a track change into three frames (timings now measured)

`22:21:38.058` title only (no PlaybackAttributes, no artworkId), `.069` title-less record naming
`artworkId=130`, `.189` the 160,674 B JPEG, `.194` `card: art decode`. §12.1 holds: title → id → JPEG,
11 ms then 120 ms. Two consequences, both confirmed here:

- a track change publishes **three** `MediaMetadata` rebuilds (`art=none`, then `queueId`, then
  `art=300x300`) — 49 publishes for 9 track changes, and the card shows ~100–150 ms of no art
  (since 2026-10-29 a card with no picture is held for it, 500 ms and from 233 1 s, so one publish goes out;
  see §16 "Recurred 2026-10-29");
- the **title frame carries no PlaybackAttributes at all** — no `elapsedMs`, no `playbackStatus`.
  That is §14.4.

### 14.3 FIXED: a `durationMs: 0` from the phone erased a known duration

`22:21:37.536` publishes `dur=163854` for "Last Night"; **3 ms later** `.539` publishes the same title,
same artwork id and same `queueId` with **`dur=0`**. `21:59:16.277` is the same shape on "230. What
Happens When the Trump Loyalty Test Goes Wrong?" (`dur=2438400` → `dur=0`), restored to `2438400`
0.5 s later at `.804`. The only code path that can change a published duration is a record carrying
`durationMs`, so iOS stated **0** — a duration it had not resolved — and the merge took it literally
(`json.optLongOrNull("durationMs") ?: base.durationMs`; `0` is not null). `publishNow` then omits
`METADATA_KEY_DURATION` (`if (s.durationMs > 0)`), so the card loses its remaining-time input until
some later frame restores it — and for a track that never gets one ("Call It What You Want",
`22:26:48`, `dur=0` for the whole item) it never comes back.

Fix: `mergeDuration(prev, incoming)` in `NowPlayingState.kt` — a **non-positive** `durationMs` is "not
stated" and leaves the previous value standing. A track change still starts at 0 (its base is blank),
so a new item never inherits the old length. Pinned by `zeroDurationNeverErasesAKnownOne`.

**Also FIXED 2026-11-08: the next item's length can arrive before its title.** Twice on the
2026-11-08 morning drive the phone sent a title-less tick carrying the NEW song's length with the
position back near 0 (`12:53:38.157 pos=544`, `.158 dur=203573` on the old title), and the new title
0.54 s later with no length (`.816 dur=0`); the same at `12:57:02` (0.57 s). The old title took the
new length for half a second (and a wasted lyrics lookup for that pairing), and the new title, merged
onto the blank base, played to its end with `dur=0`: no remaining time on the card, no progress line
in the media pane, and its lyrics looked up without a length (LRCLIB's first timed hit instead of the
closest-length one). The whole-item `dur=0` above may have been the same thing. Fix: `LengthAhead` in
`NowPlayingState.kt` holds a title-less length that disagrees with a known one by more than 2 s for
3 s; a new title in that time starts with it, otherwise the next record applies it to the current
item. Pinned by `aLengthAheadOfItsTitleGoesToTheNewTitle` and its two neighbours. Where the title
came first (`13:01:55`, length 0.1 s later) nothing changes. Verified on the car the same day on 237
(`16:59:43`): the title-less tick came 0.54 s before the title again, the old title kept
`dur=321213`, and the new one published `dur=310375` with its lyrics looked up at 310 s.

### 14.4 FIXED: a track-change frame published a fabricated `pos=0 rate=1.0`

`22:21:42.043` publishes the new title "The Fate of Ophelia" (from 549 ms on the previous item) and
`.045` publishes `card: state=3 pos=0 rate=1.0 source=status` — position 0, rate 1, from a frame that
stated no `elapsedMs`. `elapsedMs` fell through to the blank track-change base, so 0 was published as a
real position. The next tick corrects it only when the true playhead is more than `SEEK_DEDUP_MS`
(2 s) away; otherwise AAOS interpolates from a baseline that is off by whatever elapsed the phone had
on the new item — and a boundary received while the phone is **paused** has no tick coming at all, so
the card sits at 0:00 with `remaining = full length` for the whole paused item.

Fix: `Snapshot.elapsedKnown` (excluded from `equals`, like `elapsedMs`, so it never triggers a
metadata rebuild) is cleared by a track-change record that omits the field and set by any record that
states it. `publishedPosition()` then publishes `PlaybackState.PLAYBACK_POSITION_UNKNOWN` instead of a
fabricated 0, and `publishState` treats a push that left the position unknown as owing AAOS the first
real one — otherwise extrapolating from `-1` makes every later tick look "within 2 s of the line" and
the card would sit with no progress indefinitely. The card log prints `pos=?` for it. Pinned by
`unknownPositionIsNotZero` and `snapshotIgnoresElapsedKnownForMetadataEquality`.

### 14.5 OPEN — the silence chain: GM's source-change probe takes focus, and nothing recovers

This is the "play/pause doesn't match the audio" half, and it is **reproduced identically twice**:

```text
21:37:07.400  transport: first caller package=com.android.car uid=1000 — candidate steering-wheel source
21:37:07.401  transport: pause caller=com.android.car uid=1000 dropped — source-change probe
21:37:07.411  transport: stop  caller=com.android.car uid=1000 dropped — source-change probe
21:37:07.795  media focus LOSS — request cleared; waiting for user play        (+0.38 s)
21:37:07.797  focus: LOSS(permanent) → phone PAUSE sent=true (status was 1)
21:37:07.945  [input] media-btn index=2 sent=true
22:22:45.289/.302  the same pause+stop probe pair
22:22:45.858  media focus LOSS — request cleared; waiting for user play        (+0.56 s)
```

The app does the right thing at the edge: gain 0, phone PAUSE, card PAUSED. What it cannot do is
recover, because `permanentFocusLoss` is latched for the session and `onStreamStart` returns early:

- `22:03:21` — a new media stream (26 min after the previous one ended, so a phone-side play): decoded
  at gain 0 for 34 minutes, **23,194 frames played, 23,089 of them at gain 0**, until the lanes retired;
- `22:21:37` — recovered only because the driver pressed play in GM's UI at `22:20:13`
  (`transport: play … forwarded` → `media audio focus: GRANTED`);
- `22:22:45` — same probe → same loss → `22:24:28` another phone-side stream, playing at gain 0 again.

So the phone streams, the card says PAUSED, and the cabin is silent — while the *other* common
presentation is a card frozen on the last track. The discriminating line in any future capture is
`media playing at gain 0 with no focus held — driver hears nothing` (4 occurrences here).

**Not changed yet, on purpose.** The comment on `AacPlayer.requestFocus` records a device experiment
(`4.0+mirror`) where re-requesting inside the loss callback made the phone tear the media stream down
after 630 frames. A fix has to pick one of two contracts and prove it on the truck:

1. treat the `com.android.car` pause+stop **probe pair** as bookkeeping rather than a displacement —
   do not latch `permanentFocusLoss` (and do not send PAUSE) when the LOSS lands within ~1 s of that
   pair, and re-request focus once; or
2. keep the latch for a real LOSS but let a **fresh media stream with the phone's own PLAY** reclaim
   it, and on refusal stop decoding rather than burning 34 minutes of muted audio.

Option 2 is the smaller change, but the log cannot confirm what the phone thought at `22:03:21`: the
only `0x5001` frames there are 12 B ticks — **status frames are not re-sent on resume**, so the card can
hold PAUSE while the phone plays. That is why this needs `dumpsys audio` alongside the next drive
(§14.7) rather than a guess.

### 14.6 Not the cause (log-refuted in this capture)

- **Artwork transfer:** 11 transfers, 11 `accepted`, 11 decodes, zero `rejected`, zero `setMetadata
  failed`. The blank frame is the structural three-publish flash of §14.2, not a fetch failure.
- **Subscription:** the tunnel identified and sent `3 subscribes (now_playing, route_guidance,
  call_state)` + `TX 0x5000`; 307 `0x5001` messages arrived.
- **Tick dedup:** 266 incoming ticks produced **5** `source=tick` pushes — the gate works as designed;
  a card whose seconds freeze between pushes is AAOS interpolation, not a dropped tick.
- **Buttons:** `transport: play … -> HID media 1 sent=true`, `next … -> HID media 4 sent=true`, and a
  wheel-key caller (`com.gm.rhmi`) is a real transport source rather than a source-change probe.
- **The `pos=0` at `22:21:37.538`** (as opposed to `22:21:42.045`) is the phone's own data — that frame
  carried `elapsedMs=0` with `status=1`, i.e. the item really did restart from 0:00 after the pause.

### 14.7 Still to capture (updated 2026-10-22)

1. `dumpsys audio` + `dumpsys media_session` alongside a drive, so "who holds focus when the card says
   PAUSED" is answered by the framework rather than inferred (§14.5).
2. One session paused by the driver and resumed **on the phone**, to see whether iOS ever sends
   `playbackStatus=1` on resume — that decides option 1 vs 2 in §14.5.
3. Whether the three track-change publishes can be coalesced without delaying the title; that is the
   only remaining candidate for the visible art flash.

### 14.8 The capture that answers §14.7 (v210, 2026-10-22)

§14.1 cost **718 MB** to ask a question that needed the last hour, and answering §14.5 on the truck
needs two kinds of evidence this build now writes. Both changes are instrumentation, not behaviour —
nothing about the card or the audio path moved.

**Upload range.** The Logs page gained `Upload range` immediately above the Upload Logs button:
**1 hour / 6 hours / Today / All**, defaulting to 1 hour (`UploadWindow.DEFAULT`, persisted in
`upload_center_prefs/log_window`). The range governs both the button and its own subtitle, because a
window nobody can see is how someone uploads an hour expecting the whole day. Filtering is by each
line's own logcat stamp — `LogTimeFilter` compares 19 characters of the fixed-width `-v year -v UTC`
prefix rather than parsing a date per line (~1.4 M lines/h), keeps lines with no stamp (capture
headers, seam notices) because they are the provenance of the artifact, and falls back to the bare
`MM-DD`/local form when the device rejected `-v year`/`-v UTC`. "Today" is **local** midnight, not a
rolling 24 h and not UTC midnight (`uploadCutoffMs`), because it means the driver's day.

Two consequences worth knowing before reading a future capture:

- an upload now **fails with a reason** when every line predates the window ("oldest capture on disk
  is …; choose a longer range") instead of reporting a successful one-line upload;
- the previous implementation accumulated every batch in memory before posting, so its peak was the
  whole capture. It now counts the window, then **streams** one 500-line batch at a time — a 768 MB
directory no longer means 768 MB of heap on the head unit.

**Music-sync instrumentation.** The card can be wrong two ways and §14.1 could distinguish neither:
whether the phone sent metadata at all, and whether anyone in the car bound the browser service. Now:

- `np: sync <n>s records=N (titleChanges= metadata= ticks=) artwork= accepted= ignoredKinds=` — one
  line per 30 s, printed only when something arrived. `records=0 ignoredKinds=60 lastIgnored=routeGuidance`
  says the `:9004` seam is alive but carrying only navigation, which a per-record log cannot show
  without drowning the capture;
- one `np: sync SILENT <n>s` per gap when **nothing** arrived (no records, no art, no ignored kinds),
  and `np: sync first nowPlaying record <n>s after the seam opened` on the session's first record;
- `np: sync session records=… artwork=… firstRecordAfter=never|<n>s` at session end — the one number
  that separates "the phone never sent music" from "the card showed the wrong track";
- `browser: bind #n package=… uid=… (sessionUp=… sourceSwitchable=…)` per `onGetRoot`, answering
  "was this app even in the source switcher".

Read together with §14.5's discriminator (`media playing at gain 0 with no focus held`), a 1-hour
upload after the next drive should be enough to settle option 1 vs option 2 without another 718 MB.

### 14.9 The first v210 drive (2026-10-22, 1-hour upload) — what it showed, what was fixed

The upload worked as designed: a 1-hour window, 2,219 stamped lines of pid 6573. Music timing was
correct (position 20004 ms at 21:10:02 → 97515 ms at 21:11:20 is 77.5 s over 78 s), no `dur=0`
publishes, no fabricated `pos=0`, 3/3 artwork accepted, `0 played at gain 0`; the §14.5 chain did not
trigger in this window. What it did show, and what changed (v211):

- **`np: sync first nowPlaying record 7769s after the seam opened` was wrong.** `NowPlayingState` is
  process-wide, so its clock started at app start. `beginSession()` now re-bases it when a session
  starts (`MainActivity.launchCarPlayUi`).
- **JNI exports named for the wrong package.** All nine `Java_zeno_gmccpa_pair_NativeCore_*` exports in
  `native/carplay-jni/src/lib.rs` never matched `wasidremin.gmccpa.pair.NativeCore`, so
  `nativeSetLimitedUI` / `nativeSetNightMode` died with `No implementation found` (428 + 65 hits in
  the server log): the limited-UI-while-driving and night-mode levers never reached the phone. The
  receiver that owns the control session runs on the box (`carplayd`), which already handles
  `CMD_LIMITED_UI_ON/OFF` and `CMD_NIGHT_MODE`, so `VehicleStateWatcher` now sends those over OCBM
  (`AdapterSession.sendCommand` / `sendNightMode`) and the two dead JNI wrappers are gone. The Rust
  exports were deliberately NOT renamed: nothing proves the in-process core is dormant, and renaming
  would silently activate it.
- **`transport: pause … HID media 2 sent=false` was not a failure** — the phone was already paused and
  the duplicate is suppressed on purpose. The line now says so.
- **Double bring-up.** The USB permission grant started a link at 21:08:45.8 and the attach intent the
  same grant produces started a second at 21:08:47.8, which stopped the fresh session and made the
  box's `ocbmd` respawn. `OcbmProbe.runAll` now answers a repeat within 10 s of a healthy, subscribed
  link with that link's result (a real replug kills the transport, so it cannot hit this).
- **Underruns: instrumented, not changed.** 8 `AudioTrack` underruns in ~3 min — 2–3 per stream
  restart (documented, §`TRACK_BUFFER_MS`) plus 3 in steady playback with no logged cause. Each
  underrun now logs the gap since the previous decoded frame (a ~21 ms cadence = the device starved with
  frames on time; a gap near 750 ms = the phone stopped delivering) and the 500-frame summary carries the
  longest frame gap. The buffer depth is untouched; `AacPlayer` documents that it must not be tuned
  without measurement.
- **Left alone:** the phone paused itself 6 s after a driver play (`partial TEARDOWN`, 21:09:55.7) — not
  explained by the log; `CH_FILE pull /tmp/wlan_off.log` / `supervisor.log` `OPEN_FAILED` (files absent
  on the box); 214 `requestLayout() improperly called during layout` warnings (cosmetic).
  **Corrected 2026-11-02: not cosmetic.** They are a layout loop on the CarPlay screen. The root's
  layout listener (`measureAndLayout` → `placeTopBar` → `syncChrome`) assigned the rail fresh
  `LayoutParams` on every pass, and each assignment requests the next pass. Usually it ran in short
  bursts. On the 2026-11-02 drive (226, UI 95%) it ran at 60 Hz for the whole CarPlay session:
  exactly 180 warnings a second, 374,000 lines, 96% of that upload. `syncChrome` now assigns only
  changed params, and `placeTopBar` sets the bar's visibility once per pass instead of VISIBLE then
  GONE. Confirmed on the car the same afternoon (227, 17:13–17:21 UTC): five warnings in 7.7
  minutes of CarPlay, all while the activity and surface were first laid out.

### 14.10 The 2026-10-23 drive (v214, pid 18774) — §14.5 again, and the latch is not the whole story

Reproduced at a track boundary, then twice more on the driver's own play presses:

```text
22:44:18.703  card: state=3 pos=554 source=tick      (track boundary: "When I Was Your Man" → "Shake It Off")
22:44:18.770  transport: pause+stop caller=com.android.car — source-change probe
22:44:19.619  media focus LOSS(permanent) → phone PAUSE sent=true; gain 0
22:44:22.047  partial TEARDOWN — the phone stops the media stream
22:46:55.362  sidebar play → focus GRANTED → phone PLAY sent=true
22:46:55.605  LOSS(permanent) again, 243 ms later; probe pair at .640
22:46:56.648  sidebar play → GRANTED; .921 LOSS again (273 ms); probe pair at .966
22:47:00.971  phone status=0 — stopped for good
```

New evidence against §14.5's option 1: re-requesting focus does not stick. Two driver presses each won
focus and lost it in under 300 ms, each followed by the `com.android.car` pause+stop pair, so
something actively takes focus back. The first play of the session (22:36:37) came through
`com.gm.car.media.gmcarmediaservice` (GM's media UI, which selects the source) and held for 7 minutes.
The failed recoveries came from this app's own sidebar, which does not change GM's selected source.
This app cannot select itself either: `CarMediaManager` has no 1-argument `setMediaSource` here
(`sourceSwitchable=false`). Working hypothesis: CarMediaService or GM's media service switched the
primary source away from CarPlay at the boundary and re-asserts it on every grab. It is unconfirmed.
The capture is app-only (`scope: OWN_PROCESS (requested WHOLE_OS, READ_LOGS granted=false)`), so
the process that took focus is not in it. The next step is in-app evidence that needs no
READ_LOGS. On each LOSS, log the active `AudioPlaybackConfiguration`s (usage/state) and try a
reflective `CarMediaManager.getMediaSource` (it may throw SecurityException; log that too).

**Landed in v216 (`4.0+focus-who`): `av/FocusForensics.kt`, log tag `focus-who`.** Instrumentation
only: it makes no focus requests and sends no transport commands. It writes three kinds of line:
- `players changed: …`: every `AudioPlaybackConfiguration` change, giving usage, content, piid,
  type and state (the uid is anonymised for a normal app).
- `snapshot [focus LOSS] …`: written on each focus change and each `com.android.car` probe, plus a
  `+1000ms` follow-up after a loss or probe. It records `musicActive`, the audio mode and the
  players, as well as the car media source.
- `car media source CHANGED …`: from a reflective `MediaSourceChangedListener`.

On the AAOS emulator both CarMediaManager reads are refused with `SecurityException: requires
android.permission.MEDIA_CONTENT_CONTROL`, and it logs `denied(SecurityException)`. Expect the same
on GM. The player list is the part that needs no permission. A USAGE_MEDIA (1) player that starts in
the same second as the LOSS is the competing source.

**Answered by the 2026-10-24 drive (v216, pid 13711, 14:18–14:21 UTC): a second media player.**
Our AacPlayer is piid 503. Its piid comes back on a user-play GAIN at 14:20:54. At each of the
three permanent LOSSes (14:18:24.7, 14:20:42.7, 14:21:02.5), piid 511 starts within 10 ms, then 503
goes. piid 511 is USAGE_MEDIA and CONTENT_MUSIC, and `musicActive` stays true +1000 ms later. The
`com.android.car` pause+stop probe sits within 400 ms of each LOSS, on either side of it. That is
CarMediaService stopping the old source when another session starts playing. The first takeover
happened at a track boundary ("Toxic") and the sidebar re-plays lost it again in about 280 ms. The
uid is anonymised, but the owner saw it on the car: **the car's built-in Spotify app**. Most likely
cause: Spotify Connect moves the account's playback to the car's own Spotify device. The app cannot
stop another app, so the fix is outside it: sign out of, or disable, the car's built-in Spotify.
The 14:20:42 retry supports the Connect reading. The PLAY came from `gmcarmediaservice`. Focus was
granted, then lost after 280 ms as piid 511 resumed. Once the car is the account's active Connect
device, a HID PLAY to the phone's Spotify plays on the car. Reclaiming focus therefore cannot win.
Only a Connect transfer back to the iPhone can (Web API `PUT /v1/me/player`, as Cloud-Bridge does
with its remembered device id). Spotify has no setting to turn off automatic device switching
(community thread "[Connect] Disable automatic switching between devices"). openautolink's
troubleshooting doc also says to disable native copies of Spotify on the head unit.

**v217 adds "Play Spotify on connect"** (Settings ▸ Playback; `AudioRoute.autoPlay`, on by default).
Once per session it opens Spotify with the vision launcher, the same path as the top bar's Spotify
tile (built-in `strip/grid.spotify` templates). 1.5 s after the launcher finishes it sends one PLAY,
through the same path as a sidebar press (focus first, then the HID media key). It starts 4 s after
session up and waits up to 8 s more for the phone's first playback status. It does nothing if the
phone is already playing, if the user has pressed play or pause, or on the Bluetooth route. If the
launcher fails or is busy it sends PLAY anyway, and HID failures are retried until 20 s.
*Changed 2026-12-03 (T41):* the icon tap landed on Spotify's main screen and failed 8 times in 45 in the
car's uploads. With `CAP_UI_URL` it opens Spotify by `spotify:` instead, and once the phone reports
playing (up to 8 s after PLAY) sends `nowplaying:`, unless the driver has touched the screen or pressed
a key since (`av/AutoPlay.kt`). The icon tap stays for an adapter without URLs.
*Changed 2026-12-13:* in the car's next three starts `nowplaying:` was sent once. The phone took 20.1 s
to play on 2026-12-07, so the wait after PLAY is 30 s. And the session-up is reported twice at every start
(the adapter's keying, then the main screen's launch) and again at each return to the main screen during a
session, and each report armed a run: the second sent PLAY within 40 ms of `spotify:`, once stood the first
down as "user pressed play/pause" during a phone alert, and once ran 36 min into a drive. Only a session's
first report arms it now (`AutoPlay.armsAt`). *Changed again 2026-12-13, after Play 280's first morning:*
the phone played 17.6 s after PLAY and the driver tapped the screen just before, and after an adapter power
cycle the music went on from before and got nothing. Now Playing is now asked for 1.5 s after PLAY whether
the phone plays or not, again once it plays, and once at a start where the music is already going; the
phone has played 0.2 to 20.2 s after PLAY since October, so waiting for it was the wrong condition.
*Fixed 2026-12-22:* at all 5 starts of 2026-12-20 with the music already going, the app's own limited-UI
message, sent as the session came up, counted as the driver's input and stood Now Playing down. Only a
command that can change the app iOS shows counts now (`ocbm/AdapterSession.kt` `changesTheApp`). Input the
app sends by itself must never pass for the driver's.

## 15. The top bar: ten CarPlay-style tiles (v211, regrouped 2026-10-23, Now Playing 2026-11-02)

The seven thin outline icons (car, apps, controls, music, nav, phone, energy) are replaced by nine
CarPlay-style app tiles — rounded square, soft gradient, solid glyph. A tenth, CarPlay Now Playing,
joined after Spotify on 2026-11-02 at the owner's request. **Regrouped 2026-10-23 into two
families (`BarTarget.group`): our app first, then the car's own apps**, separated by a divider, with
each car-app tile flagged by a small corner **car badge** so "this leaves for the car" reads at a glance.

| # | Family | Tile (`BarTarget`) | Goes to | Mechanism |
|---|---|---|---|---|
| 1 | ours | `CP_HOME` | CarPlay home | vision launcher role `home` (strip Home toggle, surface-verified) |
| 2 | ours | `CP_MAPS` | CarPlay Maps | URL `maps:` when the adapter reports `CAP_UI_URL` (234), else vision launcher `maps` (template match) |
| 3 | ours | `CP_SPOTIFY` | CarPlay Spotify | URL `spotify:` (234), else vision launcher `spotify` |
| 4 | ours | `CP_NOW_PLAYING` | CarPlay's Now Playing app, which opens whatever app is playing | URL `nowplaying:` (234), else vision launcher `nowplaying`, Home grid only (built-in `grid.nowplaying`) |
| 5 | ours | `CP_PHONE` | CarPlay Phone | telephony action while a call exists, else URL `mobilephone:` (234), else vision launcher `phone` |
| 6 | ours | `APP_SETTINGS` | this app's settings | `MainActivity`, tab 0 |
| 7 | ours | `INSIGHTS` | this app's EV insights | `MainActivity`, tab 3 |
| — | | *divider* | — | car-vs-ours boundary, drawn in the group gap |
| 8 | car | `AAOS_HOME` | the car's home screen | `CATEGORY_HOME` (GM's launcher) — badged |
| 9 | car | `CHARGING` | GM Charging | resolved: `com.gm.hmi.energy/…MainLauncherActivity` — badged |
| 10 | car | `AAOS_SETTINGS` | car settings | resolved: `com.android.car.settings/…Settings_Launcher_Homepage` — badged |

**By URL (234, 2026-11-07).** When the adapter's `HELLO_ACK` carries `CAP_UI_URL`, tiles 2–5 send
`CMD_REQUEST_UI_URL` and CarPlay opens the app itself: no capture, no toggle, no template. Each URL was
benched on the owner's iPhone (iOS 27.2) by recording the picture after it
(`docs/carplay/01_OCBM_PROTOCOL.md`). No URL opens CarPlay Home, so `CP_HOME` stays on the vision
launcher, as does Settings ▸ Troubleshooting ▸ Test app launch ("Play Spotify on connect" moved to
the URL on 2026-12-03, T41). Not yet
used in the car. The vision-launcher notes below describe the fallback.

**Now Playing (228, 2026-11-02, car-verified 2026-11-03).** CarPlay's Now Playing icon is never in the
recent-apps strip, so the launch is the strip's Home toggle, then the grid. It only finds the
icon when the Home page CarPlay returns to shows it: on 2026-10-15 it sat under Phone, on the same
page as Maps and Spotify. `grid.nowplaying` is cut from that iOS 26.6.2 capture
(`cap2_home_grid.png`, 0.186, 0.636), and the phone now runs iOS 27.2. If the icon changed, the
tile logs `NOT_FOUND`; cut a new template in Calibration (the role is listed as "Now Playing").
On 2026-11-03 (iOS 27.2) it matched at 0.919, at (0.190, 0.637), and Now Playing opened. From
full-screen Maps that took two toggles and about 3 s, which the owner found too slow (§9 item 4,
"Faster toggles"); it also logged a false `VERIFY_FAILED` (§9 item 4, "The glyph shows where the
toggle leads"). The tile drew the album art in that drive's captures.
The tile shows the current album art, cropped to its centred square, and its own glyph when there
is none (`BarArtwork`, fed from `onMetadataChanged`, decoded once per JPEG off the seam thread).
Because a new title reaches the seam 25–124 ms before its picture, the old art stays for up to
500 ms on a track change instead of blinking to the glyph.
A ten-tile row on an untraced bar takes one ×0.94 size step (`BarTilesTest`); on the owner's traced
bar the tiles are already ~107 px with ~600 px spare, so nothing moves.

Rationale for the order: **"our app" is everything this app draws and keeps you inside** — the CarPlay
surfaces it projects (home/maps/Spotify/phone) and its own pages (settings/insights); **"car app" is the
three native AAOS destinations that leave the app** for the car's own UI. CarPlay tiles lead because they
are the app's purpose and the most-tapped; the app's own pages follow; the car destinations are grouped
last behind the divider. The two families must stay contiguous (ours then car) in the enum —
`BarTilesTest.theTwoFamiliesAreContiguousOursFirst` pins it, because the bar draws exactly one divider and
badges a single trailing block.

Destinations on the car are RESOLVED from what the head unit exports (`VehicleLaunch`, ranking in
`VehicleDestinations.kt`, pinned by `VehicleDestinationTest`), never hard-coded; a missing one falls back
to car home. **Where the CarPlay ones lead is only as good as the vision launcher:** in the 2026-10-15/17
logs `maps` and `phone` verified SUCCESS, `spotify` ended `VERIFY_FAILED` both times it ran (the tap fired
and the screen changed; the post-tap surface check disagreed), and `home` is new in v211 and unproven on
the truck. The owner's 2026-10-23 short drive reported all nine resolving as expected. The old
Spotify→Music fallback to a play/pause toggle is gone — an explicit Spotify tile that cannot find Spotify
now sends nothing.

**Fit (reworked 2026-10-23, see §12.2).** Tiles are one level, left-justified, bottom-justified
row at 0.9 of the bar height (`topBarTiles` at the `GmTopBarView` call site: gap 0.18, group gap
`GROUP_GAP_FRAC` 0.4), shrunk only where the driver's traced outline dips into a tile, or (×0.94
steps) if the right cluster would fall below 80% of its natural width. The clock/temperature
cluster is bottom-justified and right-justified `CLUSTER_END_INDENT_FRAC` (0.1 bar height) inside the traced right edge
— or the picture's right edge when untraced — with the 0.8-bar-height minimum gap to the tiles.
The earlier slope solve (tiles ≈ 0.5 h, cluster near x 1600) rested on the misread cutout wedge.
Pinned by `BarTilesTest`/`GlassOutlineTest`.

**On the settings screen.** `TopBarHost` builds and positions the same bar for both activities;
`LauncherUi.applyCalibrationFrame` reserves the strip (`VideoFrame.topPx` × the latch scale) at the top of
the calibration frame and starts the settings host below it. The tile for the current tab is ringed. A
CarPlay tile tapped there brings `CarPlayActivity` forward with `EXTRA_BAR_TARGET` and acts 900 ms later,
once the picture is up; with no live session it says so (toast + log) instead of doing nothing.

*Changed 2026-12-20:* "no live session" was this settings screen's own record, and a settings screen
made after the session came up had none. In the car the screen was destroyed at 09:23:52, as the
adapter was unplugged for a USB hub (nothing in the log said why), and the session came up at 09:24:56
with no settings screen alive. Opened at 09:25:41, after a tap on the car's Home left CarPlay running
behind the car's home screen, it stayed on settings, and Spotify answered "Connect your iPhone" four
times until a Restart Session. A settings screen now takes a session that is already running as its
own when it is made (`adoptsSession`), so opening the app brings the CarPlay screen back and its tiles
work; the choice `onResume` makes is `resumeCarPlay`, both in `SettingsResume.kt` and pinned by
`SettingsResumeTest`. Its `onDestroy` logs `settings screen destroyed — <why>` (finishing, a
configuration change with its mask, or the system). Unit tests only; not yet on the car.

**Calls on the rail (2026-12-03, T41).** The call pill (`CallPillView`) is gone (owner: "get rid of
that"). The rail's phone button takes iOS green to answer and red with the hang-up handset
(`phone.down.fill`, the handset rotated 135°) to end; the mic capsule is the mute button while a call is
connected, white with a slashed mic when muted, the way CarPlay's engaged toggles read
(`av/CallRail.kt`). Preview without a phone: `--es run topbar_preview --es call_preview
ring|active|muted [--es call_name …]`, which also puts the call on the driver display's card.

**Wi-Fi, not the iPhone's hotspot (2026-12-07, T42).** The right cluster shows a Wi-Fi fan, left of the
pin, while the car is on any Wi-Fi network (an `ActiveSet` of networks, watched in `TopBarVehicleData`). It replaced a green
link meant for the iPhone's Personal Hotspot only, recognised by the hotspot's 172.20.10.0/28 addresses:
on its first drive it logged `no` while the car's connection was Wi-Fi, and developers on Apple's forums
report that since iOS 18 every hotspot client is given 192.0.0.2 instead. Telling a phone's hotspot from
home Wi-Fi by address is guesswork against a range Apple does not document; the owner wanted only "on
Wi-Fi", which needs no address at all.

**The microphone, repeated at the top (2026-12-09, T43).** Left of the Wi-Fi fan, a dark microphone on a
green disc while CarPlay has the car's mic open (`av/CarMic`, fed by `MicUplink`'s capture thread). The
owner asked to have "the little green microphone" moved up from the far bottom right. That one is
Android's privacy indicator, drawn by GM's system bar for any recording; an ordinary app can neither move
nor hide it, so the bar repeats it rather than replaces it. It follows this app's own recorders, not
Android's list of every recording: the car may run recordings of its own (a hotword listener, say) that
would keep a mirror of the whole list lit, and those are GM's indicator's business.

---

## 16. CarPlay turn-by-turn in GM's cluster (T13: raised 2026-10-26, works on the car since 2026-10-27)

> Moved here from `docs/ops/08_FUTURE_TASKS.md` T13 on 2026-11-12, when the task was done, as that
> document's rule asks. References to "T13" elsewhere mean this section.

**Why.** Apple Maps' next turn, distance and ETA belong in the Equinox cluster. The box already
delivers them: the Proven tier declares and subscribes iAP2 route guidance (`features.rs`), and
`metadata.rs` emits `routeGuidance` (`0x5201`) and `maneuver` (`0x5202`) JSON on `:9004`. Until
2026-10-26 the app dropped both (`ignoredKinds=60 lastIgnored=routeGuidance`,
`host/gm_ccpa/docs/14_LESSONS_LEARNED.md` §14.8).

**How (app-only, no adapter change).** The only third-party route into a GM cluster is the Car App
Library: a navigation `CarAppService` calls `NavigationManager.updateTrip()`. The Templates Host,
which holds the privileged `CAR_NAVIGATION_MANAGER`, forwards it to CarService, GM's VMSPlugin and
the cluster. On the VCU, VMSPlugin forwards only the maneuver TYPE enum and the cluster draws GM's
own glyph (lvalen91 `gminfo_resources` `projection/cluster_navigation.md`, firmware-verified on a
CT5). Ported from lvalen91/carlink (Unlicense): the maneuver table, the trip shape and the
primary-session logic. Code: `host/gm_ccpa/netprobe_app/app/src/main/java/wasidremin/gmccpa/nav/`
(`RouteGuidance` merge, `ClusterNav` toggle and bootstrap) and `app/src/carapp/` (Gradle builds only,
since `tools/build_apk.sh` has no AndroidX). It is off by default, under Settings ▸ Navigation.
The Templates Host binds only after the app launches a hidden `CarAppActivity`, so the first route
after the app starts flashes the screen for about a second.

**Verify on a drive.** Turn it on, start an Apple Maps route, then grep the capture for `nav:`.
Expect, in order:
1. `nav: route state - -> 1`;
2. `nav: bootstrap — launched CarAppActivity`;
3. `nav: session bound`;
4. `nav: navigationStarted`;
5. `nav: updateTrip #1 … -> TYPE n`.

Then check the cluster's turn view.

These lines mean something specific when they appear:
- `EXPECTED-MISSING session` means the host never bound. Read the `CarApp.*` lines for the reason,
  for example a validator rejection.
- `host stopped navigation` means another navigation app took the cluster.

The beat line now reads `nav=N`.

**Car result (2026-10-27, versionCode 220).** The owner reports the cluster shows the turns. In the
log, the toggle went on with a route already running (11:03:09). The bootstrap launched
`CarAppActivity`, the host bound a session 0.5 s later, and `navigationStarted` and `updateTrip #1`
followed. MainActivity was back in front at +1.1 s. `updateTrip` then ran at about 1 Hz through two
reroutes. The owner confirms (2026-11-02) that the cluster clears when a route ends: the album art
comes back immediately, and it shows whenever no route is running.

**The hidden screen left in front (2026-12-11, Play 279; fixed 2026-12-12).** On the Equinox the
`CarAppActivity` is black. The car woke at 05:42 with it on top and the driver saw nothing else for
52 s, with CarPlay not connecting, because the link's relink waits for the main screen. What put it
on top happened before the hour uploaded. The app now covers it with its own screen: the screen a
bootstrap covered when that bootstrap's hand-back has not taken 2.5 s after the launch, otherwise
the main screen, at once (`nav/HiddenScreen.kt`, `ClusterNav.handBackCheck`; log line `nav: the
hidden car-app screen was still in front …`). Emulator-checked with no bootstrap; not yet on the car.

**Album art in the cluster while full-screen Maps is in front (owner's idea 2026-11-02; built
2026-11-04, published in 230 on 2026-11-05, works on the car 2026-11-05 with misreads, fixed in
231 the same day).** While full-screen Maps is in front, the
cluster shows the album art instead of the turns, and the turns come back when Maps leaves. The
Dashboard counts as "not Maps" (it shows a turn card of its own), so turns stay in the cluster
there. Settings ▸ Navigation ▸ "Album art while Maps is on screen" is on by default.
- **Cluster half.** `ClusterNavSession.render` ends navigation while `ClusterNav.mapsInFront`. The
  cluster clears at once on `navigationEnded()` (owner-confirmed 2026-11-02). When Maps leaves,
  the next render calls `navigationStarted()` and `updateTrip`, since route records keep arriving
  either way.
- **Knowing Maps is in front.** No CarPlay message the app reads says which app is on screen (T9's
  UI context is unbuilt, and doc 03 §9 lists `changeUIContext` as accessory→iPhone only). So
  `av/MapsWatch` reads the screen every 2.5 s, only while a route is up, a cluster session is bound
  and CarPlay is on screen. It skips a read while the vision launcher is busy, since both use the
  same frame buffer. Each read grabs one frame and runs `ScreenModel.mapsCard`, which looks for
  Maps' turn card: a flat dark panel top left, right of the strip, with clear left, right and top
  edges. A read costs about 50 ms of one background thread, like a launcher frame (2026-11-02). The
  card check itself takes under 1 ms. The cluster switches only after two reads in a row agree (`MapsAgreement`), so
  a glance at another app does not make it flicker. A successful top-bar launch switches at once.
  The log reads `nav: full-screen Apple Maps is in front …` or `… not in front …`, with the card
  evidence.
- **The rule was set on local captures** (never committed, since they show where the car was).
  Dusk: 2026-11-03 22:46–22:48 UTC, full-screen Maps twice (once with the route panel open) and the
  Dashboard once. Daylight: 2026-11-04 12:19 UTC, full-screen Maps and the Dashboard, which had a
  third card (calendar), so its layout is not fixed. The card sat at x 152–788, y 16–231 of the
  2470x960 frame at 0.951x. Its background was 0.10 at dusk and 0.24 in daylight. On the nine
  iOS 27.2 frames at that size, the three full-screen guidance frames passed and the six others
  (Dashboards, Spotify, Maps with no route) failed. That held for scales 0.92–0.98, with the right
  edge searched ±5 px. No other screen scored above 0.35 on that edge; passing needs 0.7.
  `MapsCardTest` pins the rule on synthetic frames.
- **On the car (230, 2026-11-05 morning, daylight).** The first read (12:19:18) was the Dashboard
  and found no card. A top-bar launch of Maps switched the cluster to the art at 12:19:26, and a
  top-bar launch of Spotify switched it back at 12:29:12. In between, the cluster went back to the
  turns three times while Maps stayed in front: 12:21:27–12:21:42, 12:27:14–12:27:19 and
  12:27:24–12:27:31. Nothing could have changed the app. The adapter numbers every touch it sends
  the phone, and the count went from #2 (the Maps launch, 12:19:24) to #3 (the Spotify launch,
  12:29:11). Each losing read still saw the card's tone (0.25), a flat interior (0.76–0.83 against
  0.85–0.91 when found) and its top edge. It missed one side edge: right 0.50 at 12:21:27, then left
  0.35 and 0.00. Why that side failed is not known yet. A moved card, something drawn on the edge,
  or a neighbour in the card's tone would each do it.
- **Fix (231, 2026-11-05, unverified on the car).** Only input sent to the phone changes the app it shows. Every touch,
  telephony key, command (Siri) and nav key now stamps `MapsWatch.noteInput` in `AdapterSession`.
  While Maps is in front and nothing was sent since the card was last seen (or up to 3 s before),
  a lost card needs 8 reads (20 s) instead of 2 (`readsToAgree`). "Hey Siri" can still change the app
  without input and waits out the 20 s. Each read that loses the card while Maps is in front is
  logged with `ScreenModel.mapsCardEdges`. For each side, that shows how much of the inside is off
  the card's tone, how much of the outside is on it, and the best score within ±5 px with its
  offset. The next misread will show which of the three it is.
- **Not covered.** Maps with a panel over the turn card reads as "not Maps", which keeps the
  turns: the safe side. So would a light turn card, if iOS ever drew one.
- **A cheaper signal may exist (found 2026-11-04).** `RouteGuidanceUpdate` (0x5201) has param 15
  `RouteGuidanceVisibleInApp` (bool). Box firmware built after 2026-11-04 forwards it
  (`metadata::route_guidance`), and the app logs it as `nav: iOS says route guidance visible in
  app=N`, with the screen reading next to it. It reaches the car only after the adapter is
  reflashed on the bench (`ocbm_install.sh --full`). If iOS sends it and it agrees with the screen
  reading, it can replace the screen reading. **Answered 2026-11-12: it cannot.** The flag has
  arrived since 2026-11-08, but it does not track Maps in front: across the drives to 11-12 both
  values occur with Maps in front (18 times 1, 10 times 0) and with Maps not in front, so the screen
  reading stays.

**Watch (2026-10-27 evening, versionCode 221): the cluster went without album art for a while.**
The owner reports that title and artist showed the whole time, with only the artwork missing.
The artwork came back when they switched playlists. The navigation toggle was not touched. The
app side is unchanged. Every track still publishes a 300×300 bitmap under both `ALBUM_ART` and
`ART` (`card: metadata "Mexico" art=300x300 …`), the same as before T13. The cluster's own process
(`com.gm.rhmi`) is not in an `OWN_PROCESS` capture. The earlier suspect was stale navigation state
left by the morning route, which the 11:40 update cut off before `navigationEnded`. It is unlikely
now, since a playlist change would not clear it. One lead, unproven: each track change publishes
twice. A first `art=none` publish goes out under the new `queueId`, then the art follows 20–80 ms
later. A consumer that latches the first publish for a queue item would miss the art until the next
track.

**Recurred 2026-10-29 morning (versionCode 225): "the cluster image isn't always showing up".**
Again the session's last card for every track had a 300×300 bitmap. Each of 12 track changes went
out as `art=none` twice and then the art, 25–115 ms after the title. Three Spotify tracks were worse
("the cure" 11:36:13, "Choosin' Texas" 11:41:11, "So Easy" 11:45:04): an identical 18,307 B stand-in
cover came first, then a new art id about 540 ms later and the real cover 20–70 ms after that. So
those cards went picture, none, picture within 0.6 s. The owner restarted the session from the app
20 s after the third of these (11:45:24). The cluster's own process is still not in the capture, so
which publish it missed is unproven.
**Again 2026-10-30 morning, still versionCode 225** (the change below had not shipped). Every title
change went out as `art=none` twice, then the art 25–124 ms after the title. Two were the stand-in
kind: "Choosin' Texas" took the 18,307 B cover at 11:01:45, 0.5 s before "Angel Of My Dreams"
replaced it, and "I Just Might" (11:05:39) showed the stand-in for 1.5 s before its real cover. The
owner restarted the session from the app twice (11:03:18, 11:04:45). Neither restart could help: each
replayed "Angel Of My Dreams" as none, none, picture within 56 ms. So the missing art is not stale
cluster state that a restart clears; it follows each title that reaches the car without its picture.
*Change (versionCode 226, 2026-10-30):* `CarPlayMediaBrowserService` holds a card with no picture for up to 500 ms
while one may be coming (`holdForArt`): a new title ahead of its JPEG, or the same title whose art id
moved. A track change now reaches the car as one card with its picture. The stand-in case becomes
stand-in, then real cover, never a blank in between. A track with no art waits once, then logs
`card: no picture 500 ms after "<title>"`. Playback state is never held.
**First drive on 226 (2026-11-02, 12:32–13:06 UTC).** No `art=none` card at all. Each of the four
title changes went out as one card with its picture, 86–102 ms after the title. The stand-in case
(12:32:59) put the 18,307 B cover on the outgoing "Sinister" card, and "Mountain With A View" then
went out once with its real cover. No `card: no picture` line, so no track waited the full 500 ms.
The owner confirms the cluster showed the art on that drive.
**A second mechanism, 2026-11-02 afternoon (17:13 UTC, still versionCode 226, minutes before Play
replaced it with 227).** At session start "Landslide" went out with its picture (17:13:12.060). One
second later the phone re-titled the same item "Landslide • The Chicks" with no artworkId, and 0.6 s
after that back to "Landslide", again with no id. `ArtworkKeeper` read each as a new track and
cleared the art (`np: art dropped on title change (id 129 -> -1)`). iOS never resent the JPEG, since
for the phone the item and its art had not changed. The hold waited 500 ms twice and then published
`art=none` (`card: no picture 500 ms after "Landslide"`). Duration went to 0 as well, because a track
change merges onto a blank record. The art came back only with the fresh iAP2 session that 227's
process start brought. The 2026-10-27 11:06:58 capture has the same shape (a podcast episode title,
then the title plus ` • ` and the show name, then the title, and `art=none` from there on), so at
least one of the 10-27 sightings was this and not the double publish.
*Change (228, 2026-11-02):* `NowPlayingState` treats a title that is the previous one plus ` • <byline>`,
or the reverse, as the same item (`isBylineVariant`). Picture and duration are kept, the title still
updates, and the log reads `np: track "…" is the same item with or without its byline`.
*If it still happens:* note the track and whether it is the stand-in kind. The original Carlink app
also publishes the art as a granted `content://` URI, because upstream found GM's RHMI cluster
service (`com.gm.rhmi`) reads art through its own provider. This app sends only the bitmap; that
path is the next thing to try.
**A third mechanism, 2026-11-05 evening (230, 22:18–22:25 UTC, no route).** The owner reported
"cluster artwork isn't working". Spotify's first podcast episode went out with its 127,032 B cover.
When it ended (22:19:17) the next episode arrived as a title alone: no artworkId in any later
record, and no transfer or size-0 probe at the adapter. `ArtworkKeeper` cleared the art on the title
change as usual. Every follow-up it waits for never came, so the card read `art=none` for the
remaining six minutes. In every other title change on record (45 since 10-18) the phone named the
new id 1–18 ms after the title. The likely reason it did not here: iOS sends only what changed, and
the next episode of the same show has the same cover. The same 127,032 B cover came with that show's
episode that morning (12:29:37).
*Change (231, 2026-11-05, unverified on the car):* when no id or picture follows a new title within 250 ms
(`ArtworkKeeper.CARRY_MS`, under the card's 500 ms wait), the previous picture is kept, logged as
`np: no artwork id 250 ms after the title change — same cover, keeping id N`. A new id that comes
later still replaces it. The cost: if a new item has a different cover the phone never names, the
card shows the old one instead of none.
**A fourth case, 2026-11-07 11:22 local (232).** "Believer" came as a title, then an id whose
transfer was an empty probe (the adapter logs `size=0 probe`), then a second id with the 76,675 B
cover 617 ms after the title. The 500 ms hold expired first, so the car got `art=none` twice and the
picture 125 ms later. Of 140 title changes on record the picture followed in 90 ms at the median and
178 ms at the 95th percentile. The four slower ones, 554–657 ms, all had this probe-first shape
(10-18 17:17, 11-05 12:28 and 12:29, 11-07 16:22 UTC).
*Change (233, 2026-11-07, unverified on the car):* `ART_WAIT_MS` is 1 s, so every title change on
record would have gone out once with its picture. A title with no picture at all now waits 1 s,
logged as `card: no picture 1000 ms after "<title>"`.

**Later (adapter firmware, `tools/ocbm_install.sh`).**
- Done 2026-11-07 (ported from enigy/ocbm; on the adapter, not yet seen on the car's wire): `0x5202`
  params 10/11 (junction and exit angles) are forwarded, and selector 3 brings ExitInfo, which the
  cluster's road text now leads with (`docs/carplay/05_METADATA_AND_CONTROLS.md`). The cluster draws
  GM's own glyph, so the `_WITH_ANGLE` roundabout angles have no consumer here.
- Add `0x5200` selectors 4–5 so the time zone and EV fields arrive (doc 03 selector gap).
- `0x5204` lane guidance is Extended-tier only. Moving it into Proven changes a proven Identify and
  risks an unrecoverable `0x1D03`, so prove it at the Extended tier first. **Done that way
  (2026-11-11):** the app pushes `extended` when Settings ▸ Driver display ▸ Lane guidance is on,
  the phone accepted it on the car, and the app draws the lanes under its own turn card on the
  driver display. Proven stays unchanged.

**Done means.** On the Equinox, a CarPlay route shows its next turn with the right GM arrow,
distance counting down, and the ETA. The cluster clears when the route ends.

**The driver display route (Play 236–247, 2026-11-08 to 11-12).** Besides GM's cluster, the app
now opens its own window on the driver display, shows CarPlay's cluster map there, and draws its own
turn card (with lanes, the turn after and route signs), now-playing and call card, and the Drive card
over it. When that window holds the display, the Car App Library turns stand down. The record,
drive by drive, is `02_GM_AAOS_FIELD_REFERENCE.md` §9 (moved from `docs/ops/04_OPEN_ITEMS.md` 2026-11-26); the settings are in
`host/gm_ccpa/docs/SETTINGS_AUDIT.md` (Driver display rows).
