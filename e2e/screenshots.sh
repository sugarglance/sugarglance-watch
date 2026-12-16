#!/usr/bin/env bash
# Screenshots of a set-up emulator (after the e2e run), sample contacts only.
#   e2e/screenshots.sh <serial> <out dir>
set -uo pipefail
serial=${1:?serial}; out=${2:?out dir}
mkdir -p "$out"
adb() { command adb -s "$serial" "$@"; }
shot() { sleep "${2:-3}"; adb exec-out screencap -p > "$out/$1.png"; echo "  $out/$1.png"; }
test() { adb shell am broadcast -n io.github.sugarglance/.TestReceiver "$@" >/dev/null; }

adb shell input keyevent KEYCODE_WAKEUP
# The SugarGlance face (Watch Face Format). Best effort: the debug command
# differs between Wear OS versions, and the face picker is the real way.
adb shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
  --es operation set-watchface --es watchFaceId io.github.sugarglance.face >/dev/null 2>&1
adb shell input keyevent KEYCODE_HOME
shot face 8

# One picker at a time: close each (Back) and let it settle before the next.
# Opened through the glucose screen's test hook: Android won't let a
# background broadcast open a screen.
picker() { adb shell am start --activity-clear-task -n io.github.sugarglance/.MainActivity "$@" >/dev/null; }
done_with() { adb shell input keyevent KEYCODE_HOME; sleep 3; }
picker --es test_pick call;                       shot call-picker 4;            done_with
picker --es test_pick text;                       shot text-picker 4;            done_with
picker --es test_pick call --es test_highlight Mom; shot call-picker-missed-mom 4; done_with
test --es cmd lock
adb shell am start -a android.settings.SETTINGS >/dev/null; shot pin-lock 4
adb shell input keyevent KEYCODE_HOME
