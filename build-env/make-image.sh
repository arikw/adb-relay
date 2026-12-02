#!/bin/sh
# Makes localhost/adb-relay-builder, the same image as Containerfile, with podman run + commit
# (`podman build` fails on some machines with an overlay error).
set -eu
cd "$(dirname "$0")"
BASE=$(sed -n 's/^FROM //p' Containerfile)
podman rm -f adb-relay-builder-tmp >/dev/null 2>&1 || true
nice -n 19 ionice -c3 podman run --name adb-relay-builder-tmp -v "$PWD/install.sh:/tmp/install.sh:ro,Z" "$BASE" sh /tmp/install.sh
podman commit -q --change 'ENV ANDROID_HOME=/opt/android-sdk' --change 'WORKDIR /p/app' adb-relay-builder-tmp localhost/adb-relay-builder
podman rm adb-relay-builder-tmp >/dev/null
echo "built localhost/adb-relay-builder"
