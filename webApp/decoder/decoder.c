// Decodes what browsers and Symphonia can't: WMA, and Opus for the fingerprints, to 16-bit PCM. FFmpeg's part of it is
// LGPL 2.1 or later; build.sh makes decoder.wasm from its unchanged source.
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <math.h>

#define EXPORT(name) __attribute__((export_name(#name))) name

// The song file, read by the page: how many bytes came, fewer at its end
__attribute__((import_module("env"), import_name("read"))) int read_file(double position, uint8_t *to, int size);

static double position, length;
static AVFormatContext *format;
static AVCodecContext *decoder;
static AVPacket *packet;
static AVFrame *frame;
static int stream, is_ended;
static int16_t *pcm;
static unsigned int capacity;

static int on_read(void *opaque, uint8_t *buffer, int size) {
    int count = read_file(position, buffer, size);
    if (count <= 0) {
        return AVERROR_EOF;
    }
    position += count;
    return count;
}

static int64_t on_seek(void *opaque, int64_t offset, int whence) {
    switch (whence & ~AVSEEK_FORCE) {
        case AVSEEK_SIZE: return (int64_t) length;
        case SEEK_CUR: position += offset; break;
        case SEEK_END: position = length + offset; break;
        default: position = offset;
    }
    return (int64_t) position;
}

// Opens the file of size bytes; false when it isn't one of these formats, or is broken or copy-protected
int EXPORT(start)(double size) {
    length = size;
    av_log_set_level(AV_LOG_QUIET);
    format = avformat_alloc_context();
    format->pb = avio_alloc_context(av_malloc(32768), 32768, 0, NULL, on_read, NULL, on_seek);
    if (avformat_open_input(&format, "", NULL, NULL) < 0 || avformat_find_stream_info(format, NULL) < 0) {
        return 0;
    }
    const AVCodec *codec;
    stream = av_find_best_stream(format, AVMEDIA_TYPE_AUDIO, -1, -1, &codec, 0);
    if (stream < 0) {
        return 0;
    }
    decoder = avcodec_alloc_context3(codec);
    if (avcodec_parameters_to_context(decoder, format->streams[stream]->codecpar) < 0) {
        return 0;
    }
    decoder->pkt_timebase = format->streams[stream]->time_base;
    packet = av_packet_alloc();
    frame = av_frame_alloc();
    return avcodec_open2(decoder, codec, NULL) >= 0;
}

int EXPORT(rate)(void) { return decoder->sample_rate; }

int EXPORT(channels)(void) { return decoder->ch_layout.nb_channels; }

// What the file says; 0 when it doesn't
double EXPORT(seconds)(void) { return format->duration > 0 ? (double) format->duration / AV_TIME_BASE : 0; }

static int16_t sample(int channel, int index) {
    int is_planar = av_sample_fmt_is_planar(frame->format);
    const uint8_t *data = frame->extended_data[is_planar ? channel : 0];
    int at = is_planar ? index : index * frame->ch_layout.nb_channels + channel;
    switch (av_get_packed_sample_fmt(frame->format)) {
        case AV_SAMPLE_FMT_S16: return ((const int16_t *) data)[at];
        case AV_SAMPLE_FMT_S32: return ((const int32_t *) data)[at] >> 16;
        case AV_SAMPLE_FMT_FLT: return av_clip_int16(lrintf(((const float *) data)[at] * 32768));
        default: return 0;
    }
}

int16_t *EXPORT(samples)(void) { return pcm; }

// Decodes the next piece into samples, the channels in turn; how many bytes, 0 at the end. Damaged pieces are skipped
int EXPORT(next)(void) {
    while (1) {
        int result = avcodec_receive_frame(decoder, frame);
        // A file whose format changes on the way can't be one WAV
        if (result == 0 && frame->ch_layout.nb_channels == decoder->ch_layout.nb_channels && frame->nb_samples > 0) {
            int count = frame->ch_layout.nb_channels, bytes = frame->nb_samples * count * 2;
            av_fast_malloc(&pcm, &capacity, bytes);
            if (!pcm) {
                return 0;
            }
            for (int i = 0; i < frame->nb_samples; i++) {
                for (int channel = 0; channel < count; channel++) {
                    pcm[i * count + channel] = sample(channel, i);
                }
            }
            return bytes;
        }
        if (result == AVERROR_EOF || (result == AVERROR(EAGAIN) && is_ended)) {
            return 0;
        }
        if (result != AVERROR(EAGAIN)) {
            continue;
        }
        if (av_read_frame(format, packet) < 0) {
            is_ended = 1;
            avcodec_send_packet(decoder, NULL);
        } else {
            if (packet->stream_index == stream) {
                avcodec_send_packet(decoder, packet);
            }
            av_packet_unref(packet);
        }
    }
}
