# adb-relay

adb access to the owner's phone from this devcontainer, from anywhere, through the owner's VPN.
Addresses live in `local.env` (not in git; copy `local.env.example`).

## The relay container (`adb-relay-socat`)

The phone calls in on port 7000; adb connects on `127.0.0.1:5557`; socat joins the two. Each new phone
call hangs up the previous one (`relay/call.sh`): after a phone reboot or a network change the old call is
dead, but the host's port forwarding (VS Code) keeps its end open, so it would otherwise block the new call.
One adb connection at a time.

    podman run -d --name adb-relay-socat --restart=unless-stopped \
      -p 7000:7000 -p 127.0.0.1:5557:5557 \
      -v "$PWD/relay:/relay:ro,Z" --entrypoint socat docker.io/alpine/socat:latest \
      -d -d -lh OPENSSL-LISTEN:7000,reuseaddr,fork,cert=/relay/tls/relay.pem,cafile=/relay/tls/phone.crt,verify=1,min-version=TLS1.3 \
      EXEC:/relay/call.sh

(run from the project root).

Port 7000 is mutual TLS 1.3: the relay proves itself with `relay/tls/relay.pem` (its certificate is built into
the app as `app/res/raw/relay_cert.crt`), and accepts only the app's own key (`relay/tls/phone.crt`, exported
by the app to logcat tag `AdbRelayCert`). Anything else is refused before it can touch the current call.
`relay/tls/` is not in git. If the app's key changes (reinstalled from scratch), fetch the new certificate
with `adb logcat -d -s AdbRelayCert -v raw` (over wireless debugging) into `relay/tls/phone.crt`. The inner command lives in a script because socat would split a `:` inside
an inline `SYSTEM:` command.

- Stop / start: `podman stop adb-relay-socat` then `podman start adb-relay-socat` (never `podman restart`).
- `--restart=unless-stopped` brings it back after a crash, not after the devcontainer restarts.
- Log: `podman logs -f adb-relay-socat` (`--- phone call <time>` for each call).

## The adb server (`adb-relay-adb`): the one way to reach the phone

Every program in the devcontainer that talks to the phone goes through this container's adb server
(127.0.0.1:5037, host network). Its key is made fresh on every start and lives only in memory (tmpfs), so
after a container or devcontainer restart the new key must be paired once (below).

    adb/build.sh        # makes localhost/adb-relay-adb (podman build fails here; see the script)
    podman run -d --name adb-relay-adb --network host --restart=unless-stopped \
      --tmpfs /root/.android:rw,size=1m,mode=0700 localhost/adb-relay-adb

Use it:

    podman exec adb-relay-adb phone <project> shell <cmd>
    podman exec adb-relay-adb phone <project> install -r /tmp/app.apk   # copy the APK in with podman cp

`phone` (`adb/phone`, installed in the image) is `adb -s 127.0.0.1:5557` that first sends the phone a no-op
`: adb-relay project=<name> b64=<command>`. The app reads the adb traffic it relays, so its "פקודות" tab
lists every service that ran (shell commands, installs, push/pull) and names the project when announced.
    # or any adb client on --network host (same protocol version 41) uses this server automatically

- Don't start other adb servers (an adb client with no server running starts one; with this container up,
  5037 is taken and clients use it). 
- Emulator scanning is off (`ADB_LOCAL_TRANSPORT_MAX_PORT=5554`): the relay's 5557 is in the scanned range,
  and a second connection to it would fight the real one.
- **Approving a new key** (after a restart; `podman logs adb-relay-adb | grep fingerprint` shows it): a few
  seconds after the new key reaches the phone, the app notifies "מחשב חדש מבקש גישת adb". The owner compares
  the fingerprint in the app with the one from the log and taps "אשר את המחשב הזה"; the app makes it the only
  computer key (the old one is removed) and redials. Works from anywhere. The phone's own "Allow debugging?"
  dialog can't be used: without a USB cable it closes at once. Fallback at home: Wireless debugging ->
  "Pair device with pairing code", then `podman exec adb-relay-adb adb pair <phone LAN IP>:<port> <code>`.

## Tests

- `scripts/longrun-test.sh <log> [duration_s] [interval_s]` — read-only check every few minutes (Doze
  state, screen, which network route). Logs in `test-logs/`.
