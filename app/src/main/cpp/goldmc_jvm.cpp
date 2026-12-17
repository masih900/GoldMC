#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include "goldmc_android_bridge.h"
#include <AL/alc.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "GoldMC-JVM"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using CreateJavaVMFn = jint (*)(JavaVM**, void**, void*);
static std::atomic<JavaVM*> g_vm{nullptr};
static void* g_jvm_handle = nullptr;
static void* g_glfw_handle = nullptr;
static std::atomic<bool> g_running{false};
static std::atomic<bool> g_stop_requested{false};
static jobject g_main_thread = nullptr;
static pthread_mutex_t g_mutex = PTHREAD_MUTEX_INITIALIZER;
static std::mutex g_cursor_mutex;
static double g_cursor_x = 0.0;
static double g_cursor_y = 0.0;

static std::string to_string(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

static std::vector<std::string> to_strings(JNIEnv* env, jobjectArray values) {
    std::vector<std::string> result;
    if (!values) return result;
    const jsize count = env->GetArrayLength(values);
    result.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        result.emplace_back(to_string(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return result;
}

static void publish_surface(JNIEnv* env, jobject surface) {
    ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    goldmc_glfw_set_native_window(window);
    if (window) ANativeWindow_release(window);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativeSetSurface(JNIEnv* env, jobject, jobject surface) {
    publish_surface(env, surface);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushButton(JNIEnv* env, jobject, jstring action, jboolean pressed) {
    const std::string name = to_string(env, action);
    static const char* names[] = {"FORWARD", "BACK", "LEFT", "RIGHT", "JUMP", "SNEAK", "SPRINT", "ATTACK", "USE", "INVENTORY", "CHAT", "PAUSE", "HOTBAR_NEXT", "HOTBAR_PREVIOUS"};
    int code = -1;
    for (int i = 0; i < 14; ++i) if (name == names[i]) { code = i; break; }
    if (code >= 0) goldmc_glfw_send_action(code, pressed == JNI_TRUE ? 1 : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushRawKey(JNIEnv*, jobject, jint androidKey,
                                                                     jint action, jint metaState, jint codepoint) {
    goldmc_glfw_send_android_key(androidKey, action, metaState, static_cast<unsigned int>(codepoint));
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushPointer(JNIEnv*, jobject, jfloat dx, jfloat dy) {
    if (!std::isfinite(dx) || !std::isfinite(dy)) return;
    std::lock_guard<std::mutex> guard(g_cursor_mutex);
    g_cursor_x += dx;
    g_cursor_y += dy;
    goldmc_glfw_send_cursor_position(g_cursor_x, g_cursor_y);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushScroll(JNIEnv*, jobject, jfloat amount) {
    if (std::isfinite(amount)) goldmc_glfw_send_scroll(0.0, static_cast<double>(amount));
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativeNotifyGamepadConnected(JNIEnv*, jobject) {
    goldmc_glfw_notify_gamepad_connected();
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushGamepadButton(JNIEnv*, jobject, jint button, jboolean pressed) {
    goldmc_glfw_set_gamepad_button(button, pressed == JNI_TRUE ? 1 : 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushGamepadAxes(JNIEnv*, jobject,
    jfloat leftX, jfloat leftY, jfloat rightX, jfloat rightY, jfloat leftTrigger, jfloat rightTrigger) {
    goldmc_glfw_set_gamepad_axes(leftX, leftY, rightX, rightY, leftTrigger, rightTrigger);
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativeResetGamepad(JNIEnv*, jobject) {
    goldmc_glfw_reset_gamepad();
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeGraphicsInputBridge_nativePushResize(JNIEnv*, jobject, jint width, jint height) {
    if (width > 0 && height > 0) goldmc_glfw_set_display_size(width, height, 60);
}

static void log_java_property(JNIEnv* env, const char* key) {
    jclass system_class = env->FindClass("java/lang/System");
    if (!system_class || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    jmethodID get_property = env->GetStaticMethodID(system_class, "getProperty", "(Ljava/lang/String;)Ljava/lang/String;");
    if (!get_property || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(system_class);
        return;
    }
    jstring key_string = env->NewStringUTF(key);
    auto value = static_cast<jstring>(env->CallStaticObjectMethod(system_class, get_property, key_string));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    } else if (value) {
        const char* chars = env->GetStringUTFChars(value, nullptr);
        if (chars) {
            LOGI("Embedded JVM %s=%s", key, chars);
            env->ReleaseStringUTFChars(value, chars);
        }
        env->DeleteLocalRef(value);
    }
    if (key_string) env->DeleteLocalRef(key_string);
    env->DeleteLocalRef(system_class);
}

static void run_openal_smoke_test() {
    ALCdevice* device = alcOpenDevice(nullptr);
    if (!device) {
        LOGE("OpenAL Soft could not open the Android OpenSL ES device (error 0x%x).", alcGetError(nullptr));
        return;
    }
    ALCcontext* context = alcCreateContext(device, nullptr);
    if (!context) {
        LOGE("OpenAL Soft could not create a smoke-test context (error 0x%x).", alcGetError(device));
        alcCloseDevice(device);
        return;
    }
    if (!alcMakeContextCurrent(context)) {
        LOGE("OpenAL Soft could not make the smoke-test context current (error 0x%x).", alcGetError(device));
        alcDestroyContext(context);
        alcCloseDevice(device);
        return;
    }
    const ALCchar* device_name = alcGetString(device, ALC_DEVICE_SPECIFIER);
    LOGI("OpenAL Soft Android backend initialized: %s", device_name ? device_name : "unknown device");
    alcMakeContextCurrent(nullptr);
    alcDestroyContext(context);
    if (!alcCloseDevice(device)) LOGE("OpenAL Soft smoke-test device did not close cleanly.");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_goldmc_launcher_NativeEmbeddedJvmBridge_nativeStart(
    JNIEnv* env, jobject,
    jstring java_home, jstring jvm_library, jstring main_class,
    jobjectArray jvm_arguments, jobjectArray game_arguments,
    jstring classpath, jstring working_directory,
    jstring native_library_directory, jobject android_surface) {

    pthread_mutex_lock(&g_mutex);
    if (g_running.load()) {
        pthread_mutex_unlock(&g_mutex);
        LOGE("A JVM is already running.");
        return -1001;
    }
    g_running.store(true);
    g_stop_requested.store(false);
    // OpenAL Soft's Android backend key is "opensl" (OpenSL ES).
    ::setenv("ALSOFT_DRIVERS", "opensl", 0);
    ::setenv("ALSOFT_LOGLEVEL", "1", 0);
    pthread_mutex_unlock(&g_mutex);
    run_openal_smoke_test();

    const std::string home = to_string(env, java_home);
    const std::string library = to_string(env, jvm_library);
    const std::string main = to_string(env, main_class);
    const std::string cp = to_string(env, classpath);
    const std::string cwd = to_string(env, working_directory);
    const std::string native_dir = to_string(env, native_library_directory);
    auto jvm_args = to_strings(env, jvm_arguments);
    auto game_args = to_strings(env, game_arguments);

    // GLFW owns the EGL window/context lifecycle. Android supplies only the Surface;
    // Minecraft creates its GLFW window through the normal LWJGL API.
    publish_surface(env, android_surface);
    {
        std::lock_guard<std::mutex> guard(g_cursor_mutex);
        g_cursor_x = 0.0;
        g_cursor_y = 0.0;
    }

    jint result = -1;
    JavaVM* vm = nullptr;
    CreateJavaVMFn create_vm = nullptr;
    JNIEnv* jni = nullptr;
    std::vector<std::string> option_storage;
    option_storage.reserve(jvm_args.size() + 10);
    option_storage.emplace_back("-Djava.class.path=" + cp);
    option_storage.emplace_back("-Djava.home=" + home);
    option_storage.emplace_back("-Duser.dir=" + cwd);
    option_storage.emplace_back("-Djava.library.path=" + native_dir + ":" + home + "/lib:" + home + "/lib/server");
    option_storage.emplace_back("-Dfile.encoding=UTF-8");
    option_storage.emplace_back("-Djava.awt.headless=false");
    for (const auto& arg : jvm_args) {
        // The host owns java.library.path and must keep the APK native directory
        // (GLFW + LWJGL JNI modules) ahead of the runtime's private native folder.
        if (arg.rfind("-Djava.library.path=", 0) == 0) continue;
        if (arg.rfind("-Djava.class.path=", 0) == 0) continue;
        option_storage.push_back(arg);
    }

    std::vector<JavaVMOption> options(option_storage.size());
    for (size_t i = 0; i < option_storage.size(); ++i) {
        options[i].optionString = const_cast<char*>(option_storage[i].c_str());
        options[i].extraInfo = nullptr;
    }

    JavaVMInitArgs init_args{};
    init_args.version = JNI_VERSION_1_6;
    init_args.nOptions = static_cast<jint>(options.size());
    init_args.options = options.data();
    init_args.ignoreUnrecognized = JNI_FALSE;

    // Export GLFW's C ABI globally so the LWJGL JNI library can resolve glfw* symbols.
    g_glfw_handle = dlopen("libglfw.so", RTLD_NOW | RTLD_GLOBAL);
    if (!g_glfw_handle) {
        LOGE("dlopen libglfw.so failed: %s", dlerror());
        result = -1010;
        goto cleanup;
    }

    g_jvm_handle = dlopen(library.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!g_jvm_handle) {
        LOGE("dlopen libjvm failed: %s", dlerror());
        result = -1002;
        goto cleanup;
    }
    create_vm = reinterpret_cast<CreateJavaVMFn>(dlsym(g_jvm_handle, "JNI_CreateJavaVM"));
    if (!create_vm) {
        LOGE("JNI_CreateJavaVM symbol not found: %s", dlerror());
        result = -1003;
        goto cleanup;
    }
    {
        const jint created = create_vm(&vm, reinterpret_cast<void**>(&jni), &init_args);
        if (created != JNI_OK || !vm || !jni) {
            LOGE("JNI_CreateJavaVM failed: %d", created);
            result = created == JNI_OK ? -1004 : created;
            goto cleanup;
        }
    }
    g_vm.store(vm);
    log_java_property(jni, "java.version");
    log_java_property(jni, "java.home");
    log_java_property(jni, "os.arch");
    log_java_property(jni, "java.library.path");

    {
        jclass thread_class = jni->FindClass("java/lang/Thread");
        jmethodID current_thread = thread_class ? jni->GetStaticMethodID(thread_class, "currentThread", "()Ljava/lang/Thread;") : nullptr;
        jobject current = (current_thread && !jni->ExceptionCheck())
            ? jni->CallStaticObjectMethod(thread_class, current_thread) : nullptr;
        if (jni->ExceptionCheck()) {
            jni->ExceptionDescribe();
            jni->ExceptionClear();
        }
        if (current) {
            jobject global = jni->NewGlobalRef(current);
            pthread_mutex_lock(&g_mutex);
            g_main_thread = global;
            pthread_mutex_unlock(&g_mutex);
            jni->DeleteLocalRef(current);
        }
        if (thread_class) jni->DeleteLocalRef(thread_class);
    }

    {
        std::string internal_main = main;
        for (char& ch : internal_main) if (ch == '.') ch = '/';
        jclass main_class_ref = jni->FindClass(internal_main.c_str());
        if (!main_class_ref || jni->ExceptionCheck()) {
            jni->ExceptionDescribe();
            jni->ExceptionClear();
            LOGE("Could not load Minecraft main class: %s", main.c_str());
            result = -1005;
            goto destroy_vm;
        }
        jmethodID main_method = jni->GetStaticMethodID(main_class_ref, "main", "([Ljava/lang/String;)V");
        if (!main_method || jni->ExceptionCheck()) {
            jni->ExceptionDescribe();
            jni->ExceptionClear();
            LOGE("Minecraft main(String[]) method not found.");
            result = -1006;
            goto destroy_vm;
        }
        jclass string_class = jni->FindClass("java/lang/String");
        jobjectArray args = jni->NewObjectArray(static_cast<jsize>(game_args.size()), string_class, nullptr);
        for (size_t i = 0; i < game_args.size(); ++i) {
            jstring item = jni->NewStringUTF(game_args[i].c_str());
            jni->SetObjectArrayElement(args, static_cast<jsize>(i), item);
            jni->DeleteLocalRef(item);
        }
        jni->CallStaticVoidMethod(main_class_ref, main_method, args);
        if (jni->ExceptionCheck()) {
            jni->ExceptionDescribe();
            jni->ExceptionClear();
            result = -1007;
        } else {
            result = 0;
        }
        jni->DeleteLocalRef(args);
        jni->DeleteLocalRef(string_class);
        jni->DeleteLocalRef(main_class_ref);
    }

destroy_vm:
    if (vm) {
        pthread_mutex_lock(&g_mutex);
        if (g_main_thread) {
            jni->DeleteGlobalRef(g_main_thread);
            g_main_thread = nullptr;
        }
        pthread_mutex_unlock(&g_mutex);
        const jint destroyed = vm->DestroyJavaVM();
        if (destroyed != JNI_OK) LOGE("DestroyJavaVM returned %d", destroyed);
    }
    g_vm.store(nullptr);

cleanup:
    if (g_jvm_handle) {
        dlclose(g_jvm_handle);
        g_jvm_handle = nullptr;
    }
    if (g_glfw_handle) {
        dlclose(g_glfw_handle);
        g_glfw_handle = nullptr;
    }
    g_running.store(false);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_goldmc_launcher_NativeEmbeddedJvmBridge_nativeStop(JNIEnv*, jobject) {
    g_stop_requested.store(true);
    // Request a graceful GLFW close before interrupting the embedded Java main thread.
    goldmc_glfw_request_close();
    JavaVM* vm = g_vm.load();
    if (!vm) {
        LOGI("Stop requested while no embedded JVM is active.");
        return;
    }
    JNIEnv* jni = nullptr;
    bool attached_here = false;
    const jint state = vm->GetEnv(reinterpret_cast<void**>(&jni), JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (vm->functions->AttachCurrentThread(vm, reinterpret_cast<void**>(&jni), nullptr) != JNI_OK) {
            LOGE("Could not attach stop-request thread to embedded JVM.");
            return;
        }
        attached_here = true;
    } else if (state != JNI_OK || !jni) {
        LOGE("Could not obtain JNI environment for stop request.");
        return;
    }

    jobject main_thread = nullptr;
    pthread_mutex_lock(&g_mutex);
    if (g_main_thread) main_thread = jni->NewLocalRef(g_main_thread);
    pthread_mutex_unlock(&g_mutex);
    if (main_thread) {
        jclass thread_class = jni->FindClass("java/lang/Thread");
        jmethodID interrupt = thread_class ? jni->GetMethodID(thread_class, "interrupt", "()V") : nullptr;
        if (interrupt) jni->CallVoidMethod(main_thread, interrupt);
        if (jni->ExceptionCheck()) jni->ExceptionClear();
        if (thread_class) jni->DeleteLocalRef(thread_class);
        jni->DeleteLocalRef(main_thread);
    }
    if (attached_here) vm->functions->DetachCurrentThread(vm);
    LOGI("Stop requested; interrupted embedded Java main thread.");
}
