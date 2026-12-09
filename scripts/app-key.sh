#!/bin/sh
# Approves the adb-relay app's own adb key again, from anywhere, through the relay (the computer's key must be
# approved on the phone). Needed when the app says its key is no longer approved: Android drops it when a computer
# is paired over Wireless debugging. Root on the phone (su for adb's shell).
# Usage: scripts/app-key.sh                 the owner's phone
#        scripts/app-key.sh <serial>        another phone, by its serial (as `phone --device`)
# Uses podman if it is installed, docker otherwise.
set -eu
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)
if [ $# -ge 1 ]; then DEV="--device $1"; else DEV=; fi
p() { "$CT" exec adb-relay-adb phone adb-relay $DEV "$@"; }
KEY=$(p shell dumpsys activity service net.wzmn.adbrelay/.RelayService | tr -d '\r' \
  | sed -n 's/^ *adb key: \([A-Za-z0-9+/=]*\) .*/\1/p' | tail -1)
[ -n "$KEY" ] || { echo "couldn't read the app's key: is the app on?" >&2; exit 1; }
p shell "su 0 sh -c 'F=/data/misc/adb/adb_keys; grep -qF $KEY \$F && echo \"already approved\" \
  || { echo \"$KEY adb-relay-app@phone\" >> \$F && echo \"approved the app key\"; }'"
echo "The app sees it within half an hour, or at once when you open it."
