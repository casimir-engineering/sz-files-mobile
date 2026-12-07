#!/bin/bash
# Vendors Shenzhen Friends into SZ Files from a monorepo checkout (casimir-engineering/shenzhen-apps), at the commit
# that checkout has checked out, and records that commit in friends-core/friends.lock:
#
#   - friends-core/src/main/java   the Kotlin half (tauri/android/src/main/java), the Tauri API stand-in
#                                  (android/shim) and the facade (android/embed), unchanged
#   - friends-core/src/main/res, AndroidManifest.xml, consumer-rules.pro
#   - friends-core/src/main/jniLibs/arm64-v8a/libszfriends_android.so   (core-rs/tools/android-so.sh)
#   - friends/src/main/assets/friends-panel/                            the React panel (apps/3d/src/friends) built
#                                                                       with friends/panel/ as its page
#
#   tools/update-friends.sh [--no-so-build] <monorepo checkout>
#
# The checkout must be clean (what is built is exactly its commit). --no-so-build copies the library that checkout
# already built (apps/pdf/portable/build/friends/android/jniLibs) instead of building it again; it must be newer than
# the commit. Needs: rustup stable with aarch64-linux-android, cargo-ndk and an NDK (android-so.sh), and node with
# the monorepo's apps/3d dependencies installed (in the checkout or in the repository's main checkout).
set -euo pipefail

build_so=1
if [ "${1:-}" = "--no-so-build" ]; then build_so=0; shift; fi
mono=${1:?usage: tools/update-friends.sh [--no-so-build] <monorepo checkout>}
mono=$(cd "$mono" && pwd)
here=$(cd "$(dirname "$0")/.." && pwd)

commit=$(git -C "$mono" rev-parse HEAD)
if [ -n "$(git -C "$mono" status --porcelain --untracked-files=no)" ]; then
    echo "$mono has local changes: commit them or use a clean checkout" >&2
    exit 1
fi
friends=$mono/apps/pdf/portable/friends
[ -f "$friends/docs/android-embedding.md" ] || { echo "no Friends Android embedding at $commit" >&2; exit 1; }
mac_version=$(sed -n 's/^MAC_VERSION ?= //p' "$mono/apps/pdf/portable/Makefile")
mac_build=$(sed -n 's/^MAC_BUILD ?= //p' "$mono/apps/pdf/portable/Makefile")
helper_build=$(echo "$mac_version" | awk -F. -v b="$mac_build" '{ printf "%02d%02d%02d%02d", $1, $2, $3, b }')

# The native library, arm64-v8a only: SZ Files ships for arm64 phones and tablets (and the arm64 emulators).
so=$mono/apps/pdf/portable/build/friends/android/jniLibs/arm64-v8a/libszfriends_android.so
if [ $build_so = 1 ]; then
    "$friends/core-rs/tools/android-so.sh" arm64-v8a
else
    [ -f "$so" ] || { echo "no built library at $so" >&2; exit 1; }
    built=$(stat -f %m "$so")
    committed=$(git -C "$mono" log -1 --format=%ct)
    [ "$built" -ge "$committed" ] || { echo "$so is older than $commit: build it again" >&2; exit 1; }
fi

core=$here/friends-core/src/main
rm -rf "$core/java" "$core/res" "$core/jniLibs"
mkdir -p "$core/java" "$core/jniLibs/arm64-v8a"
cp -R "$friends/tauri/android/src/main/java/." "$core/java/"
cp -R "$friends/android/shim/." "$core/java/"
cp -R "$friends/android/embed/." "$core/java/"
cp -R "$friends/tauri/android/src/main/res" "$core/res"
cp "$friends/tauri/android/src/main/AndroidManifest.xml" "$core/AndroidManifest.xml"
cat "$friends/tauri/android/consumer-rules.pro" "$friends/android/consumer-rules.pro" > "$here/friends-core/consumer-rules.pro"
cp "$so" "$core/jniLibs/arm64-v8a/"

# The panel: Shenzhen 3D's React panel, unchanged, in friends/panel/'s page; one classic script and one stylesheet,
# so the WebView loads it from the APK's assets without a server.
modules=$mono/apps/3d/node_modules
if [ ! -d "$modules/vite" ]; then
    main=$(cd "$(git -C "$mono" rev-parse --git-common-dir)/.." && pwd)
    modules=$main/apps/3d/node_modules
fi
[ -d "$modules/vite" ] || { echo "install apps/3d's dependencies (npm ci) in $mono or its main checkout" >&2; exit 1; }
out=$here/friends/src/main/assets/friends-panel
rm -rf "$out"
SZF_PANEL_SRC="$mono/apps/3d/src/friends" SZF_NODE_MODULES="$modules" SZF_PANEL_OUT="$out" \
    node "$modules/vite/bin/vite.js" build --config "$here/friends/panel/vite.config.mjs" --logLevel warn

so_sha=$(shasum -a 256 "$core/jniLibs/arm64-v8a/libszfriends_android.so" | cut -d' ' -f1)
panel_sha=$(cd "$out" && find . -type f | sort | xargs shasum -a 256 | shasum -a 256 | cut -d' ' -f1)
cat > "$here/friends-core/friends.lock" <<EOF
# Written by tools/update-friends.sh; do not edit. What friends-core/ and friends/src/main/assets/friends-panel/
# were built from.
url=https://github.com/casimir-engineering/shenzhen-apps
commit=$commit
helper_build_number=$helper_build
so_arm64_v8a_sha256=$so_sha
panel_sha256=$panel_sha
EOF
echo "Friends $commit (helper $helper_build) vendored"
ls -l "$core/jniLibs/arm64-v8a/libszfriends_android.so" "$out"/*
