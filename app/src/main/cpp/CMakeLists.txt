cmake_minimum_required(VERSION 3.22.1)
project(goldmc_native LANGUAGES C CXX)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Third-party native dependencies. GLFW is an Android platform backend built
# from its own upstream source; GoldMC owns the Java-side surface/input bridge.
set(ANDROID ON CACHE BOOL "Build GL4ES for Android" FORCE)
set(NOX11 ON CACHE BOOL "No X11 on Android" FORCE)
set(NOEGL ON CACHE BOOL "GLFW owns EGL; GL4ES consumes current context" FORCE)
set(STATICLIB ON CACHE BOOL "Link GL4ES into GLFW" FORCE)
set(NO_INIT_CONSTRUCTOR ON CACHE BOOL "Initialize GL4ES after EGL becomes current" FORCE)
set(NO_LOADER ON CACHE BOOL "GL4ES uses GLFW EGL proc-address callback" FORCE)
set(DEFAULT_ES 2 CACHE STRING "Use GLES2 as GL4ES backend" FORCE)
set(USE_ANDROID_LOG ON CACHE BOOL "Use Android logging" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/gl4es
                 ${CMAKE_CURRENT_BINARY_DIR}/gl4es)

set(BUILD_SHARED_LIBS ON CACHE BOOL "Build GLFW shared library for LWJGL" FORCE)
set(GLFW_LIBRARY_TYPE SHARED CACHE STRING "Build GLFW as a shared library" FORCE)
set(GLFW_BUILD_ANDROID ON CACHE BOOL "Build Android GLFW platform" FORCE)
set(GLFW_BUILD_X11 OFF CACHE BOOL "No X11" FORCE)
set(GLFW_BUILD_WAYLAND OFF CACHE BOOL "No Wayland" FORCE)
set(GLFW_BUILD_EXAMPLES OFF CACHE BOOL "No GLFW examples" FORCE)
set(GLFW_BUILD_TESTS OFF CACHE BOOL "No GLFW tests" FORCE)
set(GLFW_BUILD_DOCS OFF CACHE BOOL "No GLFW docs" FORCE)
set(GLFW_INSTALL OFF CACHE BOOL "No GLFW install target" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/glfw_android
                 ${CMAKE_CURRENT_BINARY_DIR}/glfw)
# LWJGL resolves the library by the exact basename "glfw" from java.library.path.
# Do not package a versioned-only libglfw.so.3.5 filename on Android.
set_target_properties(glfw PROPERTIES OUTPUT_NAME glfw VERSION "" SOVERSION "" NO_SONAME ON)
target_include_directories(glfw PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/gl4es/include)
target_link_libraries(glfw PRIVATE GL ${CMAKE_DL_LIBS} m EGL GLESv2)

# Android OpenAL Soft backend (OpenSL ES) for Minecraft/LWJGL audio.
set(ALSOFT_UTILS OFF CACHE BOOL "Do not build OpenAL utility programs" FORCE)
set(ALSOFT_EXAMPLES OFF CACHE BOOL "Do not build OpenAL examples" FORCE)
set(ALSOFT_TESTS OFF CACHE BOOL "Do not build OpenAL tests" FORCE)
set(ALSOFT_INSTALL OFF CACHE BOOL "Do not install OpenAL into the build image" FORCE)
set(ALSOFT_INSTALL_CONFIG OFF CACHE BOOL "Do not install OpenAL config" FORCE)
set(ALSOFT_INSTALL_HRTF_DATA OFF CACHE BOOL "Do not install HRTF data" FORCE)
set(ALSOFT_INSTALL_AMBDEC_PRESETS OFF CACHE BOOL "Do not install AmbDec presets" FORCE)
set(ALSOFT_INSTALL_EXAMPLES OFF CACHE BOOL "Do not install OpenAL examples" FORCE)
set(ALSOFT_INSTALL_UTILS OFF CACHE BOOL "Do not install OpenAL utilities" FORCE)
set(ALSOFT_UPDATE_BUILD_VERSION OFF CACHE BOOL "Use pinned OpenAL source version" FORCE)
set(ALSOFT_BACKEND_OBOE OFF CACHE BOOL "Use OpenSL ES backend without Oboe" FORCE)
set(LIBTYPE SHARED CACHE STRING "Build OpenAL Soft as a shared library" FORCE)
if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    set(ALSOFT_BACKEND_OPENSL ON CACHE BOOL "Use Android OpenSL ES audio" FORCE)
    set(ALSOFT_REQUIRE_OPENSL ON CACHE BOOL "Fail if Android OpenSL ES is unavailable" FORCE)
else()
    # Host CMake configure checks can still validate the target graph without NDK headers.
    set(ALSOFT_BACKEND_OPENSL OFF CACHE BOOL "Use Android OpenSL ES audio" FORCE)
    set(ALSOFT_REQUIRE_OPENSL OFF CACHE BOOL "Fail if Android OpenSL ES is unavailable" FORCE)
endif()
set(ALSOFT_BACKEND_PULSEAUDIO OFF CACHE BOOL "No PulseAudio on Android" FORCE)
set(ALSOFT_BACKEND_ALSA OFF CACHE BOOL "No ALSA on Android" FORCE)
set(ALSOFT_BACKEND_JACK OFF CACHE BOOL "No JACK on Android" FORCE)
set(ALSOFT_BACKEND_PORTAUDIO OFF CACHE BOOL "No PortAudio on Android" FORCE)
set(ALSOFT_BACKEND_WAVE OFF CACHE BOOL "No wave-file backend in the launcher" FORCE)
set(ALSOFT_BACKEND_SDL2 OFF CACHE BOOL "No SDL2 backend" FORCE)
set(ALSOFT_BACKEND_SDL3 OFF CACHE BOOL "No SDL3 backend" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/openal-soft
                 ${CMAKE_CURRENT_BINARY_DIR}/openal-soft)
# LWJGL resolves OpenAL as the unversioned libopenal.so from java.library.path.
set_target_properties(OpenAL PROPERTIES OUTPUT_NAME openal VERSION "" SOVERSION "" NO_SONAME ON)

add_library(goldmc_jvm SHARED goldmc_jvm.cpp)
target_include_directories(goldmc_jvm PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/openal-soft/include
)
target_compile_features(goldmc_jvm PRIVATE cxx_std_17)
target_compile_options(goldmc_jvm PRIVATE -Wall -Wextra -Werror=return-type)
target_include_directories(goldmc_jvm PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/glfw_android/src)
find_library(android-lib android)
find_library(log-lib log)
find_library(egl-lib EGL)
find_library(gles-lib GLESv2)
target_link_libraries(goldmc_jvm PRIVATE glfw OpenAL ${android-lib} ${log-lib} ${egl-lib} ${gles-lib} ${CMAKE_DL_LIBS})
