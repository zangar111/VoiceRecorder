package com.ouou.voicerecorder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Чтение отсчётов из WAV-файла (PCM 16 бит). Нужно для отладки и тестов:
 * у эмулятора микрофон «немой», поэтому речь подаём из файла.
 */
public final class WavReader {

    private WavReader() {
    }

    public static short[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) != -1) out.write(b, 0, n);
        in.close();
        byte[] bytes = out.toByteArray();
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12;   // после "RIFF....WAVE"
        // Файл состоит из блоков; звук лежит в блоке "data"
        while (pos + 8 <= bytes.length) {
            String id = new String(bytes, pos, 4, StandardCharsets.US_ASCII);
            int size = bb.getInt(pos + 4);
            if (id.equals("data")) {
                int len = Math.min(size, bytes.length - pos - 8) / 2;
                short[] pcm = new short[len];
                bb.position(pos + 8);
                bb.asShortBuffer().get(pcm);
                return pcm;
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("no data chunk");
    }
}
