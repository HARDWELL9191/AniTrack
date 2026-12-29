// swift-tools-version: 6.3

import PackageDescription

// MPVUI 0.14.0 (LePips/MPVUI, MIT), its Swift sources with a few changes (search for "JellyReco:"), with
// the native library replaced by JellyReco's build: the same MPVUI recipe built from source on
// GitHub Actions without its GPL parts (LGPL), with the newest libraries plus JellyReco's mpv patches (libmpv/patches/mpv on the libmpv-build branch,
// workflow "libmpv build"). Android and test targets are left out.
//
// The builds are kept on the repo's libmpv-binaries branch (libmpv-jr-<build number>/), not in its
// Releases. To move to a new library build: put its zip URL and sha256 below.
let package = Package(
    name: "MPVUI",
    platforms: [
        .iOS(.v18),
        .macOS(.v15),
        .tvOS(.v18),
    ],
    products: [
        .library(name: "MPVCore", targets: ["MPVCore"]),
        .library(name: "MPVUI", targets: ["MPVUI"]),
    ],
    dependencies: [],
    targets: [
        .target(
            name: "CMPV",
            dependencies: ["Libmpv"],
            path: "Sources/CMPV",
            publicHeadersPath: "include"
        ),
        .target(name: "MPVCore", dependencies: ["CMPV"], path: "Sources/MPVCore", resources: [.process("PrivacyInfo.xcprivacy")]),
        .target(
            name: "MPVUI",
            dependencies: [
                "Libmpv",
                "MPVCore",
                .target(name: "_MPVUIPictureInPicture", condition: .when(platforms: [.macOS])),
            ],
            path: "Sources",
            exclude: ["MPVCore", "CMPV", "Player/PictureInPicture/_MPVUIPictureInPicture"],
            sources: ["Engine", "Models", "Player", "Views", "MPVCoreExports.swift"],
            resources: [.process("PrivacyInfo.xcprivacy")],
            linkerSettings: [
                .linkedFramework("AVFoundation"),
                .linkedFramework("AVKit"),
                .linkedFramework("CoreImage"),
                .linkedFramework("AudioToolbox"),
                .linkedFramework("CoreAudio"),
                .linkedFramework("CoreFoundation"),
                .linkedFramework("CoreGraphics"),
                .linkedFramework("CoreMedia"),
                .linkedFramework("CoreText"),
                .linkedFramework("CoreVideo"),
                .linkedFramework("Foundation"),
                .linkedFramework("IOSurface"),
                .linkedFramework("Metal"),
                .linkedFramework("QuartzCore"),
                .linkedFramework("Security"),
                .linkedFramework("VideoToolbox"),
                .linkedFramework("AppKit", .when(platforms: [.macOS])),
                .linkedFramework("OpenGL", .when(platforms: [.macOS])),
                .linkedFramework("IOKit", .when(platforms: [.macOS])),
                .linkedFramework("UIKit", .when(platforms: [.iOS, .tvOS, .visionOS])),
                .linkedLibrary("bz2"),
                .linkedLibrary("iconv"),
                .linkedLibrary("expat"),
                .linkedLibrary("resolv"),
                .linkedLibrary("xml2"),
                .linkedLibrary("z"),
                .linkedLibrary("c++"),
            ]
        ),
        .target(
            name: "_MPVUIPictureInPicture",
            path: "Sources/Player/PictureInPicture/_MPVUIPictureInPicture",
            publicHeadersPath: "include",
            linkerSettings: [.linkedFramework("AppKit", .when(platforms: [.macOS]))]
        ),
        // LIBMPV_BINARY_BEGIN (SwiftPM only accepts the zip if its sha256 matches the checksum)
        .binaryTarget(
            name: "Libmpv",
            url: "https://raw.githubusercontent.com/HARDWELL9191/AniTrack/libmpv-binaries/libmpv-jr-27/Libmpv.xcframework.zip",
            checksum: "948f0e5a78edd8882bd2a572f2f9778e3c5abf2b0fc9ec07b21123d6bfc0f51b"
        ),
        // LIBMPV_BINARY_END
    ],
    swiftLanguageModes: [.v6]
)
