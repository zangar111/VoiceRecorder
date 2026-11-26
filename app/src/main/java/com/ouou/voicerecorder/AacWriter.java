package com.ouou.voicerecorder;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Превращает «сырой» звук (PCM 16 бит) в файл .m4a:
 * MediaCodec сжимает его в AAC, MediaMuxer упаковывает в контейнер MP4.
 */
public class AacWriter {

    private static final long TIMEOUT_US = 10_000;   // 10 мс

    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final int sampleRate;
    private final int channels;

    private int track = -1;
    private boolean muxerStarted = false;
    private volatile long framesWritten = 0;   // сколько отсчётов (на канал) уже отдали кодеку

    /** Длина уже записанного звука, мс — это точное «время в файле» (паузы не считаются). */
    public long getWrittenMs() {
        return framesWritten * 1000L / sampleRate;
    }

    public AacWriter(File out, int sampleRate, int channels, int bitRate) throws IOException {
        this.sampleRate = sampleRate;
        this.channels = channels;

        MediaFormat format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024);

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();
        muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    /** Записать count отсчётов из pcm. */
    public void write(short[] pcm, int count) {
        int offset = 0;
        while (offset < count) {
            int index = codec.dequeueInputBuffer(TIMEOUT_US);
            if (index >= 0) {
                ByteBuffer in = codec.getInputBuffer(index);
                in.clear();
                in.order(ByteOrder.LITTLE_ENDIAN);
                int n = Math.min(count - offset, in.remaining() / 2);
                n -= n % channels;   // не разрываем стерео-пару
                in.asShortBuffer().put(pcm, offset, n);
                // Время считаем по количеству отсчётов — поэтому паузы не оставляют «дыр»
                long ptsUs = framesWritten * 1_000_000L / sampleRate;
                codec.queueInputBuffer(index, 0, n * 2, ptsUs, 0);
                offset += n;
                framesWritten += n / channels;
            }
            drain(false);
        }
    }

    /** Забираем сжатые кусочки из кодека и пишем их в файл. */
    private void drain(boolean endOfStream) {
        int idleTries = 0;
        while (true) {
            int index = codec.dequeueOutputBuffer(info, endOfStream ? TIMEOUT_US : 0);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                // Во время записи просто выходим; в конце ждём, но не бесконечно
                if (!endOfStream || ++idleTries > 200) return;
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
                muxerStarted = true;
            } else if (index >= 0) {
                ByteBuffer out = codec.getOutputBuffer(index);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    info.size = 0;   // служебные данные муксер уже получил через формат
                }
                if (info.size > 0 && muxerStarted && out != null) {
                    out.position(info.offset);
                    out.limit(info.offset + info.size);
                    muxer.writeSampleData(track, out, info);
                }
                codec.releaseOutputBuffer(index, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            }
        }
    }

    /** Закончить файл. Возвращает false, если записать ничего не успели. */
    public boolean finish() {
        try {
            int index = -1;
            for (int i = 0; i < 100 && index < 0; i++) {
                index = codec.dequeueInputBuffer(TIMEOUT_US);
                if (index < 0) drain(false);
            }
            if (index >= 0) {
                long ptsUs = framesWritten * 1_000_000L / sampleRate;
                codec.queueInputBuffer(index, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                drain(true);
            }
        } catch (RuntimeException ignored) {
        }
        try {
            codec.stop();
        } catch (RuntimeException ignored) {
        }
        codec.release();
        boolean ok = muxerStarted && framesWritten > sampleRate / 2;   // хотя бы полсекунды
        try {
            if (muxerStarted) muxer.stop();
        } catch (RuntimeException e) {
            ok = false;
        }
        muxer.release();
        return ok;
    }
}
