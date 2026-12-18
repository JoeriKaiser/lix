#!/usr/bin/env bash
# One ephemeral AVD. Never select an existing device or touch the user's AVD directory.
set -euo pipefail
api=${1:?API level required}
case "$api" in
    29) abi=x86 ;;
    36) abi=x86_64 ;;
    *) exit 2 ;;
esac
image="${2:-google_apis}"
port=$((5500 + 2 * api))
export ANDROID_SERIAL="emulator-$port"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
if adb devices | grep -q "^$ANDROID_SERIAL[[:space:]]"; then
    echo "Emulator port occupied" >&2
    exit 1
fi
export ANDROID_AVD_HOME
ANDROID_AVD_HOME=$(mktemp -d)
cleanup() {
    if [[ -n ${pid:-} ]]; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" || true
    fi
    rm -rf -- "$ANDROID_AVD_HOME"
}
trap cleanup EXIT
echo no | avdmanager create avd -n "lix$api" -k "system-images;android-$api;$image;$abi" -d pixel_4
emulator -avd "lix$api" -port "$port" -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -cores 2 -memory 2048 >"$ANDROID_AVD_HOME/boot.log" 2>&1 &
pid=$!
for i in {1..180}; do
    kill -0 "$pid" || { echo "Emulator process exited" >&2; exit 1; }
    if [[ $(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; then
        [[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == "$api" ]]
        adb shell input keyevent 82
        if [[ ${LIX_REPLAY:-0} == 1 ]]; then
            ./gradlew --offline assembleDebug assembleDebugAndroidTest
            adb install -r app/build/outputs/apk/debug/app-debug.apk
            adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
            python3 -B "$(dirname "$0")/instrument.py" --progress-replay
        else
            make android-test
            adb logcat -d -s LixAudioTest:I | grep "run=" || true
        fi
        exit
    fi
    sleep 2
done
echo "Emulator boot timed out" >&2
exit 1
