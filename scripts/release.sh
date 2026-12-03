#!/bin/sh
# Builds, signs and publishes a release: scripts/release.sh 1.0.0
#
# 1. Builds the unsigned APK from the committed code in the pinned build environment (build-env/).
# 2. Signs it with the release key (app/.signing-release/, never leaves this machine).
# 3. Tags the commit, pushes the tag, and creates the GitHub release with the APK.
# GitHub then rebuilds the APK from the tag without the key, checks it equals the release apart from the
# signature, and attests it (.github/workflows/verify-release.yml).
set -eu
CT=$(command -v podman >/dev/null 2>&1 && echo podman || echo docker)   # podman if installed, else docker
V=${1:?usage: scripts/release.sh <version, e.g. 1.0.0>}
cd "$(dirname "$0")/.."
[ -z "$(git status --porcelain)" ] || { echo "commit your changes first" >&2; exit 1; }
git rev-parse -q --verify "refs/tags/v$V" >/dev/null && { echo "tag v$V exists" >&2; exit 1; }
IFS=. read -r MA MI PA <<EOF
$V
EOF
CODE=$((MA * 10000 + MI * 100 + PA))
K=app/.signing-release
[ -f $K/release.keystore ] && [ -f $K/password ] || { echo "no release key in $K" >&2; exit 1; }
mkdir -p dist
APK=dist/adb-relay-$V.apk

nice -n 19 ionice -c3 "$CT" run --rm -v "$PWD:/p:Z" -w /p/app -e NO_DEV_SIGN=1 \
  -e VERSION_NAME="$V" -e VERSION_CODE="$CODE" localhost/adb-relay-builder sh build.sh
"$CT" run --rm -v "$PWD:/p:Z" -w /p localhost/adb-relay-builder sh -c "
  BT=/opt/android-sdk/build-tools/35.0.0
  \$BT/apksigner sign --alignment-preserved --v4-signing-enabled false \
    --ks $K/release.keystore --ks-key-alias release --ks-pass file:$K/password \
    --out $APK app/out/adb-relay-unsigned.apk
  \$BT/apksigner verify --print-certs $APK | grep -E 'SHA-256'"
echo "signed $APK  sha256 $(sha256sum "$APK" | cut -d' ' -f1)"

git tag -a "v$V" -m "adb-relay $V"
git -c credential.helper= -c credential.helper="!gh auth git-credential" push https://github.com/arikw/adb-relay.git "v$V"
gh release create "v$V" "$APK" --repo arikw/adb-relay --title "adb-relay $V" --notes-file - <<EOF
## Install

Download \`adb-relay-$V.apk\` below, or add this repository in [Obtainium](https://obtainium.imranr.dev).
Then follow the setup in the README.

## The APK is built from this code

GitHub rebuilds the APK from this tag without the signing key, checks that the APK here is exactly that
build plus a signature, and only then attests it. Check it yourself:

    gh attestation verify adb-relay-$V.apk --repo arikw/adb-relay

APK signing certificate SHA-256:
\`A7:D2:1C:4E:C8:A1:BB:70:AA:C5:C5:00:9D:47:B8:D6:83:9B:22:E5:20:A8:E6:AE:EF:9A:EA:47:F3:54:7F:74\`
EOF
echo "released v$V"
