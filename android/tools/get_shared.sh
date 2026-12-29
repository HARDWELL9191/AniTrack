#!/bin/bash
# The test cases all JellyReco apps share, from the iPhone app's released branch (never a copy kept here).
set -e
cd "$(dirname "$0")/../.."
git fetch -q --depth 1 origin +refs/heads/jellyfin:refs/remotes/origin/jellyfin +refs/heads/jellyreco:refs/remotes/origin/jellyreco
mkdir -p android/app/src/test/resources
git show origin/jellyfin:tools/track_cases.json > android/app/src/test/resources/track_cases.json
git show origin/jellyreco:jellyreco/tools/track_cases.json | cmp - android/app/src/test/resources/track_cases.json || { echo "::error::the iPhone's and the PC's track_cases.json differ"; exit 1; }
