package com.example.answermachine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class WavUtil {
    private WavUtil() {
    }

    public static byte[] pcm16ToWav(short[] pcm, int sampleRate) throws IOException {
        int channels = 1;
        int bitsPerSample = 16;
        int byteRate = sampleRate * channels * bitsPerSample / 8;
        int blockAlign = channels * bitsPerSample / 8;
        int dataSize = pcm.length * 2;
        int riffSize = 36 + dataSize;

        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + dataSize);

        writeAscii(out, "RIFF");
        writeLeInt(out, riffSize);
        writeAscii(out, "WAVE");

        writeAscii(out, "fmt ");
        writeLeInt(out, 16);                  // PCM fmt chunk size
        writeLeShort(out, (short) 1);          // AudioFormat = PCM
        writeLeShort(out, (short) channels);
        writeLeInt(out, sampleRate);
        writeLeInt(out, byteRate);
        writeLeShort(out, (short) blockAlign);
        writeLeShort(out, (short) bitsPerSample);

        writeAscii(out, "data");
        writeLeInt(out, dataSize);

        for (short sample : pcm) {
            writeLeShort(out, sample);
        }

        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
    }

    private static void writeLeInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static void writeLeShort(ByteArrayOutputStream out, short value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
    }
}
