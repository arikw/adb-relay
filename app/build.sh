#!/bin/sh
# Builds the app without Gradle: aapt2 + javac + d8 + zipalign, in the pinned build environment
# (build-env/). The unsigned APK is reproducible: the same commit gives the same bytes anywhere, which
# is what lets GitHub check a release (see .github/workflows/verify-release.yml).
#
# From the project root:
#   build-env/make-image.sh            # once (makes localhost/adb-relay-builder)
#   docker run --rm -v "$PWD:/p:Z" -w /p/app localhost/adb-relay-builder sh build.sh    # or podman run
#
# Output: out/adb-relay-unsigned.apk, and out/adb-relay.apk signed with a local development key
# (.signing/, made on first use, not in git). Releases are signed separately: scripts/release.sh.
# VERSION_NAME / VERSION_CODE override the version (release.sh sets them).
#
# PRIVATE=1: the owner's private build, with additions from app/private/ (not in git; private/build.sh says what
# they add). Releases are built without it: none of that is in them.
set -eu
SDK=${ANDROID_HOME:-/opt/android-sdk}
BT=$SDK/build-tools/35.0.0
JAR=$SDK/platforms/android-35/android.jar
VERSION_NAME=${VERSION_NAME:-1.0.0-dev}
VERSION_CODE=${VERSION_CODE:-100}
export TZ=UTC LC_ALL=C
rm -rf out && mkdir -p out/gen out/classes out/dex

"$BT/aapt2" compile --dir res -o out/res.zip
MANIFEST=AndroidManifest.xml
SRC="src out/gen"
if [ "${PRIVATE:-}" = 1 ]; then
  [ -f private/build.sh ] || { echo "PRIVATE=1 needs app/private/ (not in git)"; exit 1; }
  . ./private/build.sh      # may change MANIFEST and add to SRC
fi
"$BT/aapt2" link -I "$JAR" --manifest $MANIFEST \
  --min-sdk-version 31 --target-sdk-version 35 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java out/gen -o out/unsigned.apk out/res.zip

javac -nowarn -source 11 -target 11 -encoding UTF-8 -classpath "$JAR" -d out/classes \
  $(find $SRC -name '*.java' | sort) 2>&1 | grep -v 'bootstrap classpath' || true
[ -n "$(find out/classes -name '*.class')" ] || { echo "javac failed"; exit 1; }

"$BT/d8" --release --lib "$JAR" --min-api 31 --output out/dex $(find out/classes -name '*.class' | sort)
# Fixed timestamp for the zip entry, so the APK doesn't depend on when it was built.
touch -d '1981-01-01 00:00:00' out/dex/classes.dex
(cd out/dex && "$BT/aapt" add ../unsigned.apk classes.dex >/dev/null)
"$BT/zipalign" -f 4 out/unsigned.apk out/adb-relay-unsigned.apk
rm out/unsigned.apk
echo "built out/adb-relay-unsigned.apk ($(sha256sum out/adb-relay-unsigned.apk | cut -c1-16)...)"

[ "${NO_DEV_SIGN:-}" = 1 ] && exit 0
mkdir -p .signing
if [ ! -f .signing/relay.keystore ]; then
  keytool -genkeypair -keystore .signing/relay.keystore -storepass adbrelay -keypass adbrelay \
    -alias relay -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=adb-relay" >/dev/null 2>&1
fi
"$BT/apksigner" sign --alignment-preserved --ks .signing/relay.keystore --ks-pass pass:adbrelay --key-pass pass:adbrelay \
  --out out/adb-relay.apk out/adb-relay-unsigned.apk
echo "built out/adb-relay.apk (development key)"
