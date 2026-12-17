#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_ROOT="${GOLDMC_NATIVE_BUILD_DIR:-$ROOT/build/lwjgl3-native}"
SOURCE_DIR="$BUILD_ROOT/source"
LWJGL_REPO="https://github.com/MojoLauncher/lwjgl3.git"
LWJGL_REV="24d00b1dedf916e6c14f6490c8adc5f218a9ec51"
API_LEVEL="${GOLDMC_NATIVE_API_LEVEL:-26}"
ABIS=("${GOLDMC_ABIS:-arm64-v8a,armeabi-v7a,x86,x86_64}")
IFS=',' read -r -a ABI_LIST <<< "${ABIS[0]}"

if [[ "${1:-}" == "--dry-run" ]]; then
  printf 'LWJGL source: %s @ %s\n' "$LWJGL_REPO" "$LWJGL_REV"
  printf 'Android API: %s\n' "$API_LEVEL"
  printf 'ABIs: %s\n' "${ABI_LIST[*]}"
  printf 'Build command: ant -f build.xml compile-templates compile-native (core, GLFW JNI, OpenGL, OpenAL, STB)\n'
  exit 0
fi

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the installed Android NDK directory}"
command -v git >/dev/null || { echo "git is required" >&2; exit 1; }
command -v ant >/dev/null || { echo "Apache Ant is required (install ant)" >&2; exit 1; }

mkdir -p "$BUILD_ROOT"
if [[ ! -d "$SOURCE_DIR/.git" ]]; then
  git clone --filter=blob:none "$LWJGL_REPO" "$SOURCE_DIR"
fi
git -C "$SOURCE_DIR" fetch --depth 1 origin "$LWJGL_REV"
git -C "$SOURCE_DIR" checkout --detach "$LWJGL_REV"

export ANDROID_NDK_HOME
export LWJGL_BUILD_TYPE=nightly
unset LWJGL_BUILD_OFFLINE || true

for abi in "${ABI_LIST[@]}"; do
  case "$abi" in
    arm64-v8a) arch=arm64 ;;
    armeabi-v7a) arch=arm32 ;;
    x86) arch=x86 ;;
    x86_64) arch=x64 ;;
    *) echo "Unsupported GoldMC LWJGL ABI: $abi" >&2; exit 2 ;;
  esac

  echo "[GoldMC] Building LWJGL core/GLFW/OpenGL/OpenAL/STB JNI for $abi (Android API $API_LEVEL)"
  (
    cd "$SOURCE_DIR"
    LWJGL_BUILD_ARCH="$arch" ant -f build.xml \
      -Dbuild.arch="$arch" \
      -Dndk.abi="$API_LEVEL" \
      -Dmodule.lwjgl=modules/lwjgl \
      -Dmodule.core.path=org/lwjgl \
      -Dmodule.opengl.path=org/lwjgl/opengl \
      -Dmodule.opengles.path=org/lwjgl/opengles \
      -Dmodule.openal.path=org/lwjgl/openal \
      -Dmodule.glfw.path=org/lwjgl/glfw \
      -Dmodule.stb.path=org/lwjgl/stb \
      -Dbinding.core=true \
      -Dbinding.opengl=true \
      -Dbinding.assimp=false \
      -Dbinding.bgfx=false \
      -Dbinding.cuda=false \
      -Dbinding.fmod=false \
      -Dbinding.freetype=false \
      -Dbinding.harfbuzz=false \
      -Dbinding.hwloc=false \
      -Dbinding.jawt=false \
      -Dbinding.jemalloc=false \
      -Dbinding.ktx=false \
      -Dbinding.libdivide=false \
      -Dbinding.llvm=false \
      -Dbinding.lmdb=false \
      -Dbinding.lwjglx=false \
      -Dbinding.lz4=false \
      -Dbinding.meow=false \
      -Dbinding.meshoptimizer=false \
      -Dbinding.nanovg=false \
      -Dbinding.nfd=false \
      -Dbinding.nuklear=false \
      -Dbinding.odbc=false \
      -Dbinding.opencl=false \
      -Dbinding.openxr=false \
      -Dbinding.opus=false \
      -Dbinding.par=false \
      -Dbinding.remotery=false \
      -Dbinding.rpmalloc=false \
      -Dbinding.shaderc=false \
      -Dbinding.spvc=false \
      -Dbinding.tinyexr=false \
      -Dbinding.tinyfd=false \
      -Dbinding.tootle=false \
      -Dbinding.vulkan=true \
      -Dbinding.vma=false \
      -Dbinding.xxhash=false \
      -Dbinding.yoga=false \
      -Dbinding.zstd=false \
      -Dbinding.egl=true \
      -Dbinding.glfw=true \
      -Dbinding.openal=true \
      -Dbinding.stb=true \
      -Dbinding.opengles=true \
      -Dbinding.openvr=false \
      -Dbinding.sse=false \
      compile-templates compile-native
  )

  native_root="$SOURCE_DIR/bin/libs/native/linux/$arch"
  core_lib="$native_root/org/lwjgl/liblwjgl.so"
  opengl_lib="$native_root/org/lwjgl/opengl/liblwjgl_opengl.so"
  openal_lib="$native_root/org/lwjgl/openal/liblwjgl_openal.so"
  glfw_jni_lib="$native_root/org/lwjgl/glfw/liblwjgl_glfw.so"
  stb_lib="$native_root/org/lwjgl/stb/liblwjgl_stb.so"
  [[ -s "$core_lib" ]] || { echo "Missing LWJGL core native: $core_lib" >&2; exit 3; }
  [[ -s "$opengl_lib" ]] || { echo "Missing LWJGL OpenGL native: $opengl_lib" >&2; exit 3; }
  [[ -s "$openal_lib" ]] || { echo "Missing LWJGL OpenAL native: $openal_lib" >&2; exit 3; }
  [[ -s "$glfw_jni_lib" ]] || { echo "Missing LWJGL GLFW JNI native: $glfw_jni_lib" >&2; exit 3; }
  [[ -s "$stb_lib" ]] || { echo "Missing LWJGL STB native: $stb_lib" >&2; exit 3; }

  destination="$ROOT/app/src/main/jniLibs/$abi"
  mkdir -p "$destination"
  install -m 0755 "$core_lib" "$destination/liblwjgl.so"
  install -m 0755 "$opengl_lib" "$destination/liblwjgl_opengl.so"
  install -m 0755 "$openal_lib" "$destination/liblwjgl_openal.so"
  install -m 0755 "$glfw_jni_lib" "$destination/liblwjgl_glfw.so"
  install -m 0755 "$stb_lib" "$destination/liblwjgl_stb.so"
done

echo "[GoldMC] LWJGL Android native libraries staged in app/src/main/jniLibs"