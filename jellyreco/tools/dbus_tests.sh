#!/usr/bin/env bash
# Run in jellyreco/src-tauri with: dbus-run-session -- ../tools/dbus_tests.sh
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
DBUS_SYSTEM_BUS_ADDRESS="$DBUS_SESSION_BUS_ADDRESS" cargo test --release --lib -- --ignored --nocapture local_bus_test local_desktop_test
# Tauri's own tests of the one-app-at-a-time plugin, on the copy in vendor/ (outside this tree, so nothing is left in it).
work="$(mktemp -d)"
cp -r "$here/src-tauri/vendor/tauri-plugin-single-instance" "$work/plugin"
export CARGO_TARGET_DIR="$work/target"
test_one() { local out; out="$(cargo test --manifest-path "$work/plugin/Cargo.toml" --test "$1" -- --ignored --exact "$2" 2>&1)" || { echo "$out" | tail -40; exit 1; }; echo "$out" | grep "^test $2 ... ok"; }
test_one dbus_errors dbus_setup_errors
for t in cleanup_before_exit_releases_the_lock destroy_releases_the_lock lock_is_held_during_the_exit_event; do test_one instance_lock "$t"; done
rm -rf "$work"
