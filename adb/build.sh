#!/bin/sh
# Makes the image localhost/adb-relay-adb: Alpine + adb + entrypoint.sh + the `phone` wrapper.
# `podman build` fails on this machine (overlay "invalid argument", with or without a context folder),
# so the image is made with run + commit instead. Run again after editing entrypoint.sh.
set -eu
cd "$(dirname "$0")"
podman rm -f adb-relay-adb-build >/dev/null 2>&1 || true
nice -n 19 ionice -c3 podman run --name adb-relay-adb-build -v "$PWD/entrypoint.sh:/src/entrypoint.sh:ro,Z" -v "$PWD/phone:/src/phone:ro,Z" \
  docker.io/library/alpine:3 sh -c 'apk add -q --no-cache android-tools && cp /src/entrypoint.sh /entrypoint.sh && install -m 755 /src/phone /usr/local/bin/phone'
podman commit -q --change 'ENTRYPOINT ["/bin/sh","/entrypoint.sh"]' adb-relay-adb-build localhost/adb-relay-adb
podman rm adb-relay-adb-build >/dev/null
echo "built localhost/adb-relay-adb"
