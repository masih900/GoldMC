#pragma once
#include <android/native_window.h>
#if defined(__GNUC__)
#define GOLDMC_GLFW_EXPORT __attribute__((visibility("default")))
#else
#define GOLDMC_GLFW_EXPORT
#endif
#ifdef __cplusplus
extern "C" {
#endif
GOLDMC_GLFW_EXPORT void goldmc_glfw_set_native_window(ANativeWindow* window);
GOLDMC_GLFW_EXPORT void goldmc_glfw_set_display_size(int width, int height, int refresh_hz);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_key(int glfw_key, int android_scancode, int action, int mods, unsigned int codepoint);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_android_key(int android_key, int action, int android_mods, unsigned int codepoint);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_mouse_button(int button, int action, int mods);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_cursor_position(double x, double y);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_scroll(double x, double y);
GOLDMC_GLFW_EXPORT void goldmc_glfw_send_action(int action, int pressed);
GOLDMC_GLFW_EXPORT void goldmc_glfw_notify_gamepad_connected(void);
GOLDMC_GLFW_EXPORT void goldmc_glfw_set_gamepad_button(int button, int pressed);
GOLDMC_GLFW_EXPORT void goldmc_glfw_set_gamepad_axes(float left_x, float left_y, float right_x, float right_y, float left_trigger, float right_trigger);
GOLDMC_GLFW_EXPORT void goldmc_glfw_reset_gamepad(void);
GOLDMC_GLFW_EXPORT void goldmc_glfw_request_close(void);
#ifdef __cplusplus
}
#endif
