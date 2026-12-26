#!/bin/sh
# run_tests.sh — the ACTUAL test suite.
#
# `cargo test` and `cargo test --workspace` at the repo root do NOT run most of this project's tests:
# `crates/vendor/{iap2-core,receiver,rtsp,pairing,mfi,mfi-i2c-local,metadata,eld-codec}` are all in
# the root Cargo.toml `exclude` list, so they build as path dependencies only. That meant ~130 tests
# could be added, or silently broken, without anything noticing.
#
# `receiver` is run with --no-default-features: the default set pulls `eld-codec`, whose build script
# needs a cross-built libfdk-aac that is not present on a plain host checkout.
set -e
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$PATH"

fail=0
run() {
  echo "=== $1"
  shift
  "$@" || fail=1
}

run "iap2-core"  cargo test -p carplay-iap2-core --quiet
run "receiver"   cargo test --manifest-path crates/vendor/receiver/Cargo.toml --no-default-features --quiet
# ...and again in the BOX configuration. `local-mfi` (direct /dev/i2c-1 chip access) became an
# OPTIONAL feature on 2026-08-27 so the Android head-unit app can leave it off and install a remote
# signer instead. That split means the two configurations compile DIFFERENT code, and the line above
# only ever exercises the Android one -- a `local-mfi`-only break would ship to the box unseen.
run "receiver (box: local-mfi)" cargo test --manifest-path crates/vendor/receiver/Cargo.toml \
  --no-default-features --features local-mfi --quiet
run "ocbm-proto" cargo test -p ocbm-proto --quiet
run "ocbmd"      cargo test -p ocbmd --quiet
run "iap2d"      cargo test -p iap2d --quiet
# These are excluded from the workspace too, and were missing from this script until 2026-07-29 —
# 103 further passing tests, including `btd`, which is one of the four SHIPPED box
# binaries, and `carplay-metadata`, a direct dependency of iap2-core.
run "metadata"   cargo test --manifest-path crates/vendor/metadata/Cargo.toml --quiet
run "wireless"   cargo test -p btd --quiet
# bt-common holds the Bluetooth primitives extracted from btd on 2026-09-01. Its
# 29 tests used to run under the "wireless" line above; without this one they would silently
# stop running, which is the failure mode an extraction is most likely to cause.
run "bt-common"  cargo test -p bt-common --quiet
# box-common carries the shared owner flag and AP-address definitions ocbmd and btd depend on.
run "box-common" cargo test -p box-common --quiet
# carplayd's own tests (discovery, the connect timeline) were run by nothing until 2026-11-20. Without
# the AAC-ELD feature: its libfdk-aac is cross-built for the box and the app, not for this host.
run "carplayd"   cargo test -p carplayd --no-default-features --quiet
run "pairing"    cargo test --manifest-path crates/vendor/pairing/Cargo.toml --quiet
run "rtsp"       cargo test --manifest-path crates/vendor/rtsp/Cargo.toml --quiet
run "mfi"        cargo test --manifest-path crates/vendor/mfi/Cargo.toml --quiet
run "ocbm-host"  cargo test -p ocbm-host --quiet
# The adapter's update script (T20), under busybox's shell when the host has it, as on the box.
run "fw_apply"   env FW_SH="$(command -v busybox >/dev/null && echo 'busybox sh' || echo sh)" sh tools/tests/fw_apply_test.sh
run "lyrics_pack" python3 -I tools/tests/lyrics_pack_test.py
run "radio_hal"  env sh tools/tests/radio_hal_test.sh
run "radio_ap"   env sh tools/tests/radio_ap_test.sh
run "ahead"      env sh tools/tests/connect_ahead_test.sh
run "contracts"  python3 -m unittest discover -s tools/tests

[ "$fail" -eq 0 ] || { echo "FAILURES"; exit 1; }
echo "all suites passed"
