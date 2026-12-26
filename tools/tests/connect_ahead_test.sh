#!/bin/sh
# connect_ahead_test.sh — the supervisor's connect ahead of the app (T25 step 2b): when it starts, when
# it gives up, and what the app's arrival does to it. Runs the functions out of session_supervisor.sh
# itself, with the radios stubbed.
set -u
REPO=$(cd "$(dirname "$0")/../.." && pwd)
SUP=$REPO/tools/session_supervisor.sh
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fails=0
ok() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: want '$3', got '$2'"; fails=$((fails + 1)); fi; }

WIRELESS_CFG=$T/cfg AHEAD_FILE=$T/ahead AHEAD_ON=$T/on AHEAD_TRIED=$T/tried BT_READY=$T/bt HOSTAPD_CONF=$T/hostapd.conf WLAN_LOG=$T/wlan.log
fn() { sed -n "/^$1() {/,/^}/p" "$SUP"; }
one() { grep -E "^$1\(\) \{.*\}$" "$SUP"; }
for f in pairing_interactive pairing_mode cfg_value; do eval "$(fn $f)"; done
for f in wireless_enabled wifi_ap_enabled; do eval "$(one $f)"; done
eval "$(sed -n '/^# --- Connecting ahead of the app/,/^wireless_up() {/p' "$SUP" | sed '$d')"

UP=0 CABLE=0 RUNS=0 CALLS=$T/calls
now() { echo "$UP"; }
wired_iphone_on_usb() { [ "$CABLE" = 1 ]; }
wireless_launch() { echo "launch $*" >> "$CALLS"; }
wireless_down() { echo "down $*" >> "$CALLS"; ahead=done; rm -f "$AHEAD_ON"; }
wireless_running() { [ "$RUNS" = 1 ]; }
sync() { :; }
boot() { rm -f "$T"/on "$T"/tried "$T"/bt "$CALLS"; ahead=idle; CABLE=0; }
calls() { cat "$CALLS" 2>/dev/null; }
app() { printf 'name: "x"\nwireless: %s\npairing: %s\nwifi_ap: true\nwifi_ssid: ccpa\nwifi_pass: %s\nwifi_channel: 149\n%s\n' "$1" "$2" "$3" "$4" > "$WIRELESS_CFG"; }
printf 'channel=149\nssid=ccpa-0000\nwpa_passphrase=secret pass\n' > "$HOSTAPD_CONF"

# The app's choice, kept for the next start.
app true just_works "secret pass" "connect_ahead: 60"; ahead_keep >/dev/null
ok "the app's limit and pairing are kept" "$(cat "$AHEAD_FILE")" "limit=60 pairing=just_works interactive=0"
rm -f "$WIRELESS_CFG"; ahead_keep
ok "no config says nothing: the choice stays" "$(cat "$AHEAD_FILE")" "limit=60 pairing=just_works interactive=0"
for off in "connect_ahead: 0" "" "connect_ahead: soon"; do
  echo "limit=60 pairing=just_works interactive=0" > "$AHEAD_FILE"
  app true just_works p "$off"; ahead_keep >/dev/null
  ok "'$off' turns it off" "$(cat "$AHEAD_FILE" 2>/dev/null)" ""
done
echo "limit=60 pairing=just_works interactive=0" > "$AHEAD_FILE"
app false just_works p "connect_ahead: 60"; ahead_keep >/dev/null
ok "wireless off turns it off" "$(cat "$AHEAD_FILE" 2>/dev/null)" ""

# Starting.
boot; UP=9; : > "$BT_READY"; ahead_tick
ok "without the app's choice nothing starts" "$(calls)$ahead" "done"
echo "limit=60 pairing=numeric interactive=1" > "$AHEAD_FILE"
boot; UP=8; ahead_tick
ok "it waits for the preload's Bluetooth" "$(calls)$ahead" "idle"
UP=9; : > "$BT_READY"; ahead_tick >/dev/null
ok "then starts, once, as the app last asked" "$(calls)|$ahead" "launch numeric 1 1 0|on"
ok "and says so to ocbmd" "$([ -e "$AHEAD_ON" ] && echo yes)" "yes"
UP=59; ahead_tick
ok "inside the limit it holds" "$(calls | wc -l | tr -d ' ')$ahead" "1on"
UP=60; ahead_tick
ok "at the limit it lets the phone go" "$(calls | tail -1)|$ahead" "down no app within 60s of power-on|done"
ahead=idle; UP=61; : > "$BT_READY"; ahead_tick
ok "a respawned supervisor does not try again" "$(calls | wc -l | tr -d ' ')$ahead" "2done"
boot; UP=70; : > "$BT_READY"; ahead_tick
ok "Bluetooth ready only past the limit: not at all" "$(calls)$ahead" "done"
boot; UP=9; CABLE=1; : > "$BT_READY"; ahead_tick
ok "an iPhone on the cable keeps the radios quiet" "$(calls)$ahead" "done"

# The app's arrival.
boot; UP=9; : > "$BT_READY"; ahead_tick >/dev/null
wireless_started; ok "a stack launched this second counts, though pgrep has not seen it" "$?" 0
UP=13; wireless_started; ok "one that never showed up does not" "$?" 1
RUNS=1; wireless_started; ok "a running one always does" "$?" 0
RUNS=0; ahead=done; UP=9; wireless_started; ok "without a start ahead only a running one does" "$?" 1
echo "limit=60 pairing=just_works interactive=0" > "$AHEAD_FILE"
app true just_works "secret pass" "connect_ahead: 60"; ahead_fits; ok "the same settings: taken over" "$?" 0
app true just_works "secret pass" "connect_ahead: 0"; ahead_fits; ok "turning it off does not cut this one" "$?" 0
app true just_works "another" "connect_ahead: 60"; ahead_fits; ok "another passphrase: the phone has not heard one yet" "$?" 0
app true numeric "secret pass" "connect_ahead: 60"; ahead_fits; ok "another pairing mode: begun again" "$?" 1

# Taking over: the access point is left alone, unless the app has other settings for it.
apply_host_wifi_creds() { echo creds >> "$CALLS"; }
setsid() { echo "$*" >> "$CALLS"; }
for pass in "secret pass" "another"; do
  boot; ahead=on; app true just_works "$pass" "connect_ahead: 60"; ahead_take_over >/dev/null; wait
  want=""; [ "$pass" = another ] && want="creds sh -c sh /script/radio_hal.sh wifi_ap_off; sh /script/radio_hal.sh wifi_ap_on"
  ok "taken over with '$pass'" "$(calls | tr '\n' ' ' | sed 's/ $//')|$ahead" "$want|done"
done

[ "$fails" -eq 0 ] || { echo "$fails failed"; exit 1; }
echo "connect_ahead: all passed"
