# GoldMC engine implementation roadmap

GoldMC reads existing user-selected game files only. It must not download, copy, patch, or install Minecraft game content.

## Implemented foundations
- SAF folder selection and persisted read access.
- Version folder discovery and JSON inspection.
- Device/ABI/RAM detection.
- Runtime archive installer foundation with HTTPS and SHA-256 validation.
- Launch pipeline contracts, diagnostics, OAuth configuration contract, and normalized input profile model.

## Required before a playable first launch
1. Validate build on GitHub Actions and fix all compile errors.
2. Select and audit a redistributable Android/Bionic Java 17+ runtime for supported ABIs; implement JNI/native JVM startup and lifecycle. Desktop Linux JREs are incompatible.
3. Resolve SAF documents to readable file descriptors or a safe app-private access strategy without copying game content. Validate client JAR, version JSON, libraries, assets index, asset objects, natives, and logging configuration. Missing files must be reported, not downloaded.
4. Implement version inheritance and argument expansion for modern and legacy Minecraft metadata, including classpath, JVM args, game args, placeholders, and asset properties.
5. Implement Microsoft OAuth using an owner-provided public client ID, browser-based PKCE where supported, Xbox Live authentication, XSTS, Minecraft Services entitlement/profile checks, token refresh, and secure token storage.
6. Implement Android native library loading and a compatible LWJGL/OpenGL translation stack, EGL surface lifecycle, input bridge, audio, resize/orientation handling, and crash reporting.
7. Connect MinecraftProcessEngine to the JVM provider and graphics backend; handle pause/resume, process exit, stdout/stderr, memory limits, and cleanup.
8. Add touch HUD editor, keyboard/mouse event forwarding, USB/Bluetooth gamepad discovery and configurable mappings.
9. Detect Fabric, Forge, Quilt, and NeoForge profiles; support only loader profiles whose required files already exist locally.
10. Test on physical Android devices across API 26+, ARM64 first. Other ABIs require separate runtime and native graphics artifacts.

## Current limitations
The interfaces in LaunchPipeline.kt, MicrosoftAccount.kt, and ControlProfiles.kt are integration contracts, not implementations of a JVM, renderer, OAuth exchange, or running Minecraft process. No game files are fetched. Do not label the launcher playable until a physical-device launch reaches the Minecraft title screen.