#include "android_input_queue.h"
#include <assert.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <time.h>

static uint32_t received[2048];
static size_t received_count;
static queue_top_t queue;

static void collect(input_event_t* event) {
    received[received_count++] = (uint32_t) event->k.code;
}

static void* waiting_consumer(void* unused) {
    (void) unused;
    _input_queue_wait(&queue, collect);
    return NULL;
}

static void* concurrent_producer(void* arg) {
    const uint32_t base = (uint32_t)(uintptr_t)arg;
    for (uint32_t i = 0; i < 200; ++i) {
        input_event_t event = { .type = 3, .k.code = (int32_t)(base + i) };
        _input_queue_push(&queue, &event);
    }
    return NULL;
}

int main(void) {
    assert(_input_queue_init(&queue));

    for (uint32_t i = 0; i < 520; ++i) {
        input_event_t event = { .type = 3, .k.code = (int32_t) i };
        _input_queue_push(&queue, &event);
    }
    _input_queue_dequeue(&queue, collect);
    assert(received_count == 512);
    for (uint32_t i = 0; i < 512; ++i) assert(received[i] == i);

    received_count = 0;
    for (uint32_t i = 0; i < 16; ++i) {
        input_event_t event = { .type = 3, .k.code = (int32_t) (1000 + i) };
        _input_queue_push(&queue, &event);
    }
    _input_queue_dequeue(&queue, collect);
    assert(received_count == 16);
    for (uint32_t i = 0; i < 16; ++i) assert(received[i] == 1000 + i);

    received_count = 0;
    pthread_t consumer;
    assert(pthread_create(&consumer, NULL, waiting_consumer, NULL) == 0);
    struct timespec pause = { .tv_sec = 0, .tv_nsec = 20 * 1000 * 1000 };
    nanosleep(&pause, NULL);
    input_event_t wake = { .type = 3, .k.code = 4242 };
    _input_queue_push(&queue, &wake);
    assert(pthread_join(consumer, NULL) == 0);
    assert(received_count == 1 && received[0] == 4242);

    received_count = 0;
    pthread_t producers[4];
    for (uintptr_t i = 0; i < 4; ++i)
        assert(pthread_create(&producers[i], NULL, concurrent_producer, (void*)(i * 1000)) == 0);
    for (int i = 0; i < 4; ++i) assert(pthread_join(producers[i], NULL) == 0);
    _input_queue_dequeue(&queue, collect);
    assert(received_count == 512);

    _input_queue_destroy(&queue);
    return 0;
}
