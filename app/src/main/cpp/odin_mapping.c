// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
#include <android/log.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define PAD_NAME "HandyTuner Odin Controller"
#define BIT_BYTES(count) (((count) + 7) / 8)
#define MAX_BINDING_VALUES 32

struct controller {
    int physical;
    int virtual;
    bool keys[KEY_CNT];
    unsigned short destination[KEY_CNT];
    unsigned short output_count[KEY_CNT];
    unsigned short hat[2];
};

static bool bit(const unsigned char *bits, int code) {
    return (bits[code / 8] & (1u << (code % 8))) != 0;
}

static bool idle(int fd, const unsigned char *axes) {
    unsigned char pressed[BIT_BYTES(KEY_CNT)] = {0};
    if (ioctl(fd, EVIOCGKEY(sizeof(pressed)), pressed) < 0) return false;
    for (size_t i = 0; i < sizeof(pressed); i++) {
        if (pressed[i] != 0) return false;
    }
    for (int code = ABS_HAT0X; code <= ABS_HAT0Y; code++) {
        if (!bit(axes, code)) continue;
        struct input_absinfo axis;
        if (ioctl(fd, EVIOCGABS(code), &axis) < 0 || axis.value != 0) return false;
    }
    return true;
}

static int clone_pad(int physical, struct input_id id, const unsigned char *keys, const unsigned char *axes) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;
    struct uinput_setup setup = {.id = id, .name = PAD_NAME};
    bool ok = ioctl(fd, UI_SET_EVBIT, EV_KEY) == 0 && ioctl(fd, UI_SET_EVBIT, EV_ABS) == 0;
    for (int code = 0; ok && code < KEY_CNT; code++) {
        // A real hat on the copy delivers the same motion to games as the Odin's D-pad.
        if (code >= BTN_DPAD_UP && code <= BTN_DPAD_RIGHT) continue;
        if (bit(keys, code) || (code >= BTN_SOUTH && code <= BTN_THUMBR)) {
            ok = ioctl(fd, UI_SET_KEYBIT, code) == 0;
        }
    }
    for (int code = 0; ok && code < ABS_CNT; code++) {
        const bool hat = code == ABS_HAT0X || code == ABS_HAT0Y;
        if (!hat && !bit(axes, code)) continue;
        struct uinput_abs_setup axis = {
            .code = (unsigned short) code,
            .absinfo = {.minimum = -1, .maximum = 1},
        };
        if (bit(axes, code)) ok = ioctl(physical, EVIOCGABS(code), &axis.absinfo) == 0;
        if (ok) ok = ioctl(fd, UI_SET_ABSBIT, code) == 0 && ioctl(fd, UI_ABS_SETUP, &axis) == 0;
    }
    if (ok && ioctl(fd, UI_SET_PHYS, "handytuner/controller") == 0 &&
        ioctl(fd, UI_DEV_SETUP, &setup) == 0 && ioctl(fd, UI_DEV_CREATE) == 0) return fd;
    close(fd);
    return -1;
}

static void close_pad(struct controller *pad) {
    close(pad->physical); // Closing the evdev file releases its exclusive grab.
    if (pad->virtual >= 0) close(pad->virtual); // Also cancels the virtual pad's held keys.
    free(pad);
}

static bool take_pad(int fd, const unsigned char *axes) {
    if (ioctl(fd, EVIOCGRAB, 1) != 0) return false;
    // Discard anything queued while the original controller was still delivering input.
    struct input_event pending[64];
    for (int i = 0; i < 8; i++) {
        if (read(fd, pending, sizeof(pending)) < 0) return errno == EAGAIN && idle(fd, axes);
    }
    return false;
}

JNIEXPORT jlong JNICALL Java_com_electric_handytuner_OdinMappingService_openController(JNIEnv *env, jobject self) {
    (void) env; (void) self;
    DIR *input = opendir("/dev/input");
    if (!input) return 0;
    struct controller *pad = NULL;
    struct dirent *entry;
    while (!pad && (entry = readdir(input))) {
        if (strncmp(entry->d_name, "event", 5) != 0) continue;
        int physical = openat(dirfd(input), entry->d_name, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (physical < 0) continue;
        struct input_id id;
        char name[UINPUT_MAX_NAME_SIZE] = {0};
        unsigned char keys[BIT_BYTES(KEY_CNT)] = {0};
        unsigned char axes[BIT_BYTES(ABS_CNT)] = {0};
        if (ioctl(physical, EVIOCGID, &id) == 0 && id.vendor == 0x2020 && id.product == 0x0112 &&
            ioctl(physical, EVIOCGNAME(sizeof(name) - 1), name) >= 0 && strcmp(name, PAD_NAME) != 0 &&
            ioctl(physical, EVIOCGBIT(EV_KEY, sizeof(keys)), keys) >= 0 && bit(keys, BTN_SOUTH) &&
            ioctl(physical, EVIOCGBIT(EV_ABS, sizeof(axes)), axes) >= 0 && bit(axes, ABS_X) &&
            idle(physical, axes)) {
            pad = calloc(1, sizeof(*pad));
            if (pad) {
                pad->physical = physical;
                pad->virtual = clone_pad(physical, id, keys, axes);
                if (pad->virtual < 0 || !take_pad(physical, axes)) {
                    close_pad(pad);
                    pad = NULL;
                }
                continue;
            }
        }
        close(physical);
    }
    closedir(input);
    if (pad) __android_log_write(ANDROID_LOG_INFO, "HandyTuner", "Odin controller mapping active");
    return (jlong) (intptr_t) pad;
}

static bool emit(int fd, unsigned short type, unsigned short code, int value) {
    struct input_event event = {.type = type, .code = code, .value = value};
    return write(fd, &event, sizeof(event)) == sizeof(event);
}

static bool dpad(int code) {
    return code >= BTN_DPAD_UP && code <= BTN_DPAD_RIGHT;
}

static bool route_button(struct controller *pad, unsigned short code, bool down, const jint *pairs, int count) {
    unsigned short target = pad->destination[code];
    if (down) {
        if (target != 0) return true;
        target = code;
        for (int i = 0; i < count; i += 2) {
            if (pairs[i] == code) {
                target = (unsigned short) pairs[i + 1];
                break;
            }
        }
        pad->destination[code] = target;
        if (pad->output_count[target]++ != 0) return true;
    } else {
        if (target == 0) return true;
        pad->destination[code] = 0;
        if (--pad->output_count[target] != 0) return true;
    }
    return dpad(target) || emit(pad->virtual, EV_KEY, target, down);
}

static bool route_hat(struct controller *pad, int axis, int value, const jint *pairs, int count) {
    unsigned short next = 0;
    if (value < 0) next = axis == 0 ? BTN_DPAD_LEFT : BTN_DPAD_UP;
    if (value > 0) next = axis == 0 ? BTN_DPAD_RIGHT : BTN_DPAD_DOWN;
    unsigned short previous = pad->hat[axis];
    if (next == previous) return true;
    pad->hat[axis] = next;
    if (previous && !pad->keys[previous] && !route_button(pad, previous, false, pairs, count)) return false;
    return !next || pad->keys[next] || route_button(pad, next, true, pairs, count);
}

static bool forward(struct controller *pad, struct input_event event, const jint *pairs, int count) {
    if (event.type == EV_KEY && event.code > 0 && event.code < KEY_CNT && event.value != 2) {
        const bool down = event.value != 0;
        pad->keys[event.code] = down;
        if (event.code == pad->hat[0] || event.code == pad->hat[1]) return true;
        return route_button(pad, event.code, down, pairs, count);
    }
    if (event.type == EV_ABS) {
        if (event.code == ABS_HAT0X || event.code == ABS_HAT0Y) {
            return route_hat(pad, event.code - ABS_HAT0X, event.value, pairs, count);
        }
        return emit(pad->virtual, event.type, event.code, event.value);
    }
    if (event.type == EV_SYN && event.code == SYN_REPORT) {
        const int x = (pad->output_count[BTN_DPAD_RIGHT] != 0) - (pad->output_count[BTN_DPAD_LEFT] != 0);
        const int y = (pad->output_count[BTN_DPAD_DOWN] != 0) - (pad->output_count[BTN_DPAD_UP] != 0);
        return emit(pad->virtual, EV_ABS, ABS_HAT0X, x) && emit(pad->virtual, EV_ABS, ABS_HAT0Y, y) &&
               emit(pad->virtual, EV_SYN, SYN_REPORT, 0);
    }
    // A dropped frame can lose a release. Return to the real pad and let the worker reopen it.
    return event.type != EV_SYN || event.code != SYN_DROPPED;
}

JNIEXPORT jboolean JNICALL Java_com_electric_handytuner_OdinMappingService_forwardEvents(
        JNIEnv *env, jobject self, jlong handle, jintArray bindings) {
    (void) self;
    struct controller *pad = (struct controller *) (intptr_t) handle;
    const jsize count = (*env)->GetArrayLength(env, bindings);
    jint pairs[MAX_BINDING_VALUES];
    if (count > MAX_BINDING_VALUES || count % 2 != 0) return JNI_FALSE;
    (*env)->GetIntArrayRegion(env, bindings, 0, count, pairs);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;

    struct pollfd input = {.fd = pad->physical, .events = POLLIN};
    int ready = poll(&input, 1, 100);
    if (ready == 0 || (ready < 0 && errno == EINTR)) return JNI_TRUE;
    if (ready < 0 || (input.revents & (POLLERR | POLLHUP | POLLNVAL))) return JNI_FALSE;
    struct input_event events[64];
    ssize_t bytes = read(pad->physical, events, sizeof(events));
    if (bytes < 0 && (errno == EAGAIN || errno == EINTR)) return JNI_TRUE;
    if (bytes <= 0 || bytes % sizeof(events[0]) != 0) return JNI_FALSE;
    for (size_t i = 0; i < (size_t) bytes / sizeof(events[0]); i++) {
        if (!forward(pad, events[i], pairs, count)) return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_electric_handytuner_OdinMappingService_closeController(
        JNIEnv *env, jobject self, jlong handle) {
    (void) env; (void) self;
    close_pad((struct controller *) (intptr_t) handle);
}
