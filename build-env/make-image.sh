#!/bin/sh
# Makes localhost/adb-relay-builder, the same image as Containerfile, with run + commit
# (`podman build` fails on some machines with an overlay error). Uses podman if installed, docker otherwise.
set -eu
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)   # podman if installed, else docker
cd "$(dirname "$0")"
BASE=$(sed -n 's/^FROM //p' Containerfile)
"$CT" rm -f adb-relay-builder-tmp >/dev/null 2>&1 || true
nice -n 19 ionice -c3 "$CT" run --name adb-relay-builder-tmp -v "$PWD/install.sh:/tmp/install.sh:ro,Z" "$BASE" sh /tmp/install.sh
"$CT" commit -q --change 'ENV ANDROID_HOME=/opt/android-sdk' --change 'WORKDIR /p/app' adb-relay-builder-tmp localhost/adb-relay-builder
"$CT" rm adb-relay-builder-tmp >/dev/null
echo "built localhost/adb-relay-builder"
