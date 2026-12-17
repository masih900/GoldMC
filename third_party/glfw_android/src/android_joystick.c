//========================================================================
// GLFW Android joystick adapter - GoldMC event bridge
//========================================================================
#include "internal.h"
#include "goldmc_android_bridge.h"
#include <stdatomic.h>
#include <stdlib.h>

static const char* android_joystick_guid = "616e64726f6964000000000000000000";
static _GLFWjoystick *android_joystick = NULL;
static GLFWbool initialized = GLFW_FALSE;
static _Atomic GLFWbool joystick_connected = false;
static _Atomic unsigned char pending_buttons[GLFW_GAMEPAD_BUTTON_LAST + 1];
static _Atomic float pending_axes[GLFW_GAMEPAD_AXIS_LAST + 1];

extern void _glfwEnableGamepadAndroid(unsigned char* buttons, int buttonCount, float* axes, int axisCount);
extern void _glfwSendJoystickConnectEvent(void);

static void apply_pending_gamepad_state(void)
{
    if (!android_joystick) return;
    for (int i = 0; i <= GLFW_GAMEPAD_BUTTON_LAST; ++i)
        android_joystick->buttons[i] = atomic_load(&pending_buttons[i]);
    for (int i = 0; i <= GLFW_GAMEPAD_AXIS_LAST; ++i)
        android_joystick->axes[i] = atomic_load(&pending_axes[i]);
}

GLFWbool _glfwInitJoysticksAndroid(void)
{
    const int buttonCount = GLFW_GAMEPAD_BUTTON_LAST + 1;
    const int axisCount = GLFW_GAMEPAD_AXIS_LAST + 1;
    if (!android_joystick)
        android_joystick = _glfwAllocJoystick("GoldMC Android Gamepad", android_joystick_guid, axisCount, buttonCount, 0);
    if (!android_joystick) return GLFW_FALSE;

    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_LEFT_TRIGGER], -1.0f);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER], -1.0f);
    apply_pending_gamepad_state();
    _glfwEnableGamepadAndroid(android_joystick->buttons, buttonCount, android_joystick->axes, axisCount);
    initialized = GLFW_TRUE;
    if (atomic_load(&joystick_connected)) _glfwInputJoystick(android_joystick, GLFW_CONNECTED);
    return GLFW_TRUE;
}

void _glfwUpdateJoystickConnectSate(void)
{
    if (!initialized || !android_joystick) return;
    const GLFWbool connected = atomic_load(&joystick_connected);
    if (android_joystick->connected != connected)
        _glfwInputJoystick(android_joystick, connected ? GLFW_CONNECTED : GLFW_DISCONNECTED);
}

void goldmc_glfw_notify_gamepad_connected(void)
{
    if (!atomic_exchange(&joystick_connected, GLFW_TRUE)) _glfwSendJoystickConnectEvent();
}

void goldmc_glfw_set_gamepad_button(int button, int pressed)
{
    if (button < 0 || button > GLFW_GAMEPAD_BUTTON_LAST) return;
    atomic_store(&pending_buttons[button], pressed ? GLFW_PRESS : GLFW_RELEASE);
}

void goldmc_glfw_set_gamepad_axes(float left_x, float left_y, float right_x, float right_y,
                                  float left_trigger, float right_trigger)
{
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_LEFT_X], left_x);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_LEFT_Y], left_y);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_RIGHT_X], right_x);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_RIGHT_Y], right_y);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_LEFT_TRIGGER], left_trigger * 2.0f - 1.0f);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER], right_trigger * 2.0f - 1.0f);
}

void goldmc_glfw_reset_gamepad(void)
{
    for (int i = 0; i <= GLFW_GAMEPAD_BUTTON_LAST; ++i) atomic_store(&pending_buttons[i], GLFW_RELEASE);
    for (int i = 0; i <= GLFW_GAMEPAD_AXIS_LAST; ++i) atomic_store(&pending_axes[i], 0.0f);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_LEFT_TRIGGER], -1.0f);
    atomic_store(&pending_axes[GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER], -1.0f);
    if (atomic_exchange(&joystick_connected, GLFW_FALSE)) _glfwSendJoystickConnectEvent();
}

void _glfwTerminateJoysticksAndroid(void)
{
    initialized = GLFW_FALSE;
    if (android_joystick && android_joystick->connected)
        _glfwInputJoystick(android_joystick, GLFW_DISCONNECTED);
}

GLFWbool _glfwPollJoystickAndroid(_GLFWjoystick* js, int mode)
{
    if (js != android_joystick || !initialized) return GLFW_FALSE;
    apply_pending_gamepad_state();
    return GLFW_TRUE;
}

const char* _glfwGetMappingNameAndroid(void)
{
    return "";
}

void _glfwUpdateGamepadGUIDAndroid(char* guid)
{
    (void) guid;
}
