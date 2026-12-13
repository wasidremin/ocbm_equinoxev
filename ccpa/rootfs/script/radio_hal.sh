#!/bin/sh
########################
# radio_hal.sh - the chipset-neutral radio seam. Everything above this line (session_supervisor,
# the Rust daemons) asks for "wifi up" / "bt up" and never names a chip, a module, a firmware
# path or an attach helper.
#
# VERBS   probe | status | wifi_ap_on | wifi_ap_off | bt_prewarm | boot_preload | bt_on | bt_off | sco_on
# EXIT    0 converged now   1 ran and failed   2 already converged   3 unsupported on this unit
#
# ---------------------------------------------------------------------------------------------
# WHY THE VERB AND SCRIPT NAMES LOOK LIKE THIS. session_supervisor's teardown runs inside a
# detached `sh -c` whose own argv is visible to its own pkill patterns. That is a real bug this
# project already paid for once (2026-08-01: a plain `pkill -f` SIGKILLed the teardown subshell
# before it reached wlan_off, orphaning hostapd, which kept beaconing). So the name of this
# script and every verb MUST avoid the substrings the supervisor pattern-matches on:
# carplayd, btd, ocbmd, hostapd. Do not rename a verb without
# re-checking every pgrep/pkill pattern in session_supervisor.sh.
#
# THREE CONTRACT CLAUSES, each bought with a real failure:
#
#   1. CONVERGENT ON RETURN, NEVER FORK-AND-RETURN. When an `_on` verb returns 0, the radio is
#      up AND RESPONSIVE, and no work this verb started is still in flight. The vendor's own
#      dispatcher violates this (`/script/attach_bluetooth.sh &`, and the Broadcom branch
#      backgrounds brcm_patchram_plus) - that is precisely the uncoordinated double-bring-up
#      docs/wireless/01_BT_AND_RADIO.md recorded fighting itself for 7+ minutes on real hardware, because the caller
#      exec'd its advertiser while attach was still mid-retry. Callers rely on the return.
#
#   2. RESPONSIVENESS, NOT EXISTENCE. `hci0` can appear ~100ms after attach with firmware that
#      never loaded, and every later command then times out (docs/wireless/01_BT_AND_RADIO.md). Convergence is a real HCI
#      round-trip - read the local name back under a timeout - not a node existence test. The
#      vendor's check is `hciconfig hci0` existence, which a dead chip passes.
#
#   3. NEVER REBOOT, NEVER TOUCH SESSION DAEMONS. The vendor SD8987 branch can reboot the box
#      from inside a radio bring-up; that would bypass session_supervisor's escalation ladder
#      and its persistent reboot budget. A backend that believes only a reboot can recover says
#      so with an exit code and lets the layer that owns reboot policy decide. Likewise this
#      script never signals carplayd / btd / ocbmd: it cannot know
#      whether a live session is wired-owned, and the supervisor's conditional-reap logic
#      (docs/wireless/00_WIRELESS_CARPLAY.md #1.4) exists exactly to make that distinction.
#
# WHAT WE TAKE FROM CARLINKIT AND WHAT WE DO NOT. radio_detect.sh extracts this unit's own
# insmod/attach command lines from its own vendor dispatcher. Those lines are the vendor's
# OBSERVATIONS - fleet-deployed, working, and not re-derivable by us for parts we do not own -
# so we run them verbatim. Their surrounding control flow is their CHOICE, and it carries the
# defects above, so we supply our own. We never execute init_bluetooth_wifi.sh wholesale.
#
# THE AP LAYER IS ALWAYS OURS. Never delegate it. On a stripped box the vendor's
# start_bluetooth_wifi.sh reads config through riddleBoxCfg, which the OCBM base removes; with
# it gone that script seds an EMPTY wpa_passphrase into /etc/hostapd.conf - persistent, on
# flash - and falls back to WLANIP=192.168.50.2, which is NCM's own address, then repoints the
# DHCP pool onto the NCM subnet. Its teardown killalls every udhcpd, including NCM's. That is
# the control channel you are standing on.
########################
set -u
export PATH=/usr/sbin:/usr/bin:/sbin:/bin:/tmp/bin:$PATH

VERB="${1:-}"
CAPS=/tmp/radio_caps
WLAN_STATE=/tmp/.radio_wlan_state
BT_STATE=/tmp/.radio_bt_state
LOGP="[radio_hal]"

log() { echo "$LOGP $*"; }

# Single-flight per subsystem. mkdir is the portable atomic test-and-set on busybox (no flock
# dependency). A concurrent second bring-up must not run - the supervisor can manufacture
# overlapping edges (a respawn synthesizes a host-present edge), and stacking two insmod/rmmod
# sequences on one module is the driver-wedge class this guards against.
#
# A lock MUST be reclaimable. An earlier version had no staleness handling and no trap: a killed
# invocation (an ssh session timing out mid-bring-up is enough) left the directory behind and
# every later call refused to run, so wireless could never come up again until reboot. A lock is
# an optimisation against stacking, never a way to permanently disable a radio.
# RECLAIM ON LIVENESS, NOT ON AGE. The first version aged locks out after 2 minutes, which is
# SHORTER THAN A LEGITIMATE bt_on: against a present-but-wedged controller the convergence poll
# calls a `timeout 5` probe up to 30 times per attempt, across 4 attempts, so a genuine bring-up
# can hold the lock for many minutes. A concurrent caller would then declare the LIVE holder
# stale, delete its lock, and start a second attach against the same UART - which is exactly the
# OP_H5_SYNC collision the lock exists to prevent, manufactured by the lock itself.
#
# So the holder records its PID and reclaim requires the holder to be GONE. The age check stays
# only as a backstop for a PID that died and was recycled onto an unrelated process, and it is
# now generous enough that it can never fire against a working bring-up.
lock_take() {  # $1 = subsystem
  _lk="/tmp/.radio_lock_$1"; _n=0
  while ! mkdir "$_lk" 2>/dev/null; do
    _holder=$(cat "$_lk/pid" 2>/dev/null)
    if [ -n "$_holder" ] && [ ! -d "/proc/$_holder" ]; then
      log "lock $1 held by dead pid $_holder - reclaiming"
      rm -rf "$_lk"; continue
    fi
    if [ -z "$_holder" ] && [ -n "$(find "$_lk" -maxdepth 0 -mmin +20 2>/dev/null)" ]; then
      log "lock $1 has no holder and is >20min old - reclaiming"
      rm -rf "$_lk"; continue
    fi
    # Every 0.1 s (was 0.5): a host's bt_on waits here for the boot preload, and goes on as it ends.
    _n=$((_n+1)); [ "$_n" -ge 300 ] && {
      log "lock $1 busy >30s (held by pid ${_holder:-unknown}) - refusing to stack bring-ups"; return 1; }
    sleep 0.1
  done
  echo $$ > "$_lk/pid" 2>/dev/null
  # TWO traps, deliberately. In ash a trapped signal runs the handler and then RESUMES the
  # script: a single combined trap would release the lock on SIGTERM while the bring-up carried
  # on running, so the next caller would take the lock and stack a second attach on top of a
  # still-live one. The signal trap must therefore also exit. Both stop a Bluetooth firmware loader in
  # flight before the lock goes (bt_fw_stop: it holds the UART); the signal trap ignores a second
  # signal meanwhile, so the stop ends before the lock does (enigy/ocbm 2.7.1).
  trap 'bt_fw_stop; rm -rf "/tmp/.radio_lock_'"$1"'" 2>/dev/null' EXIT
  trap 'trap "" INT TERM HUP; bt_fw_stop; rm -rf "/tmp/.radio_lock_'"$1"'" 2>/dev/null; trap - EXIT; exit 143' INT TERM HUP
  return 0
}
lock_drop() { trap - EXIT INT TERM HUP; rm -rf "/tmp/.radio_lock_$1" 2>/dev/null; }

# Atomic so a reader can never see a half-written descriptor. Consumers (the Rust daemons) must
# treat a missing or malformed file as "absent" and fall back to their compiled defaults - this
# file is an override channel, never a hard dependency.
publish() {  # $1 = state file, rest = KEY=VALUE...
  _f=$1; shift
  { for kv in "$@"; do echo "$kv"; done; } > "$_f.new" 2>/dev/null && mv "$_f.new" "$_f"
}

caps() {
  # DERIVE THE DESCRIPTOR ONLY WHEN WE ACTUALLY NEED TO (2026-10-02).
  #
  # This used to re-run detection on every single call, on the reasoning that it is "read-only
  # and cheap". Measured on a CCPA it is NEITHER: `radio_detect.sh` walks /sys, /proc and the
  # module list, and cost ~2.05 s per bring-up. That made it the single largest item in
  # subscribe -> discoverable — larger than every hciconfig step in btd's bring-up put together,
  # and it was paid on the wireless path where BT was ALREADY converged and the whole answer was
  # "skipping preload".
  #
  # Why skipping is safe: $CAPS lives on /tmp, which is tmpfs, so an existing descriptor was
  # necessarily written during THIS boot — and a unit's chipset cannot change without a reboot
  # (docs/wireless/01_BT_AND_RADIO.md: only the driver set for a unit's own chip is in its
  # rootfs). Re-deriving it mid-session therefore cannot produce a different answer, only a
  # slower one.
  #
  # The force-redetect escape hatch exists because detection is the thing that REPAIRS a stale or
  # half-written descriptor, and a failed bring-up is exactly when you want a second opinion.
  # Callers set RADIO_REDETECT=1 on that path (see do_bt_on's failure branches).
  if [ ! -s "$CAPS" ] || [ "${RADIO_REDETECT:-0}" = 1 ]; then
    [ -x /script/radio_detect.sh ] && sh /script/radio_detect.sh -q >/dev/null 2>&1
  fi
  [ -f "$CAPS" ] || { log "no descriptor at $CAPS and radio_detect.sh is missing"; return 1; }

  # A MALFORMED DESCRIPTOR MUST NEVER ABORT THIS SCRIPT. Measured: an extracted vendor line
  # carrying an unexpanded shell variable - e.g. the NXP branch's
  #     insmod /tmp/moal.ko "mod_para=$nxpWiFiConfig"
  # - makes `.` fail under `set -u` with status **2** in ash/dash, and 2 is this script's
  # "already converged" code. The verb would exit before the backend switch, reporting SUCCESS,
  # and the caller would start its advertiser over radios that were never brought up. That is
  # the silent-failure class this whole seam exists to eliminate, so it is not acceptable to
  # merely "usually" avoid it: source defensively and then require what we depend on.
  set +u
  . "$CAPS" 2>/dev/null
  set -u
  # Every key this script consumes gets a defined default, so a descriptor written by an older
  # or partially-failed detect can degrade to "unsupported" instead of killing the shell.
  : "${RADIO_BACKEND:=none}"   "${RADIO_WIRELESS:=no}"      "${RADIO_CHIP:=unknown}"
  : "${RADIO_SDIO_DEVICE:=}"   "${RADIO_SDIO_VENDOR:=}"     "${RADIO_FW_TREE:=}"
  : "${RADIO_KO_TARBALL:=}"    "${RADIO_WLAN_MODULES:=}"    "${RADIO_WLAN_INSMOD:=}"
  : "${RADIO_BT_LDISC_KO:=}"   "${RADIO_BT_ATTACH_CMD:=}"   "${RADIO_BT_ATTACH:=}"
  : "${RADIO_BT_PRELOAD:=}"    "${RADIO_BT_PRELOAD_CMD:=}"  "${RADIO_BT_AFTER_WLAN:=0}"
  : "${RADIO_BT_SCO_MTU_CMD:=}"  "${RADIO_BT_SCO_ROUTE_CMD:=}"
  : "${RADIO_BT_UART:=/dev/ttymxc2}"
  return 0
}

# Enumerate the wireless interface rather than assuming a name. The name is an insmod PARAMETER
# that differs per chip (Realtek if2name=sta0, Broadcom iface_name=sta), and on Broadcom wlan0
# does not exist until something explicitly creates it on top of sta0. A cfg80211/wext netdev is
# identifiable without knowing the driver: it carries wireless/ or phy80211/ in sysfs.
#
# NOTE THE VARIABLE NAMES. These helpers are called from inside caller loops, and sh has no
# function scope, so a bare or short loop variable here silently overwrites the caller's. That is
# not theoretical: wlan_iface() once used `_n`, the BT wait loop used `_n` as its counter, and
# calling the helper replaced the counter with a sysfs path — `_n=$((_n+1))` then failed with an
# arithmetic syntax error. It only ever reached that line when NO interface existed (otherwise
# the caller's `&& break` fired first), i.e. exclusively in the BT-only bridge role. Keep these
# names distinctive.
# The access point's interface: the first wireless interface.
wlan_iface() {
  for _wif_d in /sys/class/net/*/; do
    [ -e "$_wif_d/wireless" ] || [ -e "$_wif_d/phy80211" ] || continue
    basename "$_wif_d"; return 0
  done
  return 1
}

hci_dev() {
  for _hcid_d in /sys/class/bluetooth/hci*/; do
    [ -d "$_hcid_d" ] && { basename "${_hcid_d%/}"; return 0; }
  done
  return 1
}

# Clause 2: a real HCI round-trip under a timeout. `hciconfig <dev>` merely existing proves
# nothing - the whole point. Single-shot: used inside the convergence poll, where a fast
# negative is what we want because we are about to poll again anyway.
bt_responsive() {  # $1 = hci dev
  timeout 5 hciconfig "$1" name 2>/dev/null | grep -q "Name:"
}
# Kernel flags only (HCIGETDEVINFO, what `hciconfig <dev>` prints): never reaches the chip, so it
# answers instantly even against a wedged controller. Says nothing about responsiveness - that is
# still bt_responsive's job - only whether a name read can possibly succeed.
bt_powered_up() {  # $1 = hci dev
  timeout 5 hciconfig "$1" 2>/dev/null | grep -q "UP RUNNING"
}
# `hciconfig <dev> up|down` at SCHED_FIFO 1 where chrt exists. Both wait in the kernel's
# __hci_req_sync, which on the CCPA's single-core 3.14 kernel can lose its wake-up and sleep the
# full 10 s timeout; a real-time caller is always waiting before the HCI workqueue can even send
# the command (btd's bt_bringup::run_rt has the details; enigy/ocbm measured it). A chrt that
# exists but fails (applet missing, EPERM) never runs hciconfig, so any failure there is retried
# plain; repeating up or down is harmless (EALREADY, which hciconfig exits 0 on).
hci_rt() {
  if command -v chrt >/dev/null 2>&1 && chrt -f 1 hciconfig "$@"; then return 0; fi
  hciconfig "$@"
}
# Page and inquiry scan off with a raw Write_Scan_Enable(0x00), not `hciconfig noscan`: that
# ioctl can sleep its full 10 s timeout on the CCPA's 3.14 kernel (lost wake-up, btd's
# hci::write_scan_enable), and both callers hold the bt lock the next session's bt_on waits on.
hci_scan_off() {  # $1 = hci dev
  timeout 5 hcitool -i "$1" cmd 0x03 0x001a 0x00 >/dev/null 2>&1
}
# The peer address of every ACL on $1, one per line.
hci_acl_peers() {  # $1 = hci dev
  timeout 3 hcitool -i "$1" con 2>/dev/null | awk '/ACL/ {print $3}'
}
# End every ACL on $1 with a real HCI Disconnect before a power-down. `down` resets the controller,
# and a reset is not a disconnect: the phone is not told the link ended and may only learn it from
# its supervision timeout (enigy/ocbm saw the next session's first page fail in 3 of 8 reconnects,
# each costing the reconnect loop's backoff). `hcitool dc` exits 0 whether or not the controller
# took the command, so the result is read back from the connection list (up to 1 s). Address tail
# only in the log, as ssp_agent does: box.log is uploaded.
hci_drop_acls() {  # $1 = hci dev
  for _a in $(hci_acl_peers "$1"); do
    timeout 3 hcitool -i "$1" dc "$_a" >/dev/null 2>&1
    _n=0
    while hci_acl_peers "$1" | grep -qi "^$_a\$" && [ "$_n" -lt 10 ]; do _n=$((_n+1)); sleep 0.1; done
    if hci_acl_peers "$1" | grep -qi "^$_a\$"; then
      log "BT ..${_a#*:*:*:*:} still connected after HCI Disconnect - powering down anyway"
    else
      log "BT disconnected ..${_a#*:*:*:*:} before power-down"
    fi
  done
}

# Confirmed variant - used for DECISIONS, never inside a poll loop.
#
# MEASURED on an RTL8822CS: a healthy, attached controller intermittently times out a name read
# - about one attempt in four, with the next attempts a second later succeeding. So the probe is
# not a clean oracle, and the two questions we ask it deserve DIFFERENT bars:
#
#   "did my attach succeed?"        -> strict. One real round-trip, poll until it answers.
#   "is this radio already up?"     -> reluctant. A false negative here does not merely misreport;
#                                      it sends us into rmmod + GPIO reset + re-attach against a
#                                      working chip, which during a live session drops the phone.
#
# Hence: be strict to declare success, reluctant to destroy. Five spaced attempts cost up to a
# few tens of seconds in the rare all-miss case, and only on the decision path.
bt_responsive_confirmed() {  # $1 = hci dev
  _t=0
  while [ "$_t" -lt 5 ]; do
    bt_responsive "$1" && return 0
    _t=$((_t+1)); [ "$_t" -lt 5 ] && sleep 2
  done
  return 1
}

# A hostapd that runs, asked of pidof, which names a process by its own name (its comm, or its
# argv[0]'s base), never by a command line. From enigy/ocbm 8d8adf0 (Unlicense; NOTICE.md). The
# `ps | grep -w hostapd` this fell back to passes for any process whose command line names hostapd,
# and BusyBox's sh runs each applet as a process of its own: on enigy's cold boot of 2026-11-29 a
# `pidof hostapd` beside it was taken for the AP, wifi_ap_on said "already converged" with no hostapd
# at all, and no AP came up until the owner reset the adapter. This adapter runs no such keeper, but
# any process naming hostapd or its file (a sed or cp of /etc/hostapd.conf) beside a start, or beside
# the teardown's check after `killall hostapd`, would have fooled it the same way.
ap_running() { pidof hostapd >/dev/null 2>&1; }

# THE BOX IDENTITY. Wi-Fi and Bluetooth MUST advertise the same ccpa-<4hex>, and the only way to
# guarantee that is to decide it ONCE and persist it.
#
# Deriving it per-radio does not work, and the failure is not hypothetical. The natural sources
# disagree: on the validated unit the WLAN MAC and the BT controller address share no octets at
# all (Realtek sets no bd_addr, so BT uses its own chip efuse), giving suffixes like ccpa-AABB
# from Wi-Fi and ccpa-CCDD from Bluetooth. So which name a radio gets would depend on which radio
# happened to be up when it was asked — and in the BT-only bridge role (wifi_ap:false) the WLAN
# driver is never loaded at all, so BT would silently take the other name. Worse, the answer
# could change between boots, and the phone stores the name in its bonded record.
#
# So: first successful derivation wins and is written to /etc/carplay_ident; everything after
# reads that file. One small flash write, once per box.
IDENT_FILE=/etc/carplay_ident
box_name() {  # $1 = optional hci dev, used only as a late fallback source
  if [ -s "$IDENT_FILE" ]; then head -1 "$IDENT_FILE"; return 0; fi
  _sfx=""
  # Preference order is about STABILITY, not availability: the Wi-Fi MAC is what the SSID has
  # historically been derived from, so a box that already has a name keeps it.
  _wi=$(wlan_iface 2>/dev/null) && _sfx=$(cat "/sys/class/net/$_wi/address" 2>/dev/null | tr -d ':' | tr 'A-F' 'a-f' | sed 's/.*\(....\)$/\1/')
  case "$_sfx" in ''|*[!0-9a-f]*) _sfx="" ;; esac
  # The vendor helper reports the Wi-Fi MAC without the interface being up, which is exactly the
  # bridge-role case. Kept by the base install's radio guard where it exists.
  if [ -z "$_sfx" ] && command -v set_wifi_mac >/dev/null 2>&1; then
    _sfx=$(set_wifi_mac 2>/dev/null | grep -oE '([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}' | head -1 \
           | tr -d ':' | tr 'A-F' 'a-f' | sed 's/.*\(....\)$/\1/')
    case "$_sfx" in ''|*[!0-9a-f]*) _sfx="" ;; esac
  fi
  if [ -z "$_sfx" ] && [ -n "${1:-}" ]; then
    _sfx=$(cat "/sys/class/bluetooth/$1/address" 2>/dev/null | tr -d ':' | tr 'A-F' 'a-f' | sed 's/.*\(....\)$/\1/')
    case "$_sfx" in ''|*[!0-9a-f]*) _sfx="" ;; esac
  fi
  [ -n "$_sfx" ] || _sfx=$(cat /etc/serial_number 2>/dev/null | tr -cd '0-9a-fA-F' | tr 'A-F' 'a-f' | sed 's/.*\(....\)$/\1/')
  # Do NOT persist a placeholder: if every source failed we want the next call to try again
  # rather than freezing ccpa-0000 into flash forever.
  [ -n "$_sfx" ] || { echo "ccpa-0000"; return 0; }
  echo "ccpa-$_sfx" > "$IDENT_FILE" 2>/dev/null
  echo "ccpa-$_sfx"
}

# Name the controller. The owned bt_on.sh has always done this; the mapped path did not, which
# left a non-IW416 unit advertising its chip default (an RTL8822CS came up as "RTK_BT_4.2") while
# its SoftAP was correctly named ccpa-<4hex> — one box, two identities.
#
# Two mechanisms, both needed: /etc/.custom_bluetooth_name is the flag bluetoothDaemon honours
# when it applies a custom name (without it the daemon BLANKS the adapter name during init), and
# the direct hciconfig set covers the case where the daemon is not managing us. The retry exists
# because the daemon can blank the name AFTER our first set — assert until it sticks.
bt_set_name() {  # $1 = hci dev
  _bn=$(box_name "$1")
  echo "$_bn" > /etc/.custom_bluetooth_name 2>/dev/null
  echo "$_bn" > /etc/bluetooth_name 2>/dev/null
  _n=0
  while [ "$_n" -lt 10 ]; do
    hciconfig "$1" name "$_bn" 2>/dev/null
    sleep 0.5
    _cur=$(timeout 5 hciconfig "$1" name 2>/dev/null | sed -n "s/.*Name: '\(.*\)'.*/\1/p")
    [ "$_cur" = "$_bn" ] && break
    _n=$((_n+1))
  done
  log "BT name=$_bn (asserted after $_n retries, now '${_cur:-unknown}')"
}

# This unit's driver modules into /tmp, each file whole or not at all. $1 = the module the caller
# needs. Bench, 2026-11-26: a host that subscribed 5 s into the boot ran bt_on and wifi_ap_on side
# by side; bt_on's untar was still writing /tmp/mlan.ko when wifi_ap_on saw it there and loaded it
# ("insmod: can't insert '/tmp/mlan.ko': invalid module format"), and the phone had no access point.
# So the tarball goes into a directory of this call's own and each file is renamed into /tmp: a
# rename on one tmpfs is atomic, and a second unpacker's rename puts an identical whole file there.
ko_unpack() {
  [ -e "/tmp/$1" ] && return 0
  _kd=/tmp/.ko_unpack.$$
  rm -rf "$_kd"; mkdir -p "$_kd" || return 1
  tar -xzf "$RADIO_KO_TARBALL" -C "$_kd" 2>/dev/null || tar -xf "$RADIO_KO_TARBALL" -C "$_kd" 2>/dev/null
  for _kf in "$_kd"/*; do [ -f "$_kf" ] && mv -f "$_kf" /tmp/; done
  rm -rf "$_kd"
  [ -e "/tmp/$1" ]
}

# Load THIS unit's WLAN driver and nothing else - no AP, no addressing. Factored out of
# wifi_ap_on because bt_on needs it too: on the parts whose vendor script makes BT attach wait
# for the WLAN interface, the BT-only bridge role (wifi_ap:false) never calls wifi_ap_on, so
# waiting for an interface is waiting for something nobody will ever create. See do_bt_on.
# Returns 0 if the driver is loaded (or was already), 1 if there is nothing to load.
wlan_driver_up() {
  [ -n "$RADIO_WLAN_INSMOD" ] || { log "no WLAN insmod mapping for this unit"; return 1; }
  ko_unpack "${RADIO_WLAN_MODULES%% *}"
  log "wlan driver: $RADIO_WLAN_INSMOD"
  _old=$IFS; IFS=';'
  for _cmd in $RADIO_WLAN_INSMOD; do
    [ -n "$_cmd" ] || continue
    IFS=$_old
    # Idempotent: a module already in /proc/modules is success, not the "File exists" error
    # insmod would print. Both verbs must be safe to call repeatedly - the supervisor can invoke
    # them on any host-presence edge, and a driver already loaded is the common case.
    _mod=$(echo "$_cmd" | sed 's|.*/tmp/||; s/ .*//; s/\.ko$//')
    if [ -n "$_mod" ] && grep -q "^$_mod " /proc/modules 2>/dev/null; then
      log "  $_mod already loaded"
    else
      $_cmd 2>&1 | sed "s|^|$LOGP   |"
    fi
    IFS=';'
  done
  IFS=$_old
  # set_wifi_mac is the vendor's per-unit MAC applier and is kept by the base install's radio
  # guard on every variant. Harmless where absent.
  command -v set_wifi_mac >/dev/null 2>&1 && set_wifi_mac >/dev/null 2>&1
  return 0
}

# ---------------------------------------------------------------------------------------------
# SCO (HFP call audio). Re-apply THIS UNIT'S OWN post-attach SCO setup.
#
# WHY A SEPARATE VERB. `btd`'s `bt_bringup::bring_up` forces a DOWN->UP cycle on the
# controller (it is the only way the kernel re-sends its Set_Event_Mask, without which SSP pairing
# silently never reaches the host). This controller is hciattach'd over UART, so it carries
# HCI_QUIRK_RESET_ON_CLOSE and that `down` issues a real HCI_Reset -- discarding everything
# attach_bluetooth.sh set after ITS attach, the SCO setup included. For as long as nothing carried
# audio over SCO that was a documented, harmless side effect. Wireless Android Auto carries call
# and Assistant audio over HFP/SCO, so it is now a real fault, and the daemon calls this verb after
# every bring-up.
#
# The commands are the VENDOR'S, extracted per-branch by radio_detect.sh -- never composed here.
# On this unit's Realtek branch the vendor sets ONLY the SCO MTU and no routing command at all
# (Realtek routes SCO over HCI by default); on NXP and BCM4358 there is also a vendor-opaque
# routing command. Emitting one chip's routing command on another chip is precisely the failure
# the no-chipset-whitelist rule exists to prevent, so a branch we cannot resolve yields NO mapping
# and this verb reports `unsupported` (3) rather than guessing.
#
# The vendor writes `hci0` literally. Retarget it at the device we actually enumerated rather than
# firing a command at a node that may not exist -- the ONLY edit made to a captured line, and it is
# logged when it happens.
apply_sco() {  # $1 = hci dev; echoes what it did. 0 = applied, 3 = nothing to apply
  _sd=$1; _did=0
  for _sc in sco_mtu sco_route; do
    case "$_sc" in
      sco_mtu)   _cmd=$RADIO_BT_SCO_MTU_CMD ;;
      sco_route) _cmd=$RADIO_BT_SCO_ROUTE_CMD ;;
    esac
    [ -n "$_cmd" ] || continue
    case "$_cmd" in
      *" hci0"*|*" hci0")
        [ "$_sd" = hci0 ] || { log "retargeting the vendor $_sc line from hci0 to $_sd"
                               _cmd=$(echo "$_cmd" | sed "s/ hci0/ $_sd/g"); } ;;
    esac
    log "$_sc: $_cmd"
    $_cmd >/dev/null 2>&1 || log "  $_sc returned non-zero (non-fatal)"
    _did=1
  done
  [ "$_did" = 1 ] || return 3
  return 0
}

do_sco_on() {
  caps || { log "no descriptor - cannot restore SCO setup"; return 3; }
  _d=$(hci_dev 2>/dev/null) || {
    log "no HCI device - nothing to apply SCO setup to"; return 3; }
  if ! apply_sco "$_d"; then
    log "no SCO mapping could be extracted for chipset ${RADIO_SDIO_DEVICE:-unknown} - HFP call audio will not be restored after a controller reset"
    return 3
  fi
  # Read the controller back. `hciconfig <dev>` prints `SCO MTU: 240:32` and `Voice: 0x0060`; those
  # are the two facts an HFP call depends on, and a readback is the only thing that distinguishes
  # "applied" from "the command exited 0 and the controller ignored it".
  _rb=$(timeout 5 hciconfig "$_d" 2>/dev/null | tr -s ' ' | grep -o 'SCO MTU: [0-9]*:[0-9]*')
  log "SCO setup applied to $_d (${_rb:-SCO MTU unreadable})"
  return 0
}

# =============================================================================================
# WLAN
# =============================================================================================
do_wifi_ap_on() {
  caps || { publish "$WLAN_STATE" "result=unsupported" "detail=no-descriptor"; return 3; }

  if ap_running && wlan_iface >/dev/null 2>&1; then
    _i=$(wlan_iface)
    # A running hostapd is not "the right AP". wifi_ap_on used to return here and leave whatever
    # ssid= was last written in hostapd.conf — including the app's placeholder — while the beacon
    # stayed on the name hostapd loaded at start. 0x5703 reads the file. Equinox 2026-09-22: the
    # file said "ccpa" and the beacon was ccpa-fe01, so the phone never left the vehicle hotspot.
    _want=$(box_name)
    _have=$(sed -n 's/^ssid=//p' /etc/hostapd.conf 2>/dev/null | head -1 | tr -d '\r')
    if [ "$_have" = "$_want" ]; then
      log "already converged (AP running on $_i as $_want)"
      publish "$WLAN_STATE" "result=ok" "backend=$RADIO_BACKEND" "chipset=$RADIO_SDIO_DEVICE" \
              "ap_iface=$_i" "ap_ip=$(ap_ip_of "$_i")" "wlan_mac=$(cat /sys/class/net/$_i/address 2>/dev/null)"
      return 2
    fi
    log "AP up on $_i as ssid '${_have:-empty}', box name is '$_want' — restarting so the beacon matches"
    killall hostapd 2>/dev/null
    _n=0
    while ap_running && [ "$_n" -lt 25 ]; do _n=$((_n+1)); sleep 0.1; done
  fi

  case "$RADIO_BACKEND" in
    owned)
      # The IW416 baseline's own scripts. exec keeps the process tree, signals and exit code
      # identical to calling wlan_on.sh directly, so this path is a no-op refactor for that unit.
      log "backend=owned -> /script/wlan_on.sh"
      sh /script/wlan_on.sh; _rc=$?
      _i=$(wlan_iface 2>/dev/null) || _i=""
      [ "$_rc" = 0 ] && ap_running \
        && publish "$WLAN_STATE" "result=ok" "backend=owned" "ap_iface=${_i:-wlan0}" \
                   "ap_ip=$(ap_ip_of "${_i:-wlan0}")" "wlan_mac=$(cat /sys/class/net/${_i:-wlan0}/address 2>/dev/null)" \
        || publish "$WLAN_STATE" "result=fail" "backend=owned" "detail=wlan_on.sh rc=$_rc"
      return $_rc
      ;;
    mapped)
      [ -n "$RADIO_WLAN_INSMOD" ] || {
        log "no insmod mapping could be extracted for chipset $RADIO_SDIO_DEVICE"
        publish "$WLAN_STATE" "result=unsupported" "chipset=$RADIO_SDIO_DEVICE" "detail=no-mapping"
        return 3; }
      # Stage this unit's own modules. The tarball is the unit's, extracted to tmpfs - we never
      # write to flash here (the vendor path untars overlays into / on some variants; that is
      # provisioning, not bring-up, and it does not belong in a per-session call).
      wlan_driver_up || {
        publish "$WLAN_STATE" "result=fail" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" "detail=driver-load"
        return 1; }
      # Converge on the interface appearing, discovered by enumeration.
      _n=0; while [ "$_n" -lt 100 ]; do wlan_iface >/dev/null 2>&1 && break; _n=$((_n+1)); sleep 0.1; done
      _i=$(wlan_iface 2>/dev/null) || {
        log "driver loaded but no wireless interface appeared"
        publish "$WLAN_STATE" "result=fail" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" "detail=no-iface"
        return 1; }
      log "wlan interface $_i up (mac $(cat /sys/class/net/$_i/address 2>/dev/null))"

      # The AP layer is OURS on every variant - see the header. It carries no chipset content;
      # RADIO_WLAN_IF tells it which interface to configure, defaulting to wlan0 so the IW416
      # unit's behaviour is unchanged when this variable is absent.
      #
      # DELIBERATELY /script/radio_ap_up.sh AND NOT /script/start_bluetooth_wifi.sh. Every unit
      # already ships a VENDOR file at that second path, so testing it for existence proves the
      # file is there, not that it is ours - and running the vendor's copy on a stripped box is
      # destructive: with riddleBoxCfg removed it seds an empty wpa_passphrase into
      # /etc/hostapd.conf (persistent, on flash) and defaults WLANIP to 192.168.50.2, which is
      # NCM's own address, then repoints the DHCP pool onto the management subnet. An
      # unambiguous name is the guard: presence at this path means it is the owned layer.
      [ -x /script/radio_ap_up.sh ] || {
        log "driver is up but the owned AP layer (/script/radio_ap_up.sh) is not installed"
        log "  NOT falling back to /script/start_bluetooth_wifi.sh - that is the vendor's copy and"
        log "  on a stripped box it corrupts hostapd.conf and collides with the NCM subnet"
        publish "$WLAN_STATE" "result=fail" "backend=mapped" "ap_iface=$_i" "detail=no-owned-ap-layer"
        return 1; }
      # RADIO_BOX_NAME is resolved HERE, not inside the AP layer, so the SSID and the Bluetooth
      # name provably come from one decision rather than two derivations that can disagree.
      _i=$(wlan_iface)
      ONDEMAND_WIFI=1 RADIO_WLAN_IF="$_i" RADIO_BOX_NAME="$(box_name)" \
        sh /script/radio_ap_up.sh AP 2>&1 | sed "s/^/$LOGP   /"
      _n=0; while [ "$_n" -lt 50 ]; do ap_running && break; _n=$((_n+1)); sleep 0.2; done
      if ap_running; then
        publish "$WLAN_STATE" "result=ok" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" \
                "ap_iface=$_i" "ap_ip=$(ap_ip_of "$_i")" "wlan_mac=$(cat /sys/class/net/$_i/address 2>/dev/null)"
        log "AP converged on $_i"
        return 0
      fi
      publish "$WLAN_STATE" "result=fail" "backend=mapped" "ap_iface=$_i" "detail=ap-did-not-start"
      log "AP did not start on $_i"
      return 1
      ;;
    *)
      log "NO BACKEND for wifi on this unit - wireless unavailable (wired projection unaffected)"
      publish "$WLAN_STATE" "result=unsupported" "chipset=${RADIO_SDIO_DEVICE:-unknown}" "detail=no-backend"
      return 3
      ;;
  esac
}

ap_ip_of() { ifconfig "$1" 2>/dev/null | sed -n 's/.*inet addr:\([0-9.]*\).*/\1/p' | head -1; }

do_wifi_ap_off() {
  caps || true
  # Chipset-neutral teardown. Deliberately NO module unload: whether rmmod is safe (and whether
  # it disturbs BT on a combo part) is chipset policy, and the supervisor's proven end-state for
  # BT is "attached but powered down" rather than unloaded.
  if [ "${RADIO_BACKEND:-none}" = owned ] && [ -x /script/wlan_off.sh ]; then
    log "backend=owned -> /script/wlan_off.sh"
    sh /script/wlan_off.sh; _rc=$?
    publish "$WLAN_STATE" "result=ok" "backend=owned" "detail=wlan_off rc=$_rc"
    return 0
  fi
  killall hostapd 2>/dev/null
  # Kill ONLY the AP's DHCP server. A killall udhcpd here would take down the NCM one serving
  # the management link - on a box with no UART that is the only way in, and it is exactly what
  # the vendor's close_bluetooth_wifi.sh does. Identify it by its CONFIG PATH, which is
  # unambiguous: the NCM server runs `busybox udhcpd -f /tmp/udhcpd_ncm.conf`.
  # And see it GONE, up to 3 s for its lease file: one still exiting at the next AP start was that
  # AP's DHCP server that never was (radio_ap_up.sh, ap_dhcp_stop, the one copy). Its pidfile's pid
  # is no longer killed blind: a stale pidfile can name any process.
  sh /script/radio_ap_up.sh dhcp_stop 2>&1 | sed "s/^/$LOGP   /"
  _i=$(wlan_iface 2>/dev/null) && ifconfig "$_i" down 2>/dev/null
  _n=0; while [ "$_n" -lt 25 ] && ap_running; do _n=$((_n+1)); sleep 0.2; done
  ap_running && { log "hostapd still running after teardown"; publish "$WLAN_STATE" "result=fail" "detail=ap-survived"; return 1; }
  rm -f "$WLAN_STATE"
  log "wifi AP down"
  return 0
}

# =============================================================================================
# BLUETOOTH
# =============================================================================================
# The connect timeline's bt_power (crates/box-common/src/timeline.rs): bt_on has the controller up and
# answering. For the bt_on verb only (bt_prewarm shares do_bt_on and is no connect). One append, no
# fork; a failed one is ignored. From enigy/ocbm (801074f).
bt_power_stamp() {
  [ "$VERB" = bt_on ] || return 0
  _bps_up=""
  read -r _bps_up _bps_idle 2>/dev/null </proc/uptime
  case "$_bps_up" in *.*) echo "t bt_power ${_bps_up%.*}${_bps_up#*.}0" 2>/dev/null >>/tmp/startup_marks ;; esac
  return 0
}

# =============================================================================================
# THE BLUETOOTH FIRMWARE PUSH, BOUNDED AND CHECKED. Ported from enigy/ocbm 2.7.1 (Unlicense, 440a0ad:
# e7d40c6, 7072304, 602b8c8, dae79c5, b962536, 3c1addd, 34e7230; NOTICE.md), owner 2026-11-30: "port his
# loader fix". The NXP branch pushes the chip's firmware over the UART (`fw_loader_linux`) before the
# attach. Until this it ran with no time limit and its result ignored: on enigy's truck bench of 22 Nov a
# cold boot's loader exited 255 about 4 s in, the attach went on against a chip with no firmware, and the
# adapter went silent until its power was cut. The car's adapter is this branch (`RADIO_CHIP=nxp_iw416`
# in its uploaded logs); no such failure is in them yet (checked 2026-11-29).
#
# Now: the loader under a bound (RADIO_BTFW_WAIT s, then TERM, KILL 2 s later); its verdict read from
# what it printed ("Download Complete" is a push whatever its exit code); a failed push run once more; and
# two failures with no good push earlier this boot attach nothing (no hciattach, no reset), so the app's
# next connect starts Bluetooth afresh. enigy measured the timings: a push takes 2.2 to 3.2 s; the loader
# waits 4 s for the chip's boot loader; before a chip that already runs its firmware it returns 255 after
# about 4.05 s, and the attach then works. Only a SoC restart or a power cut take the firmware away (both
# empty /tmp, and every adapter update reboots: fw_apply.sh), so a good push leaves BT_FW_PUSHED and a
# later failed one this boot lets the attach go on.
RADIO_BTFW_WAIT=${RADIO_BTFW_WAIT:-10}
case "$RADIO_BTFW_WAIT" in ''|*[!0-9]*) RADIO_BTFW_WAIT=10 ;; esac
BT_FW_PUSHED=/tmp/.radio_btfw_pushed
# A Bluetooth address in the loader's lines, masked (it prints a chip id, a file, baud rates and sizes).
MAC_MASK='s/[0-9A-Fa-f][0-9A-Fa-f]\(:[0-9A-Fa-f][0-9A-Fa-f]\)\{5\}/<addr>/g'
write_empty() { { true >"$1"; } 2>/dev/null; }

# One run of the loader. 0: pushed (BT_FW_PUSHED written), or this branch has nothing to push; 1: not, with
# the loader's code and its last lines (or that the bound stopped it) in the log. _bt_fw_runs counts runs
# for the boot line.
bt_fw_preload() {
  [ -n "$RADIO_BT_PRELOAD" ] && [ -n "${RADIO_BT_PRELOAD_CMD:-}" ] || return 0
  log "firmware preload: $RADIO_BT_PRELOAD_CMD"
  _bt_fw_runs=$((${_bt_fw_runs:-0} + 1))
  up_ms >/dev/null; _bfp_t0=$_um
  # _bfp_live, _bfp_w, _bfp_tok: the loader, its watcher and this run's own token while they run, for a
  # trapped signal to stop first (bt_fw_stop); a watcher of the run before must not act on this one's token.
  _bfp_w=""; _bfp_tok=/tmp/.radio_btfw_run.$$.$_bt_fw_runs
  write_empty "$_bfp_tok" || _bfp_tok=""
  $RADIO_BT_PRELOAD_CMD >/tmp/radio_bt_fw.log 2>&1 &
  _bfp_pid=$!; _bfp_live=$_bfp_pid
  bt_fw_watch "$_bfp_pid" "$_bfp_tok" $((RADIO_BTFW_WAIT * 1000)) "$_bfp_t0" </dev/null >/dev/null 2>&1 &
  _bfp_w=$!
  # The code and time are the loader's own, taken as it returns; the watcher is never waited for (enigy's
  # hardware test, BusyBox ash: a TERM to a watcher that had not yet reset its inherited trap was lost, and
  # waiting for it read as a stop at the bound). Its token goes at once; one that missed the kill ends at
  # its next look, signalling nothing.
  wait "$_bfp_pid"; _bfp_rc=$?; _bfp_live=""
  up_ms >/dev/null; _bfp_ms=$((_um - _bfp_t0))
  if [ -n "$_bfp_tok" ]; then rm -f "$_bfp_tok"; kill "$_bfp_w" 2>/dev/null; else kill -KILL "$_bfp_w" 2>/dev/null; fi
  _bfp_w=""
  _bfp_v=$(awk '/Download Complete/ { c = 1 } /Download Error/ { e = 1 }
    END { v = "other"; if (c) v = "complete"; if (e) v = "error"; print v }' /tmp/radio_bt_fw.log 2>/dev/null)
  if [ "$_bfp_rc" != 0 ] && [ "$_bfp_v" = complete ]; then
    log "  firmware preload exited $_bfp_rc after it said Download Complete - taken as pushed"
    _bfp_rc=0
  fi
  if [ "$_bfp_rc" = 0 ]; then
    write_empty "$BT_FW_PUSHED" || log "  the push's mark could not be written ($BT_FW_PUSHED)"
    log "  firmware pushed in $_bfp_ms ms"
    return 0
  fi
  log "  firmware preload exited $_bfp_rc after $_bfp_ms ms"
  if [ "$_bfp_ms" -ge $((RADIO_BTFW_WAIT * 1000)) ]; then
    log "  the loader had not returned after $RADIO_BTFW_WAIT s - stopped"
    return 1
  fi
  log "  the loader's last lines:"
  tail -5 /tmp/radio_bt_fw.log 2>/dev/null | cut -c1-160 | sed -e "$MAC_MASK" -e "s/^/$LOGP   /"
  return 1
}

# The loader's watcher: TERM to pid $1 once $3 ms have passed since $4 (uptime ms), KILL 2 s after that, each
# only while the token $2 is there ("": none could be written, then always). A look every 0.5 s; it ends as
# soon as the token goes, so a watcher whose own kill was lost signals no pid after that.
bt_fw_watch() {  # $1 pid, $2 token, $3 after_ms, $4 start_ms
  _bfw_at=$3; _bfw_sig=TERM
  while [ -z "$2" ] || [ -e "$2" ]; do
    up_ms >/dev/null
    if [ $((_um - $4)) -ge "$_bfw_at" ]; then
      { [ -z "$2" ] || [ -e "$2" ]; } && kill -"$_bfw_sig" "$1" 2>/dev/null
      [ "$_bfw_sig" = KILL ] && return 0
      _bfw_sig=KILL; _bfw_at=$((_bfw_at + 2000))
    fi
    sleep 0.5
  done
}

# A trapped signal (lock_take's traps) ends the wait for the loader at once, and the loader would go on
# holding the UART that the bt lock's next holder pushes to or attaches on. So before the lock goes: the
# bound's watcher stopped, the loader sent TERM (KILL 2 s later by a watcher of this stop's own) and reaped.
# Nothing when no loader runs.
bt_fw_stop() {
  [ -n "${_bfp_tok:-}" ] && rm -f "$_bfp_tok"
  [ -n "${_bfp_w:-}" ] && kill -KILL "$_bfp_w" 2>/dev/null
  _bfp_w=""
  [ -n "${_bfp_live:-}" ] || return 0
  up_ms >/dev/null; _bfs_tok=/tmp/.radio_btfw_stop.$$
  write_empty "$_bfs_tok" || _bfs_tok=""
  bt_fw_watch "$_bfp_live" "$_bfs_tok" 0 "$_um" </dev/null >/dev/null 2>&1 &
  _bfs_w=$!
  wait "$_bfp_live" 2>/dev/null
  if [ -n "$_bfs_tok" ]; then rm -f "$_bfs_tok"; else kill -KILL "$_bfs_w" 2>/dev/null; fi
  _bfp_live=""
}

# The push: the loader once, once more when it failed. 0: pushed, nothing to push, or the chip runs the
# firmware pushed earlier this boot; 1: none, and the caller attaches nothing and resets nothing.
bt_fw_push() {
  bt_fw_preload && return 0
  if [ -e "$BT_FW_PUSHED" ]; then
    log "  the chip runs the firmware pushed earlier this boot - the attach goes on"
    return 0
  fi
  log "  the firmware push failed - pushing it once more"
  bt_fw_preload && return 0
  log "  the firmware push failed twice - no attach, and no reset after it"
  publish "$BT_STATE" "result=fail" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" "detail=no-firmware"
  return 1
}

do_bt_on() {
  caps || { publish "$BT_STATE" "result=unsupported" "detail=no-descriptor"; return 3; }

  _d=$(hci_dev 2>/dev/null) || _d=""
  # Only a POWERED-UP adapter can pass the confirmation: on a DOWN one every name read fails
  # instantly with ENETDOWN, so the confirmation's 5 tries x 2 s sleeps were 8 s of pure waiting
  # before the power-up branch below, paid on every session that starts from the supervisor's
  # between-sessions state (enigy/ocbm measured bt_on at 9.5 s from DOWN vs 0.4 s for the power-up).
  if [ -n "$_d" ] && bt_powered_up "$_d" && bt_responsive_confirmed "$_d"; then
    log "BT already converged — skipping preload"
    bt_power_stamp
    publish "$BT_STATE" "result=ok" "backend=$RADIO_BACKEND" "hci_dev=$_d" \
            "bt_mac=$(cat /sys/class/bluetooth/$_d/address 2>/dev/null)"
    return 2
  fi

  # POWER IT UP BEFORE CONCLUDING IT IS WEDGED. The supervisor's deliberate teardown end state is
  # "attached but powered down" (`hciconfig <dev> down`) - chosen precisely because re-attach is
  # the wedge-prone half. But a name read on a DOWN adapter fails immediately with ENETDOWN: it
  # never reaches the chip. So the check above misses on every teardown, and the code below would
  # then run the full destructive recovery - kill the helper, rmmod the line discipline, toggle
  # the reset GPIO, re-attach - against a perfectly healthy controller, once per session cycle,
  # when a single `hciconfig up` was the entire fix. Today's testing was all cold bring-up, which
  # never exercises this path.
  if [ -n "$_d" ]; then
    if bt_powered_up "$_d"; then
      log "$_d present but not answering - trying to power it up before assuming it is wedged"
    else
      log "$_d powered down (between-sessions state) - powering it up"
    fi
    hci_rt "$_d" up 2>/dev/null
    if bt_responsive_confirmed "$_d"; then
      log "$_d was only powered down - up and responsive, no reset needed"
      bt_power_stamp
      publish "$BT_STATE" "result=ok" "backend=$RADIO_BACKEND" "hci_dev=$_d" \
              "bt_mac=$(cat /sys/class/bluetooth/$_d/address 2>/dev/null)"
      return 0
    fi
    log "$_d still unresponsive after power-up - recovery is warranted"
  fi

  # Boot prewarm must never launch the owned vendor advertising daemons. Use only
  # the unit-derived attach mapping; an unresolved mapping falls back at host_present.
  if [ "${BT_PREWARM:-0}" = 1 ]; then
    [ -n "$RADIO_BT_ATTACH_CMD" ] || { log "boot prewarm unavailable — host-present fallback"; return 3; }
    RADIO_BACKEND=mapped
  fi
  case "$RADIO_BACKEND" in
    owned)
      log "backend=owned -> /script/bt_on.sh"
      sh /script/bt_on.sh; _rc=$?
      _d=$(hci_dev 2>/dev/null) || _d=""
      if [ -n "$_d" ] && bt_responsive_confirmed "$_d"; then
        bt_power_stamp
        publish "$BT_STATE" "result=ok" "backend=owned" "hci_dev=$_d" \
                "bt_mac=$(cat /sys/class/bluetooth/$_d/address 2>/dev/null)"
        return 0
      fi
      # A failed owned-backend bring-up is the other case where the cached descriptor deserves a
      # second opinion (see caps()): arm the re-detect for the next call.
      RADIO_REDETECT=1
      export RADIO_REDETECT
      publish "$BT_STATE" "result=fail" "backend=owned" "detail=bt_on.sh rc=$_rc, not responsive"
      return 1
      ;;
    mapped)
      [ -n "$RADIO_BT_ATTACH_CMD" ] || {
        log "no attach mapping could be extracted for chipset $RADIO_SDIO_DEVICE"
        publish "$BT_STATE" "result=unsupported" "chipset=$RADIO_SDIO_DEVICE" "detail=no-mapping"
        return 3; }

      # Ordering constraint, discovered not assumed: some parts wedge if BT attaches before the
      # WLAN driver is up (the vendor encodes this as a wait loop inside its attach script, and
      # radio_detect.sh reports its presence). Honour it rather than re-deriving which chips care.
      # LOAD the WLAN driver, do not merely wait for it. The constraint these chips impose is
      # "the WLAN driver must be up before BT attaches" - on 0xc822 because attaching first can
      # make WiFi fail to start, on SD8987 because it hangs the chip outright, which is why the
      # vendor there GUARDS the attach on the interface existing rather than proceeding.
      #
      # The previous version only polled for an interface and then attached anyway, quoting the
      # vendor's own timeout behaviour. That excuse does not survive the bridge role: with
      # wifi_ap:false the supervisor never calls wifi_ap_on, so nothing ever loads the driver and
      # the poll is guaranteed to time out - we would attach, every time, into the exact ordering
      # the constraint exists to forbid, on the deployment where BT is the entire product.
      #
      # Loading the driver is not an AP: no addressing, no hostapd, nothing the bridge role
      # objects to. If it cannot be loaded we fail honestly rather than wedge the chip.
      if [ "${RADIO_BT_AFTER_WLAN:-0}" = 1 ] && ! wlan_iface >/dev/null 2>&1; then
        log "chipset requires the WLAN driver before BT attach - loading it (driver only, no AP)"
        if wlan_driver_up; then
          _n=0; while [ "$_n" -lt 120 ]; do wlan_iface >/dev/null 2>&1 && break; _n=$((_n+1)); sleep 0.1; done
        fi
        if ! wlan_iface >/dev/null 2>&1; then
          log "  WLAN interface never appeared - refusing to attach BT into a documented wedge"
          publish "$BT_STATE" "result=fail" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" \
                  "detail=wlan-required-but-unavailable"
          return 1
        fi
        log "  WLAN interface $(wlan_iface) up - BT attach may proceed"
      fi

      ko_unpack "$RADIO_BT_LDISC_KO"

      # LAST-RESORT LDISC RECOVERY. Everything above depends on the DESCRIPTOR having named the
      # module, and the descriptor lives at /tmp/radio_caps -- on a tmpfs that every power loss
      # wipes. The box is USB-powered, so unplugging it to move it between the bench and the head
      # unit IS a power loss: each move starts from an empty /tmp. `caps()` re-derives the
      # descriptor by running /script/radio_detect.sh, so if that script is absent, unreadable, or
      # its extraction yields nothing, RADIO_BT_LDISC_KO comes back EMPTY -- and this whole block
      # then no-ops. The supervisor invokes us as `sh /script/radio_hal.sh bt_on 2>&1 | tee -a
      # /tmp/box.log >/tmp/bt.log` inside a detached wrapper and never reads the exit status, so
      # the failure is completely
      # silent: OCBM, MFi and CT_SUBSCRIBE all succeed, and Bluetooth simply never exists.
      #
      # Diagnosed on hardware 2026-08-28: no hci0, no pairing, and the only visible symptom was
      # hciattach reporting "Can't set line discipline: Invalid argument" -- three steps downstream
      # of the real cause, and directly beneath a flawless firmware download.
      #
      # So: if the descriptor did not name a line discipline, find one in the tarball ourselves.
      # This is deliberately independent of radio_detect.sh -- a recovery path that depends on the
      # thing that failed is not a recovery path.
      if [ -z "$RADIO_BT_LDISC_KO" ] || [ ! -e "/tmp/$RADIO_BT_LDISC_KO" ]; then
        for _cand in /tmp/*hci_uart*.ko; do
          [ -e "$_cand" ] || continue
          RADIO_BT_LDISC_KO=${_cand##*/}
          log "descriptor named no BT line discipline - recovered $RADIO_BT_LDISC_KO from $RADIO_KO_TARBALL"
          break
        done
      fi

      if [ -n "$RADIO_BT_LDISC_KO" ] && [ -e "/tmp/$RADIO_BT_LDISC_KO" ]; then
        grep -q "^${RADIO_BT_LDISC_KO%.ko} " /proc/modules 2>/dev/null \
          || insmod "/tmp/$RADIO_BT_LDISC_KO" 2>/dev/null
      fi

      # And SAY SO if the discipline still is not registered. hciattach cannot create hci0 without
      # it, so continuing quietly here is what turned a one-line fault into a multi-hour hunt.
      if ! grep -q "^n_hci" /proc/tty/ldiscs 2>/dev/null; then
        log "FATAL: no n_hci line discipline registered (ldisc_ko='${RADIO_BT_LDISC_KO:-<unset>}',"
        log "       tarball='${RADIO_KO_TARBALL:-<unset>}'). hciattach WILL fail EINVAL and no hci0"
        log "       will appear. Check that /script/radio_detect.sh exists and that the tarball"
        log "       contains an hci_uart module."
      fi

      bt_fw_push || return 1

      # NEVER launch an attach while another helper still owns the UART. Learned on hardware:
      # a controller can sit at `UP RUNNING` and still be wedged (name read times out), so we
      # correctly decide to re-attach - but if the previous helper is alive it still holds
      # /dev/ttymxc2, and the second attach's H5 SYNC collides with the first's link state:
      #   Realtek Bluetooth WARN: OP_H5_SYNC Transmission timeout
      #   Realtek Bluetooth ERROR: Retransmission exhausts
      # which leaves the chip deader than it started. A stale helper is not a reason to skip the
      # attach - it is a reason to reclaim the port FIRST. This is the same reclaim the owned
      # attach path does with `killall hciattach` before re-attaching.
      # RECLAIM-RESET-ATTACH, retried. Three lessons, each paid for on hardware:
      #
      #  1. Never attach while another helper owns the UART. A controller can sit at `UP RUNNING`
      #     and still be wedged (name read times out), so re-attaching is right - but the stale
      #     helper still holds /dev/ttymxc2 and the new H5 SYNC collides with the old link state
      #     ("OP_H5_SYNC Transmission timeout" -> "Retransmission exhausts"), leaving the chip
      #     deader than before.
      #  2. Killing the helper is not enough: the line-discipline MODULE holds the stale H5 state.
      #     Both the vendor's reset_bluetooth() and our own reset_bt() rmmod it before the reset,
      #     and a reset without that step does not revive the chip - measured.
      #  3. The reset line is asserted HIGH then released LOW (1 -> 0). Both implementations agree;
      #     driving it the other way is a no-op that looks like a reset in the log.
      #
      # One attempt is not enough either - the owned path loops reset+attach+responsiveness, so
      # this does too. Everything here is derived from the mapping, so no chip name appears.
      _helper=${RADIO_BT_ATTACH_CMD%% *}
      _ldisc=${RADIO_BT_LDISC_KO%.ko}
      bt_reclaim_reset() {
        killall "$_helper" 2>/dev/null
        _k=0; while [ "$_k" -lt 20 ] && { pgrep -x "$_helper" >/dev/null 2>&1 || ps | grep -v grep | grep -qw "$_helper"; }; do
          _k=$((_k+1)); sleep 0.25
        done
        # ESCALATE. A helper that ignored SIGTERM still owns /dev/ttymxc2, and continuing to
        # rmmod the line discipline and re-attach underneath it recreates the very H5 collision
        # this function exists to clear. The owned bt_off path already treats -9 on the helper as
        # safe; only the CONTROLLER must never be SIGKILLed mid-bring-up, not the attach process.
        if pgrep -x "$_helper" >/dev/null 2>&1 || ps | grep -v grep | grep -qw "$_helper"; then
          log "  $_helper ignored SIGTERM - escalating to -9 before touching the line discipline"
          killall -9 "$_helper" 2>/dev/null
          _k=0; while [ "$_k" -lt 12 ] && { pgrep -x "$_helper" >/dev/null 2>&1 || ps | grep -v grep | grep -qw "$_helper"; }; do
            _k=$((_k+1)); sleep 0.25
          done
        fi
        [ -n "$_ldisc" ] && grep -q "^$_ldisc " /proc/modules 2>/dev/null && { sleep 1; rmmod "$_ldisc" 2>/dev/null; }
        if [ -e /sys/class/gpio/gpio1/value ]; then
          echo 1 > /sys/class/gpio/gpio1/value 2>/dev/null; sleep 0.2
          echo 0 > /sys/class/gpio/gpio1/value 2>/dev/null; sleep 0.5
        fi
        [ -n "$RADIO_BT_LDISC_KO" ] && [ -e "/tmp/$RADIO_BT_LDISC_KO" ] \
          && { grep -q "^$_ldisc " /proc/modules 2>/dev/null || insmod "/tmp/$RADIO_BT_LDISC_KO" 2>/dev/null; }
      }

      # Clause 1: the attach runs detached so a helper that blocks cannot hang this verb, but we
      # DO NOT return until it converges. That is the whole difference from the vendor path,
      # which forks the attach and returns immediately.
      # RADIO_BT_MAX_TRIES: the boot preload sets 1, so it never reaches the reclaim+reset below
      # (the reset line pulled and the line discipline unloaded) with the Wi-Fi driver loaded.
      _try=0; _d=""
      while [ "$_try" -lt "${RADIO_BT_MAX_TRIES:-4}" ]; do
        _try=$((_try+1))
        if [ "$_try" -gt 1 ] || pgrep -x "$_helper" >/dev/null 2>&1 || ps | grep -v grep | grep -qw "$_helper"; then
          log "reclaim+reset (attempt $_try)"; bt_reclaim_reset
          # A push after each reset, before its attach (enigy/ocbm 2.7.1): the gpio1 pulse most likely
          # leaves the firmware running (by hand on enigy's bench, 20 Nov), and then the push fails in
          # about 4 s and the attach goes on; with no firmware and no good push this boot, nothing more.
          bt_fw_push || { log "  attempt $_try attaches nothing: no firmware after its reset"; return 1; }
        fi
        log "attach attempt $_try: $RADIO_BT_ATTACH_CMD"
        setsid $RADIO_BT_ATTACH_CMD </dev/null >/tmp/radio_bt_attach.log 2>&1 &
        _n=0
        while [ "$_n" -lt 30 ]; do
          _d=$(hci_dev 2>/dev/null) && bt_responsive "$_d" && break
          _n=$((_n+1)); sleep 0.5
        done
        _d=$(hci_dev 2>/dev/null) || _d=""
        [ -n "$_d" ] && bt_responsive "$_d" && break
        log "  attempt $_try did not converge"
      done
      if [ -n "$_d" ] && bt_responsive "$_d"; then
        # Vendor SCO tuning where the mapping carried it; non-fatal. Was a HARDCODED
        # `scomtu 240:32` despite this comment -- which is the Realtek/NXP value and nobody
        # else's, and which skipped the routing command the NXP and BCM4358 branches need.
        # Now the extracted per-branch mapping, same as `sco_on`.
        apply_sco "$_d" >/dev/null 2>&1 || log "no SCO mapping for this chipset (HFP call audio unavailable)"
        bt_set_name "$_d"
        publish "$BT_STATE" "result=ok" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" "hci_dev=$_d" \
                "bt_mac=$(cat /sys/class/bluetooth/$_d/address 2>/dev/null)"
        log "BT converged: $_d responsive on attempt $_try"
        bt_power_stamp
        return 0
      fi
      log "BT attach did not converge in 60s (device ${_d:-absent}); last log:"
      # radio_bt_attach.log stays a small `>`-truncated status file: it is written by a
      # setsid-backgrounded attach daemon, and piping that daemon's own stdout would change its
      # lifecycle. Only this readback (the tail below) is universal-logged, via `tee -a`.
      tail -5 /tmp/radio_bt_attach.log 2>/dev/null | sed "s/^/$LOGP   /" | tee -a /tmp/box.log
      # A non-converging bring-up is the one case where the cached descriptor deserves a second
      # opinion: caps() no longer re-detects on the happy path, so a stale or half-written
      # /tmp/radio_caps would otherwise be trusted forever. Arm the re-detect for the NEXT call.
      RADIO_REDETECT=1
      export RADIO_REDETECT
      log "  arming RADIO_REDETECT=1 so the next bring-up re-derives the descriptor"
      publish "$BT_STATE" "result=fail" "backend=mapped" "chipset=$RADIO_SDIO_DEVICE" "detail=no-convergence"
      return 1
      ;;
    *)
      log "NO BACKEND for bt on this unit - wireless unavailable (wired projection unaffected)"
      publish "$BT_STATE" "result=unsupported" "chipset=${RADIO_SDIO_DEVICE:-unknown}" "detail=no-backend"
      return 3
      ;;
  esac
}

do_bt_prewarm() {
  # Checked under the BT lock: an early subscribe may have won the lock before
  # this detached boot job. Never reset a controller now owned by a session.
  [ "$(cat /tmp/host_present 2>/dev/null)" = 1 ] && return 2
  rm -f /tmp/.radio_bt_prewarmed
  BT_PREWARM=1
  do_bt_on
  _warm_rc=$?
  case "$_warm_rc" in
    0|2) ;;
    *) log "boot BT attach failed rc=$_warm_rc — retry on host_present"; return "$_warm_rc" ;;
  esac
  _warm_dev=$(hci_dev 2>/dev/null) || return 1
  # Initialize the kernel event mask here, not on the subscribe critical path.
  # No stock advertising daemons were started by the mapped attach path.
  hci_scan_off "$_warm_dev" || return 1
  hci_rt "$_warm_dev" down 2>/dev/null || return 1
  hci_rt "$_warm_dev" up 2>/dev/null || return 1
  hci_scan_off "$_warm_dev" || return 1
  apply_sco "$_warm_dev" >/dev/null 2>&1 || true
  bt_responsive_confirmed "$_warm_dev" || return 1
  echo "$_warm_dev" > /tmp/.radio_bt_prewarmed
  _warm_ms=$(awk '{printf "%.0f", $1 * 1000}' /proc/uptime)
  log "BT pre-warmed at boot +$_warm_ms"
  return 0
}

# THE BOOT PRELOAD (T25 step 2a, 2026-11-26; the idea from enigy/ocbm 2.7.0, Unlicense, NOTICE.md).
# start_main_service.sh starts this at the top of the boot, beside the USB gadget, instead of the
# supervisor starting bt_prewarm once the gadget is up. On the car's adapter (bench, 2026-11-26) the
# gadget is bound at 5.1 s and that prewarm ended at 12.3 s, while the app arrives about 8 to 10 s into
# the boot (the gadget, then the Allow tap) and waited for it. In order:
#   1. the stock GPIO set-up's end (/tmp/.gpio_done, from start_main_service.sh), at most 3 s: it pulses
#      the Bluetooth reset line, which must not happen under an attached controller;
#   2. the radio's SDIO card, at most 3 s: detected before it enumerates, the descriptor names no
#      device (enigy/ocbm, review D of 21 Nov 2026);
#   3. Bluetooth, the supervisor's bt_prewarm with ONE attach and no reclaim+reset. A failed attach's
#      helper is stopped (no reset, no rmmod) and the host's bt_on starts on a free UART;
#   4. once Bluetooth is up, this unit's Wi-Fi driver, no access point: the host's wifi_ap_on then
#      only starts hostapd, and wlan0 exists before btd names the controller from its address.
# THE FIRST BUILD HUNG THE ADAPTER (bench, 2026-11-26): the Wi-Fi driver loaded beside the Bluetooth
# attach, with bt_on's four tries; two boots in a row stopped answering on USB about 40 s in, inside the
# preload, and needed a power cut. The reclaim+reset under a loaded Wi-Fi driver is the step this
# kernel is recorded hanging in (docs/wireless/01_BT_AND_RADIO.md), hence steps 3 and 4 as they are.
# THE GUARD, as enigy's: a preload is bracketed on flash, and two boots in a row that never finished
# one switch it off by writing /script/radio_preload_off with "guard" in it, until it is removed. That
# file, written by hand, turns it off too. Off, or with a radio_hal.sh without this verb, the
# supervisor's own bt_prewarm runs as before. Each step goes to /script/.radio_preload.log as well,
# synced, so a boot that hangs leaves where it stopped (the next boot's preload logs it, then starts it
# afresh). One line per boot, uptime ms: [radio-boot] v1 start= gpio= sdio= caps= bt= wlan= done= rc=, and
# btfw=, the firmware loader's runs (bt_fw_push: 2 when the first push failed; - with no loader).
PRELOAD_OFF=/script/radio_preload_off
PRELOAD_MARK=/script/.radio_preload_inflight
PRELOAD_UNFINISHED=/script/.radio_preload_unfinished
PRELOAD_LOG=/script/.radio_preload.log
PRELOAD_GUARD_AFTER=2
GPIO_DONE=/tmp/.gpio_done
up_ms() { read -r _um _umi </proc/uptime; _um="${_um%.*}${_um#*.}0"; echo "${_um#0}"; }
plog() { echo "$(up_ms) $*" >> "$PRELOAD_LOG"; sync; }
sdio_seen() { for _sd in /sys/bus/sdio/devices/*/device; do [ -e "$_sd" ] && return 0; done; return 1; }
bt_helper_stop() {
  _h=${RADIO_BT_ATTACH_CMD%% *}; [ -n "$_h" ] || return 0
  killall "$_h" 2>/dev/null
  _k=0; while [ "$_k" -lt 20 ] && pgrep -x "$_h" >/dev/null 2>&1; do _k=$((_k + 1)); sleep 0.1; done
  pgrep -x "$_h" >/dev/null 2>&1 && killall -9 "$_h" 2>/dev/null
  return 0
}
do_boot_preload() {
  _b0=$(up_ms)
  touch /tmp/.radio_bt_prewarm_started   # the supervisor's own prewarm stands down
  if [ -e "$PRELOAD_OFF" ]; then
    log "boot preload off ($(head -1 "$PRELOAD_OFF" 2>/dev/null)); rm $PRELOAD_OFF to turn it on"
    rm -f /tmp/.radio_bt_prewarm_started; return 3
  fi
  if [ -e "$PRELOAD_MARK" ]; then
    _pn=$(cat "$PRELOAD_UNFINISHED" 2>/dev/null); case "$_pn" in ''|*[!0-9]*) _pn=0 ;; esac
    _pn=$((_pn + 1)); rm -f "$PRELOAD_MARK"
    log "boot preload: the last boot's stopped after: $(tail -1 "$PRELOAD_LOG" 2>/dev/null)"
    if [ "$_pn" -ge "$PRELOAD_GUARD_AFTER" ]; then
      echo "guard: $_pn boots in a row never finished the boot preload" > "$PRELOAD_OFF"; rm -f "$PRELOAD_UNFINISHED"; sync
      log "boot preload: $_pn boots in a row never finished it - switched OFF (rm $PRELOAD_OFF to turn it on)"
      rm -f /tmp/.radio_bt_prewarm_started; return 1
    fi
    echo "$_pn" > "$PRELOAD_UNFINISHED"; sync
    log "boot preload: the last boot's never finished ($_pn of $PRELOAD_GUARD_AFTER in a row before it is switched off)"
  fi
  : > "$PRELOAD_LOG"; touch "$PRELOAD_MARK"; plog start
  _bg=-; _n=0
  while [ ! -e "$GPIO_DONE" ] && [ "$_n" -lt 60 ]; do _n=$((_n + 1)); sleep 0.05; done
  [ -e "$GPIO_DONE" ] && _bg=$(up_ms) || log "boot preload: no end mark from the GPIO set-up in 3 s - going on"
  _bs=-; _n=0
  while ! sdio_seen && [ "$_n" -lt 30 ]; do _n=$((_n + 1)); sleep 0.1; done
  sdio_seen && _bs=$(up_ms) || log "boot preload: no SDIO card in 3 s - the descriptor may name no device"
  plog "gpio=$_bg sdio=$_bs"
  _bc=- _bb=- _bw=- _br=3
  # The Wi-Fi lock from here until the driver is in: a host that arrives meanwhile (5.9 s into the
  # boot on the bench, 2026-11-26) waits in its wifi_ap_on instead of loading the driver beside this
  # Bluetooth attach. Its access point is needed only at the Wi-Fi handoff, seconds after the page.
  _wl=0; lock_take wlan && _wl=1
  if caps; then
    _bc=$(up_ms); plog "caps backend=$RADIO_BACKEND bt_after_wlan=${RADIO_BT_AFTER_WLAN:-0}"
    if lock_take bt; then
      RADIO_BT_MAX_TRIES=1; do_bt_prewarm; _br=$?; unset RADIO_BT_MAX_TRIES
      if [ "$_br" = 0 ]; then
        _bb=$(up_ms)
      elif [ "$_br" != 2 ]; then
        bt_helper_stop; log "boot preload: Bluetooth did not come up in one attach; its helper stopped, the host's bt_on starts afresh"
      fi
      lock_drop bt
    else
      _br=1
    fi
    plog "bt rc=$_br"
    if [ "$_wl" = 1 ] && { [ "$_br" = 0 ] || [ "$_br" = 2 ]; } && [ "$RADIO_BACKEND" = mapped ] && [ -n "$RADIO_WLAN_INSMOD" ]; then
      plog "wlan load"
      if wlan_driver_up; then
        _n=0; while [ "$_n" -lt 100 ]; do wlan_iface >/dev/null 2>&1 && break; _n=$((_n + 1)); sleep 0.05; done
        wlan_iface >/dev/null 2>&1 && _bw=$(up_ms)
        # The name's suffix, read here before any access point: with hostapd up, wlan0 reported another
        # address (bench, 2026-11-26: CarLink-ff01 for 13d0). iap2-core's KEPT_SUFFIX reads this file.
        if [ ! -s /etc/ocbm/name_suffix ] && [ -r /sys/class/net/wlan0/address ] && [ -d /etc/ocbm ]; then
          _ns=$(tr -cd '0-9a-fA-F' </sys/class/net/wlan0/address | tr 'A-F' 'a-f' | sed 's/.*\(....\)$/\1/')
          case "$_ns" in [0-9a-f][0-9a-f][0-9a-f][0-9a-f])
            echo "$_ns" > /etc/ocbm/name_suffix.new && mv -f /etc/ocbm/name_suffix.new /etc/ocbm/name_suffix && plog "name suffix kept" ;;
          esac
        fi
      fi
      plog "wlan=$_bw"
    fi
  fi
  [ "$_wl" = 1 ] && rm -rf /tmp/.radio_lock_wlan
  trap - EXIT INT TERM HUP
  rm -f "$PRELOAD_MARK" "$PRELOAD_UNFINISHED"; plog done
  echo "[radio-boot] v1 start=$_b0 gpio=$_bg sdio=$_bs caps=$_bc bt=$_bb wlan=$_bw done=$(up_ms) rc=$_br btfw=${_bt_fw_runs:--}" >> /tmp/box.log
  return "$_br"
}

do_bt_off() {
  rm -f /tmp/.radio_bt_prewarmed
  # End state: powered down but STILL ATTACHED. Never rmmod the line discipline and never -9 the
  # attach helper - re-attach is the wedge-prone half, which is why the supervisor stops at
  # `hciconfig down` rather than calling bt_off.sh.
  _d=$(hci_dev 2>/dev/null) || { rm -f "$BT_STATE"; return 0; }
  hci_scan_off "$_d"
  hci_drop_acls "$_d"
  hci_rt "$_d" down 2>/dev/null
  rm -f "$BT_STATE"
  log "BT $_d powered down (attach left in place)"
  return 0
}

# =============================================================================================
case "$VERB" in
  probe)
    caps || exit 3
    echo "chipset=$RADIO_SDIO_DEVICE vendor=$RADIO_SDIO_VENDOR chip=$RADIO_CHIP backend=$RADIO_BACKEND wireless=$RADIO_WIRELESS"
    echo "wlan_insmod=\"$RADIO_WLAN_INSMOD\" bt_attach=\"$RADIO_BT_ATTACH_CMD\" bt_after_wlan=$RADIO_BT_AFTER_WLAN"
    [ "$RADIO_WIRELESS" = yes ] && exit 0 || exit 3 ;;
  status)
    caps || exit 3
    _i=$(wlan_iface 2>/dev/null) || _i=""
    _d=$(hci_dev 2>/dev/null)    || _d=""
    # Three-valued per radio: absent (no driver) / down / up. A cold box is "absent", which is
    # normal on this platform - radios load on demand - and must never read as failure.
    echo "wlan=$([ -z "$_i" ] && echo absent || { ap_running && echo up || echo down; }) iface=${_i:-none}"
    echo "bt=$([ -z "$_d" ] && echo absent || { bt_responsive_confirmed "$_d" && echo up || echo down; }) hci=${_d:-none}"
    [ -f "$WLAN_STATE" ] && sed 's/^/wlan_state: /' "$WLAN_STATE"
    [ -f "$BT_STATE" ]   && sed 's/^/bt_state:   /' "$BT_STATE"
    exit 0 ;;
  wifi_ap_on)  lock_take wlan || exit 1; do_wifi_ap_on;  _r=$?; lock_drop wlan; exit $_r ;;
  wifi_ap_off) lock_take wlan || exit 1; do_wifi_ap_off; _r=$?; lock_drop wlan; exit $_r ;;
  bt_prewarm)  lock_take bt   || exit 1; do_bt_prewarm;  _r=$?; lock_drop bt;   exit $_r ;;
  # Takes its own locks: the Wi-Fi driver's beside Bluetooth's.
  boot_preload) do_boot_preload; exit $? ;;
  bt_on)       lock_take bt   || exit 1; do_bt_on;       _r=$?; lock_drop bt;   exit $_r ;;
  bt_off)      lock_take bt   || exit 1; do_bt_off;      _r=$?; lock_drop bt;   exit $_r ;;
  # Best-effort and idempotent: the daemon calls it after every bring-up DOWN->UP, and a unit
  # whose branch carries no SCO mapping must report that (3) rather than fail the caller.
  sco_on)      lock_take bt   || exit 1; do_sco_on;      _r=$?; lock_drop bt;   exit $_r ;;
  *) echo "$LOGP usage: radio_hal.sh probe|status|wifi_ap_on|wifi_ap_off|bt_prewarm|boot_preload|bt_on|bt_off|sco_on" >&2; exit 64 ;;
esac
