# GoldMC execution and graphics integration notes

## Core execution engine
- Added an NDK-built native JNI host.
- The host dynamically loads the selected Android/Bionic runtime libjvm.so, calls JNI_CreateJavaVM, resolves the requested Java main class, and invokes main(String[]) in-process.
- `GoldMcLaunchCoordinator` now builds a launch plan and checks account, ABI-matched runtime, native bridge, and diagnostics from the Play button. `AndroidMinecraftExecutionEngine` opens classpath JARs through `SafClasspathBridge` and keeps proxy descriptors alive while the VM runs. GoldMC-managed vanilla versions are downloaded into the private game directory; imported SAF game files are not copied.
- `SafGameFileAccess` provides read-only relative lookup, listing, bounded metadata reads, and seekable descriptors for individual files without copying.
- The child ProcessBuilder route is not used.
- Runtime/JVM ABI compatibility, JVM invocation support, classpath loading from /proc/self/fd, and actual game startup still require device tests.
- SAF-backed assets, natives, saves, config, and a complete POSIX-compatible filesystem view are not yet mounted. Individual files can be opened as proxy descriptors, but Minecraft expects ordinary directory/file paths. The launch coordinator therefore blocks Play with `SAF_GAME_ROOT_NOT_MOUNTED` instead of starting an incomplete session.
- Stop requests now attempt to interrupt the embedded Java main thread through JNI. This remains best-effort; Minecraft or native libraries may ignore interruption, and forced JVM termination is not guaranteed.

## Graphics and rendering host
- Added an Android SurfaceView host that publishes the Android `Surface` as an `ANativeWindow` to GLFW. GLFW now owns EGL/window creation; the Kotlin-side competing EGL render thread was removed. GL4ES initializes after GLFW makes the context current.
- This proves only the Android surface/context lifecycle. It is not Minecraft rendering.
- Minecraft Java Edition desktop OpenGL/LWJGL calls still require a compatible translation implementation and native libraries for each supported ABI. No third-party binaries are bundled or claimed as complete.
- The render host currently clears the surface as a lifecycle test; it does not draw Minecraft frames.

## Build
- Gradle is configured to compile the native JNI library for ARM64, ARMv7, x86, and x86_64 using Android NDK 27.2.12479018 and CMake 3.22.1.
- Compilation and physical-device validation have not yet been performed.

## Milestones 3–5: account, input, mods, and performance (source pass)

### 3. Microsoft account
- Added Microsoft consumer-account OAuth authorization-code flow with PKCE and `XboxLive.signin` / `offline_access` scopes.
- Added Xbox Live, XSTS, Minecraft Services token exchange, profile lookup, Java entitlement-name validation, token refresh, and sign-out.
- OAuth state and Minecraft session are encrypted with AES-GCM using Android Keystore-backed keys.
- Requires the app's Microsoft client ID in `GOLDMC_MICROSOFT_CLIENT_ID`, redirect URI `com.goldmc.launcher:/oauth2redirect`, and live account validation. No client ID has been supplied and no auth flow has been tested.

### 4. Controls
- Added touch HUD actions, default keyboard and mouse bindings, common gamepad button/D-pad mappings, joystick-axis dead-zone handling, mouse movement and scroll routing, and persisted profiles.
- Input events are forwarded into GLFW’s bounded Android native queue. They are not yet verified end-to-end inside Minecraft because Android NDK compilation and device gameplay testing remain pending.

### 5. Mod profiles and performance
- Added read-only discovery of local `.jar` files under the selected game's `mods` folder and bounded inspection of Fabric, Quilt, Forge, NeoForge, and legacy metadata.
- Added named enablement profiles saved in launcher preferences. These choices do not yet alter the mod files or the classpath because a no-copy SAF filesystem mount and loader-specific launch integration remain outstanding.
- Added live total/available RAM, Android app heap limit, process PSS, low-memory detection, and a conservative recommended JVM heap calculation. The launch coordinator now caps the selected heap and passes it through the JVM `-Xmx` argument; device validation remains.

### Verification status
- `git diff --check` passes for this source pass.
- No Gradle/Android NDK build, OAuth exchange, physical controller test, mod-loader launch, or Minecraft gameplay test has been run.


## Latest three-stage implementation pass

### Stage 1 — execution engine integration
- Added `GoldMcLaunchCoordinator`, which builds the selected version's plan, injects Microsoft session identity, checks the installed ABI-matched Android JVM and native bridge, and exposes blocking diagnostics.
- Wired the Home screen Play button to this coordinator. It reports blockers rather than claiming the game started when the prerequisites are incomplete.
- Added observable engine running/error state and a best-effort JNI interrupt of the embedded Java main thread for stop requests.

### Stage 2 — no-copy SAF file access and runtime selection
- Added `SafGameFileAccess` for read-only document lookup, listing, bounded text reads, and seekable proxy descriptors for individual files.
- Fixed descriptor bookkeeping so closed proxy descriptors are removed from the bridge's live set.
- Runtime selection now follows Android's ABI preference order and verifies that `libjvm.so` resolves inside the selected runtime directory.
- Remaining blocker: Android's SAF document provider is not a POSIX directory. A complete no-copy filesystem view for Minecraft assets, saves, configs and native files is still required; individual descriptors are not enough.

### Stage 3 — graphics host hardening
- Added explicit RGBA surface format and EGL capability reporting (GL version, renderer, vendor, extensions).
- GL4ES is now connected to GLFW’s EGL context and proc-address path. It is only a GLES2 compatibility layer; full desktop OpenGL 3.2/4.x support and a working Minecraft frame renderer remain unverified.

### Verification
- `git diff --check` passed.
- Native C++ passed `clang++ -fsyntax-only` against host JNI headers and an Android log stub. This is not an Android NDK compile.
- No Gradle build was run, per the source-first workflow. No device/JVM/gameplay test has been performed.


## Follow-up hardening pass

- Extended the read-only SAF game-file API with bounded recursive directory enumeration, grouped descriptor leases, and bounded byte reads. This still does not emulate POSIX directory semantics or `java.io.File`; it is a safe document-provider API only.
- Hardened relative-path handling and directory checks against provider-specific document IDs.
- Tightened imported runtime discovery: runtime metadata must be inside the app runtime root, ABI must match a supported Android ABI, `release` metadata and an in-tree `libjvm.so` must exist, and runtime archive layout must declare `JAVA_VERSION` and contain a Java executable.
- No Android Gradle build or device test was run in this source-only pass.


## Graphics host extension

- Added `GoldMcRenderer` callbacks for EGL surface creation/destruction, viewport changes, and per-frame drawing. Callbacks run on the dedicated EGL thread and receive frame dimensions, bounded frame delta, frame index, and GL capability information.
- Added GLES version and texture/renderbuffer limit reporting. The default remains a simple surface-clear fallback.
- GLFW and GL4ES are now connected in source, but the LWJGL JNI libraries have not yet been built/loaded on Android and the Minecraft renderer has not been tested.


## Runtime memory integration

- `GoldMcLaunchCoordinator` now takes a fresh Android memory snapshot before preparing a launch, caps the selected heap to the conservative current recommendation, and passes that value into the launch plan's `-Xmx` argument. It records a warning when the user's requested value is reduced or Android reports low-memory conditions.
- This is argument-level heap enforcement; embedded-JVM memory behavior and safe limits still require device testing.


## Input and renderer lifecycle hardening (latest source pass)

- Expanded controller analog handling: left stick movement, right stick camera deltas (including common Z/RZ and RX/RY layouts), and analog triggers for attack/use. Trigger thresholds and stick dead zones prevent idle drift.
- Input actions now track the individual physical source holding them. Releasing a trigger no longer cancels an action still held by a keyboard key, controller button, or touch control. Multiple controllers/devices can hold the same action without premature release.
- EGL render host now observes renderer replacement while the surface is active and calls surface-created/destroyed lifecycle callbacks when switching renderers. Frame pacing was reduced from an approximately 125 FPS loop to an approximately 60 FPS loop to avoid unnecessary battery/CPU use.
- Version JSON reads are now capped at 8 MiB. Mod inspection is bounded to 5,000 local JARs and 20,000 ZIP entries per archive to avoid unbounded metadata scans.
- These improvements harden Android input, rendering lifecycle, and metadata inspection. Input now enters GLFW’s Android event queue; end-to-end game control and modern desktop-GL compatibility remain major blockers.
- `git diff --check` passes. No Gradle/NDK build or device test was run.


## Three additional source milestones

### Touch controls and focus lifecycle
- Added drag-to-look camera input on the unused touch-screen area while keeping movement/action HUD buttons above that surface. The look surface tracks pointer IDs so a second finger does not reset the primary look gesture.
- HUD buttons now track their own pointer and release on cancellation/up, and the game activity releases held inputs when paused or losing window focus to avoid stuck movement after app switching.
- These events now flow into GLFW’s native Android event queue; device testing is still required to confirm Minecraft responds correctly.

### Mod profile management
- Added safe profile rename and delete operations, protects the built-in Default profile, prevents case-insensitive duplicate names, and atomically migrates the active-profile selection and stored enabled-mod set.
- Mod enable/disable changes now reject filenames that are not in the current discovered file set. Profile toggles remain metadata only until the loader/classpath pipeline can consume them.

### SAF directory scan hardening
- Added a 50,000-entry per-directory safety ceiling and rejects provider-returned names containing path separators, dot traversal names, or NUL characters.
- Listing a path now verifies that the target is actually a directory before querying its children. This keeps malformed or unusually large document providers from being treated as a normal game tree.

### Verification
- `git diff --check` passes. No Gradle/NDK build or device test was run; the project still has no checked-in Gradle wrapper in the working tree.


## Three further platform/session milestones

### Persistent performance settings and thermal awareness
- The chosen JVM heap size is now persisted in app preferences and restored after relaunch.
- Settings now display Android thermal status (where the platform exposes it) alongside live RAM and PSS. GoldMC does not bypass Android thermal throttling; the value is informational until adaptive render-quality controls are connected.

### Game audio session lifecycle
- Game display requests Android game-audio focus on resume and abandons it on pause/destroy. Focus loss marks the future mixer as unfocused and releases held input to avoid continued movement while another app owns audio.
- Audio focus coordination remains in the activity. OpenAL Soft is now vendored and configured for Android OpenSL ES, but no game sound has been verified on a device.

### Full-screen game session behavior
- The game view now hides system bars using immersive sticky behavior and requests that the screen remain awake during gameplay; both are restored/released when the activity is destroyed.
- These are Android activity lifecycle improvements and do not resolve the missing LWJGL graphics bridge or filesystem mount.

### Verification
- `git diff --check` passes. No Android build, native NDK build, or physical-device test was run for this pass.

- Launch preparation now includes a warning when Android reports severe or higher thermal pressure; this remains advisory and does not override OS thermal management.


## Additional launcher-management milestones

### Persistent game-library selection
- GoldMC now restores the previously selected version after relaunch when the saved SAF folder permission is still valid.
- Changing the selected version persists its ID. If the saved version is no longer present in the selected folder, GoldMC safely falls back to the first detected local version.
- This does not bypass Android document-provider permission revocation; if access is revoked, the user must select the game folder again.

### Mod profile management UI
- The Mods tab now exposes active-profile rename and delete actions, displays operation errors, and protects the built-in Default profile through the manager's validation rules.
- Profile selection, creation, rename and deletion are now accessible from the launcher UI.
- Enablement still remains launcher metadata only; selected profiles are not applied to Minecraft's classpath or mod filesystem until the VFS/loader integration exists.

### Installed runtime management UI
- Home now lists installed runtime packages that pass the manager's metadata, supported-ABI, release-file and `libjvm.so` checks.
- A runtime can be removed from the launcher UI. This removes its private runtime directory; the already-created `GoldMcRuntime` status snapshot may require app restart to refresh.
- Runtime package management now includes checksum-pinned Android/Bionic Java 17 and Java 21 catalogs; actual JVM startup on a device remains unverified.

### Verification
- `git diff --check` passes after this source update. No Gradle/NDK build or device test was run.

- Runtime removal now asks for confirmation before deleting a private runtime directory. Mod profile creation now rejects case-insensitive duplicate names and checks that preference persistence succeeds.

## Launch argument regression coverage
- Added JVM unit tests for modern JVM/game argument expansion, placeholder substitution and unresolved-token reporting.
- Added regression coverage for platform allow/disallow rules, array-valued rule entries, legacy quoted/escaped arguments, and missing legacy argument metadata.
- These tests are source-level coverage only until Gradle test execution is authorized and dependencies/toolchains are available.

- Mod enable/disable operations now surface persistence or validation errors in the Mods screen rather than silently ignoring a failed update.
- Added the standalone JSON implementation as a local-unit-test dependency so launch argument tests can execute against real `JSONObject`/`JSONArray` implementations instead of Android's mockable API stubs.
- Hardened legacy argument tokenization so a trailing escape character is preserved instead of silently discarded.

- Expanded argument regression suite to cover last-matching-rule semantics, explicit feature flags, and trailing escape preservation. Total: nine launch-argument unit tests.

## Official version catalog and installation (new source pass)
- Added `MinecraftVersionInstaller`: reads Mojang's official version manifest v2 over HTTPS, caches it for six hours, and presents the entire manifest list sorted by release timestamp (oldest first), including release, snapshot, old alpha, and old beta entries when Mojang publishes them.
- Added verified download/install of version JSON, client JAR, Maven library artifacts, asset index, and SHA-1-addressed asset objects. Downloads are stored in GoldMC's private `files/minecraft` directory; each artifact is checked against Mojang's SHA-1 when supplied, written to a `.part` file first, and only then promoted to its final path.
- Added UI search and type filters so the long historical list is usable, plus install progress and installed-version selection. Existing user-supplied `.minecraft` folders remain importable.
- `GameDirectoryManager` now scans GoldMC's private ordinary filesystem game root as well as SAF trees; local file URIs resolve through canonical-path containment checks. The classpath bridge opens private local JAR files directly without copying them.
- The SAF-only filesystem blocker is removed for GoldMC-installed local versions; imported SAF trees remain blocked until a full POSIX-compatible filesystem view exists.
- Important remaining launch limitations: no Android NDK/Gradle build has been completed, LWJGL native libraries have not been built/loaded, GL4ES does not cover all modern OpenGL features, legacy LWJGL2 versions lack a backend, and no Minecraft gameplay has been tested on a device. Downloading game files does not by itself make Minecraft playable.


## Historical version installer hardening (source pass)

- The official Mojang manifest is sorted chronologically oldest-first, retaining the published release, snapshot, old_alpha, and old_beta catalog entries. The Versions screen filters by type and search, pages through the entire catalog in batches, and shows install progress.
- Version installation downloads metadata, client JAR, Maven libraries, asset index/object files, and the declared client logging configuration into GoldMC's private game directory. Existing files are reused after SHA-1 validation when Mojang supplies hashes.
- Older manifest entries that specify Maven coordinates instead of modern downloads.artifact records now resolve their repository path rather than being silently skipped.
- Interrupted transfers retain .part files and request HTTP byte ranges on retry; resumed data is re-hashed from byte zero and promoted only after the published SHA-1 check succeeds. Non-HTTPS redirects and invalid resume ranges are rejected.
- The catalog list now pages through all matching versions instead of permanently truncating the UI to the first 120 entries. The legacy inspector no longer rejects historical versions solely because they lack a modern asset-index declaration.
- This is not proof that every alpha/beta metadata format is playable. Some very old clients use resource layouts not represented by modern asset indexes. Desktop native classifiers cannot be used on Android; GoldMC supplies its own LWJGL3/GLFW/OpenAL libraries in source/build pipelines, but the legacy LWJGL2 path and device compatibility are still missing.
- No Gradle/NDK build or device gameplay test has been run.

## Version installer correctness pass (source-only)

- Installer dependency downloads now apply Mojang's ordered library allow/disallow rules against the Android device ABI instead of blindly downloading every declared artifact.
- Desktop Linux native classifier JARs are explicitly not fetched as if they were Android libraries; they are glibc desktop binaries and require a separate Android/Bionic native backend.
- A repair attempt removes the old completion marker first and writes a new marker only after metadata, client JAR, libraries, asset index/objects, and logging configuration steps complete. A failed repair can no longer leave a stale `.goldmc-installed` marker.
- Download resume rejects an already-saved partial file larger than the per-file safety limit. Fallback promotion stages a complete copy before replacing the target, reducing the chance of leaving a truncated final artifact.
- `git diff --check` passes. No Gradle/NDK build or device test was run, in accordance with the source-first workflow.

## Native graphics and input engine (current source pass)

- GL4ES is vendored at upstream revision `806c8089e60c2a266588f2580a4a3d90452c7b6d` under MIT license. GLFW's Android-capable 3.5 source is vendored at `4d7d4488152ff7e7c76b5d0575f1f68a2b846c38` under its zlib license. See `THIRD_PARTY_NOTICES.md`.
- Android CMake builds GL4ES as a static GLES2 compatibility library and GLFW as a shared Android platform library. The host CMake configure/target-generation check succeeded with placeholder system libraries; this only validates the CMake target graph, not Android compilation.
- GLFW owns the EGL display/context/window lifecycle; the obsolete standalone Kotlin EGL-context implementation was removed to prevent a second context from competing with GLFW. GoldMC publishes its `Surface` as an `ANativeWindow`; Minecraft creates its normal GLFW window through LWJGL. The old competing EGL context in the embedded-JVM host was removed.
- GL4ES initializes after GLFW makes its EGL context current. GLFW's `glfwGetProcAddress` first asks GL4ES for translated desktop-GL entrypoints and then falls back to EGL. This is a GLES2 translation path, not full OpenGL 3.2/4.x support.
- Android hardware keyboard events (including character input), mouse buttons, pointer deltas, scrolling, touch actions, and gamepad buttons/axes now enter GLFW's native Android event queue. The GLFW queue was hardened with a mutex-protected double buffer, 512-event capacity, overflow drop-newest behavior, and condition-variable loops that avoid lost wakeups.
- A standalone C test passed FIFO ordering, 512-event capacity (new events are dropped when full), buffer reuse, blocking wake-up, and concurrent-producer cases. `git diff --check` passes.
- Android clipboard and cursor-image integration are still no-op fallbacks. Gamepad state is populated from Android axes/buttons through atomic staging and copied on GLFW’s polling thread; it is reset on activity pause. Controller coverage needs device testing.
- A pinned LWJGL Android native build script now fetches MojoLauncher/LWJGL at revision `24d00b1dedf916e6c14f6490c8adc5f218a9ec51`, builds `liblwjgl.so` (core JNI), `liblwjgl_glfw.so` (GLFW JNI bridge), `liblwjgl_opengl.so`, `liblwjgl_openal.so`, and `liblwjgl_stb.so` with the Android NDK, and stages them for ARM64, ARMv7, x86, and x86_64. The Android GLFW platform library itself is built separately as `libglfw.so` by GoldMC CMake; LWJGL’s GLFW JNI binding is also required to expose GLFW calls to Minecraft Java code. GitHub Actions is wired to run it before Gradle. The script has only passed shell syntax/dry-run checks; it has not run with an NDK yet. OpenAL Soft `libopenal.so` is built separately by the Android CMake target, while `liblwjgl_openal.so` is the LWJGL JNI binding.
- No Android NDK/Gradle build, LWJGL native loading, GLFW window creation, Minecraft render, or device gameplay test has been performed. The server lacks Android SDK/NDK; no APK was built or uploaded.


### Android runtime catalog and Java-major selection

- Added checksum-pinned OpenJDK 17 Android archives for ARM64, ARMv7, x86, and x86_64 from PojavLauncherTeam release `jre17-ec28559`. Archive bytes were downloaded on the server and SHA-256 values computed locally.
- Added OpenJDK 21.0.12.8 Android archives for ARM64 and ARMv7 from `nlauncher-jre-android` release `jre21-21.0.12.8-nl1`; the release specifies Android API 29+ and the ARM64/ARMv7 SHA-256 digests match the published release digest.
- Runtime install now detects ZIP and TAR.XZ, normalizes nested JRE roots, enforces archive entry/expanded-size limits, rejects path traversal and special files, and creates only root-confined symlinks after regular files are extracted. `libjvm.so` ELF machine is checked against the target ABI.
- Runtime catalog UI supports one-tap download, checksum verification, install/remove, and local ZIP/TAR.XZ import. Imported runtime version is read from the JRE `release` file.
- Minecraft launch metadata's `javaVersion.majorVersion` (including inherited parent metadata) is now carried in the launch plan. The runtime provider selects the smallest installed Java major that satisfies that requirement, matching GoldMC's primary native process ABI. Java 8-targeted versions can use Java 17; Java 21-targeted versions require Java 21.
- Four standalone JUnit tests for valid TAR.XZ extraction, safe relative symlinks, ZIP/TAR path traversal, and escaping symlinks passed on the server. The extractor also successfully unpacked the real Java 17 ARM64 and Java 21 ARM64 TAR.XZ archives, validating their `release` and `libjvm.so` files and preserving 208 and 103 symlinks. These checks did not launch either JVM. The paths have not been exercised through Android Gradle or on a device. Java 17 packages are older builds; Java 21 is an experimental third-party build. Actual JVM startup and Minecraft compatibility remain unverified.


### Native audio backend integration

- Vendored OpenAL Soft 1.25.2 at commit `b2c48f7718ef3fcf67921a8b6534c4914e328970` (LGPL-2.0-or-later), with HRTF/PFFFT/BSD notices retained.
- Android CMake now builds an unversioned `libopenal.so`, requires the OpenSL ES backend, disables desktop audio backends/tools/tests, and links it into the native app library so it is packaged and available to LWJGL through `java.library.path`. GoldMC sets `ALSOFT_DRIVERS=opensl` by default before starting the embedded JVM, performs a non-audible OpenAL device/context smoke test with cleanup, and declares `MODIFY_AUDIO_SETTINGS` for Android audio focus.
- This supplies the native OpenAL implementation expected by Minecraft's LWJGL sound system, but no sound playback, device loss, focus pause/resume, or latency behavior has been verified on a phone.


### Graceful game-session shutdown

- Added an Android-to-GLFW close request that is consumed on the GLFW event-loop thread and calls GLFW's window-close request API. The native stop action queues a wake event, requests graceful window closure, then interrupts the embedded Java main thread as a fallback.
- GameDisplayActivity now requests native shutdown when the user presses Back and again during activity destruction, before the Android Surface is released. This reduces the chance of leaving a JVM/game loop running after the game display exits. It still requires a device test to confirm each Minecraft version responds correctly to GLFW close requests.


### LWJGL/native classifier compatibility guard

- Version inspection no longer treats Mojang's desktop Linux native classifiers for LWJGL3 core/GLFW/OpenGL/OpenAL/STB as missing Android files; GoldMC supplies those Android-native libraries itself. Other unhandled native classifiers remain blocking.
- Launch planning now blocks LWJGL2 versions with a clear `LWJGL2_UNSUPPORTED` diagnostic instead of attempting to load LWJGL3 native code into an LWJGL2 client. LWJGL3 versions other than 3.3.3 receive a non-blocking native-version compatibility warning.


### Embedded JVM startup diagnostics

- After `JNI_CreateJavaVM` succeeds, the native host logs the embedded runtime's `java.version`, `java.home`, `os.arch`, and `java.library.path`. This makes ABI/runtime selection and native library search failures diagnosable from device logs. It does not substitute for a successful Minecraft launch test.
