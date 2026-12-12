#!/usr/bin/env bash
# Moves the app on a phone to a build signed with another key (e.g. the owner's private build), keeping its
# settings and command log. Android can't update an app to another signature, so this removes it
# and installs the new one. That cuts the relay (it runs through the app), so everything goes over wireless debugging,
# like scripts/after-reboot.sh, which this runs at the end (new adb key approved, new certificate to the relay, guard
# rules for the new uid, adb opened).
# Not kept: the app's keys (in Android's keystore, bound to the old install), so the computer approves new ones; and
# the VPN firewall's (Rethink) permission, which goes by uid: the owner allows the app again there.
# Needs root on the phone (su). Usage:
#   [PHONE=2] scripts/move-signature.sh <wireless-debugging port> <signed apk>
set -eu
PORT=${1:?usage: [PHONE=2] move-signature.sh <wireless-debugging port> <apk>}
APK=${2:?usage: [PHONE=2] move-signature.sh <wireless-debugging port> <apk>}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
. "$ROOT/local.env"
if [ "${PHONE:-1}" = 2 ]; then LAN=${PHONE2_LAN_IP:?set PHONE2_LAN_IP in local.env}; else LAN=$PHONE_LAN_IP; fi
W=$LAN:$PORT
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)
adb() { "$CT" exec adb-relay-adb adb -P 15037 "$@"; }
PKG=net.wzmn.adbrelay
B=/data/local/tmp/adbrelay-move

echo "1. connecting over wireless debugging ($W)"
adb connect "$W"; sleep 2
OLD_UID=$(adb -s "$W" shell pm list packages -U $PKG | sed -n 's/.*uid:\([0-9]*\).*/\1/p')
[ -n "$OLD_UID" ] || { echo "the app isn't installed" >&2; exit 1; }
OLD_KEY=$(adb -s "$W" shell dumpsys activity service $PKG/.RelayService | tr -d '\r' \
  | sed -n 's/^ *adb key: \([A-Za-z0-9+/=]*\) .*/\1/p' | tail -1)
OVERLAY=$(adb -s "$W" shell appops get $PKG SYSTEM_ALERT_WINDOW | tr -d '\r')
IDLE=$(adb -s "$W" shell dumpsys deviceidle whitelist | grep -c ",$PKG," || true)

echo "2. keeping its settings and command log (uid $OLD_UID)"
adb -s "$W" shell "su 0 sh -c 'rm -rf $B; mkdir -p $B; cp -a /data/user_de/0/$PKG/shared_prefs /data/user_de/0/$PKG/files $B/ 2>/dev/null; ls $B'"
"$CT" cp "$APK" adb-relay-adb:/tmp/move.apk
adb -s "$W" push /tmp/move.apk $B/new.apk >/dev/null
"$CT" exec adb-relay-adb rm -f /tmp/move.apk

echo "3. removing the old app and installing the new one"
adb -s "$W" shell "su 0 sh -c 'pm uninstall $PKG && pm install $B/new.apk'"
NEW_UID=$(adb -s "$W" shell pm list packages -U $PKG | sed -n 's/.*uid:\([0-9]*\).*/\1/p')
[ -n "$NEW_UID" ] || { echo "the new app didn't install; the old data is kept in $B on the phone" >&2; exit 1; }

echo "4. putting its settings back (new uid $NEW_UID), and its permissions"
adb -s "$W" shell "su 0 sh -c '
  D=/data/user_de/0/$PKG
  for d in shared_prefs files; do [ -d $B/\$d ] && { rm -rf \$D/\$d; cp -a $B/\$d \$D/\$d; }; done
  chown -R $NEW_UID:$NEW_UID \$D/shared_prefs \$D/files; restorecon -R \$D
  pm grant $PKG android.permission.WRITE_SECURE_SETTINGS; pm grant $PKG android.permission.POST_NOTIFICATIONS
  for T in iptables ip6tables; do
    \$T -w -D OUTPUT -o lo -p tcp --dport 5555 -m owner ! --uid-owner $OLD_UID -j REJECT --reject-with tcp-reset 2>/dev/null
  done
  [ -n \"$OLD_KEY\" ] && sed -i \"\\#$OLD_KEY#d\" /data/misc/adb/adb_keys
  rm -rf $B; echo done'"
case "$OVERLAY" in *allow*) adb -s "$W" shell appops set $PKG SYSTEM_ALERT_WINDOW allow;; esac
[ "$IDLE" -gt 0 ] && adb -s "$W" shell dumpsys deviceidle whitelist +$PKG >/dev/null
adb -s "$W" shell su 0 am broadcast -a android.intent.action.BOOT_COMPLETED -n $PKG/.BootReceiver >/dev/null   # starts its service
sleep 4

echo "5. allow the app in Rethink on the phone now (it has a new uid: $NEW_UID); then the rest:"
adb disconnect "$W" >/dev/null 2>&1 || true
exec "$ROOT/scripts/after-reboot.sh" "$PORT"
