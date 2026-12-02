#!/bin/sh
# Runs inside adb-relay-socat once per phone call (port 7000), with the call on stdin/stdout.
# Hangs up the previous call first: after a phone reboot or a network change the old call is dead, but
# the host's port forwarding (VS Code) keeps its end open, so it would otherwise block the new one forever.
# Then joins this call to the first adb client that connects to 5557.
pkill -f '^socat -d -d -lh - TCP-LISTE[N]:5557'
sleep 0.3
echo "--- phone call $(date '+%F %T')" >&2
exec socat -d -d -lh - TCP-LISTEN:5557,bind=0.0.0.0,reuseaddr
