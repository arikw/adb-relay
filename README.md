# adb-relay

![adb-relay](docs/social-preview.png)

**Remote adb to your own Android phone, from anywhere, without opening a single port on the phone.**

The phone calls *out* to your computer over your VPN, through a mutually-authenticated TLS tunnel, and joins
that call to its own adb. Tools on the computer then use plain `adb` as if the phone were plugged in, whether
the phone is on your home Wi-Fi, someone else's Wi-Fi, or mobile data.

It was built for a devcontainer where several coding sessions (and AI agents) need to install and debug apps on
one real phone, with the owner able to see, at a glance, who ran what.

<p align="center">
  <img src="docs/screenshots/status.png" width="300" alt="Status: connected, adb open with auto-close, protection on">
  &nbsp;
  <img src="docs/screenshots/commands.png" width="300" alt="Command log filtered by project and root">
</p>

## How it works

```
  computer (devcontainer)                                phone
 +--------------------------------+                    +------------------------------------+
 | your tools                     |                    | adb-relay app (foreground service) |
 |   phone <project> <adb args>   |                    |   - guards 127.0.0.1:5555          |
 |      |                         |  VPN, mutual TLS   |   - logs every adb service         |
 |      v                         |                    |                                    |
 | adb-relay-adb (adb server)     |                    |                                    |
 |      |                         |                    |                                    |
 |      v  127.0.0.1:5557         |   phone calls out  |                                    |
 | adb-relay-socat <--------------+--------------------+-- app --> adbd 127.0.0.1:5555      |
 |   (port 7000, TLS)             |   to port 7000     |                                    |
 +--------------------------------+                    +------------------------------------+
```

- **`app/` — the Android app.** A foreground service dials the computer, wraps the call in TLS 1.3 with a
  client key that lives in the Android Keystore, and copies bytes between that call and adbd on
  `127.0.0.1:5555`. It also guards that port, closes adb after idle time, approves a new computer key, and
  keeps a log of what ran. Plain Java, no Gradle, no libraries.
- **`relay/` — the relay container** (`adb-relay-socat`). Accepts the phone's call on port 7000 (mutual TLS:
  only the app's key gets in) and hands it to the first adb client on `127.0.0.1:5557`. A new call replaces the
  old one, so a dead call never blocks a reconnect.
- **`adb/` — the adb server container** (`adb-relay-adb`). The one adb server every tool shares. Its key is
  made fresh on each start and lives only in memory. `phone <project> <adb args>` is `adb` aimed at the phone
  that also tells the app which project is asking.
- **`scripts/`** — opening adb after a phone reboot, and a long-running check.

## Security model

- **Nothing on the phone accepts connections from the network.** adbd listens on port 5555, but two firewall
  rules (put back by the app after every boot) drop connections from outside the phone and refuse every app
  inside the phone except this one. After a reboot adb stays closed until the computer opens it once.
- **Both ends authenticate.** The relay accepts only the app's certificate; the app accepts only the relay's
  certificate (built into the app). A wrong address or a stranger on the network gets nowhere and can't
  disconnect the phone.
- **adb's own keys still apply.** The computer's adb key must be approved on the phone. Because the computer's
  key is kept only in memory, every restart brings a new key, which the owner approves in the app after
  comparing fingerprints. The app then removes the previous computer key, so only one is ever trusted.
- **Visible and bounded.** A notification shows the line's state; a pop-up appears when work starts (naming the
  project); the app's log lists every shell command, install, push and pull; adb closes itself after a chosen
  idle time.
- **Secrets stay out of git.** TLS keys (`relay/tls/`), the app's signing key (`app/.signing/`) and your
  addresses (`local.env`) are ignored.

## Requirements

- A phone where an adb shell can run `su` (for example a userdebug build): the firewall rules and opening adb on
  TCP need root once per boot. The app never runs as root itself; it asks adbd.
- A VPN that lets the phone reach the computer (the phone only ever makes outbound connections).
- On the computer: podman, and an image with Android SDK 35 (build-tools 35.0.0) and JDK 17 to build the app.

## Setup

1. **Addresses.** `cp local.env.example local.env` and fill in the computer's address as the phone reaches it,
   the relay port, and the phone's Wi-Fi address.
2. **The relay's TLS key.**

       mkdir -p relay/tls && cd relay/tls
       openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 7300 \
         -subj /CN=adb-relay-computer -keyout relay.key -out relay.crt
       cat relay.crt relay.key > relay.pem && chmod 600 relay.key relay.pem

3. **Build and install the app** (the build bakes in `local.env` and `relay/tls/relay.crt`):

       podman run --rm -v "$PWD:/p:Z" -w /p/app <android-sdk-image> sh build.sh
       adb install app/out/adb-relay.apk

   Open it, allow notifications, and lift its battery restriction.
4. **Approve the app in adb** (once): in the app, "Approve this app in adb". It connects to adbd as a client;
   approve its key on the phone (the system dialog needs a USB cable plugged in), comparing the fingerprint the
   app shows. From then on the app puts the firewall rules back by itself and grants itself the permission to
   switch adb on and off.
5. **Export the app's TLS certificate** to the computer:

       adb logcat -d -s AdbRelayCert -v raw | sed -n '/BEGIN CERT/,/END CERT/p' > relay/tls/phone.crt

6. **Start the relay** (from the project root):

       podman run -d --name adb-relay-socat --restart=unless-stopped \
         -p 7000:7000 -p 127.0.0.1:5557:5557 \
         -v "$PWD/relay:/relay:ro,Z" --entrypoint socat docker.io/alpine/socat:latest \
         -d -d -lh OPENSSL-LISTEN:7000,reuseaddr,fork,cert=/relay/tls/relay.pem,cafile=/relay/tls/phone.crt,verify=1,min-version=TLS1.3 \
         EXEC:/relay/call.sh

7. **Start the adb server** (`adb/build.sh` makes the image with `podman run` + `commit`):

       adb/build.sh
       podman run -d --name adb-relay-adb --network host --restart=unless-stopped \
         --tmpfs /root/.android:rw,size=1m,mode=0700 localhost/adb-relay-adb

   Approve its key in the app (next section).

## Daily use

    podman exec adb-relay-adb phone my-project shell getprop ro.build.version.release
    podman cp app.apk adb-relay-adb:/tmp/ && podman exec adb-relay-adb phone my-project install -r /tmp/app.apk

- **A new computer key** (after the adb container or the computer restarts): the app pops up
  "A new computer asks for adb access". Compare its fingerprint with
  `podman logs adb-relay-adb | grep fingerprint` and tap "Approve this computer". Works from anywhere.
- **After a phone reboot**, adb stays closed on purpose. At home, turn on Wireless debugging and run
  `scripts/after-reboot.sh <wireless-debugging port>`: it puts the firewall rules back, opens adb on 5555, and
  waits for the app to call in.
- **Logs:** `podman logs -f adb-relay-socat` (one line per phone call); the app's "Commands" tab filters by
  project and by commands that ran as root.

## Notes

- adb's emulator scan is turned off in the adb container (`ADB_LOCAL_TRANSPORT_MAX_PORT=5554`): the relay's
  5557 falls in the scanned range, and a second connection would fight the real one.
- One adb connection at a time goes through the relay; share the one adb server rather than starting others.
- If the computer is reached through a port forward that keeps connections open (VS Code, for example), a dead
  call can look alive; the relay handles it by letting each new call replace the previous one.
- `scripts/longrun-test.sh` checks the line every few minutes (Doze state, screen, route) and logs to
  `test-logs/` (ignored by git).

## Layout

    app/        Android app (AndroidManifest.xml, src/, res/, build.sh)
    relay/      socat relay: call.sh (TLS keys in relay/tls/, not in git)
    adb/        adb server image: entrypoint.sh, the phone wrapper, build.sh
    scripts/    after-reboot.sh, longrun-test.sh
    docs/       social preview image, screenshots

## License

Copyright (C) 2026 Arik W. (https://wzmn.net)

Free software under the **GNU General Public License v3.0 or later** ([`LICENSE`](LICENSE)). A
commercial license is available on request: [open an issue](https://github.com/arikw/adb-relay/issues).
Details: [`LICENSING.md`](LICENSING.md). Contributions: [`CONTRIBUTING.md`](CONTRIBUTING.md).
