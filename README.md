file: /sec/root/mcp-agent/GoldMC-work/README.md
lines 1-35 of 35

# GoldMC — Original Minecraft Java launcher for Android

**Status: Alpha 0.2 source foundation.** GoldMC is an original Android launcher, not a PojavLauncher fork.

## User-owned game files
GoldMC does not download, install, or redistribute Minecraft game files. The user selects an existing `.minecraft` directory, its `versions` directory, or an individual version directory through Android's Storage Access Framework. GoldMC persists read access and scans version folders for matching `<version>.json` metadata and optional `<version>.jar` files. Files remain in their original location.

## Implemented
- Kotlin + Jetpack Compose launcher UI.
- Android/API/ABI/RAM capability detection.
- User-selected Minecraft folder access with persisted Android document-tree permission.
- Existing version-folder discovery; no game file downloading or installation.
- Configurable memory target UI (not yet enforced by a game process).
- Generic HTTPS/SHA-256 checked Android Java runtime archive installer foundation.
- GitHub Actions debug APK workflow.

## Not yet implemented / not launch-ready
- A vetted Android/Bionic Java runtime catalog and device-tested runtime packages.
- Java VM process invocation and lifecycle management.
- Microsoft/Xbox authentication and Minecraft entitlement validation. A registered Microsoft application/client ID and OAuth configuration are required before this can be enabled.
- Minecraft classpath/library/native dependency resolution for user-imported versions. GoldMC will not download missing game files; missing dependencies must be reported to the user.
- OpenGL ES/Vulkan translation backend and renderer integration.
- Touchscreen controls, keyboard/mouse mappings, controller input routing.
- Fabric/Forge/Quilt/NeoForge mod-loader compatibility and mod management.
- Effective runtime memory limits, crash reporting, and device-specific performance tuning.

## Build
The project uses Android Gradle Plugin 8.7.3, Kotlin 2.0.21, compile SDK 35, min SDK 26, and Java 17 bytecode. GitHub Actions builds the debug APK.

## Compatibility
Android 8.0/API 26 is the declared minimum. ARM64 is the primary target; each ABI requires a matching Android-native runtime and graphics dependencies. This does not imply support for every Android device or Minecraft version.

## Legal and security
Users must provide game files they are entitled to use. Runtime archives must be Android/Bionic-compatible and distributed under their own licenses. Runtime downloads require HTTPS and SHA-256 verification. OAuth secrets must not be committed to source control.