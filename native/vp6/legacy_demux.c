// SPDX-License-Identifier: GPL-3.0-only
// Demux only local legacy streams. JNI never receives a filename or protocol.
#include <errno.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>
#include <libswresample/swresample.h>

#define ENTRY(function) Java_org_quiettv_launcher_player_LegacyNative_##function
#define READ_SIZE (64 * 1024)
#define MAX_STREAMS 32
#define MAX_PACKET (4 * 1024 * 1024)
#define MAX_EXTRA 65536
#define MAX_SAMPLES 48000
#define PCM 100
#define OGM 6
#define OGM_MPEG4 12
#define SKIP (-2)

typedef struct {
    int code, bad_packets, need_key;
    AVCodecContext *decoder;
    SwrContext *swr;
    AVFrame *frame;
    int64_t next_pts;
} Track;

typedef struct {
    // All operations are synchronous. Release may run on another JNI thread.
    JNIEnv *env;
    jobject input;
    jbyteArray temp;
    jmethodID read_at;
    int64_t size, offset, origin, budget, last_seek;
    int seeks, io_error, streams, pending_audio, eof, flush;
    int ogm_video;
    AVFormatContext *fmt;
    AVIOContext *io;
    AVPacket *packet;
    Track tracks[MAX_STREAMS];
    uint8_t *pcm;
} Source;

static int64_t seek_at(void *opaque, int64_t value, int whence) {
    Source *s = opaque;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return s->size;
    int64_t base;
    switch (whence) {
        case SEEK_SET: base = 0; break;
        case SEEK_CUR: base = s->offset; break;
        case SEEK_END: base = s->size; break;
        default: return AVERROR(EINVAL);
    }
    if (value < -base || value > s->size - base || --s->seeks < 0) return AVERROR(EINVAL);
    s->offset = base + value;
    return s->offset;
}

static int read_at(void *opaque, uint8_t *buffer, int count) {
    Source *s = opaque;
    JNIEnv *env = s->env;
    if (s->offset >= s->size) return AVERROR_EOF;
    if (count > READ_SIZE) count = READ_SIZE;
    if (count > s->size - s->offset) count = (int)(s->size - s->offset);
    if (count <= 0 || count > s->budget || s->io_error) return AVERROR(EIO);
    jint n = (*env)->CallIntMethod(env, s->input, s->read_at, (jlong)s->offset, s->temp, count);
    if ((*env)->ExceptionCheck(env)) {
        // Keep the original JNI exception pending; no further Java calls on this attempt.
        s->io_error = 1;
        return AVERROR(EIO);
    }
    if (n == -1) return AVERROR_EOF;
    if (n <= 0 || n > count) {
        s->io_error = 1;
        return AVERROR(EIO);
    }
    (*env)->GetByteArrayRegion(env, s->temp, 0, n, (jbyte *)buffer);
    if ((*env)->ExceptionCheck(env)) {
        s->io_error = 1;
        return AVERROR(EIO);
    }
    s->offset += n;
    s->budget -= n;
    return n;
}

static void destroy(JNIEnv *env, Source *s) {
    if (!s) return;
    av_packet_free(&s->packet);
    av_free(s->pcm);
    for (int i = 0; i < MAX_STREAMS; ++i) {
        av_frame_free(&s->tracks[i].frame);
        swr_free(&s->tracks[i].swr);
        avcodec_free_context(&s->tracks[i].decoder);
    }
    avformat_close_input(&s->fmt);
    if (s->io) av_freep(&s->io->buffer);
    avio_context_free(&s->io);
    if (s->temp) (*env)->DeleteGlobalRef(env, s->temp);
    if (s->input) (*env)->DeleteGlobalRef(env, s->input);
    free(s);
}

static int codec_code(enum AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_WMV1: return 1;
        case AV_CODEC_ID_WMV2: return 2;
        case AV_CODEC_ID_WMV3: return 3;
        case AV_CODEC_ID_VC1: return 4;
        case AV_CODEC_ID_MSMPEG4V1: return 5;
        case AV_CODEC_ID_MSMPEG4V2: return 6;
        case AV_CODEC_ID_MSMPEG4V3: return 7;
        case AV_CODEC_ID_VP6: return 8;
        case AV_CODEC_ID_FLV1: return 9;
        case AV_CODEC_ID_MPEG1VIDEO: return 10;
        case AV_CODEC_ID_MPEG2VIDEO: return 11;
        case AV_CODEC_ID_WMAV1:
        case AV_CODEC_ID_WMAV2:
        case AV_CODEC_ID_WMAPRO:
        case AV_CODEC_ID_ADPCM_MS:
        case AV_CODEC_ID_MP1: return PCM;
        case AV_CODEC_ID_AC3: return 101;
        case AV_CODEC_ID_MP3: return 102;
        case AV_CODEC_ID_MP2: return 103;
        default: return 0;
    }
}

static int prepare_audio(Track *t, AVStream *stream) {
    AVCodecParameters *p = stream->codecpar;
    const AVCodec *codec = avcodec_find_decoder(p->codec_id);
    if (!codec) return 0;
    t->decoder = avcodec_alloc_context3(codec);
    t->frame = av_frame_alloc();
    if (!t->decoder || !t->frame || avcodec_parameters_to_context(t->decoder, p) < 0) return 0;
    t->decoder->pkt_timebase = stream->time_base;
    t->decoder->thread_count = 1;
    t->next_pts = AV_NOPTS_VALUE;
    return avcodec_open2(t->decoder, codec, NULL) >= 0;
}

static int setup_tracks(Source *s, int kind) {
    if (!s->fmt->nb_streams || s->fmt->nb_streams > MAX_STREAMS) return 0;
    s->streams = (int)s->fmt->nb_streams;
    s->ogm_video = -1;
    int video = 0;
    for (int i = 0; i < s->streams; ++i) {
        AVStream *st = s->fmt->streams[i];
        AVCodecParameters *p = st->codecpar;
        int code = codec_code(p->codec_id);
        // The AVI probe permits MPEG-4 Part 2 only alongside Microsoft ADPCM.
        if (kind == 2 && p->codec_id == AV_CODEC_ID_MPEG4) code = 12;
        if (kind == OGM) {
            if (p->codec_type == AVMEDIA_TYPE_VIDEO) {
                if (p->codec_id != AV_CODEC_ID_MPEG4 || s->ogm_video >= 0) return 0;
                s->ogm_video = i;
                code = OGM_MPEG4;
            } else if (p->codec_id == AV_CODEC_ID_VORBIS) {
                // FFmpeg handles the Xiph identification and setup headers from Ogg.
                // Each audio stream keeps an independent decoder and playback clock.
                code = PCM;
            }
        }
        // Old FLV muxers may contain incomplete MP3 packets at either boundary.
        // Use the same software path as WMA for those streams only.
        if (code == 102 && strcmp(s->fmt->iformat->name, "flv") == 0) code = PCM;
        if (!code || p->extradata_size < 0 || p->extradata_size > MAX_EXTRA ||
            st->time_base.num <= 0 || st->time_base.den <= 0) continue;
        if (p->codec_type == AVMEDIA_TYPE_VIDEO && code < PCM) {
            if (p->width <= 0 || p->width > 2048 || p->height <= 0 || p->height > 2048) continue;
            video++;
        } else if (p->codec_type == AVMEDIA_TYPE_AUDIO && code >= PCM) {
            if (p->sample_rate < 4000 || p->sample_rate > 192000 ||
                p->ch_layout.nb_channels < 1 || p->ch_layout.nb_channels > 8) continue;
            if (code == PCM && !prepare_audio(&s->tracks[i], st)) continue;
        } else continue;
        s->tracks[i].code = code;
        s->tracks[i].next_pts = AV_NOPTS_VALUE;
    }
    return video > 0;
}

JNIEXPORT jlong JNICALL ENTRY(open)(JNIEnv *env, jclass type, jobject input, jlong size, jint kind) {
    (void)type;
    const char *names[] = { NULL, "asf", "avi", "flv", "mpeg", "mpeg", "ogg" };
    if (!input || size <= 0 || kind < 1 || kind > OGM) return 0;
    const AVInputFormat *demux = av_find_input_format(names[kind]);
    if (!demux) return 0;
    av_log_set_level(AV_LOG_QUIET);
    Source *s = calloc(1, sizeof(*s));
    if (!s) return 0;
    s->env = env;
    s->input = (*env)->NewGlobalRef(env, input);
    if (!s->input) goto fail;
    jclass cls = (*env)->GetObjectClass(env, input);
    if (!cls) goto fail;
    s->read_at = (*env)->GetMethodID(env, cls, "readAt", "(J[BI)I");
    if (!s->read_at) goto fail;
    jbyteArray arr = (*env)->NewByteArray(env, READ_SIZE);
    if (!arr) goto fail;
    s->temp = (*env)->NewGlobalRef(env, arr);
    if (!s->temp) goto fail;
    s->size = size;
    s->budget = 12LL << 20;
    s->seeks = 80;
    s->pending_audio = -1;
    s->packet = av_packet_alloc();
    s->fmt = avformat_alloc_context();
    if (!s->packet || !s->fmt) goto fail;
    uint8_t *buf = av_malloc(READ_SIZE);
    if (!buf) goto fail;
    s->io = avio_alloc_context(buf, READ_SIZE, 0, s, read_at, NULL, seek_at);
    if (!s->io) { av_free(buf); goto fail; }
    s->fmt->pb = s->io;
    s->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    // MPEG-PS can leave the elementary video codec unspecified in its system map.
    // The local signature probe has already verified the sequence header and extension.
    if (kind == 4 || kind == 5) {
        s->fmt->video_codec_id = kind == 4 ? AV_CODEC_ID_MPEG1VIDEO : AV_CODEC_ID_MPEG2VIDEO;
        s->fmt->max_probe_packets = 24;
    }
    s->fmt->max_streams = MAX_STREAMS;
    s->fmt->probesize = 1 << 20;
    s->fmt->max_analyze_duration = 1800000;
    s->fmt->max_index_size = 8 << 20;
    if (avformat_open_input(&s->fmt, NULL, demux, NULL) < 0 || s->io_error) goto fail;
    avformat_find_stream_info(s->fmt, NULL);
    if (s->io_error || !setup_tracks(s, kind)) goto fail;
    int64_t st = s->fmt->start_time;
    s->origin = st == AV_NOPTS_VALUE || st < -3600LL*AV_TIME_BASE || st > 86400LL*AV_TIME_BASE ? 0 : st;
    return (jlong)(uintptr_t)s;
fail:
    destroy(env, s);
    return 0;
}

JNIEXPORT void JNICALL ENTRY(close)(JNIEnv *env, jclass type, jlong handle) {
    (void)type;
    destroy(env, (Source *)(uintptr_t)handle);
}

static int scaled(AVRational value) {
    if (value.num <= 0 || value.den <= 0 || (double)value.num/value.den > 1000.) return 0;
    return (int)av_rescale(value.num, 1000, value.den);
}

JNIEXPORT jlongArray JNICALL ENTRY(info)(JNIEnv *env, jclass type, jlong handle, jint index) {
    (void)type;
    Source *s = (Source *)(uintptr_t)handle;
    if (!s || index < -1 || index >= s->streams) return NULL;
    jlong values[8] = {0};
    int count = 8;
    if (index == -1) {
        const int64_t duration = s->fmt->duration;
        values[0] = duration > 0 && duration < 86400LL*AV_TIME_BASE ? duration : 0;
        values[1] = s->streams;
        count = 2;
    } else {
        AVStream *stream = s->fmt->streams[index];
        AVCodecParameters *p = stream->codecpar;
        int code = s->tracks[index].code;
        values[0] = !code ? 0 : (code < PCM ? 1 : 2);
        values[1] = code;
        values[2] = p->width;
        values[3] = p->height;
        values[4] = p->sample_rate;
        values[5] = p->ch_layout.nb_channels;
        values[6] = scaled(av_guess_frame_rate(s->fmt, stream, NULL));
        values[7] = scaled(av_guess_sample_aspect_ratio(s->fmt, stream, NULL));
    }
    jlongArray result = (*env)->NewLongArray(env, count);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, count, values);
    return result;
}

JNIEXPORT jbyteArray JNICALL ENTRY(extra)(JNIEnv *env, jclass type, jlong handle, jint index) {
    (void)type;
    Source *s = (Source *)(uintptr_t)handle;
    if (!s || index < 0 || index >= s->streams) return NULL;
    AVCodecParameters *p = s->fmt->streams[index]->codecpar;
    if (!p->extradata || p->extradata_size <= 0 || p->extradata_size > MAX_EXTRA) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, p->extradata_size);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, p->extradata_size, (jbyte *)p->extradata);
    return result;
}

static int push(JNIEnv *env, jbyteArray dest, jlongArray meta, int index, int64_t pts, int key,
                const uint8_t *data, int count) {
    if (count < 1 || count > MAX_PACKET || count > (*env)->GetArrayLength(env, dest) || !data)
        return -1;
    const jlong values[] = {index, pts < 0 ? 0 : pts, key};
    (*env)->SetLongArrayRegion(env, meta, 0, 3, values);
    if ((*env)->ExceptionCheck(env)) return -1;
    (*env)->SetByteArrayRegion(env, dest, 0, count, (const jbyte *)data);
    return (*env)->ExceptionCheck(env) ? -1 : count;
}

static int64_t timestamp(Source *s, int index, int64_t pts) {
    if (pts == AV_NOPTS_VALUE) return AV_NOPTS_VALUE;
    int64_t us = av_rescale_q(pts, s->fmt->streams[index]->time_base, AV_TIME_BASE_Q);
    if (us < -3600LL*AV_TIME_BASE || us > 7LL*86400*AV_TIME_BASE) return AV_NOPTS_VALUE;
    return us - s->origin;
}

static int pcm(JNIEnv *env, Source *s, jbyteArray dest, jlongArray meta) {
    int index = s->pending_audio;
    Track *t = &s->tracks[index];
    AVCodecParameters *p = s->fmt->streams[index]->codecpar;
    AVFrame *f = t->frame;
    int status = avcodec_receive_frame(t->decoder, f);
    if (status < 0) {
        s->pending_audio = -1;
        return status == AVERROR(EAGAIN) || status == AVERROR_EOF ? SKIP : -8;
    }
    const int channels = f->ch_layout.nb_channels;
    if (channels <= 0 || channels > 8 || channels != p->ch_layout.nb_channels ||
        f->sample_rate != p->sample_rate || f->nb_samples <= 0 || f->nb_samples > MAX_SAMPLES)
        return -1;
    if (!t->swr) {
        if (swr_alloc_set_opts2(&t->swr, &f->ch_layout, AV_SAMPLE_FMT_S16, f->sample_rate,
            &f->ch_layout, (enum AVSampleFormat)f->format, f->sample_rate, 0, NULL) < 0 ||
            swr_init(t->swr) < 0) return -1;
    }
    if (!s->pcm) s->pcm = av_malloc(MAX_SAMPLES * 8 * 2);
    if (!s->pcm) return -1;
    int n = swr_convert(t->swr, &s->pcm, MAX_SAMPLES, (const uint8_t **)f->extended_data, f->nb_samples);
    if (n <= 0 || n > MAX_SAMPLES) return -1;
    int64_t pts = timestamp(s, index, f->pts);
    if (pts == AV_NOPTS_VALUE) pts = t->next_pts == AV_NOPTS_VALUE ? s->last_seek : t->next_pts;
    t->next_pts = pts + av_rescale(n, AV_TIME_BASE, f->sample_rate);
    av_frame_unref(f);
    return push(env, dest, meta, index, pts, 1, s->pcm, n * channels * 2);
}

JNIEXPORT jint JNICALL ENTRY(read)(JNIEnv *env, jclass type, jlong handle, jbyteArray dest,
                                   jlongArray meta) {
    (void)type;
    Source *s = (Source *)(uintptr_t)handle;
    if (!s || !dest || !meta || (*env)->GetArrayLength(env, meta) < 3) return -1;
    s->env = env;
    s->budget = 8LL << 20;
    s->seeks = 48;
    if (s->pending_audio >= 0) return pcm(env, s, dest, meta);
    AVPacket *pkt = s->packet;
    av_packet_unref(pkt);
    if (!s->eof) {
        int status = av_read_frame(s->fmt, pkt);
        if (s->io_error) return -3;
        if (status == AVERROR_EOF) s->eof = 1;
        else if (status < 0) return status == AVERROR_INVALIDDATA ? -4 : status == AVERROR(EIO) ? -5 : -6;
    }
    if (s->eof) {
        while (s->flush < s->streams) {
            int index = s->flush++;
            Track *t = &s->tracks[index];
            if (t->code == PCM && avcodec_send_packet(t->decoder, NULL) >= 0) {
                s->pending_audio = index;
                return pcm(env, s, dest, meta);
            }
        }
        return 0;
    }
    int index = pkt->stream_index;
    if (index < 0 || index >= s->streams || pkt->size < 1) return SKIP;
    Track *t = &s->tracks[index];
    if (!t->code) return SKIP;
    if (pkt->size > MAX_PACKET || av_packet_get_side_data(pkt, AV_PKT_DATA_ENCRYPTION_INFO, NULL)) return -1;
    int64_t pts = timestamp(s, index, pkt->pts == AV_NOPTS_VALUE ? pkt->dts : pkt->pts);
    if (t->code == PCM) {
        // A seek can land in a split audio frame. Do not mask a persistent failure.
        int error = avcodec_send_packet(t->decoder, pkt);
        if (error == AVERROR_INVALIDDATA && ++t->bad_packets <= 2) return SKIP;
        if (error < 0) return -7;
        t->bad_packets = 0;
        if (t->next_pts == AV_NOPTS_VALUE) t->next_pts = pts;
        s->pending_audio = index;
        return pcm(env, s, dest, meta);
    }
    if (t->need_key && !(pkt->flags & AV_PKT_FLAG_KEY)) return SKIP;
    t->need_key = 0;
    if (pts == AV_NOPTS_VALUE) {
        // Several OGM packets can share one granule position at the end of a
        // page. Don't drop the initial VOL/key picture when it has no timestamp.
        if (t->code == OGM_MPEG4 && t->next_pts == AV_NOPTS_VALUE && s->last_seek == 0)
            t->next_pts = 0;
        if (t->next_pts == AV_NOPTS_VALUE) return SKIP;
        pts = t->next_pts;
    }
    int64_t duration = av_rescale_q(pkt->duration, s->fmt->streams[index]->time_base, AV_TIME_BASE_Q);
    if (duration <= 0 && t->code == OGM_MPEG4)
        duration = av_rescale_q(1, s->fmt->streams[index]->time_base, AV_TIME_BASE_Q);
    t->next_pts = pts + (duration > 0 && duration < 10000000 ? duration : 0);
    return push(env, dest, meta, index, pts, !!(pkt->flags & AV_PKT_FLAG_KEY), pkt->data, pkt->size);
}

JNIEXPORT jboolean JNICALL ENTRY(seek)(JNIEnv *env, jclass type, jlong handle, jlong time_us, jlong byte_position) {
    (void)type;
    Source *s = (Source *)(uintptr_t)handle;
    if (!s || time_us < 0 || time_us > 86400LL * AV_TIME_BASE) return JNI_FALSE;
    s->env = env;
    s->seeks = 128;
    s->budget = 24LL << 20;
    s->io_error = 0;
    // A previous load may have been interrupted by the user's seek.
    s->io->eof_reached = 0;
    s->io->error = 0;
    int mpeg1 = s->fmt->video_codec_id == AV_CODEC_ID_MPEG1VIDEO;
    int64_t anchor = mpeg1 ? (time_us > 2000000 ? time_us - 2000000 : 0) : time_us;
    // Ogg can start with an audio stream. Seek on the video granule timeline
    // so the demuxer's keyframe search is applied to the MPEG-4 stream.
    int stream = s->ogm_video;
    int64_t target = anchor + s->origin;
    if (stream >= 0)
        target = av_rescale_q(target, AV_TIME_BASE_Q, s->fmt->streams[stream]->time_base);
    // Older FLV without a keyframe table falls back to a scan from the beginning.
    // Reuse the bounded tag locator and seek only to a validated Sorenson key tag.
    if (byte_position > 0) {
        if (byte_position < 13 || byte_position >= s->size || strcmp(s->fmt->iformat->name, "flv") != 0 ||
            av_seek_frame(s->fmt, -1, byte_position, AVSEEK_FLAG_BYTE) < 0 || s->io_error) return JNI_FALSE;
    } else if (target == AV_NOPTS_VALUE || av_seek_frame(s->fmt, stream, target, AVSEEK_FLAG_BACKWARD) < 0 ||
               s->io_error) {
        return JNI_FALSE;
    }
    s->pending_audio = -1;
    s->eof = s->flush = 0;
    s->last_seek = time_us;
    for (int i = 0; i < s->streams; ++i) {
        Track *t = &s->tracks[i];
        t->next_pts = AV_NOPTS_VALUE;
        t->need_key = mpeg1 || i == s->ogm_video;
        t->bad_packets = 0;
        if (t->decoder) avcodec_flush_buffers(t->decoder);
        swr_free(&t->swr);
    }
    return JNI_TRUE;
}
