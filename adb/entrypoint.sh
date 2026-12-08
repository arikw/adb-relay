#!/bin/sh
# Starts the shared adb server (127.0.0.1:5037, host network) and keeps the phones connected through their relays:
# 127.0.0.1:5557 (the first phone, `phone`) and 127.0.0.1:5558 (a second one, `phone2`), when they are there.
# The adb key is made once and kept in /root/.android: mount a volume there (-v adb-relay-key:/root/.android) so the
# phones approve it once. With a tmpfs there instead, every start makes a new key, to approve again on each phone
# (compare the fingerprint below).
set -eu
umask 077
[ -s /root/.android/adbkey ] || adb keygen /root/.android/adbkey >/dev/null 2>&1
FP=$(cut -d' ' -f1 /root/.android/adbkey.pub | base64 -d | md5sum | cut -c1-32 | tr a-f A-F | sed 's/../&:/g; s/:$//')
echo "adb key fingerprint (compare with the phone's 'Allow debugging?' dialog): $FP"
echo "$FP" > /root/.android/fingerprint

# Don't scan for emulators on 5555-5585: the relays' 5557/5558 are in that range, and a second connection to one
# (as "emulator-5556") would fight the real one for the relay's single slot.
export ADB_LOCAL_TRANSPORT_MAX_PORT=5554
adb -L tcp:localhost:5037 server nodaemon &
SERVER=$!
sleep 2
while kill -0 "$SERVER" 2>/dev/null; do
  for P in ${PHONE_PORTS:-5557 5558}; do
    if ! adb devices 2>/dev/null | grep -q "^127.0.0.1:$P[[:space:]]*device"; then
      adb connect 127.0.0.1:$P >/dev/null 2>&1 || true
    fi
  done
  sleep 10
done
echo "adb server exited"
exit 1
