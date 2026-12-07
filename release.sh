#!/bin/zsh
# Builds a release of SZ Files and, with --publish, puts it on GitHub, where the app's updater finds it.
#
#   ./release.sh 0.1            dry run: bumps the version, builds dist/0.1/, prints what it would publish
#   ./release.sh 0.1 --publish  the same, then commits the version and notes, pushes and creates the GitHub release v0.1
#
# Notes go in release-notes/<version>.md: a few "- " highlight bullets (shown in the app's update window and
# notification, under 500 characters), a line with only "---", then the detailed notes. See
# shenzhen-apps/docs/RELEASE-NOTES.md for what belongs in them.
#
# What it builds: the release variant, package com.intuition.szfiles, signed with this Mac's debug key
# (~/.android/debug.keystore). An update only installs when it is signed with the same key as the installed app,
# so the build stops unless the APK carries the certificate below.
set -e
cd "${0:A:h}"
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk} JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
PATH=$JAVA_HOME/bin:$PATH
BT=$ANDROID_HOME/build-tools/36.0.0
CERT=3cba6bd5760eed14ae08b4c911b49aea18a8ae17d61722554b67f9c2c12e04ad
REPO=casimir-engineering/sz-files-mobile

version=$1; publish=$2
[[ -n $version ]] || { echo "usage: ./release.sh <version> [--publish]"; exit 1; }
[[ $version =~ ^[0-9]+(\.[0-9]+)*$ ]] || { echo "version must be numbers and dots, like 0.1"; exit 1; }
notes=release-notes/$version.md
[[ -f $notes ]] || { echo "missing $notes"; exit 1; }

# The updater is how every later fix reaches people: never publish one that hasn't passed its end-to-end check.
updater_fp=$(cat updates/src/main/java/com/intuition/updates/*.java | shasum -a 256 | cut -d' ' -f1)
[[ $updater_fp == "$(cat updater-tested.sha256 2>/dev/null)" ]] || {
  echo "The updater changed since its last end-to-end check: run ../sz-tunnel/tools/updater-e2e/run.sh first."; exit 1; }
grep -qE '^[[:space:]]*---[[:space:]]*$' $notes || { echo "$notes needs a line with only --- under the highlights"; exit 1; }
highlights=$(awk '/^[[:space:]]*---[[:space:]]*$/{exit} {print}' $notes)
[[ -n ${highlights//[[:space:]]/} ]] || { echo "$notes has no highlights above ---"; exit 1; }
(( ${#highlights} <= 500 )) || { echo "highlights are ${#highlights} characters; keep them under 500"; exit 1; }

current=$(sed -nE 's/^szfilesVersionName=(.*)$/\1/p' gradle.properties)
code=$(sed -nE 's/^szfilesVersionCode=([0-9]+)$/\1/p' gradle.properties)
if [[ $current != $version ]]; then
  code=$((code + 1))
  sed -i '' -E "s/^szfilesVersionCode=[0-9]+$/szfilesVersionCode=$code/; s/^szfilesVersionName=.*$/szfilesVersionName=$version/" gradle.properties
  echo "version $current -> $version (code $code)"
fi

./gradlew :app:assembleRelease -q
built=app/build/outputs/apk/release/app-release.apk
signer=$($BT/apksigner verify --print-certs $built | sed -nE 's/^Signer #1 certificate SHA-256 digest: //p; s/^V2 Signer: certificate SHA-256 digest: //p' | head -1)
[[ $signer == $CERT ]] || { echo "$built is signed with $signer, not the key the installed app uses ($CERT); build on the Mac that holds it"; exit 1; }

out=dist/$version; mkdir -p $out
apk=SZFiles.apk   # same name every release: the README's download button points at it
cp $built $out/$apk
(cd $out && shasum -a 256 $apk > SHA256SUMS.txt)
echo "built $out/$apk (code $code)"; cat $out/SHA256SUMS.txt

if [[ $publish == --publish ]]; then
  git diff --quiet gradle.properties && git ls-files --error-unmatch $notes >/dev/null 2>&1 \
    || { git add gradle.properties $notes; git commit -qm "SZ Files $version"; }
  git push -q
  gh release create v$version $out/$apk $out/SHA256SUMS.txt --repo $REPO --notes-file $notes --title "SZ Files $version"
else
  echo "dry run: would commit the version and notes, push, and run"
  echo "  gh release create v$version $out/$apk $out/SHA256SUMS.txt --repo $REPO --notes-file $notes --title \"SZ Files $version\""
fi
