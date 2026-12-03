#!/usr/bin/env bash
# After a phone reboot: opens legacy TCP adb on the phone (127.0.0.1:5555, guarded) so the adb-relay app
# can join it to the computer. adb doesn't come up on 5555 by itself at boot, on purpose.
# Needs: the phone on home Wi-Fi with wireless debugging on, and the adb-relay-adb container running
# with a key that is paired with the phone (pair: wireless debugging -> "Pair device with pairing code",
# then `podman exec adb-relay-adb adb pair <phone LAN IP>:<pairing port> <code>`).
# The first time (or after the app was reinstalled) it also copies the app's TLS certificate from the phone to
# relay/tls/phone.crt, the one phone the relay lets in, and restarts the relay.
# Usage: scripts/after-reboot.sh <wireless-debugging port>
set -eu
PORT=${1:?usage: after-reboot.sh <wireless-debugging port>}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
. "$ROOT/local.env"          # PHONE_LAN_IP (not in git; see local.env.example)
W=$PHONE_LAN_IP:$PORT
adb() { podman exec adb-relay-adb adb "$@"; }

echo "1. connecting over wireless debugging ($W)"
adb connect "$W"
sleep 2
UID_APP=$(adb -s "$W" shell pm list packages -U net.wzmn.adbrelay | sed -n 's/.*uid:\([0-9]*\).*/\1/p')
[ -n "$UID_APP" ] || { echo "the adb-relay app isn't installed" >&2; exit 1; }

# The app prints its certificate (public) when asked through dumpsys (its service has to be running).
CRT=$ROOT/relay/tls/phone.crt
NEW=$(adb -s "$W" shell dumpsys activity service net.wzmn.adbrelay/.RelayService | tr -d '\r' | awk '
  /BEGIN CERTIFICATE/ { on = 1; b = "" }
  on { sub(/^ +/, ""); b = b $0 "\n" }
  /END CERTIFICATE/ { on = 0; last = b }
  END { printf "%s", last }')
if [ -z "$NEW" ]; then
  [ -f "$CRT" ] || { echo "couldn't read the app's certificate: open the app and turn it on, then run this again" >&2; exit 1; }
  echo "   (couldn't read the app's certificate; keeping relay/tls/phone.crt)"
elif [ "$NEW" != "$(cat "$CRT" 2>/dev/null)" ]; then
  [ -d "$ROOT/relay/tls" ] || { echo "no relay/tls: make the relay's key first (README, Setup)" >&2; exit 1; }
  [ -f "$CRT" ] && mv "$CRT" "$CRT.old"
  printf '%s\n' "$NEW" > "$CRT"
  echo "   the app's certificate is now relay/tls/phone.crt: restarting the relay"
  podman stop adb-relay-socat >/dev/null && podman start adb-relay-socat >/dev/null
fi

echo "2. guarding port 5555 before opening it: outside -> dropped; inside the phone -> only the app (uid $UID_APP)"
adb -s "$W" shell "su 0 sh -c '
  for T in iptables ip6tables; do
    \$T -w -C INPUT -p tcp --dport 5555 ! -i lo -j DROP 2>/dev/null || \$T -w -I INPUT -p tcp --dport 5555 ! -i lo -j DROP
    \$T -w -C OUTPUT -o lo -p tcp --dport 5555 -m owner ! --uid-owner $UID_APP -j REJECT --reject-with tcp-reset 2>/dev/null \
      || \$T -w -I OUTPUT -o lo -p tcp --dport 5555 -m owner ! --uid-owner $UID_APP -j REJECT --reject-with tcp-reset
  done; echo rules-ok'"

echo "3. opening adb on port 5555 and restarting adbd (the wireless connection drops here; that's expected)"
adb -s "$W" shell 'su 0 setprop service.adb.listen_addrs tcp:5555; su 0 setprop ctl.restart adbd' || true
adb disconnect "$W" >/dev/null 2>&1 || true

echo "4. waiting for the app to call in"
for i in $(seq 1 12); do
  sleep 5
  adb connect 127.0.0.1:5557 >/dev/null 2>&1 || true
  if [ "$(adb -s 127.0.0.1:5557 shell echo relay-ok 2>/dev/null)" = relay-ok ]; then
    echo "OK: the phone answers through the relay (127.0.0.1:5557). Wireless debugging can be turned off."
    exit 0
  fi
done
echo "FAILED: no answer through the relay after 60 s. Check the app's screen on the phone." >&2
exit 1
