#define _POSIX_C_SOURCE 200809L
#include <string.h>
#include <stdatomic.h>
#include <errno.h>

#include "android_input_queue.h"

#define GOLDMC_GLFW_INPUT_CAPACITY 512

static bool queue_has_events(queue_top_t* top) {
    queue_t* active = &top->queues[atomic_load(&top->index)];
    return atomic_load(&active->events_total) != 0;
}

bool _input_queue_init(queue_top_t* top) {
    atomic_store(&top->index, 0);
    for (int i = 0; i < 2; ++i) atomic_store(&top->queues[i].events_total, 0);
    if (pthread_mutex_init(&top->wait_mutex, NULL) != 0) return false;
    if (pthread_mutex_init(&top->queue_mutex, NULL) != 0) {
        pthread_mutex_destroy(&top->wait_mutex);
        return false;
    }

    pthread_condattr_t attr;
    if (pthread_condattr_init(&attr) != 0) goto fail_mutexes;
    if (pthread_condattr_setclock(&attr, CLOCK_MONOTONIC) != 0) goto fail_attr;
    if (pthread_cond_init(&top->wait_cond, &attr) != 0) goto fail_attr;
    pthread_condattr_destroy(&attr);
    return true;

fail_attr:
    pthread_condattr_destroy(&attr);
fail_mutexes:
    pthread_mutex_destroy(&top->queue_mutex);
    pthread_mutex_destroy(&top->wait_mutex);
    return false;
}

void _input_queue_destroy(queue_top_t* top) {
    pthread_cond_destroy(&top->wait_cond);
    pthread_mutex_destroy(&top->queue_mutex);
    pthread_mutex_destroy(&top->wait_mutex);
}

void _input_queue_wait_unlock(queue_top_t* top) {
    pthread_mutex_lock(&top->wait_mutex);
    pthread_cond_broadcast(&top->wait_cond);
    pthread_mutex_unlock(&top->wait_mutex);
}

void _input_queue_push(queue_top_t* top, input_event_t* event) {
    if (!event) return;
    pthread_mutex_lock(&top->queue_mutex);
    queue_t* current = &top->queues[atomic_load(&top->index)];
    const uint16_t count = atomic_load(&current->events_total);
    if (count < GOLDMC_GLFW_INPUT_CAPACITY) {
        memcpy(&current->events[count], event, sizeof(input_event_t));
        atomic_store(&current->events_total, (uint16_t)(count + 1));
    }
    pthread_mutex_unlock(&top->queue_mutex);

    pthread_mutex_lock(&top->wait_mutex);
    pthread_cond_broadcast(&top->wait_cond);
    pthread_mutex_unlock(&top->wait_mutex);
}

void _input_queue_dequeue(queue_top_t* top, dequeue_callback_t cb) {
    pthread_mutex_lock(&top->queue_mutex);
    const unsigned char old_index = atomic_load(&top->index);
    atomic_store(&top->index, (unsigned char)(old_index ^ 1u));
    queue_t* ready = &top->queues[old_index];
    const uint16_t count = atomic_load(&ready->events_total);
    atomic_store(&ready->events_total, 0);
    pthread_mutex_unlock(&top->queue_mutex);

    if (!cb) return;
    for (uint16_t i = 0; i < count; ++i) cb(&ready->events[i]);
}

void _input_queue_timedwait(queue_top_t* top, dequeue_callback_t cb, struct timespec* timeout) {
    pthread_mutex_lock(&top->wait_mutex);
    while (!queue_has_events(top)) {
        const int result = pthread_cond_timedwait(&top->wait_cond, &top->wait_mutex, timeout);
        if (result == ETIMEDOUT) break;
    }
    pthread_mutex_unlock(&top->wait_mutex);
    _input_queue_dequeue(top, cb);
}

void _input_queue_wait(queue_top_t* top, dequeue_callback_t cb) {
    pthread_mutex_lock(&top->wait_mutex);
    while (!queue_has_events(top)) pthread_cond_wait(&top->wait_cond, &top->wait_mutex);
    pthread_mutex_unlock(&top->wait_mutex);
    _input_queue_dequeue(top, cb);
}
