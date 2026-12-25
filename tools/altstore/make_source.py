#!/usr/bin/env python3
"""Builds the AltStore source (source.json) for AniReco from the app that was just built.

Usage: make_source.py <AniReco.app> <AniReco.ipa> <download-url> <raw-base-url> <notes> <out-dir>

Version, build number, minimum iOS and the privacy permissions are read from the built
app's Info.plist, so the source always matches the IPA exactly (AltStore refuses to
install an app whose permissions don't match what the source lists).
"""
import json
import os
import plistlib
import sys
from datetime import datetime, timezone

app, ipa, download_url, raw_base, notes, out_dir = sys.argv[1:7]

with open(os.path.join(app, "Info.plist"), "rb") as f:
    info = plistlib.load(f)

bundle_id = info["CFBundleIdentifier"]
version = info["CFBundleShortVersionString"]
build = info["CFBundleVersion"]
privacy = {k: v for k, v in sorted(info.items()) if k.endswith("UsageDescription")}

source = {
    "name": "AniReco",
    "subtitle": "An AniList client for iPhone with AI picks from your own list.",
    "description": "Official source for AniReco. Add it in AltStore to install AniReco and get every new build as an update.",
    "iconURL": f"{raw_base}/icon.png",
    "website": "https://github.com/HARDWELL9191/AniTrack/tree/main",
    "tintColor": "#3D99FF",
    "nsfw": False,
    "featuredApps": [bundle_id],
    "apps": [
        {
            "name": "AniReco",
            "bundleIdentifier": bundle_id,
            "developerName": "HARDWELL9191",
            "subtitle": "AniList client with AI recommendations.",
            "localizedDescription": (
                "Your AniList lists and AI anime picks on iPhone.\n\n"
                "• For You: picks based on what you watched and how you rated it\n"
                "• Your lists, with one row per show, filters and sorting\n"
                "• Changes are saved straight to your AniList account\n\n"
                "Requires an AniList account for your lists. iOS 26 or later."
            ),
            "iconURL": f"{raw_base}/icon.png",
            "tintColor": "#3D99FF",
            "category": "entertainment",
            "screenshots": [],
            "versions": [
                {
                    "version": version,
                    "buildVersion": build,
                    "date": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                    "localizedDescription": notes,
                    "downloadURL": download_url,
                    "size": os.path.getsize(ipa),
                    "minOSVersion": info.get("MinimumOSVersion", "26.0"),
                }
            ],
            "appPermissions": {
                # Unsigned build: no entitlements beyond the ones AltStore adds itself when signing.
                "entitlements": [],
                "privacy": privacy,
            },
        }
    ],
    "news": [],
}

os.makedirs(out_dir, exist_ok=True)
with open(os.path.join(out_dir, "source.json"), "w") as f:
    json.dump(source, f, indent=2, ensure_ascii=False)
    f.write("\n")
print(json.dumps(source["apps"][0]["versions"][0], indent=2))
print("privacy:", list(privacy))
