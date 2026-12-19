#!/usr/bin/env bash
# sys.boot_completed can turn 1 before the device is usable for the
# instrumented tests on the API 37.0 image (pam-team#336, #737):
# - the package and activity services are not registered yet;
# - user 0 is not unlocked yet: shared storage answers "/sdcard/Android:
#   Transport endpoint is not connected" (the FUSE daemon is not up) and the
#   contacts provider, which lives in credential-encrypted storage, is not
#   published;
# - system_server restarts a few seconds after everything above answered
#   (run 49784870980: ready at +5 s, "Can't find service: package" 30 ms
#   later, still down 30 s after), which takes the provider and shared
#   storage down with it and failed every picker test with "Unknown
#   authority com.android.contacts".
# Wait until all of them answer under the same system_server process for
# SETTLE seconds in a row. A restart is reported with the crash and system
# logs, and the wait starts over. On timeout, name what was missing, print
# the same logs and fail.
set -uo pipefail
timeout=${1:-120}
settle=${2:-45}
# The settle window comes on top of the boot wait the caller asked for.
deadline=$((SECONDS + timeout + settle))
missing=""
server=""
since=""
restarts=0

# An AVD created by an avdmanager that cannot parse the image version gets
# target=android-0, which is reported to misconfigure the emulator's
# graphics on API 37 images: print what the AVD says before waiting.
avd_dir=${ANDROID_AVD_HOME:-$HOME/.android/avd}
echo "--- runner $(. /etc/os-release && echo "$PRETTY_NAME"); avdmanager $(command -v avdmanager)"
grep -hE '^(target|image\.sysdir\.1|hw\.gpu\.mode)=' "$avd_dir"/*.ini "$avd_dir"/*.avd/config.ini 2>/dev/null | sed 's/^/--- avd /'

# The shell may lack READ_CONTACTS on some images: a permission error still
# proves the provider is published, so only "no such provider" counts.
contacts_provider_ready() {
  local out
  out=$(adb shell content query --uri content://com.android.contacts/raw_contacts --projection _id --where "_id=-1" 2>&1)
  ! grep -qiE 'could not find provider|unknown authority|unknown url|no content provider|device offline|no devices' <<<"$out"
}

logs() {
  echo "--- uptime and user 0: $(adb shell cat /proc/uptime 2>&1) / $(adb shell am get-started-user-state 0 2>&1)"
  echo "--- crash log"
  adb logcat -d -b crash 2>&1 | tail -80
  echo "--- system log (system_server, watchdog, fatal)"
  adb logcat -d -b system,main 2>&1 | grep -iE 'system_server|watchdog|fatal|zygote|restart|beginning of crash' | tail -60
}

while [ "$SECONDS" -lt "$deadline" ]; do
  pid=$(adb shell pidof system_server 2>/dev/null | tr -d '\r')
  if [ -z "$pid" ]; then
    missing="system_server"
  elif ! adb shell cmd package list packages >/dev/null 2>&1; then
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
    missing=""
  fi
  if [ -n "$pid" ] && [ -n "$server" ] && [ "$pid" != "$server" ]; then
    restarts=$((restarts + 1))
    echo "::warning::system_server restarted (pid ${server} -> ${pid}) at +${SECONDS}s in this step; waiting ${settle}s more"
    [ "$restarts" -le 3 ] && logs
    since=""
  fi
  [ -n "$pid" ] && server=$pid
  if [ -n "$missing" ]; then
    since=""
  elif [ -z "$since" ]; then
    since=$SECONDS
    echo "services, unlocked user, shared storage and contacts provider ready at +${SECONDS}s (system_server ${pid}); settling ${settle}s"
  elif [ $((SECONDS - since)) -ge "$settle" ]; then
    echo "ready and stable for ${settle}s at +${SECONDS}s (system_server ${pid}, ${restarts} restart(s) seen)"
    exit 0
  fi
  sleep 2
done
echo "::error::not ready and stable ${timeout}+${settle}s after boot: ${missing:-system_server did not stay up for ${settle}s}"
logs
exit 1
