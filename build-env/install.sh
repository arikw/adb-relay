#!/bin/sh
# Installs the Android SDK pieces the app needs, at fixed versions, into an Ubuntu + JDK 17 image.
# Used by Containerfile (on GitHub) and by make-image.sh (here), so both build with the same tools.
# Not Alpine: aapt2 and zipalign are glibc binaries.
set -eu
CMDLINE_TOOLS=commandlinetools-linux-16111833_latest.zip
ANDROID_HOME=/opt/android-sdk
apt-get update
apt-get install -y --no-install-recommends unzip curl
rm -rf /var/lib/apt/lists/*
mkdir -p $ANDROID_HOME/cmdline-tools
curl -fsSL -o /tmp/ct.zip https://dl.google.com/android/repository/$CMDLINE_TOOLS
unzip -q /tmp/ct.zip -d $ANDROID_HOME/cmdline-tools
mv $ANDROID_HOME/cmdline-tools/cmdline-tools $ANDROID_HOME/cmdline-tools/latest
rm /tmp/ct.zip
yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses > /dev/null
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --install "platforms;android-35" "build-tools;35.0.0" > /dev/null
