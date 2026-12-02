#!/bin/sh
# Starts the shared adb server (127.0.0.1:5037, host network) with a fresh key made on every start.
# /root/.android is a tmpfs, so the key is never written to disk: after a container or devcontainer
# restart there is a new key, and the phone asks the owner to approve it (compare the fingerprint below).
# Keeps the phone (127.0.0.1:5557, the relay) connected.
set -eu
umask 077
adb keygen /root/.android/adbkey >/dev/null 2>&1
FP=$(cut -d' ' -f1 /root/.android/adbkey.pub | base64 -d | md5sum | cut -c1-32 | tr a-f A-F | sed 's/../&:/g; s/:$//')
echo "adb key fingerprint (compare with the phone's 'Allow debugging?' dialog): $FP"
echo "$FP" > /root/.android/fingerprint

# Don't scan for emulators on 5555-5585: the relay's 5557 is in that range, and a second connection to it
# (as "emulator-5556") would fight the real one for the relay's single slot.
export ADB_LOCAL_TRANSPORT_MAX_PORT=5554
adb -L tcp:localhost:5037 server nodaemon &
SERVER=$!
sleep 2
while kill -0 "$SERVER" 2>/dev/null; do
  if ! adb devices 2>/dev/null | grep -q '^127.0.0.1:5557[[:space:]]*device'; then
    adb connect 127.0.0.1:5557 >/dev/null 2>&1 || true
  fi
  sleep 10
done
echo "adb server exited"
exit 1
