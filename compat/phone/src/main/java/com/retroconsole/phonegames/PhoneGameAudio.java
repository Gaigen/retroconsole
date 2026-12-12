package com.retroconsole.phonegames;

import com.retroconsole.emu.LibretroRuntime;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

final class PhoneGameAudio implements AutoCloseable {
    private final short[] samples = new short[4096];
    private final byte[] pcm = new byte[samples.length * 2];
    private SourceDataLine line;

    PhoneGameAudio(double sampleRate) {
        if (!Double.isFinite(sampleRate) || sampleRate < 8000 || sampleRate > 192000) return;
        var format = new AudioFormat((float) sampleRate, 16, 2, true, false);
        try {
            line = AudioSystem.getSourceDataLine(format);
            int bufferSize = (int) (sampleRate * 0.075) * format.getFrameSize();
            line.open(format, bufferSize);
            line.start();
        } catch (LineUnavailableException | IllegalArgumentException error) {
            close();
            LoggerFactory.getLogger(PhoneGameAudio.class).warn("Phone game audio output is unavailable: {}", error.toString());
        }
    }

    void feed(LibretroRuntime runtime, float volume) {
        int count = runtime.readAudio(samples) & ~1;
        if (line == null || count == 0) return;
        int writable = Math.min(count * 2, line.available() & ~3);
        for (int i = 0; i < writable / 2; i++) {
            int sample = Math.round(samples[i] * volume);
            pcm[i * 2] = (byte) sample;
            pcm[i * 2 + 1] = (byte) (sample >> 8);
        }
        if (writable > 0) line.write(pcm, 0, writable);
    }

    @Override
    public void close() {
        if (line == null) return;
        line.close();
        line = null;
    }
}
