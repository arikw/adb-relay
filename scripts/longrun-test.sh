#!/usr/bin/env bash
# Long-running check of the relay: every INTERVAL seconds, asks the phone a few read-only questions
# through 127.0.0.1:5557 and logs one line. Stops after DURATION seconds.
# Goes through the shared adb-relay-adb container, announced as project "adb-relay-test".
# Reads COMPUTER_HOST from local.env (not in git).
# Usage: scripts/longrun-test.sh <logfile> [duration_s=14400] [interval_s=300]
set -u
. "$(dirname "$0")/../local.env"
LOG=$1; DURATION=${2:-14400}; INTERVAL=${3:-300}
ADB="adb -P 15037"   # the shared server (adb/entrypoint.sh)
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)   # podman if installed, else docker
end=$(( $(date +%s) + DURATION ))
echo "# start $(date '+%F %T'), duration ${DURATION}s, interval ${INTERVAL}s" >> "$LOG"
while [ "$(date +%s)" -lt "$end" ]; do
  t0=$(date +%s)
  out=$(timeout 60 "$CT" exec adb-relay-adb sh -c "
    $ADB devices | grep -q '^127.0.0.1:5557[[:space:]]*device' || $ADB connect 127.0.0.1:5557 >/dev/null 2>&1
    phone adb-relay-test shell 'echo ok \$(dumpsys deviceidle get deep) \$(dumpsys power | grep -o \"mWakefulness=[A-Za-z]*\") \$(ip route get $COMPUTER_HOST | grep -o \"dev [a-z0-9]*\")'
  " 2>&1 | tr '\n' ' ')
  echo "$(date '+%F %T') $(( $(date +%s) - t0 ))s ${out:-NO-OUTPUT}" >> "$LOG"
  sleep "$INTERVAL"
done
echo "# end $(date '+%F %T')" >> "$LOG"
"$CT" logs --since 4h30m adb-relay-socat 2>&1 | grep -E 'session ended|accepting' >> "$LOG"
