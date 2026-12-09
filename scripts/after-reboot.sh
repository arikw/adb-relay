#!/usr/bin/env bash
# After a phone reboot: opens legacy TCP adb on the phone (127.0.0.1:5555, guarded) so the adb-relay app
# can join it to the computer. adb doesn't come up on 5555 by itself at boot, on purpose.
# Needs: the phone on home Wi-Fi with wireless debugging on, and the adb-relay-adb container running
# with a key that is paired with the phone (pair: wireless debugging -> "Pair device with pairing code",
# then `docker exec adb-relay-adb adb -P 15037 pair <phone LAN IP>:<pairing port> <code>`).
# The first time (or after the app was reinstalled) it also approves the app's adb key, and copies the app's
# TLS certificate to relay/tls/phone.crt (phone2.crt for the second phone: the one phone that relay lets in)
# and restarts that relay.
# Without root on the phone (no `su` for adb's shell) it opens adb with `adb tcpip`, without the guard rules:
# adb then listens on every network the phone is on while it's open (see the README).
# Uses podman if it is installed, docker otherwise.
# Usage: scripts/after-reboot.sh <wireless-debugging port>             the first phone
#        PHONE=2 scripts/after-reboot.sh <wireless-debugging port>     the second phone (relay 7001, 127.0.0.1:5558)
set -eu
PORT=${1:?usage: [PHONE=2] after-reboot.sh <wireless-debugging port>}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
. "$ROOT/local.env"          # PHONE_LAN_IP, PHONE2_LAN_IP (not in git; see local.env.example)
if [ "${PHONE:-1}" = 2 ]; then
  LAN=${PHONE2_LAN_IP:?set PHONE2_LAN_IP in local.env}; CRT_NAME=phone2.crt; RELAY=adb-relay-socat-2
  VIA=127.0.0.1:5558
else
  LAN=$PHONE_LAN_IP; CRT_NAME=phone.crt; RELAY=adb-relay-socat; VIA=127.0.0.1:5557
fi
W=$LAN:$PORT
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)
adb() { "$CT" exec adb-relay-adb adb -P 15037 "$@"; }   # the shared server (adb/entrypoint.sh)
PKG=net.wzmn.adbrelay

echo "1. connecting over wireless debugging ($W)"
adb connect "$W"
sleep 2
UID_APP=$(adb -s "$W" shell pm list packages -U $PKG | sed -n 's/.*uid:\([0-9]*\).*/\1/p')
[ -n "$UID_APP" ] || { echo "the adb-relay app isn't installed" >&2; exit 1; }
# Root: su for adb's shell. `setprop debug.adbrelay.noroot 1` makes a rooted phone act as one without (to try it).
ROOT_OK=$(adb -s "$W" shell 'if [ "$(getprop debug.adbrelay.noroot)" != 1 ] && command -v su >/dev/null; then echo yes; else echo no; fi' | tr -d '\r')
[ "$ROOT_OK" = yes ] || echo "   no root on the phone: adb opens without the guard rules (see the README)"

# The app prints its adb key and its TLS certificate (both public) through dumpsys; its service has to run.
DUMP=$(adb -s "$W" shell dumpsys activity service $PKG/.RelayService | tr -d '\r')
KEY=$(printf '%s\n' "$DUMP" | sed -n 's/^ *adb key: \([A-Za-z0-9+/=]*\) .*/\1/p' | tail -1)
CERT=$(printf '%s\n' "$DUMP" | awk '
  /BEGIN CERTIFICATE/ { on = 1; b = "" }
  on { sub(/^ +/, ""); b = b $0 "\n" }
  /END CERTIFICATE/ { on = 0; last = b }
  END { printf "%s", last }')
[ -n "$KEY" ] && [ -n "$CERT" ] || {
  echo "couldn't read the app's key and certificate: open the app (it must be on), then run this again" >&2; exit 1; }

echo "2. the app: its adb key approved, and allowed to switch adb on and off"
if [ "$ROOT_OK" = yes ]; then
  adb -s "$W" shell "su 0 sh -c 'F=/data/misc/adb/adb_keys; grep -qF $KEY \$F && echo \"   already approved\" \
    || { echo \"$KEY adb-relay-app@phone\" >> \$F && echo \"   approved its key\"; }'"
else
  echo "   (no root: the app doesn't need its own key approved)"
fi
adb -s "$W" shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS

echo "3. the relay: lets in only this app's certificate"
CRT=$ROOT/relay/tls/$CRT_NAME
if [ "$CERT" = "$(cat "$CRT" 2>/dev/null)" ]; then
  echo "   already has it"
else
  [ -d "$ROOT/relay/tls" ] || { echo "no relay/tls: make the relay's key first (README, Setup)" >&2; exit 1; }
  [ -f "$CRT" ] && mv "$CRT" "$CRT.old"
  printf '%s\n' "$CERT" > "$CRT"
  if "$CT" inspect $RELAY >/dev/null 2>&1; then
    echo "   saved relay/tls/$CRT_NAME; restarting the relay ($RELAY)"
    "$CT" stop $RELAY >/dev/null && "$CT" start $RELAY >/dev/null
  else
    echo "   saved relay/tls/$CRT_NAME; there is no $RELAY container yet: create it (README), then run this again" >&2
  fi
fi

if [ "$ROOT_OK" != yes ]; then
  echo "4. no root: no guard rules"
  echo "5. opening adb on port 5555 (adb tcpip; the wireless connection drops here; that's expected)"
  adb -s "$W" tcpip 5555 || true
else
echo "4. guarding port 5555 before opening it: outside -> dropped; inside the phone -> only the app (uid $UID_APP)"
adb -s "$W" shell "su 0 sh -c '
  for T in iptables ip6tables; do
    \$T -w -C INPUT -p tcp --dport 5555 ! -i lo -j DROP 2>/dev/null || \$T -w -I INPUT -p tcp --dport 5555 ! -i lo -j DROP
    \$T -w -C OUTPUT -o lo -p tcp --dport 5555 -m owner ! --uid-owner $UID_APP -j REJECT --reject-with tcp-reset 2>/dev/null \
      || \$T -w -I OUTPUT -o lo -p tcp --dport 5555 -m owner ! --uid-owner $UID_APP -j REJECT --reject-with tcp-reset
  done; echo \"   rules on\"'"

echo "5. opening adb on port 5555 and restarting adbd (the wireless connection drops here; that's expected)"
adb -s "$W" shell 'su 0 setprop service.adb.listen_addrs tcp:5555; su 0 setprop ctl.restart adbd' || true
fi
adb disconnect "$W" >/dev/null 2>&1 || true

echo "6. waiting for the app to call in"
for i in $(seq 1 12); do
  sleep 5
  adb connect $VIA >/dev/null 2>&1 || true
  if [ "$(adb -s $VIA shell echo relay-ok 2>/dev/null | tr -d '\r')" = relay-ok ]; then
    echo "OK: the phone answers through the relay. Wireless debugging can be turned off."
    exit 0
  fi
done
echo "FAILED: no answer through the relay after 60 s. Check the app's screen on the phone." >&2
exit 1
