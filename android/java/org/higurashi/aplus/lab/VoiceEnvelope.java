package org.higurashi.aplus.lab;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.Consumer;

/** Positive PCM peaks in immutable 50 ms batches on the media presentation timeline. */
final class VoiceEnvelope {
    private static final int WINDOW_MS = 50, BATCH_WINDOWS = 8;
    private static final int MAX_WINDOWS = 120_000 / WINDOW_MS;
    private static final int BATCH_COUNT = 1 + (MAX_WINDOWS - 1 + BATCH_WINDOWS - 1) / BATCH_WINDOWS;
    private static final long MAX_TIME_US = (long) MAX_WINDOWS * WINDOW_MS * 1000;
    private final float[][] batches;
    private final int windows;

    private VoiceEnvelope(float[][] batches, int windows) {
        this.batches = batches;
        this.windows = windows;
    }

    float at(int positionMs) {
        int index = positionMs / WINDOW_MS;
        if (positionMs < 0 || index >= windows) return 0;
        if (index == 0) return batches[0][0];
        int remainder = index - 1;
        return batches[1 + remainder / BATCH_WINDOWS][remainder % BATCH_WINDOWS];
    }

    static VoiceEnvelope decode(ContentResolver resolver, Uri uri, CancellationSignal signal,
                                long deadline, Consumer<VoiceEnvelope> publish) throws IOException {
        if (!"content".equals(uri.getScheme()) || expired(signal, deadline)) return null;
        MediaExtractor extractor = new MediaExtractor();
        try {
            try (AssetFileDescriptor file = resolver.openAssetFileDescriptor(uri, "r", signal)) {
                if (file == null || expired(signal, deadline)) return null;
                setSource(extractor, file);
            }
            int tracks = extractor.getTrackCount();
            for (int i = 0; i < tracks && !expired(signal, deadline); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                extractor.selectTrack(i);
                return decodeTrack(extractor, format, mime, signal, deadline, publish);
            }
            return null;
        } finally {
            extractor.release();
        }
    }

    private static void setSource(MediaExtractor extractor, AssetFileDescriptor file) throws IOException {
        long offset = file.getStartOffset();
        long length = file.getDeclaredLength();
        if (offset < 0) throw new IOException("Invalid asset offset");
        if (length == AssetFileDescriptor.UNKNOWN_LENGTH) {
            if (offset == 0) { extractor.setDataSource(file.getFileDescriptor()); return; }
            android.os.ParcelFileDescriptor pfd = file.getParcelFileDescriptor();
            if (pfd == null) throw new IOException("Missing file descriptor for offset asset");
            long size = pfd.getStatSize();
            if (size <= offset) throw new IOException("Cannot determine length of offset asset");
            length = size - offset;
        }
        if (length <= 0 || length > Long.MAX_VALUE - offset) throw new IOException("Invalid asset length");
        extractor.setDataSource(file.getFileDescriptor(), offset, length);
    }

    private static boolean expired(CancellationSignal signal, long deadline) {
        return signal.isCanceled() || SystemClock.elapsedRealtime() >= deadline;
    }

    private static VoiceEnvelope decodeTrack(MediaExtractor extractor, MediaFormat format, String mime,
            CancellationSignal signal, long deadline, Consumer<VoiceEnvelope> publish) throws IOException {
        MediaCodec decoder = MediaCodec.createDecoderByType(mime);
        try {
            decoder.configure(format, null, null, 0);
            if (expired(signal, deadline)) return null;
            decoder.start();
            return readPcm(extractor, decoder, signal, deadline, publish);
        } finally { decoder.release(); }
    }

    private static VoiceEnvelope readPcm(MediaExtractor extractor, MediaCodec decoder,
            CancellationSignal signal, long deadline, Consumer<VoiceEnvelope> publish) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        Peaks peaks = new Peaks(publish);
        MediaFormat output = null;
        boolean inputEnded = false;
        while (!expired(signal, deadline)) {
            if (!inputEnded) {
                int input = decoder.dequeueInputBuffer(0);
                if (input >= 0) inputEnded = feed(extractor, decoder, input);
            }
            int index = decoder.dequeueOutputBuffer(info, 10_000);
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = decoder.getOutputFormat();
            else if (index >= 0) {
                boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                boolean full = false;
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (output == null) output = decoder.getOutputFormat(index);
                        full = peaks.add(decoder.getOutputBuffer(index), info, output);
                    }
                } finally { decoder.releaseOutputBuffer(index, false); }
                if (end || full) return expired(signal, deadline) ? null : peaks.finish();
            }
        }
        return null;
    }

    private static boolean feed(MediaExtractor extractor, MediaCodec decoder, int index) throws IOException {
        ByteBuffer input = decoder.getInputBuffer(index);
        if (input == null) throw new IOException("Missing codec input");
        input.clear();
        int size = extractor.readSampleData(input, 0);
        if (size < 0) { decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); return true; }
        if (size > input.capacity()) throw new IOException("Oversize audio packet");
        decoder.queueInputBuffer(index, 0, size, extractor.getSampleTime(), 0);
        extractor.advance();
        return false;
    }

    private static final class Peaks {
        private final Consumer<VoiceEnvelope> publish;
        private final float[] values = new float[MAX_WINDOWS];
        private final float[][] batches = new float[BATCH_COUNT][];
        private int published, written;

        Peaks(Consumer<VoiceEnvelope> publish) { this.publish = publish; }

        boolean add(ByteBuffer pcm, MediaCodec.BufferInfo info, MediaFormat format) throws IOException {
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING) ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            int sampleBytes;
            switch (encoding) {
                case AudioFormat.ENCODING_PCM_8BIT: sampleBytes = 1; break;
                case AudioFormat.ENCODING_PCM_16BIT: sampleBytes = 2; break;
                case AudioFormat.ENCODING_PCM_FLOAT: sampleBytes = 4; break;
                default: throw new IOException("Unsupported PCM encoding");
            }
            if (channels < 1 || channels > 32 || rate < 1 || rate > 384_000 || pcm == null || info.offset < 0
                    || info.size < 0 || info.size > pcm.capacity() - info.offset) throw new IOException("Invalid PCM buffer");
            int frameBytes = sampleBytes * channels;
            if (info.size % frameBytes != 0) throw new IOException("Invalid PCM buffer");
            if (info.presentationTimeUs >= MAX_TIME_US) return true;
            if (info.presentationTimeUs < -MAX_TIME_US) throw new IOException("Invalid PCM timestamp");
            long time = Math.floorDiv(info.presentationTimeUs * rate + 500_000L, 1_000_000L) * 1_000_000L;
            long window = (long) WINDOW_MS * 1000 * rate;
            ByteBuffer samples = pcm.duplicate().order(ByteOrder.nativeOrder());
            samples.clear();
            samples.position(info.offset);
            samples.limit(info.offset + info.size);
            long limit = window * MAX_WINDOWS;
            while (samples.hasRemaining() && time < limit) {
                int bucket = time < 0 ? -1 : (int)(time / window);
                if (bucket < published) {
                    samples.position(samples.position() + frameBytes);
                } else {
                    float peak = values[bucket];
                    for (int channel = 0; channel < channels; channel++) {
                        float sample;
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) sample = samples.getFloat();
                        else if (encoding == AudioFormat.ENCODING_PCM_16BIT) sample = samples.getShort() / 32768f;
                        else sample = ((samples.get() & 0xff) - 128) / 128f;
                        if (sample > peak && Float.isFinite(sample)) peak = Math.min(sample, 1f);
                    }
                    values[bucket] = peak;
                    written = Math.max(written, bucket + 1);
                }
                time += 1_000_000;
            }
            int complete = (int)Math.min(MAX_WINDOWS, time / window);
            if (complete > 0) {
                int batchEnd = 1 + (complete - 1) / BATCH_WINDOWS * BATCH_WINDOWS;
                if (batchEnd > published) publish.accept(snapshot(batchEnd));
            }
            return time >= limit;
        }

        private VoiceEnvelope snapshot(int end) {
            while (published < end) {
                int batch = published == 0 ? 0 : 1 + (published - 1) / BATCH_WINDOWS;
                int next = Math.min(end, published + (published == 0 ? 1 : BATCH_WINDOWS));
                // Once assigned, a batch is immutable. Earlier snapshots cannot read new rows.
                batches[batch] = Arrays.copyOfRange(values, published, next);
                published = next;
            }
            return new VoiceEnvelope(batches, published);
        }

        VoiceEnvelope finish() {
            // EOS also seals any final short window, whose missing samples contribute zero.
            return snapshot(written);
        }
    }
}
