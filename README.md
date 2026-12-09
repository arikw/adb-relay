# adb-relay

![adb-relay](docs/social-preview.png)

**Remote adb to your own Android phone, from anywhere, without opening a single port on the phone.**

## What is this for?

adb (the Android Debug Bridge) is how a computer takes charge of an Android phone. With it, the computer can
install and remove apps, copy files to and from the phone, take screenshots, read the phone's logs when something
breaks, give apps permissions the phone's own settings don't offer, and run scripts that tap and type on the
phone.

The catch: adb works only while the phone is plugged into the computer with a cable, or both are on the same
Wi-Fi.

adb-relay lifts that limit. Your computer reaches your phone wherever it is: at home, at work, on mobile data.
From afar you can do what you'd otherwise do at the desk with the cable: copy the day's photos off the phone,
install a test version of an app you're building, or let an AI agent that works on your app try each new version
on your real phone while you're out.

The phone stays closed to the outside. Nothing can connect to it: the phone itself calls your computer, and only
yours. The app on the phone shows everything that was done on it, and which project did it.

<p align="center">
  <img src="docs/screenshots/status.png" width="300" alt="Status: connected, adb open with auto-close, protection on">
  &nbsp;
  <img src="docs/screenshots/commands.png" width="300" alt="Command log filtered by project and root">
</p>

## How it works

The phone calls *out* to your computer over your VPN, through a mutually-authenticated TLS tunnel, and joins
that call to its own adb. Tools on the computer then use plain `adb` as if the phone were plugged in, whether
the phone is on your home Wi-Fi, someone else's Wi-Fi, or mobile data.

It was built for a devcontainer where several coding sessions (and AI agents) need to install and debug apps on
one real phone, with the owner able to see, at a glance, who ran what.

```
 computer (devcontainer)                                            phone
 ┌──────────────────────────────┐                     ┌────────────────────────────────────┐
 │ your tools                   │                     │ adb-relay app (foreground service) │
 │   └─ phone <project> <adb…>  │                     │   │ guards 127.0.0.1:5555          │
 │        │                     │   VPN, mutual TLS   │   │ logs every adb service         │
 │ adb-relay-adb (adb server) ──┼── 127.0.0.1:5557    │   ▼                                │
 │                              │   adb-relay-socat ◄─┼── calls out to :7000 ─► adbd :5555 │
 └──────────────────────────────┘                     └────────────────────────────────────┘
```

- **`app/` — the Android app.** A foreground service dials the computer, wraps the call in TLS 1.3 with a
  client key that lives in the Android Keystore, and copies bytes between that call and adbd on
  `127.0.0.1:5555`. It also guards that port, closes adb after idle time, approves a new computer key, and
  keeps a log of what ran. Plain Java, no Gradle, no libraries.
- **`relay/` — the relay container** (`adb-relay-socat`). Accepts the phone's call on port 7000 (mutual TLS:
  only the app's key gets in) and hands it to the first adb client on `127.0.0.1:5557`. A new call replaces the
  old one, so a dead call never blocks a reconnect.
- **`adb/` — the adb server container** (`adb-relay-adb`). The one adb server every tool shares, on port
  15037 rather than adb's usual 5037, so a plain `adb` reaches no phone by accident. Its key is made once and
  kept in a volume, so each phone approves it once. Inside it, `phone <project> <adb args>` is `adb` aimed at
  the phone that also tells the app which project is asking.
- **`bin/phone`** — the same from the computer: `phone <adb args>` run from a project's folder names the
  project by itself, and copies files in and out for `install`, `push` and `pull`.
- **`scripts/`** — opening adb after a phone reboot, and a long-running check.

## Security model

- **Nothing on the phone accepts connections from the network.** adbd listens on port 5555, but two firewall
  rules (put back by the app after every boot) drop connections from outside the phone and refuse every app
  inside the phone except this one. After a reboot adb stays closed until the computer opens it once.
- **Both ends authenticate.** The relay accepts only the app's certificate; the app accepts only the relay's
  certificate (confirmed by you, by fingerprint, on first contact). A wrong address or a stranger on the network gets nowhere and can't
  disconnect the phone.
- **adb's own keys still apply.** The computer's adb key must be approved on the phone. Because the computer's
  key is kept only in memory, every restart brings a new key, which the owner approves in the app after
  comparing fingerprints. The app then removes the previous computer key, so only one is ever trusted.
- **Visible and bounded.** A notification shows the line's state; a pop-up appears when work starts (naming the
  project); the app's log lists every shell command, install, push and pull; adb closes itself after a chosen
  idle time.
- **Secrets stay out of git.** TLS keys (`relay/tls/`), signing keys (`app/.signing*/`) and your addresses
  (`local.env`) are ignored. The released APK contains no address and no certificate.

### Without root

The firewall rules and approving keys from the app need root (`su` for adb's shell). Without it, the rest works
the same, with less protection, and the app says so on its Settings tab:

- **While adb is open, it listens on every network the phone is on,** not only inside the phone, and any app on
  the phone can reach it. `scripts/after-reboot.sh` opens it with `adb tcpip 5555`. What keeps others out is
  adb's key approval alone: only a computer whose key you approved gets in. Keep adb closed when you don't use
  it, and the auto-close time short.
- **A new computer key is approved on the phone itself:** its "Allow debugging?" question (some phones, GrapheneOS
  among them, show it only with a USB cable plugged in), or pairing in Wireless debugging at home. That's why the
  adb container keeps its key across restarts (the `adb-relay-key` volume): approve it once.

## Install

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/arikw/adb-relay"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54"></a>

- **Obtainium**: tap the button on your phone, or add `https://github.com/arikw/adb-relay` in Obtainium; it
  installs and updates the app from the releases here.
- **Or** download the APK from [Releases](https://github.com/arikw/adb-relay/releases).

The APK contains nothing about your setup: you enter your computer's address in the app, and confirm your
computer's certificate the first time it connects.

### The APK is built from this code

Each release is built and signed by the maintainer. GitHub then rebuilds the APK from the release's tag,
without the signing key, in the same pinned build environment (`build-env/`), checks that the released APK
is exactly that build plus a signature, and only then attests it. Check a downloaded APK:

    gh attestation verify adb-relay-<version>.apk --repo arikw/adb-relay

Every check is public in the repository's Actions tab (workflow "Verify release").

## Requirements

- Best: a phone where an adb shell can run `su` (for example a userdebug build), for the firewall rules that
  guard adb, and for approving new computer keys from anywhere. The app never runs as root itself; it asks
  adbd. Without root it works with less protection: see [Without root](#without-root).
- A VPN that lets the phone reach the computer (the phone only ever makes outbound connections).
- On the computer: Docker, or Podman: the commands below are written for Docker, and work the same with
  `podman` in place of `docker`. The scripts use Podman when it is installed, Docker otherwise.

## Setup

On the computer first, then the app walks you through the phone's side.

1. **The relay's TLS key** (the computer's identity; its certificate is public, the key stays here):

       mkdir -p relay/tls && cd relay/tls
       openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 7300 \
         -subj /CN=adb-relay-computer -keyout relay.key -out relay.crt
       cat relay.crt relay.key > relay.pem && chmod 600 relay.key relay.pem
       openssl x509 -in relay.crt -noout -fingerprint -sha256     # you'll compare this on the phone

2. **Start the relay** (from the project root):

       docker run -d --name adb-relay-socat --restart=unless-stopped \
         -p 7000:7000 -p 127.0.0.1:5557:5557 \
         -v "$PWD/relay:/relay:ro,Z" --entrypoint socat docker.io/alpine/socat:latest \
         -d -d -lh OPENSSL-LISTEN:7000,reuseaddr,fork,cert=/relay/tls/relay.pem,cafile=/relay/tls/phone.crt,verify=1,min-version=TLS1.3 \
         EXEC:/relay/call.sh

   It lets in only the phone whose certificate is in `relay/tls/phone.crt`. `scripts/after-reboot.sh` puts it
   there the first time it runs (step 5).
3. **Start the adb server** (`adb/build.sh` makes the image with `run` + `commit`):

       adb/build.sh
       docker run -d --name adb-relay-adb --network host --restart=unless-stopped \
         -v adb-relay-key:/root/.android localhost/adb-relay-adb

   Its adb key stays in the `adb-relay-key` volume. For a key that lives only in memory (a new one, to approve
   again, on every start) use `--tmpfs /root/.android:rw,size=1m,mode=0700` instead.

4. **Your addresses** for the scripts: `cp local.env.example local.env` and fill it in.
5. **Install the app** (above) and follow its setup steps. In short:
   - allow notifications and background use, and enter the computer's address (as the phone reaches it over
     the VPN) and port 7000;
   - at home, turn on Wireless debugging; the first time pair the adb server with it
     (`docker exec adb-relay-adb adb -P 15037 pair <address>:<pairing port> <code>`), then run
     `scripts/after-reboot.sh <wireless-debugging port>`. The first time, it also approves the app's adb key,
     copies the app's certificate to `relay/tls/phone.crt` and restarts the relay;
   - trust the computer: compare the fingerprint the app shows with the one from step 1;
   - the app then sees it is approved in adb (from then on it puts the firewall rules back by itself after a
     restart). If not, it can ask instead: with a USB cable plugged in (the phone closes its "Allow debugging?"
     question at once without one), compare the fingerprint the app shows.

## Building the app yourself

    build-env/make-image.sh       # the pinned build environment, as localhost/adb-relay-builder
    docker run --rm -v "$PWD:/p:Z" -w /p/app localhost/adb-relay-builder sh build.sh

`app/out/adb-relay-unsigned.apk` is reproducible (same commit, same bytes); `app/out/adb-relay.apk` is the same
signed with a local development key. Releases: `scripts/release.sh <version>`.

## Daily use

From a project's folder (the project's name is the folder's):

    /path/to/adb-relay/bin/phone shell getprop ro.build.version.release
    /path/to/adb-relay/bin/phone install -r app/out/app.apk

Or inside the container, naming the project: `docker exec adb-relay-adb phone my-project shell ...`.

- **A new computer key** (after the adb container or the computer restarts): the app pops up
  "A new computer asks for adb access". Compare its fingerprint with
  `docker exec adb-relay-adb cat /root/.android/fingerprint` and tap "Approve this computer". Works from
  anywhere. With the key kept in its volume this happens once per phone.
- **"This app's own adb key is no longer approved"** on the app's main card: Android dropped the app's key (it
  does when a computer is paired over Wireless debugging). `scripts/app-key.sh` approves it again from
  anywhere, through the relay. The app also uses its key once a day, so Android's 7-day limit doesn't remove it.
- **After a phone reboot**, adb stays closed on purpose. At home, turn on Wireless debugging and run
  `scripts/after-reboot.sh <wireless-debugging port>`: it puts the firewall rules back, opens adb on 5555, and
  waits for the app to call in.
- **Logs:** `docker logs -f adb-relay-socat` (one line per phone call); the app's "Commands" tab filters by
  project and by commands that ran as root.

## Notes

- adb's emulator scan is turned off in the adb container (`ADB_LOCAL_TRANSPORT_MAX_PORT=5554`): the relay's
  5557 falls in the scanned range, and a second connection would fight the real one.
- One adb connection at a time goes through the relay; share the one adb server rather than starting others.
- If the computer is reached through a port forward that keeps connections open (VS Code, for example), a dead
  call can look alive; the relay handles it by letting each new call replace the previous one.
- **A second phone** gets its own relay: the same app, set to port 7001, and a second relay container that lets
  in only its certificate (`relay/tls/phone2.crt`) and hands it to `127.0.0.1:5558`:

      docker run -d --name adb-relay-socat-2 --restart=unless-stopped \
        -p 7001:7000 -p 127.0.0.1:5558:5557 \
        -v "$PWD/relay:/relay:ro,Z" --entrypoint socat docker.io/alpine/socat:latest \
        -d -d -lh OPENSSL-LISTEN:7000,reuseaddr,fork,cert=/relay/tls/relay.pem,cafile=/relay/tls/phone2.crt,verify=1,min-version=TLS1.3 \
        EXEC:/relay/call.sh

  After its reboots: `PHONE=2 scripts/after-reboot.sh <port>` (with `PHONE2_LAN_IP` in `local.env`). `phone`
  never reaches it by default: only `phone --device <its serial> ...`, and only if the phone answering has that
  serial (`getprop ro.serialno`).
- `scripts/longrun-test.sh` checks the line every few minutes (Doze state, screen, route) and logs to
  `test-logs/` (ignored by git).

## Layout

    app/        Android app (AndroidManifest.xml, src/, res/, build.sh)
    build-env/  the pinned build environment (Containerfile, install.sh, make-image.sh)
    relay/      socat relay: call.sh (TLS keys in relay/tls/, not in git)
    adb/        adb server image: entrypoint.sh, the phone wrapper, the adb guard, build.sh
    bin/        phone: the same wrapper, run from the computer
    scripts/    after-reboot.sh, longrun-test.sh, release.sh
    docs/       social preview image, screenshots

## License

Copyright (C) 2026 Arik W. (https://wzmn.net)

Free software under the **GNU General Public License v3.0 or later** ([`LICENSE`](LICENSE)). A
commercial license is available on request: [open an issue](https://github.com/arikw/adb-relay/issues).
Details: [`LICENSING.md`](LICENSING.md). Contributions: [`CONTRIBUTING.md`](CONTRIBUTING.md).
