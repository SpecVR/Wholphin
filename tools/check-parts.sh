#!/usr/bin/env bash
# Fails if the app is missing a playback library: Gradle only warns when it can't fetch them, and the
# result plays some films without sound.  check-parts.sh APK LIST_OF_LIBRARIES
set -euo pipefail
have=$(unzip -l "$1" | grep -oE 'lib/armeabi-v7a/[^ ]+\.so' | sed 's#.*/##' | sort -u)
missing=$(comm -13 <(echo "$have") <(sort -u "$2"))
if [ -n "$missing" ]; then echo "MISSING from $(basename "$1"):"; echo "$missing"; exit 1; fi
echo "all $(wc -l < "$2") playback parts are in $(basename "$1")"
