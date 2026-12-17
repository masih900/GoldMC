# Third-party notices

## GL4ES

- Project: GL4ES, an OpenGL compatibility layer translating legacy desktop OpenGL calls to OpenGL ES.
- Upstream: https://github.com/ptitSeb/gl4es
- Pinned upstream revision: `806c8089e60c2a266588f2580a4a3d90452c7b6d`
- License: MIT. The complete upstream license text is in `third_party/gl4es/LICENSE`.
- GoldMC builds GL4ES as a static library with GLES2 selected; GLFW owns Android EGL/window lifecycle and GL4ES consumes the current context (`NOEGL`, `NOX11`).
- GL4ES does not provide GLFW, LWJGL's Android native bindings, or full OpenGL 3.2/4.x compatibility. It is one layer of the graphics stack, not a complete Minecraft renderer.


## GLFW Android platform backend

- Project: [MojoLauncher/glfw](https://github.com/MojoLauncher/glfw), GLFW 3.5 Android platform backend.
- Pinned source revision: `4d7d4488152ff7e7c76b5d0575f1f68a2b846c38`.
- License: zlib/libpng-style license; original notice is retained in `third_party/glfw_android/LICENSE.md`.
- GoldMC modifications: direct `ANativeWindow` C bridge, input event C bridge, monitor-size updates, removal of Java callback dependency for window/input handoff, and GL4ES proc-address/context initialization hooks.



## LWJGL Android JNI native build sources

- Project: [MojoLauncher/lwjgl3](https://github.com/MojoLauncher/lwjgl3), used only to build LWJGL's Android-compatible core, OpenGL, and STB JNI shared libraries.
- Pinned source revision: `24d00b1dedf916e6c14f6490c8adc5f218a9ec51`.
- License: BSD 3-Clause; the upstream `LICENSE.md` is retained by the source repository fetched by `scripts/build-lwjgl-android.sh`.
- The build script stages `liblwjgl.so`, `liblwjgl_opengl.so`, and `liblwjgl_stb.so` under Android `jniLibs` for ARM64, ARMv7, x86, and x86_64. It does not build a Minecraft renderer or an OpenAL audio backend.


## Downloadable Android Java runtimes

These runtimes are downloaded only when the user chooses Install. GoldMC verifies each archive against the pinned SHA-256 before extraction. The binaries are not bundled in the APK.

- Java 17 (ARM64, ARMv7, x86, x86_64): [PojavLauncherTeam/android-openjdk-build-multiarch, release `jre17-ec28559`](https://github.com/PojavLauncherTeam/android-openjdk-build-multiarch/releases/tag/jre17-ec28559). These are older 2021/2022 Android OpenJDK builds.
- Java 21.0.12.8 (ARM64, ARMv7; Android API 29+): [Unxkki/nlauncher-jre-android, release `jre21-21.0.12.8-nl1`](https://github.com/Unxkki/nlauncher-jre-android/releases/tag/jre21-21.0.12.8-nl1). This is an experimental third-party build; device compatibility must be validated.
- OpenJDK license: GPLv2 with the Classpath Exception; HotSpot components are GPLv2. Refer to each upstream release/source archive for the complete license texts and notices.


## OpenAL Soft

- Upstream: https://github.com/kcat/openal-soft
- Pinned release: `1.25.2` (commit `b2c48f7718ef3fcf67921a8b6534c4914e328970`).
- License: GNU Library General Public License version 2 or later (LGPL-2.0-or-later); upstream `COPYING` is retained in `third_party/openal-soft`. The default HRTF dataset has an Apache-2.0 notice in `LICENSE.Apache-2.0.txt`; PFFFT and bundled BSD-3-Clause components retain their notices in `LICENSE-pffft` and `LICENSE.BSD-3-Clause.txt`.
- GoldMC builds an unversioned shared `libopenal.so` with the Android OpenSL ES backend, disables Oboe and desktop backends, and links the library into the native bridge so LWJGL can load it by its standard library name. This is source integration only; audio playback has not yet been tested on an Android device.
