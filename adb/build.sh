#!/bin/sh
# Makes the image localhost/adb-relay-adb: Alpine + adb + entrypoint.sh + the `phone` wrapper.
# Made with run + commit rather than a build (`podman build` fails on some machines with an overlay
# error). Uses podman if installed, docker otherwise. Run again after editing entrypoint.sh.
set -eu
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)   # podman if installed, else docker
cd "$(dirname "$0")"
"$CT" rm -f adb-relay-adb-build >/dev/null 2>&1 || true
nice -n 19 ionice -c3 "$CT" run --name adb-relay-adb-build -v "$PWD/entrypoint.sh:/src/entrypoint.sh:ro,Z" -v "$PWD/phone:/src/phone:ro,Z" -v "$PWD/adb-guard:/src/adb-guard:ro,Z" \
  docker.io/library/alpine:3 sh -c 'apk add -q --no-cache android-tools && cp /src/entrypoint.sh /entrypoint.sh && install -m 755 /src/phone /usr/local/bin/phone && install -m 755 /src/adb-guard /usr/local/bin/adb'
"$CT" commit -q --change 'ENTRYPOINT ["/bin/sh","/entrypoint.sh"]' adb-relay-adb-build localhost/adb-relay-adb
"$CT" rm adb-relay-adb-build >/dev/null
echo "built localhost/adb-relay-adb"
