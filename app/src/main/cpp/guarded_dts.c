// The Kotlin decoder owns one handle per continuous stream. All calls on a
// handle are serialized, and an error invalidates the entire output packet.
#include <jni.h>
#include <errno.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavcodec/version.h>
#include <libavutil/channel_layout.h>
#include <libavutil/frame.h>
#include <libavutil/version.h>

#if LIBAVCODEC_VERSION_INT != AV_VERSION_INT(60, 3, 100) || \
    LIBAVUTIL_VERSION_INT != AV_VERSION_INT(58, 2, 100)
#error Use the headers matching the bundled Jellyfin FFmpeg decoder.
#endif
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
#error This bridge writes little-endian PCM16.
#endif

#define JNI_DTS(name) Java_com_yingqiao_bridge_ui_player_stereo2d3d_GuardedDtsNative_##name

typedef struct {
    AVCodecContext *codec;
    AVPacket *packet;
    AVFrame *frame;
} Decoder;

enum {
    BAD_BUFFER = -1,
    BAD_PACKET = -2,
    BAD_FRAME = -3,
    BAD_LAYOUT = -4,
    OUTPUT_FULL = -5,
    BYTE_MASK = 0x00ffffff,
};

static void destroy(Decoder *d) {
    if (!d) return;
    av_frame_free(&d->frame);
    av_packet_free(&d->packet);
    avcodec_free_context(&d->codec);
    free(d);
}

static jlong open_decoder(const char *name) {
    const AVCodec *codec = avcodec_find_decoder_by_name(name);
    // This interface associates each output with its input packet's PTS.
    if (!codec || (codec->capabilities & AV_CODEC_CAP_DELAY)) return 0;
    Decoder *d = calloc(1, sizeof(*d));
    if (!d) return 0;
    d->codec = avcodec_alloc_context3(codec);
    d->packet = av_packet_alloc();
    d->frame = av_frame_alloc();
    if (!d->codec || !d->packet || !d->frame ||
        avcodec_open2(d->codec, codec, NULL) < 0) {
        destroy(d);
        return 0;
    }
    return (jlong)(intptr_t)d;
}

JNIEXPORT jlong JNICALL JNI_DTS(open)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return open_decoder("dca");
}

JNIEXPORT jlong JNICALL JNI_DTS(openTrueHd)(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return open_decoder("truehd");
}

// AV_CHANNEL_ORDER_NATIVE guarantees increasing AVChannel order for the
// exact mask. Reject unspecified, custom, wide and height layouts.
static int layout_id(const AVChannelLayout *layout) {
    if (layout->order != AV_CHANNEL_ORDER_NATIVE || !av_channel_layout_check(layout)) return 0;
    switch (layout->u.mask) {
        case AV_CH_LAYOUT_7POINT1:      return 1; // FL FR FC LFE BL BR SL SR
        case AV_CH_LAYOUT_5POINT1:      return 2; // FL FR FC LFE SL SR
        case AV_CH_LAYOUT_5POINT1_BACK: return 3; // FL FR FC LFE BL BR
        default: return 0;
    }
}

// DCA supplies planar samples. TrueHD supplies packed S16/S32 in FFmpeg
// channel order. At 48 kHz both can be converted without a resampler.
static int interleave(AVFrame *frame, uint8_t *out, int capacity) {
    const int channels = frame->ch_layout.nb_channels;
    const int samples = frame->nb_samples;
    if (frame->sample_rate != 48000 || samples <= 0 || !frame->extended_data ||
        frame->decode_error_flags || (frame->flags & (AV_FRAME_FLAG_CORRUPT | AV_FRAME_FLAG_DISCARD))) {
        return BAD_FRAME;
    }
    if (samples > capacity / (channels * 2)) return OUTPUT_FULL;
    const int format = frame->format;
    const int packed = format == AV_SAMPLE_FMT_S16 || format == AV_SAMPLE_FMT_S32;
    if (!packed && format != AV_SAMPLE_FMT_S16P && format != AV_SAMPLE_FMT_S32P &&
        format != AV_SAMPLE_FMT_FLTP) return BAD_FRAME;
    const int stride = format == AV_SAMPLE_FMT_S16P || format == AV_SAMPLE_FMT_S16 ? 2 : 4;
    const int planes = packed ? 1 : channels;
    const int values = packed ? samples * channels : samples;
    const int plane_bytes = values * stride;
    if (frame->linesize[0] < plane_bytes) return BAD_FRAME;
    for (int c = 0; c < planes; ++c) {
        const uint8_t *plane = frame->extended_data[c];
        const AVBufferRef *buf = av_frame_get_plane_buffer(frame, c);
        if (!plane || !buf || buf->size < (size_t)plane_bytes ||
            (uintptr_t)plane - (uintptr_t)buf->data > buf->size - plane_bytes) return BAD_FRAME;
        for (int i = 0; i < values; ++i) {
            const uint8_t *src = plane + i * stride;
            uint8_t *dst = out + (i * planes + c) * 2;
            if (format == AV_SAMPLE_FMT_FLTP) {
                float v;
                memcpy(&v, src, sizeof(v));
                if (!isfinite(v)) return BAD_FRAME;
                const int16_t pcm = v <= -1.0f ? INT16_MIN :
                    v >= 32767.0f / 32768.0f ? INT16_MAX : (int16_t)lrintf(v * 32768.0f);
                memcpy(dst, &pcm, sizeof(pcm));
            } else {
                // FFmpeg left-aligns signed integer samples, including 24-bit XLL.
                memcpy(dst, src + (stride - 2), 2);
            }
        }
    }
    return samples * channels * 2;
}

JNIEXPORT jint JNICALL JNI_DTS(decode)(JNIEnv *env, jobject self, jlong handle,
                                     jobject input, jint offset, jint bytes, jobject output) {
    (void)self;
    Decoder *d = (Decoder *)(intptr_t)handle;
    // A Media3 TrueHD packet can contain multiple short access units.
    // Use FFmpeg-owned padding instead of reading past the active range.
    if (!d || !input || !output || offset < 0) return BAD_BUFFER;
    const int truehd = d->codec->codec_id == AV_CODEC_ID_TRUEHD;
    if (bytes < (truehd ? 4 : 16) || bytes > 0x104000) return BAD_BUFFER;
    const jlong input_size = (*env)->GetDirectBufferCapacity(env, input);
    const jlong output_size = (*env)->GetDirectBufferCapacity(env, output);
    if ((jlong)offset + bytes > input_size || output_size <= 0) return BAD_BUFFER;
    const uint8_t *src = (*env)->GetDirectBufferAddress(env, input);
    uint8_t *dst = (*env)->GetDirectBufferAddress(env, output);
    if (!src || !dst) return BAD_BUFFER;
    if (av_new_packet(d->packet, bytes) < 0) return BAD_PACKET;
    memcpy(d->packet->data, src + offset, bytes);
    int result = avcodec_send_packet(d->codec, d->packet);
    av_packet_unref(d->packet);
    if (result < 0) return BAD_PACKET;

    const int capacity = output_size > BYTE_MASK ? BYTE_MASK : (int)output_size;
    int used = 0;
    int layout = 0;
    for (;;) {
        result = avcodec_receive_frame(d->codec, d->frame);
        if (result == AVERROR(EAGAIN)) return used ? (layout << 24) | used : 0;
        if (result < 0) return BAD_FRAME;
        int next = layout_id(&d->frame->ch_layout);
        // Keep the ordinary eight-channel mix available for nonstandard TrueHD.
        // Layout 4 must never qualify for directional processing.
        if (!next && truehd && d->frame->ch_layout.nb_channels == 8) next = 4;
        const int length = (!next || (layout && layout != next)) ? BAD_LAYOUT :
            interleave(d->frame, dst + used, capacity - used);
        av_frame_unref(d->frame);
        if (length < 0) return length;
        used += length;
        layout = next;
    }
}

JNIEXPORT void JNICALL JNI_DTS(close)(JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    destroy((Decoder *)(intptr_t)handle);
}
