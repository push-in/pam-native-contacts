#!/usr/bin/env bash
# sys.boot_completed can turn 1 before the device is usable for the
# instrumented tests on the API 37.0 image (pam-team#336, #737):
# - the package and activity services are not registered yet, or system_server
#   restarts right after boot ("cmd: Can't find service: package", 0 tests run);
# - user 0 is not unlocked yet: shared storage answers "/sdcard/Android:
#   Transport endpoint is not connected" (the FUSE daemon is not up) and the
#   contacts provider, which lives in credential-encrypted storage, is not
#   published, so every picker test failed in setUp within a millisecond.
# Wait until all of them answer. On timeout, name what was missing, print the
# crash and system logs and fail.
set -uo pipefail
timeout=${1:-120}
deadline=$((SECONDS + timeout))
missing=""

# The shell may lack READ_CONTACTS on some images: a permission error still
# proves the provider is published, so only "no such provider" counts.
contacts_provider_ready() {
  local out
  out=$(adb shell content query --uri content://com.android.contacts/raw_contacts --projection _id --where "_id=-1" 2>&1)
  ! grep -qiE 'could not find provider|unknown authority|unknown url|no content provider' <<<"$out"
}

while [ "$SECONDS" -lt "$deadline" ]; do
  if ! adb shell cmd package list packages >/dev/null 2>&1; then
    missing="package service"
  elif ! adb shell am get-current-user >/dev/null 2>&1; then
    missing="activity service"
  elif ! adb shell am get-started-user-state 0 2>&1 | grep -q RUNNING_UNLOCKED; then
    missing="user 0 unlocked"
  elif ! adb shell ls /sdcard/Android >/dev/null 2>&1; then
    missing="shared storage"
  elif ! contacts_provider_ready; then
    missing="contacts provider"
  else
    echo "package and activity services, unlocked user, shared storage and contacts provider ready (+${SECONDS}s in this step)"
    # Who may see the provider: the shell resolves it, apps go through package visibility (#737).
    adb shell cmd package resolve-content-provider com.android.contacts 2>&1 | head -5
    adb shell dumpsys package queries 2>&1 | grep -iE 'queryable|providers\.contacts' | head -20
    exit 0
  fi
  sleep 2
done
echo "::error::not ready ${timeout}s after boot: ${missing}"
adb shell am get-started-user-state 0 2>&1 || true
adb logcat -d -b crash,system | tail -200
exit 1
