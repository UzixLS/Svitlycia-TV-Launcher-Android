// SPDX-License-Identifier: GPL-3.0-only
// Clear elementary video packets only. Media3 keeps the playback clock and the
// existing VP6 surface/release helpers own the returned AVFrame references.
#include <jni.h>
#include <stdint.h>
#include <libavcodec/avcodec.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <string.h>

#define ENTRY(function) Java_org_quiettv_launcher_player_LegacyVideoNative_##function
#define SIDE 2048
#define EXTRA (64 * 1024)
#define PACKET (4 * 1024 * 1024)

// Explicit protocol numbers, independent of the AVCodecID values in a given build.
static enum AVCodecID video_id(jint code) {
    switch (code) {
        case 1: return AV_CODEC_ID_WMV1;
        case 2: return AV_CODEC_ID_WMV2;
        case 3: return AV_CODEC_ID_WMV3;
        case 4: return AV_CODEC_ID_VC1;
        case 5: return AV_CODEC_ID_MSMPEG4V1;
        case 6: return AV_CODEC_ID_MSMPEG4V2;
        case 7: return AV_CODEC_ID_MSMPEG4V3;
        case 8: return AV_CODEC_ID_VP6;
        case 9: return AV_CODEC_ID_FLV1;
        case 10: return AV_CODEC_ID_MPEG1VIDEO;
        case 11: return AV_CODEC_ID_MPEG2VIDEO;
        case 12: return AV_CODEC_ID_MPEG4;
        case 13: return AV_CODEC_ID_H264;
        default: return AV_CODEC_ID_NONE;
    }
}

JNIEXPORT jlong JNICALL ENTRY(open)(JNIEnv *env, jclass type, jint code,
                                    jint width, jint height, jbyteArray extra) {
    (void)type;
    if (width <= 0 || width > SIDE || height <= 0 || height > SIDE || !extra) return 0;
    jsize n = (*env)->GetArrayLength(env, extra);
    if (n > EXTRA) return 0;
    av_log_set_level(AV_LOG_QUIET);
    const AVCodec *codec = avcodec_find_decoder(video_id(code));
    if (!codec) return 0;
    AVCodecContext *ctx = avcodec_alloc_context3(codec);
    if (!ctx) return 0;
    ctx->width = width;
    ctx->height = height;
    ctx->max_pixels = SIDE * SIDE;
    ctx->thread_count = code == 13 ? 3 : 1;
    ctx->thread_type = code == 13 ? FF_THREAD_FRAME | FF_THREAD_SLICE : 0;
    ctx->pkt_timebase = (AVRational){1, 1000000};
    if (n > 0) {
        ctx->extradata = av_mallocz((size_t)n + AV_INPUT_BUFFER_PADDING_SIZE);
        if (!ctx->extradata) goto fail;
        (*env)->GetByteArrayRegion(env, extra, 0, n, (jbyte *)ctx->extradata);
        if ((*env)->ExceptionCheck(env)) goto fail;
        ctx->extradata_size = n;
    }
    if (avcodec_open2(ctx, codec, NULL) < 0) goto fail;
    return (jlong)(uintptr_t)ctx;
fail:
    avcodec_free_context(&ctx);
    return 0;
}

JNIEXPORT void JNICALL ENTRY(close)(JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    AVCodecContext *ctx = (AVCodecContext *)(uintptr_t)handle;
    avcodec_free_context(&ctx);
}

JNIEXPORT jboolean JNICALL ENTRY(send)(JNIEnv *env, jclass type, jlong handle, jobject input,
                                      jint offset, jint size, jlong time_us, jboolean key) {
    (void)type;
    AVCodecContext *ctx = (AVCodecContext *)(uintptr_t)handle;
    if (!ctx) return JNI_FALSE;
    if (!input) {
        return size == 0 && offset == 0 && avcodec_send_packet(ctx, NULL) >= 0 ? JNI_TRUE : JNI_FALSE;
    }
    if (offset < 0 || size <= 0 || size > PACKET ||
        (*env)->GetDirectBufferCapacity(env, input) < (jlong)offset + size) return JNI_FALSE;
    const uint8_t *base = (*env)->GetDirectBufferAddress(env, input);
    if (!base) return JNI_FALSE;
    AVPacket *pkt = av_packet_alloc();
    if (!pkt || av_new_packet(pkt, size) < 0) {
        av_packet_free(&pkt);
        return JNI_FALSE;
    }
    // av_new_packet supplies the zero padding required by libavcodec.
    memcpy(pkt->data, base + offset, (size_t)size);
    pkt->pts = time_us;
    if (key) pkt->flags |= AV_PKT_FLAG_KEY;
    int result = avcodec_send_packet(ctx, pkt);
    av_packet_free(&pkt);
    return result >= 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL ENTRY(receive)(JNIEnv *env, jclass type, jlong handle, jlongArray info) {
    (void)type;
    AVCodecContext *ctx = (AVCodecContext *)(uintptr_t)handle;
    if (!ctx || !info || (*env)->GetArrayLength(env, info) < 3) return -1;
    AVFrame *frame = av_frame_alloc();
    if (!frame) return -1;
    int status = avcodec_receive_frame(ctx, frame);
    if (status < 0) {
        av_frame_free(&frame);
        if (status == AVERROR(EAGAIN)) return 0;
        if (status == AVERROR_EOF) return -2;
        return -1;
    }
    // Do not hand packed, high dynamic range, or unknown layouts to the SDR renderer.
    if ((frame->format != AV_PIX_FMT_YUV420P && frame->format != AV_PIX_FMT_YUV420P10LE &&
         frame->format != AV_PIX_FMT_YUV444P10LE) ||
        (ctx->codec_id == AV_CODEC_ID_H264 &&
         (frame->color_trc == AVCOL_TRC_SMPTE2084 || frame->color_trc == AVCOL_TRC_ARIB_STD_B67)) ||
        frame->width <= 0 || frame->width > SIDE || frame->height <= 0 || frame->height > SIDE ||
        !frame->data[0] || !frame->data[1] || !frame->data[2]) goto fail;
    const jlong whp[] = {frame->width, frame->height, frame->best_effort_timestamp};
    (*env)->SetLongArrayRegion(env, info, 0, 3, whp);
    if ((*env)->ExceptionCheck(env)) goto fail;
    return (jlong)(uintptr_t)frame;
fail:
    av_frame_free(&frame);
    return -1;
}
