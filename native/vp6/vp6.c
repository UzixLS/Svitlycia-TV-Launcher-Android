// SPDX-License-Identifier: GPL-3.0-only
// Only handles clear, packetized VP6 Flash video. Input and timing belong to Media3.
#include <android/native_window_jni.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>

#define ENTRY(function) Java_org_quiettv_launcher_player_Vp6Native_##function
#define MAX_SIDE 2048
#define MAX_PACKET (4 * 1024 * 1024)

typedef struct {
    AVCodecContext *codec;
    uint8_t crop;
} Decoder;

static int start_codec(Decoder *decoder) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_VP6F);
    if (!codec) return 0;
    AVCodecContext *ctx = avcodec_alloc_context3(codec);
    if (!ctx) return 0;
    ctx->max_pixels = MAX_SIDE * MAX_SIDE;
    ctx->thread_count = 1;
    ctx->thread_type = 0;
    // The single VP6F byte contains 4-bit right and bottom cropping distances.
    ctx->extradata = av_mallocz(1 + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!ctx->extradata) goto fail;
    ctx->extradata_size = 1;
    ctx->extradata[0] = decoder->crop;
    if (avcodec_open2(ctx, codec, NULL) < 0) goto fail;
    decoder->codec = ctx;
    return 1;
fail:
    avcodec_free_context(&ctx);
    return 0;
}

JNIEXPORT jlong JNICALL ENTRY(create)(JNIEnv *env, jclass type, jint crop) {
    (void)env;
    (void)type;
    if (crop < 0 || crop > 255) return 0;
    // FFmpeg is statically linked here and no FFmpeg symbols are exported.
    av_log_set_level(AV_LOG_QUIET);
    Decoder *decoder = calloc(1, sizeof(*decoder));
    if (!decoder) return 0;
    decoder->crop = (uint8_t)crop;
    if (!start_codec(decoder)) {
        free(decoder);
        return 0;
    }
    return (jlong)(uintptr_t)decoder;
}

JNIEXPORT void JNICALL ENTRY(destroy)(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    Decoder *decoder = (Decoder *)(uintptr_t)handle;
    if (!decoder) return;
    avcodec_free_context(&decoder->codec);
    free(decoder);
}

JNIEXPORT void JNICALL ENTRY(flush)(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    Decoder *decoder = (Decoder *)(uintptr_t)handle;
    if (!decoder) return;
    // A seek must not reuse references to frames before the new keyframe.
    avcodec_free_context(&decoder->codec);
    start_codec(decoder);
}

JNIEXPORT jlong JNICALL ENTRY(decode)(JNIEnv *env, jclass type, jlong handle,
                                     jobject input, jint offset, jint size, jintArray dimensions) {
    (void)type;
    Decoder *decoder = (Decoder *)(uintptr_t)handle;
    if (!decoder || !decoder->codec || !input || !dimensions ||
        (*env)->GetArrayLength(env, dimensions) < 2 || offset < 0 || size <= 0 ||
        size > MAX_PACKET || (*env)->GetDirectBufferCapacity(env, input) < (jlong)offset + size) {
        return -1;
    }
    const uint8_t *base = (*env)->GetDirectBufferAddress(env, input);
    if (!base) return -1;
    // Libavcodec may read past the final byte of a packet. av_new_packet provides
    // the required zero padding. Never let a decoder own Media3's recycled buffer.
    AVPacket *pkt = av_packet_alloc();
    if (!pkt || av_new_packet(pkt, size) < 0) {
        av_packet_free(&pkt);
        return -1;
    }
    memcpy(pkt->data, base + offset, (size_t)size);
    int status = avcodec_send_packet(decoder->codec, pkt);
    av_packet_free(&pkt);
    if (status < 0) return -1;
    AVFrame *frame = av_frame_alloc();
    if (!frame) return -1;
    status = avcodec_receive_frame(decoder->codec, frame);
    if (status < 0 || frame->format != AV_PIX_FMT_YUV420P ||
        frame->width <= 0 || frame->width > MAX_SIDE ||
        frame->height <= 0 || frame->height > MAX_SIDE ||
        !frame->data[0] || !frame->data[1] || !frame->data[2]) {
        av_frame_free(&frame);
        return status == AVERROR(EAGAIN) ? 0 : -1;
    }
    const jint wh[] = {frame->width, frame->height};
    (*env)->SetIntArrayRegion(env, dimensions, 0, 2, wh);
    if ((*env)->ExceptionCheck(env)) {
        av_frame_free(&frame);
        return -1;
    }
    // Independent AVFrame references remain alive until the output buffer is
    // released. Preserve pointer tags on arm64 and zero-extend pointers on arm.
    return (jlong)(uintptr_t)frame;
}

JNIEXPORT void JNICALL ENTRY(release)(JNIEnv *env, jclass type, jlong frameId) {
    (void)env;
    (void)type;
    AVFrame *frame = (AVFrame *)(uintptr_t)frameId;
    av_frame_free(&frame);
}

static inline uint8_t clamp(int value) {
    if (value < 0) return 0;
    if (value > 255) return 255;
    return (uint8_t)value;
}

// BT.601 limited-range YUV420 to RGBA. Use the actual strides, including negative
// video strides, and only the visible rectangle reported by the VP6F decoder.
static void draw(const AVFrame *frame, ANativeWindow_Buffer *target) {
    for (int line = 0; line < frame->height; ++line) {
        const uint8_t *y = frame->data[0] + line * frame->linesize[0];
        const uint8_t *u = frame->data[1] + (line / 2) * frame->linesize[1];
        const uint8_t *v = frame->data[2] + (line / 2) * frame->linesize[2];
        uint8_t *row = (uint8_t *)target->bits + (size_t)line * target->stride * 4;
        for (int x = 0; x < frame->width; ++x) {
            const int c = 298 * (y[x] - 16) + 128;
            const int d = u[x / 2] - 128;
            const int e = v[x / 2] - 128;
            *row++ = clamp((c + 409 * e) >> 8);
            *row++ = clamp((c - 100 * d - 208 * e) >> 8);
            *row++ = clamp((c + 516 * d) >> 8);
            *row++ = 255;
        }
    }
}

// AVC High 10. Convert to the existing 8-bit SDR surface in one pass. Each
// plane uses its own stride. Do not retain or expose any decoded samples.
static void draw_high(const AVFrame *frame, ANativeWindow_Buffer *target, int shift) {
    const int full = frame->color_range == AVCOL_RANGE_JPEG;
    const int hd = frame->colorspace == AVCOL_SPC_BT709 ||
        (frame->colorspace == AVCOL_SPC_UNSPECIFIED && frame->height >= 720);
    const int y_mul = full ? 256 : 298;
    const int y_sub = full ? 0 : 64;
    const int cr = full ? (hd ? 403 : 359) : (hd ? 459 : 409);
    const int cg1 = full ? (hd ? 48 : 88) : (hd ? 55 : 100);
    const int cg2 = full ? (hd ? 120 : 183) : (hd ? 136 : 208);
    const int cb = full ? (hd ? 475 : 454) : (hd ? 541 : 516);
    for (int line = 0; line < frame->height; ++line) {
        const uint16_t *y = (const uint16_t *)(frame->data[0] + line * frame->linesize[0]);
        const uint16_t *u = (const uint16_t *)(frame->data[1] + (line >> shift) * frame->linesize[1]);
        const uint16_t *v = (const uint16_t *)(frame->data[2] + (line >> shift) * frame->linesize[2]);
        uint8_t *row = (uint8_t *)target->bits + (size_t)line * target->stride * 4;
        for (int x = 0; x < frame->width; ++x) {
            const int c = y_mul * (y[x] - y_sub) + 512;
            const int d = u[x >> shift] - 512;
            const int e = v[x >> shift] - 512;
            *row++ = clamp((c + cr * e) >> 10);
            *row++ = clamp((c - cg1 * d - cg2 * e) >> 10);
            *row++ = clamp((c + cb * d) >> 10);
            *row++ = 255;
        }
    }
}

JNIEXPORT jboolean JNICALL ENTRY(render)(JNIEnv *env, jclass type, jlong frameId, jobject surface) {
    (void)type;
    AVFrame *frame = (AVFrame *)(uintptr_t)frameId;
    if (!surface || !frame) return JNI_FALSE;
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (!window) return JNI_FALSE;
    jboolean ok = JNI_FALSE;
    if ((ANativeWindow_getWidth(window) != frame->width ||
         ANativeWindow_getHeight(window) != frame->height ||
         ANativeWindow_getFormat(window) != WINDOW_FORMAT_RGBA_8888) &&
        ANativeWindow_setBuffersGeometry(window, frame->width, frame->height, WINDOW_FORMAT_RGBA_8888)) {
        goto finish;
    }
    ANativeWindow_Buffer target;
    if (ANativeWindow_lock(window, &target, NULL)) goto finish;
    if (target.bits && target.width == frame->width && target.stride >= frame->width &&
        target.height == frame->height && target.format == WINDOW_FORMAT_RGBA_8888) {
        switch (frame->format) {
            case AV_PIX_FMT_YUV420P: draw(frame, &target); ok = JNI_TRUE; break;
            case AV_PIX_FMT_YUV420P10LE: draw_high(frame, &target, 1); ok = JNI_TRUE; break;
            case AV_PIX_FMT_YUV444P10LE: draw_high(frame, &target, 0); ok = JNI_TRUE; break;
            default: break;
        }
    }
    if (ANativeWindow_unlockAndPost(window) != 0) ok = JNI_FALSE;
finish:
    ANativeWindow_release(window);
    return ok;
}
