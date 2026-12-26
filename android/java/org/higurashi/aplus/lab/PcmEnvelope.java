package org.higurashi.aplus.lab;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Immutable 50 ms positive-peak bins on the media timeline, not the decoder's wall clock. */
final class PcmEnvelope {
    static final long MAX_TIME_US = 120_000_000;
    static final int WINDOW_MS = 50;
    private static final int WINDOWS_PER_SECOND = 1000 / WINDOW_MS;
    private static final int MAX_WINDOWS = (int)(MAX_TIME_US / (WINDOW_MS * 1000L));
    private final float[] peaks;

    private PcmEnvelope(float[] peaks) { this.peaks = peaks; }

    float atMillis(int positionMs) {
        if (positionMs < 0) return 0f;
        int i = positionMs / WINDOW_MS;
        return i < peaks.length ? peaks[i] : 0f;
    }

    static final class Builder {
        private final int rate, channels, bytesPerSample;
        private final float[] peaks = new float[MAX_WINDOWS];
        private final int[] filled = new int[MAX_WINDOWS];
        private long endFrame, lastPts = -1;
        private int lastWindow = -1;

        Builder(int rate, int channels, int bytesPerSample) {
            if (rate < 8000 || rate > 192000 || channels < 1 || channels > 8 ||
                    (bytesPerSample != 2 && bytesPerSample != 4))
                throw new IllegalArgumentException("Unsupported PCM layout");
            this.rate = rate;
            this.channels = channels;
            this.bytesPerSample = bytesPerSample;
        }

        boolean matches(int rate, int channels, int bytesPerSample) {
            return this.rate == rate && this.channels == channels && this.bytesPerSample == bytesPerSample;
        }

        void append(ByteBuffer data, int offset, int size, long ptsUs) {
            int frameSize = channels * bytesPerSample;
            if (data == null || offset < 0 || size <= 0 || size % frameSize != 0 ||
                    offset > data.limit() || size > data.limit() - offset ||
                    ptsUs < 0 || ptsUs >= MAX_TIME_US || ptsUs <= lastPts)
                throw new IllegalArgumentException("Invalid PCM range or timestamp");
            long first = (ptsUs * rate + 500_000) / 1_000_000;
            int frames = size / frameSize;
            if (lastPts >= 0 && Math.abs(first - endFrame) <= 1) first = endFrame;
            if (first < endFrame || first + frames > MAX_TIME_US * rate / 1_000_000)
                throw new IllegalArgumentException("Overlapping or oversized PCM timeline");
            ByteBuffer pcm = data.duplicate().order(ByteOrder.nativeOrder());
            int byteIndex = offset;
            for (long frame = first; frame < first + frames; ++frame) {
                int window = (int)(frame * WINDOWS_PER_SECOND / rate);
                float peak = peaks[window];
                for (int channel = 0; channel < channels; ++channel) {
                    float v = bytesPerSample == 2 ? pcm.getShort(byteIndex) / 32768f : pcm.getFloat(byteIndex);
                    byteIndex += bytesPerSample;
                    if (v > peak && Float.isFinite(v)) peak = Math.min(v, 1f);
                }
                peaks[window] = peak;
                ++filled[window];
                lastWindow = window;
            }
            lastPts = ptsUs;
            endFrame = first + frames;
        }

        private int frameAtBoundary(int window) {
            return (window * rate + WINDOWS_PER_SECOND - 1) / WINDOWS_PER_SECOND;
        }

        PcmEnvelope finish() {
            float[] complete = Arrays.copyOf(peaks, lastWindow + 1);
            for (int i = 0; i < complete.length; ++i)
                if (filled[i] != frameAtBoundary(i + 1) - frameAtBoundary(i)) complete[i] = 0;
            return new PcmEnvelope(complete);
        }
    }
}
