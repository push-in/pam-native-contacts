#!/usr/bin/env bash
# sys.boot_completed can turn 1 before the package and activity services are
# registered, or system_server can restart right after boot (API 37.0 image,
# pam-team#336: "cmd: Can't find service: package", 0 tests run). Wait until
# both answer, and until shared storage is mounted (the same image answered
# "/sdcard/Android: Transport endpoint is not connected" while the FUSE daemon
# was not up, and the test runner's output directory could not be created).
# On timeout, print the crash and system logs and fail.
set -uo pipefail
timeout=${1:-120}
deadline=$((SECONDS + timeout))
while [ "$SECONDS" -lt "$deadline" ]; do
  if adb shell cmd package list packages >/dev/null 2>&1 \
    && adb shell am get-current-user >/dev/null 2>&1 \
    && adb shell ls /sdcard/Android >/dev/null 2>&1; then
    echo "package and activity services and shared storage ready after boot (+${SECONDS}s in this step)"
    exit 0
  fi
  sleep 2
done
echo "::error::package/activity services or shared storage not ready ${timeout}s after boot"
adb logcat -d -b crash,system | tail -200
exit 1
