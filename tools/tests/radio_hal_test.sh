#!/bin/sh
# Tests for radio_hal.sh and the supervisor's radio start that need no radio.
#   sh tools/tests/radio_hal_test.sh
set -u
HERE="$(cd "$(dirname "$0")/../.." && pwd)"
F="$HERE/ccpa/rootfs/script/radio_hal.sh"
S="$HERE/tools/session_supervisor.sh"
fails=0
is() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got '$2' want '$3'"; fails=$((fails+1)); fi; }
# The connect timeline's bt_power: bt_on stamps it on whichever path brought Bluetooth up. The bench
# run of 2026-11-21 printed bt_power=- because the already-up and owned-backend paths did not stamp.
n_ok=$(sed -n '/^do_bt_on() {/,/^}/p' "$F" | grep -c 'publish "$BT_STATE" "result=ok"')
n_st=$(sed -n '/^do_bt_on() {/,/^}/p' "$F" | grep -c '^ *bt_power_stamp$')
is "every bt_on success stamps bt_power ($n_ok of them)" "$n_st" "$n_ok"
T=$(mktemp -d)
eval "$(sed -n '/^bt_power_stamp() {/,/^}/p' "$F" | sed "s#/tmp/#$T/#g")"
VERB=bt_prewarm bt_power_stamp
is "a prewarm stamps nothing" "$(cat "$T/startup_marks" 2>/dev/null)" ""
VERB=bt_on bt_power_stamp
is "bt_on stamps one line in milliseconds" "$(sed 's/[0-9]\{3,\}$/MS/' "$T/startup_marks")" "t bt_power MS"
rm -rf "$T"
# The Wi-Fi link to the car's hotspot (T15) was removed on 2026-11-25: in the car it made every start
# wait up to 15 s for the hotspot before Bluetooth, and its join was always a start behind the
# hotspot's channel. Nothing may still join, wait for or pin a channel to it.
is "radio_hal has no client for the car's hotspot" "$(grep -c -E 'uplink|sta_keep|wpa_supplicant' "$F")" 0
is "the access point takes no channel from a client link" "$(grep -c RADIO_AP_CHANNEL "$HERE/ccpa/rootfs/script/radio_ap_up.sh")" 0
is "the supervisor neither waits for the hotspot nor starts a keeper" "$(grep -c -E 'grep -q .*sta_uplink|sta_keep|_wifi_pid|radio_uplink' "$S")" 0
# Its files hold the hotspot's passphrase and the link key: the supervisor removes them, once, and says so.
T=$(mktemp -d)
mkdir -p "$T/script" "$T/etc/ocbm" "$T/tmp"
echo 'psk=secret' > "$T/script/sta_uplink.conf"; echo key > "$T/etc/ocbm/wifi_link"; echo keep > "$T/script/other.conf"
loop=$(sed -n '/^for _old in /,/^done/p' "$S" | sed "s#/script/#$T/script/#g; s#/etc/ocbm/#$T/etc/ocbm/#g; s#/tmp/box.log#$T/tmp/box.log#")
eval "$loop"; eval "$loop"
is "the passphrase file is gone" "$([ -e "$T/script/sta_uplink.conf" ] && echo there || echo gone)" gone
is "the link key is gone" "$([ -e "$T/etc/ocbm/wifi_link" ] && echo there || echo gone)" gone
is "nothing else is touched" "$(cat "$T/script/other.conf")" keep
is "each removal is logged once, by path only" "$(grep -c 'removed .* (the retired Wi-Fi link)' "$T/tmp/box.log")" 2
is "the log never carries a file's contents" "$(grep -c secret "$T/tmp/box.log")" 0
rm -rf "$T"
# The driver modules reach /tmp whole (bench, 2026-11-26: wifi_ap_on loaded an mlan.ko that bt_on's untar
# was still writing, "invalid module format", and the phone had no access point).
is "nothing untars straight into /tmp" "$(grep -c -E 'tar -x.* -C /tmp( |$)' "$F")" 0
T=$(mktemp -d)
mkdir "$T/src"; head -c 4096 /dev/zero > "$T/src/mlan.ko"; echo ldisc > "$T/src/hci_uart.ko"
RADIO_KO_TARBALL="$T/ko.tar.gz"; tar -czf "$RADIO_KO_TARBALL" -C "$T/src" mlan.ko hci_uart.ko
eval "$(sed -n '/^ko_unpack() {/,/^}/p' "$F" | sed "s#/tmp/#$T/#g; s#/tmp\([ \"]\)#$T\1#g")"
seen=""
tar() { for _a; do [ "$_prev" = -C ] && seen="$seen $_a $(ls "$T" | grep -c '\.ko$')"; _prev=$_a; done; command tar "$@"; }
_prev=""; ko_unpack mlan.ko; r=$?
unset -f tar
is "ko_unpack says the module is there" "$r" 0
is "the untar writes into a directory of its own, with no module in /tmp yet" "$(echo "$seen" | awk '{print ($1 != "'"$T"'" ? "own" : "tmp"), $2}')" "own 0"
is "every module arrives whole" "$(wc -c < "$T/mlan.ko" | tr -d ' ') $(cat "$T/hci_uart.ko")" "4096 ldisc"
is "its directory is gone" "$(ls -A "$T" | grep -c '^\.ko_unpack')" 0
rm "$T/hci_uart.ko"; ko_unpack hci_uart.ko
is "a module still missing is unpacked again" "$(cat "$T/hci_uart.ko")" ldisc
rm -rf "$T"
# THE BOOT PRELOAD (T25 step 2a, 2026-11-26). Its first build loaded the Wi-Fi driver beside the Bluetooth
# attach with bt_on's four tries, and two boots in a row hung the adapter inside it.
P=$(sed -n '/^do_boot_preload() {/,/^}/p' "$F")
is "the preload gives Bluetooth one attach, so no reclaim+reset" "$(echo "$P" | grep -c 'RADIO_BT_MAX_TRIES=1; do_bt_prewarm')" 1
is "bt_on's tries honour that limit" "$(grep -c 'while \[ "$_try" -lt "${RADIO_BT_MAX_TRIES:-4}" \]' "$F")" 1
is "the Wi-Fi driver loads only after the Bluetooth attach" "$(echo "$P" | awk '/do_bt_prewarm/{b=NR} /wlan_driver_up/{w=NR} END{print (b && w > b) ? "after" : "not after"}')" after
is "the preload holds the Wi-Fi lock before it touches Bluetooth" "$(echo "$P" | awk '/lock_take wlan/{w=NR} /lock_take bt/{b=NR} END{print (w && w < b) ? "first" : "not first"}')" first
T=$(mktemp -d); mkdir -p "$T/script" "$T/tmp"
pre() { sed -n '/^PRELOAD_OFF=/,/^do_bt_off() {/p' "$F" | sed '$d' | sed "s#/tmp/#$T/tmp/#g; s#/script/#$T/script/#g"; }
eval "$(pre)"
log() { echo "$*" >> "$T/log"; }; caps() { return 1; }; sync() { :; }; lock_take() { return 0; }; lock_drop() { :; }
: > "$T/tmp/.gpio_done"; sdio_seen() { return 0; }
do_boot_preload; r=$?
is "a preload that ends leaves no in-flight mark" "$r $([ -e "$T/script/.radio_preload_inflight" ] && echo marked || echo clear)" "3 clear"
is "it writes its boot line" "$(grep -c '^\[radio-boot\] v1 start=' "$T/tmp/box.log")" 1
: > "$T/script/.radio_preload_inflight"
do_boot_preload
is "one unfinished boot is counted, not yet switched off" "$(grep -c '(1 of 2 in a row' "$T/log") $([ -e "$T/script/radio_preload_off" ] && echo off || echo on)" "1 on"
is "a preload that then finishes clears the count" "$([ -e "$T/script/.radio_preload_unfinished" ] && echo kept || echo cleared)" cleared
: > "$T/script/.radio_preload_inflight"; echo 1 > "$T/script/.radio_preload_unfinished"
do_boot_preload; r=$?
is "two in a row switch it off, with guard in the file" "$r $(cut -c1-6 "$T/script/radio_preload_off")" "1 guard:"
is "switched off, the supervisor's prewarm is left to run" "$([ -e "$T/tmp/.radio_bt_prewarm_started" ] && echo blocked || echo free)" free
do_boot_preload; r=$?
is "off stays off, and says how to turn it on" "$r $(tail -1 "$T/log" | grep -c 'rm .*radio_preload_off to turn it on')" "3 1"
rm -rf "$T"
# THE FIRMWARE PUSH, BOUNDED AND CHECKED (enigy/ocbm 2.7.1, ported 2026-11-30). A loader that failed was
# ignored and the attach went on against a chip with no firmware (enigy's bench, 22 Nov: a silent adapter).
D=$(sed -n '/^do_bt_on() {/,/^}/p' "$F")
is "bt_on pushes the firmware with the bounded push, before any attach" "$(echo "$D" | awk '/bt_fw_push \|\| return 1/ && !p{p=NR} /setsid \$RADIO_BT_ATTACH_CMD/ && !a{a=NR} END{print (p && p < a) ? "before" : "not before"}')" before
is "no loader runs unbounded any more" "$(grep -c '^ *\$RADIO_BT_PRELOAD_CMD >/dev/null' "$F")" 0
is "each reclaim+reset is followed by a push before its attach" "$(echo "$D" | grep -A4 'log "reclaim+reset (attempt $_try)"; bt_reclaim_reset' | grep -c 'bt_fw_push ||')" 1
is "both lock traps stop a loader in flight before the lock goes" "$(sed -n '/^lock_take() {/,/^}/p' "$F" | grep -c "^  trap '.*bt_fw_stop; rm -rf")" 2
T=$(mktemp -d); mkdir -p "$T/tmp"
fw() { sed -n '/^RADIO_BTFW_WAIT=/,/^do_bt_on() {/p' "$F" | sed '$d' | sed "s#/tmp/#$T/tmp/#g"; }
eval "$(grep '^up_ms() ' "$F")"
eval "$(fw)"
LOGP="[radio_hal]"; log() { echo "$*" >> "$T/log"; }
publish() { shift; echo "$*" > "$T/published"; }
# The stub loader: FW_SEQ lists each run's behaviour in turn (ok, fail, odd: "Download Complete" then exit 3,
# hang: deaf to TERM). Its pid goes to $T/loader.pid.
cat > "$T/loader" <<'STUB'
#!/bin/sh
n=$(cat "$FW_DIR/runs" 2>/dev/null || echo 0); n=$((n + 1)); echo "$n" > "$FW_DIR/runs"
echo $$ > "$FW_DIR/loader.pid"
set -- $FW_SEQ; shift $((n - 1)) 2>/dev/null; m=${1:-ok}
case "$m" in
  ok)   echo "Download Complete"; exit 0 ;;
  odd)  echo "Download Complete"; exit 3 ;;
  fail) echo "chip at AA:BB:CC:DD:EE:FF no answer"; echo "Download Error"; exit 255 ;;
  hang) trap '' TERM; while :; do sleep 0.2; done ;;
esac
STUB
chmod +x "$T/loader"
export FW_DIR="$T"
RADIO_BT_PRELOAD=1; RADIO_BT_PRELOAD_CMD="$T/loader"; RADIO_SDIO_DEVICE=0x9159; BT_STATE="$T/bt_state"
fresh() { rm -f "$T/runs" "$T/log" "$T/published" "$T/tmp/.radio_btfw_pushed"; _bt_fw_runs=0; FW_SEQ="$*"; export FW_SEQ; }
fresh ok; bt_fw_push >>"$T/log"; r=$?
is "a good push: pushed at once, marked" "$r $(cat "$T/runs") $([ -e "$T/tmp/.radio_btfw_pushed" ] && echo marked)" "0 1 marked"
fresh fail ok; bt_fw_push >>"$T/log"; r=$?
is "a push that fails once is pushed again and goes on" "$r $_bt_fw_runs" "0 2"
fresh fail fail; bt_fw_push >>"$T/log"; r=$?
is "two failures with no push this boot: no attach" "$r $_bt_fw_runs $(cat "$T/published")" "1 2 result=fail backend=mapped chipset=0x9159 detail=no-firmware"
is "the failure's lines are logged with the address masked" "$(grep -c '<addr> no answer' "$T/log") $(grep -c 'EE:FF' "$T/log")" "2 0"
fresh fail; : > "$T/tmp/.radio_btfw_pushed"; bt_fw_push >>"$T/log"; r=$?
is "a failure after a good push this boot: the chip runs it, the attach goes on, no second run" "$r $(cat "$T/runs")" "0 1"
fresh odd; bt_fw_push >>"$T/log"; r=$?
is "Download Complete stands over a non-zero code" "$r $(cat "$T/runs") $(grep -c 'exited 3 after it said Download Complete' "$T/log")" "0 1 1"
fresh hang hang; RADIO_BTFW_WAIT=1; t0=$(date +%s); bt_fw_push >>"$T/log" 2>&1; r=$?; t1=$(date +%s); RADIO_BTFW_WAIT=10
sleep 0.3
is "a loader deaf to TERM is killed at the bound, twice, then no attach" "$r $_bt_fw_runs $(grep -c 'had not returned after 1 s - stopped' "$T/log")" "1 2 2"
is "it is gone afterwards" "$(kill -0 "$(cat "$T/loader.pid")" 2>/dev/null && echo alive || echo gone)" gone
is "each stop came within the bound and its KILL (under 8 s for both)" "$([ $((t1 - t0)) -lt 8 ] && echo yes || echo "no: $((t1 - t0)) s")" yes
is "no watcher or token is left behind" "$(ls -A "$T/tmp" | grep -c '^\.radio_btfw_run')" 0
# A TERM to the bring-up while the loader runs: the loader is stopped before the bt lock goes.
fresh hang
( eval "$(sed -n '/^lock_take() {/,/^}/p' "$F" | sed "s#/tmp/#$T/tmp/#g")"; lock_take bt; bt_fw_preload ) 2>/dev/null &
bg=$!
n=0; while [ ! -e "$T/loader.pid" ] && [ "$n" -lt 50 ]; do n=$((n + 1)); sleep 0.1; done
sleep 0.3; kill -TERM "$bg"; wait "$bg"; r=$?
is "a TERM ends the bring-up with 143 and lets the lock go" "$r $([ -d "$T/tmp/.radio_lock_bt" ] && echo held || echo free)" "143 free"
is "the loader went before the lock did" "$(kill -0 "$(cat "$T/loader.pid")" 2>/dev/null && echo alive || echo gone)" gone
unset FW_DIR FW_SEQ
rm -rf "$T"
M="$HERE/ccpa/rootfs/script/start_main_service.sh"
is "the boot starts the GPIO set-up and the preload before the gadget" "$(awk '/^#/{next} /init_gpio.sh/ && !g{g=NR} /radio_hal.sh boot_preload/ && !p{p=NR} /ocbm_boot.sh/ && !o{o=NR} END{print (g < p && p < o) ? "in order" : "out of order"}' "$M")" "in order"
is "the hardware watchdog is fed before anything that could hang the boot" "$(awk '/^#/{next} /watchdog -T 60 -t 5 \/dev\/watchdog/ && !w{w=NR} /init_gpio.sh/ && !g{g=NR} END{print (w && w < g) ? "first" : "not first"}' "$M")" first
is "a kernel panic reboots" "$(grep -c '^echo 10 > /proc/sys/kernel/panic' "$M")" 1
is "the watchdog has an off switch" "$(grep -c '\[ -e /script/watchdog_off \]' "$M")" 1
is "it marks the GPIO set-up's end" "$(grep -c ': > /tmp/.gpio_done' "$M")" 1
is "no preload in NCM mode" "$(grep 'boot_preload' "$M" | grep -c 'ncm_only.*ncm_wifi')" 1
is "the supervisor's startup clean-up runs only on a respawn" "$(grep -c 'if \[ -e /tmp/.sup_started \] && ' "$S")" 1
is "the supervisor's look for the host is no longer a whole second" "$(grep -c 'case "$_fp" in 0|1) \[ "$_fp" != "$p" \] && break' "$S")" 1
# A HOSTAPD BY ITS OWN NAME (enigy/ocbm 8d8adf0, ported 2026-12-13). ap_running fell back to
# `ps | grep -w hostapd`, which any process naming hostapd passes: enigy's cold boot of 2026-11-29 took
# a `pidof hostapd` beside the start for the AP, wifi_ap_on said "already converged", and none came up.
eval "$(grep '^ap_running() ' "$F")"
ps() { printf '%s\n' "  PID USER       VSZ STAT COMMAND" "4321 root      1280 S    pidof hostapd" \
  "4322 root      1280 S    cp /etc/hostapd.conf /etc/hostapd.conf.stock"; }
pgrep() { return 1; }
pidof() { [ "$1" = hostapd ] && [ -n "$HAPD" ] && echo "$HAPD"; }
HAPD=""; is "no hostapd, with processes beside it that name one: not running" "$(ap_running && echo running || echo not)" not
HAPD=812; is "a hostapd by its own name: running" "$(ap_running && echo running || echo not)" running
unset -f ps pgrep pidof
is "no radio script asks ps for hostapd" \
  "$(cat "$F" "$HERE/ccpa/rootfs/script/radio_ap_up.sh" | grep -v '^ *#' | grep -c 'grep -qw hostapd')" 0
is "the supervisor asks for hostapd by its name, never by a command line" \
  "$(grep -v '^ *#' "$S" | grep -c 'pgrep -f "\[h\]ostapd"') $(sed -n '/^wireless_stack_up() {/,/^}/p' "$S" | grep -c 'pgrep -x hostapd')" "0 1"
[ "$fails" -eq 0 ] && echo "radio_hal: all passed" || { echo "radio_hal: $fails failed"; exit 1; }
