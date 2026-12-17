# GoldMC — Original Minecraft Java launcher for Android

**Status: Alpha source in active development.** GoldMC is an original Android launcher, not a PojavLauncher fork.

## Game versions
GoldMC can install official vanilla versions from Mojang's version manifest, including published releases, snapshots, old alpha, and old beta entries. The catalog is ordered oldest-to-newest and supports search, type filters, progress, retry/resume of interrupted transfers, SHA-1 validation, and repair of incomplete installs. Game files are stored in GoldMC's private app directory. Users may also import an existing .minecraft folder through Android's Storage Access Framework; imported folders remain read-only. GoldMC does not redistribute Minecraft files.

## Source modules implemented (not yet build-verified)
- Kotlin + Jetpack Compose launcher UI and Android/API/ABI/RAM capability detection.
- Persisted SAF read access, version folder discovery, bounded recursive read-only tree enumeration, safe relative-path resolution, bounded byte/text reads, grouped descriptor leases, seekable per-file proxy descriptors, and a no-copy game-file access API.
- Version metadata inheritance, Maven dependency/rule parsing, native classifier detection, and asset-index/object presence inspection.
- Modern JVM/game argument expansion, legacy argument tokenization, placeholder diagnostics, and a launch-plan model.
- Android/Bionic runtime discovery, a native JNI host that attempts in-process `JNI_CreateJavaVM` startup, a launch coordinator wired to the Play button, and best-effort Java main-thread interruption on stop requests. The child ProcessBuilder route is not used for SAF-backed game launch.
- Android GLFW 3.5 platform backend source, GLFW-owned EGL window/context lifecycle, GL4ES GLES2 translation initialization, and a direct ANativeWindow Surface bridge (Android NDK build/device verification still pending).
- Persistent touch/gamepad control profiles and a landscape HUD; hardware keyboard text/key events, mouse, pointer, scroll, touch actions, and gamepad axes/buttons are routed into GLFW’s Android native event queue.
- Microsoft OAuth 2.0 authorization-code + PKCE, Xbox Live/XSTS exchange, Minecraft Services profile and Java entitlement checks, encrypted token storage, refresh, and sign-out controls (requires a registered client ID; not API-verified).
- Read-only local mod JAR discovery, basic Fabric/Quilt/Forge/NeoForge metadata inspection, named enablement profiles, and live Android memory/heap recommendations.
- Runtime archive HTTPS/SHA-256 verification, user-selected SAF ZIP import, ELF ABI validation, extraction safety limits, and stricter installed-runtime metadata/layout validation.
- Official Mojang version catalog and vanilla installer with chronological historical listing, Maven-coordinate fallback for older metadata, client logging configuration, asset downloads, integrity checks, resumable partial transfers, repair state, and paged search/filter UI.
- Versions UI showing loader and missing local dependency/asset counts.

## Not launch-ready
- A checksum-pinned Android/Bionic Java 17 and Java 21 runtime catalog; no JRE binary is bundled and no runtime has been launched on a device yet.
- Device-verified embedded JVM startup and Android-compatible game native libraries. GoldMC-installed versions already live in a normal private filesystem tree, but their required Android-native libraries and graphics backend are not yet available.
- Microsoft OAuth/Xbox/XSTS/Minecraft Services source flow is implemented, but requires a registered client ID and real-device/API entitlement testing. The Java entitlement check recognizes the expected Java product names and must be confirmed against live account responses.
- Imported SAF game trees still cannot be launched: Android document providers are not POSIX directories. GoldMC-installed versions use a normal private filesystem tree, so this specific SAF limitation does not apply to them. However, the Android NDK build, LWJGL native loading, full modern OpenGL compatibility and actual game startup are still unverified.
- The Android GLFW backend and GL4ES proc-address path are connected in source. OpenAL Soft 1.25.2 is wired for OpenSL ES. LWJGL native loading, Minecraft window creation, audio playback and actual game rendering remain unverified. GL4ES alone does not implement the full OpenGL 3.2/4.x feature set needed by many modern Minecraft versions.
- Real JVM startup validation. The selected heap is now bounded against current Android memory headroom and passed as `-Xmx`, but device-specific tuning still needs testing.
- Android keyboard, mouse, touch, and gamepad events now enter GLFW’s Android event queue; the gamepad API is populated from Android axes/buttons. End-to-end Minecraft input still needs an Android build and real-device validation.
- Mod profiles currently store enablement state in launcher preferences; applying those states to a no-copy game filesystem view and running Fabric/Forge/Quilt/NeoForge requires the remaining SAF filesystem bridge and loader runtime integration. GoldMC does not install loaders or download mods.
- The performance panel calculates current heap recommendations; the launch coordinator now clamps the selected heap against that snapshot and passes the result as `-Xmx`. Device-specific tuning still needs testing.
- Physical-device compatibility and performance testing.

## Build
The project uses Android Gradle Plugin 8.7.3, Kotlin 2.0.21, compile SDK 35, min SDK 26, and Java 17 bytecode. GitHub Actions now runs Kotlin/JVM unit tests in a separate job that does not depend on the LWJGL native build. The full Android job builds the Android-native graphics/audio libraries first, then runs Gradle tests and assembles the debug APK; the APK artifact is uploaded only after that job succeeds. A successful unit-test job does not mean the native build or APK build succeeded.

## Compatibility
Android 8.0/API 26 is the declared minimum. ARM64 is the primary target; each ABI requires a matching Android-native runtime and graphics dependencies. This does not imply support for every Android device or Minecraft version.

## Legal and security
Users must provide game files they are entitled to use. Runtime archives must be Android/Bionic-compatible and distributed under their own licenses. Runtime downloads require HTTPS and SHA-256 verification. OAuth secrets must not be committed to source control.

## Current engine work (not yet build-verified)

Recent source additions also include a native embedded-JVM host, a GLFW 3.5 Android platform backend with a Surface/input bridge, GL4ES initialization after GLFW makes EGL current, Microsoft OAuth PKCE plus Xbox/XSTS/Minecraft Services exchange with encrypted token-state storage, touch HUD and Android input routing, mod JAR metadata inspection and profiles, and live memory recommendations.

Important limits remain: Android JRE packages are available but JVM startup is not device-tested; LWJGL JNI native libraries are staged by a CI build script but have not been built yet; GL4ES does not cover all modern OpenGL features and legacy LWJGL2 is detected and blocked with a clear diagnostic until its backend exists; input reaches GLFW but has not been verified inside Minecraft; mod profile toggles are not yet applied to a mounted game filesystem; and Microsoft sign-in requires a registered client ID. Configure the latter as Gradle property `GOLDMC_MICROSOFT_CLIENT_ID` (or GitHub Actions secret of the same name) and register redirect URI `com.goldmc.launcher:/oauth2redirect`. GoldMC downloads official vanilla game files directly from Mojang; it does not redistribute them.


## Current native graphics path (source-only)

- `libglfw.so` is built from the Android-capable GLFW 3.5 source backend. GLFW owns native window and EGL context creation; GoldMC publishes the Android `Surface` as an `ANativeWindow` through a C bridge. The JVM host no longer creates a competing EGL context.
- GL4ES is linked into GLFW as a static GLES2 compatibility layer. GLFW initializes GL4ES only after its EGL context is current and routes `glfwGetProcAddress` through GL4ES before falling back to EGL.
- Keyboard events (including Unicode characters), mouse buttons, pointer motion, scrolling, touch actions, and gamepad axes/buttons are forwarded into GLFW's Android event queue. The queue is bounded to 512 events, uses a mutex-protected double buffer, and drops newest events on overflow.
- A standalone C test for the GLFW event queue passed FIFO ordering, 512-event capacity, buffer reuse, blocking wake-up, and concurrent producers. CMake configuration and native target generation also succeeded on the host with placeholder Android system libraries; this is **not** an Android compile. A pinned Ant/NDK script now builds LWJGL core, GLFW JNI, OpenGL, OpenAL and STB JNI libraries for ARM64, ARMv7, x86, and x86_64 as part of GitHub Actions; it has not yet run in CI. The Settings/Home runtime manager now offers checksum-pinned Android Java 17 and 21 archives, supports ZIP/TAR.XZ with safe symlink extraction, and selects a runtime by the Minecraft metadata Java major version. Four standalone extractor tests passed, and real Java 17/21 TAR.XZ archives were extracted and checked (including 208 and 103 symlinks respectively).
- Cursor artwork and Android clipboard integration remain no-op fallbacks. Gamepad disconnect is reset on activity pause.
- No Android SDK/NDK build, LWJGL native loading test, Minecraft window creation test, or device gameplay test has been performed. GL4ES does not provide complete OpenGL 3.2/4.x compatibility, so this backend is not yet proven for modern Minecraft.

See `docs/ENGINE_ROADMAP.md` for the implementation boundary and `THIRD_PARTY_NOTICES.md` for pinned upstream sources and licenses.
