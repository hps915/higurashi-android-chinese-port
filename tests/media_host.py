"""桌面 JVM 假播放器测试：驱动真实 Bridge 的 sound/active/pause/dispose 与异步回调。

    python -I -B -X utf8 tests/media_host.py                 # 基线与当前 Bridge.java 各测一遍
    python -I -B -X utf8 tests/media_host.py --source PATH --work-dir build/isolated

在临时目录中用计数探针代替 Bridge 的 native 方法，去掉 loadLibrary，再编译真实 Java 源码。
假 MediaPlayer 按状态机检查调用，假 Looper 投递回调。假 MediaExtractor 和 MediaCodec 传入合成 PCM，
由生产 VoiceEnvelope 做采样。失败的目录会保留。
不改动 android/ 源码和任何构建文件，脚本与 stub 都不进入 APK。
"""
import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT/'build/rollback-v1-20261213-125755/android/java/org/higurashi/aplus/lab/Bridge.java'
LIVE = ROOT/'android/java/org/higurashi/aplus/lab/Bridge.java'
WORK = ROOT/'build/glm-media'
PACKAGE = 'org/higurashi/aplus/lab/'

NATIVE = {
    'open': ('long', 'return NativeProbe.open({});'),
    'frame': ('byte[]', 'return NativeProbe.frame({});'),
    'renderFrame': ('byte[]', 'return NativeProbe.renderFrame({});'),
    'close': ('void', 'NativeProbe.close({});'),
}

STUBS = {
'android/os/CancellationSignal': '''package android.os;

public final class CancellationSignal {
    private volatile boolean cancelled;
    public void cancel() { cancelled = true; }
    public boolean isCanceled() { return cancelled; }
}
''',
'android/media/AudioFormat': '''package android.media;

public final class AudioFormat {
    public static final int ENCODING_PCM_16BIT = 2, ENCODING_PCM_8BIT = 3, ENCODING_PCM_FLOAT = 4;
}
''',
'android/media/MediaFormat': '''package android.media;

import java.util.HashMap;
import java.util.Map;

public final class MediaFormat {
    public static final String KEY_MIME = "mime", KEY_CHANNEL_COUNT = "channel-count",
        KEY_SAMPLE_RATE = "sample-rate", KEY_PCM_ENCODING = "pcm-encoding";
    final Map<String, Object> fields = new HashMap<>();
    MediaExtractor.Clip clip;
    public String getString(String key) { return (String) fields.get(key); }
    public int getInteger(String key) { return (Integer) fields.get(key); }
    public boolean containsKey(String key) { return fields.containsKey(key); }
}
''',
'android/media/MediaExtractor': '''package android.media;

import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.CancellationSignal;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class MediaExtractor {
    public static final class Clip {
        final long[] times;
        final byte[][] packets;
        final int rate, channels, encoding;
        public long offset = 13, declared = 50, statSize = 87;
        public boolean holdOpen;
        public volatile int blockAtPacket = -1, blockedPacket = -1;
        public volatile int opens, closed, extractorReleases, codecReleases;
        public volatile Thread openThread;
        public volatile CancellationSignal signal;
        public volatile boolean sliceVerified, outputRead, openCancelled, readBlocked;

        public Clip(int rate, int channels, int encoding, long[] times, byte[][] packets) {
            this.rate = rate; this.channels = channels; this.encoding = encoding;
            this.times = times; this.packets = packets;
        }

        MediaFormat format(String mime) {
            MediaFormat result = new MediaFormat();
            result.clip = this;
            result.fields.put(MediaFormat.KEY_MIME, mime);
            result.fields.put(MediaFormat.KEY_CHANNEL_COUNT, channels);
            result.fields.put(MediaFormat.KEY_SAMPLE_RATE, rate);
            if (encoding != 0) result.fields.put(MediaFormat.KEY_PCM_ENCODING, encoding);
            return result;
        }
    }

    public static final Map<String, Clip> clips = new ConcurrentHashMap<>();
    public static final Map<FileDescriptor, Clip> descriptors = new ConcurrentHashMap<>();
    private Clip clip;
    private boolean selected;
    private int cursor;

    public static AssetFileDescriptor open(Uri uri, CancellationSignal signal) {
        Clip source = clips.get(uri.toString());
        if (source == null || signal.isCanceled()) return null;
        source.opens++;
        source.openThread = Thread.currentThread();
        source.signal = signal;
        while (source.holdOpen && !signal.isCanceled()) {
            try { Thread.sleep(1); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); return null; }
        }
        if (signal.isCanceled()) {
            source.openCancelled = true;
            return null;
        }
        return new AssetFileDescriptor(source);
    }

    public void setDataSource(FileDescriptor fd) throws IOException {
        use(fd);
        if (clip.offset != 0 || clip.declared >= 0) throw new IOException("Lost asset slice");
        clip.sliceVerified = true;
    }

    public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException {
        use(fd);
        long expected = clip.declared >= 0 ? clip.declared : clip.statSize - clip.offset;
        if (clip.offset != offset || expected != length) throw new IOException("Wrong asset slice");
        clip.sliceVerified = true;
    }

    private void use(FileDescriptor fd) throws IOException {
        clip = descriptors.get(fd);
        if (clip == null) throw new IOException("Descriptor already closed");
    }

    public int getTrackCount() { return 2; }
    public MediaFormat getTrackFormat(int i) { return clip.format(i == 0 ? "image/fake" : "audio/fake"); }

    public void selectTrack(int i) {
        if (i != 1) throw new IllegalArgumentException("Selected non-audio track");
        selected = true;
    }

    public int readSampleData(ByteBuffer data, int offset) {
        if (!selected) throw new IllegalStateException("Missing selected track");
        while (clip.blockAtPacket == cursor && !clip.signal.isCanceled()) {
            clip.blockedPacket = cursor;
            clip.readBlocked = true;
            try { Thread.sleep(1); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); return -1; }
        }
        if (clip.signal.isCanceled() || cursor == clip.packets.length) return -1;
        byte[] packet = clip.packets[cursor];
        data.position(offset);
        data.put(packet);
        return packet.length;
    }

    public long getSampleTime() { return clip.times[cursor]; }
    public boolean advance() { return ++cursor < clip.packets.length; }
    public void release() { if (clip != null) clip.extractorReleases++; }
}
''',
'android/media/MediaCodec': '''package android.media;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class MediaCodec {
    public static final int INFO_TRY_AGAIN_LATER = -1, INFO_OUTPUT_FORMAT_CHANGED = -2;
    public static final int BUFFER_FLAG_CODEC_CONFIG = 2, BUFFER_FLAG_END_OF_STREAM = 4;

    public static final class BufferInfo {
        public int offset, size, flags;
        public long presentationTimeUs;
    }

    private MediaFormat format;
    private final ByteBuffer input = ByteBuffer.allocate(128);
    private ByteBuffer output;
    private int size, flags;
    private long time;
    private boolean changed;

    public static MediaCodec createDecoderByType(String mime) {
        if (!mime.equals("audio/fake")) throw new IllegalArgumentException(mime);
        return new MediaCodec();
    }

    public void configure(MediaFormat value, Object surface, Object crypto, int mode) { format = value; }
    public void start() { }
    public int dequeueInputBuffer(long timeoutUs) { return output == null ? 0 : INFO_TRY_AGAIN_LATER; }
    public ByteBuffer getInputBuffer(int index) { return input; }

    public void queueInputBuffer(int index, int offset, int length, long timeUs, int flags) {
        size = length;
        time = timeUs;
        this.flags = flags;
        // Non-PCM padding before the part marked valid by BufferInfo.
        output = ByteBuffer.allocate(8 + length).order(ByteOrder.nativeOrder());
        output.putFloat(1f).putFloat(1f);
        output.put(input.array(), offset, length);
        output.limit(8 + length).position(8);
    }

    public int dequeueOutputBuffer(BufferInfo info, long timeoutUs) {
        if (!changed) { changed = true; return INFO_OUTPUT_FORMAT_CHANGED; }
        if (output == null) return INFO_TRY_AGAIN_LATER;
        info.offset = 8;
        info.size = size;
        info.presentationTimeUs = time;
        info.flags = flags;
        return 0;
    }

    public MediaFormat getOutputFormat() { return format; }
    public MediaFormat getOutputFormat(int index) { return format; }
    public ByteBuffer getOutputBuffer(int index) {
        format.clip.outputRead = true;
        return output;
    }
    public void releaseOutputBuffer(int index, boolean render) { output = null; }
    public void release() { format.clip.codecReleases++; }
}
''',
'android/os/Looper': '''package android.os;

import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;

/** 单线程虚拟时钟消息队列：只执行已到期的任务，顺序为（到期时间, 入队序号），对应 Android 的 Looper/MessageQueue。 */
public class Looper {
    private static final ThreadLocal<Looper> LOCAL = new ThreadLocal<>();
    private static final CopyOnWriteArrayList<Looper> ALL = new CopyOnWriteArrayList<>();
    public static final Looper main = new Looper();
    /** 虚拟 uptimeMillis，只随测试推进。 */
    public static volatile long now;

    private static final class Task { long at, seq; Runnable run; Object token; }
    private final ArrayList<Task> tasks = new ArrayList<>();
    private long seq;
    private boolean dispatchPaused;

    public void pauseDispatch(boolean value) { dispatchPaused = value; }

    private Looper() { ALL.add(this); }
    static Looper create() { return new Looper(); }
    public static void prepare() { if (LOCAL.get() == null) LOCAL.set(create()); }
    public static Looper myLooper() { return LOCAL.get(); }
    public static Looper getMainLooper() { return main; }
    public Thread getThread() { return Thread.currentThread(); }
    public boolean isCurrentThread() { return true; }
    public void quit() { }
    public void quitSafely() { }
    public void enqueue(Runnable run) { post(run, 0, null, false); }

    public synchronized void post(Runnable run, long delay, Object token, boolean front) {
        Task task = new Task();
        task.at = front ? now - 1 : now + delay; task.seq = seq++; task.run = run; task.token = token;
        tasks.add(task);
    }
    synchronized void drop(Object token) { tasks.removeIf(task -> task.token == token); }
    synchronized void drop(Runnable run) { tasks.removeIf(task -> task.run == run); }

    /** 反复执行所有 Looper 上已到期的任务，直到没有可执行的为止。 */
    public static int drain() {
        int ran = 0;
        for (boolean again = true; again; ) {
            again = false;
            for (Looper looper : ALL) {
                if (!looper.dispatchPaused && looper.dispatchOne()) { ran++; again = true; }
            }
        }
        return ran;
    }
    public boolean dispatchOne() {
        Runnable task = take();
        if (task == null) return false;
        Looper previous = LOCAL.get();
        LOCAL.set(this);
        try { task.run(); } finally { LOCAL.set(previous); }
        return true;
    }
    private synchronized Runnable take() {
        Task best = null;
        for (Task task : tasks)
            if (task.at <= now && (best == null || task.at < best.at || (task.at == best.at && task.seq < best.seq))) best = task;
        if (best != null) tasks.remove(best);
        return best == null ? null : best.run;
    }
    public synchronized boolean hasReadyTask() {
        return tasks.stream().anyMatch(task -> task.at <= now);
    }
    /** 测试：清空所有队列并把虚拟时钟归零。 */
    public static void reset() {
        now = 0;
        for (Looper looper : ALL) synchronized (looper) {
            looper.tasks.clear();
            looper.dispatchPaused = false;
        }
    }
}
''',
'android/os/Handler': '''package android.os;

public class Handler {
    public Handler() { this(Looper.myLooper()); }
    public Handler(Looper looper) {
        if (looper == null) throw new RuntimeException("Can't create handler inside thread that has not called Looper.prepare()");
        this.looper = looper;
    }
    private final Looper looper;
    public Looper getLooper() { return looper; }
    public boolean post(Runnable run) { looper.post(run, 0, null, false); return true; }
    public boolean postDelayed(Runnable run, long delayMillis) { looper.post(run, delayMillis, null, false); return true; }
    public boolean postAtTime(Runnable run, long uptimeMillis) { return postAtTime(run, null, uptimeMillis); }
    public boolean postAtTime(Runnable run, Object token, long uptimeMillis) { looper.post(run, uptimeMillis - Looper.now, token, false); return true; }
    public boolean postAtFrontOfQueue(Runnable run) { looper.post(run, 0, null, true); return true; }
    public void removeCallbacks(Runnable run) { looper.drop(run); }
    public void removeCallbacks(Runnable run, Object token) { looper.drop(run); }
    public void removeCallbacksAndMessages(Object token) { looper.drop(token); }
}
''',
'android/os/HandlerThread': '''package android.os;

/** 不启动真线程：它的 Looper 同样由 drain() 驱动。 */
public class HandlerThread extends Thread {
    private final Looper looper = Looper.create();
    public HandlerThread(String name) { super(name); }
    public Looper getLooper() { return looper; }
    public boolean quit() { return true; }
    public boolean quitSafely() { return true; }
}
''',
'android/os/SystemClock': '''package android.os;

public class SystemClock {
    public static long uptimeMillis() { return Looper.now; }
    public static long elapsedRealtime() { return Looper.now; }
    public static void sleep(long ms) { Looper.now += ms; }
}
''',
'android/os/Build': '''package android.os;

public class Build {
    public static class VERSION {
        /** 测试可改：>= 33 走 registerReceiver(receiver, filter, flags)。 */
        public static int SDK_INT = 35;
    }
}
''',
'android/os/ParcelFileDescriptor': '''package android.os;

import java.io.FileDescriptor;

public class ParcelFileDescriptor implements java.io.Closeable {
    private final long size;
    private final FileDescriptor descriptor;
    public ParcelFileDescriptor() { this(new FileDescriptor(), 1 << 20); }
    public ParcelFileDescriptor(FileDescriptor descriptor, long size) { this.descriptor = descriptor; this.size = size; }
    public long getStatSize() { return size; }
    public FileDescriptor getFileDescriptor() { return descriptor; }
    public void close() { }
}
''',
'android/media/MediaPlayer': '''package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Looper;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 桌面假播放器：按 Android 文档的状态机检查每次调用，回调只经创建线程的 Looper 异步投递。
 *
 * 与真机的约定：
 * 1. 对 PREPARING 等无效状态调用 start/pause/stop：记入 violations，实例转入 ERROR 并异步回调 onError(-38,0)。
 *    Preparing/Error 期间调用 setVolume/setLooping/isPlaying：记入 notices。release 之后调用：抛 IllegalStateException。
 * 2. 已入队的 prepared/error/completion 在 release 之后仍会投递给当时登记的监听器（AOSP 的 release() 会清空监听器，
 *    reset() 不会）。按最坏情况建模，才能检验 Bridge 自身的过期回调守卫。
 */
public class MediaPlayer {
    public static final int MEDIA_ERROR_UNKNOWN = 1, MEDIA_ERROR_SERVER_DIED = 100, MEDIA_ERROR_NOT_VALID_FOR_PROGRESSIVE_PLAYBACK = 200,
        MEDIA_ERROR_IO = -1004, MEDIA_ERROR_MALFORMED = -1007, MEDIA_ERROR_UNSUPPORTED = -1010, MEDIA_ERROR_TIMED_OUT = -110;
    public static final int MEDIA_INFO_NOT_SEEKABLE = 801;

    public enum State { IDLE, INITIALIZED, PREPARING, PREPARED, STARTED, PAUSED, STOPPED, COMPLETE, ERROR, END }

    public interface OnPreparedListener { void onPrepared(MediaPlayer mp); }
    public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
    public interface OnErrorListener { boolean onError(MediaPlayer mp, int what, int extra); }
    public interface OnInfoListener { boolean onInfo(MediaPlayer mp, int what, int extra); }

    /** 测试开关：true 时 prepareAsync 不自动回调，等 prepared()/complete()/error() 投递在途事件。 */
    public static boolean hold;
    /** 测试开关："" 正常；"io" 数据源打不开；"hang" 永不就绪。 */
    public static String fault = "";
    public static final List<MediaPlayer> all = new ArrayList<>();
    public static final List<String> log = new ArrayList<>(), violations = new ArrayList<>(), notices = new ArrayList<>();

    public State state = State.IDLE;
    public boolean preparedAsync, looping;
    public float volume = -1f;
    public int contentType;
    public Looper ownerLooper() { return looper; }
    public int starts, transitions, pauses, releases, positionMs;
    public boolean outputSuspended;
    public Boolean onErrorReturned;

    private static final int PREPARED = 1, COMPLETION = 2, ERROR = 3, INFO = 4;
    private final Looper looper = Looper.myLooper();
    private OnPreparedListener onPrepared;
    private OnCompletionListener onCompletion;
    private OnErrorListener onError;
    private OnInfoListener onInfo;
    private final int id;
    private String source;

    public MediaPlayer() {
        all.add(this);
        id = all.size();
        note("new" + (looper == null ? "（创建线程没有 Looper，回调将丢失）" : ""));
    }

    public static void clear() {
        hold = false; fault = "";
        all.clear(); log.clear(); violations.clear(); notices.clear();
    }

    @Override public String toString() { return "#" + id + " " + state + " start=" + transitions + " release=" + releases; }
    private void note(String call) { log.add("#" + id + " " + call); }

    private void invalid(String call) {
        violations.add("#" + id + " 在 " + state + " 调用 " + call);
        if (state != State.END) { state = State.ERROR; post(ERROR, -38, 0); }
    }
    private void afterRelease(String call) {
        violations.add("#" + id + " release 后调用 " + call);
        throw new IllegalStateException("#" + id + " " + call + " after release");
    }
    private void requireOwner(String call) {
        if (Looper.myLooper() == looper) return;
        violations.add("#" + id + " 跨 Looper 调用 " + call);
        throw new IllegalStateException("MediaPlayer owner: " + call);
    }

    private void usable(String call) {
        requireOwner(call);
        if (state == State.END) afterRelease(call);
        if (state == State.PREPARING || state == State.ERROR) notices.add("#" + id + " 在 " + state + " 调用 " + call);
    }
    private void post(int event, int what, int extra) {
        if (looper == null) { note("事件丢失（没有 Looper）"); return; }
        looper.post(() -> deliver(event, what, extra), 0, null, false);
    }
    private void deliver(int event, int what, int extra) {
        String late = state == State.END ? "迟到 " : "";
        if (event == PREPARED) {
            if (state == State.PREPARING) state = State.PREPARED;
            note(late + "onPrepared" + (onPrepared == null ? "（无监听）" : ""));
            if (onPrepared != null) onPrepared.onPrepared(this);
        } else if (event == COMPLETION) {
            if (state == State.STARTED) state = State.COMPLETE;
            note(late + "onCompletion" + (onCompletion == null ? "（无监听）" : ""));
            if (onCompletion != null) onCompletion.onCompletion(this);
        } else if (event == ERROR) {
            if (state != State.END) state = State.ERROR;
            note(late + "onError(" + what + "," + extra + ")" + (onError == null ? "（无监听）" : ""));
            if (onError != null) { onErrorReturned = onError.onError(this, what, extra); note("onError 返回 " + onErrorReturned); }
            if (!Boolean.TRUE.equals(onErrorReturned) && onCompletion != null) { note("错误未处理，补发 onCompletion"); onCompletion.onCompletion(this); }
        } else {
            note(late + "onInfo(" + what + "," + extra + ")");
            if (onInfo != null) onInfo.onInfo(this, what, extra);
        }
    }

        public void setDataSource(Context context, Uri uri) throws IOException { setDataSource(String.valueOf(uri)); }
    public void setDataSource(FileDescriptor fd) throws IOException {
        AssetFileDescriptor.PlaybackSource asset = AssetFileDescriptor.playbackDescriptors.get(fd);
        if (asset == null || asset.offset != 0 || asset.declared >= 0) throw new IOException("Lost playback asset slice");
        setupAsset(asset);
    }
    public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException {
        AssetFileDescriptor.PlaybackSource asset = AssetFileDescriptor.playbackDescriptors.get(fd);
        if (asset == null || offset != asset.offset || length != (asset.declared >= 0 ? asset.declared : asset.size - offset))
            throw new IOException("Wrong playback asset slice");
        setupAsset(asset);
    }
    private void setupAsset(AssetFileDescriptor.PlaybackSource asset) throws IOException {
        requireOwner("setDataSource");
        asset.setupEntered = true;
        long deadline = System.nanoTime() + 4_000_000_000L;
        while (asset.holdSetup && System.nanoTime() < deadline) {
            try { Thread.sleep(1); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException(ex); }
        }
        asset.sliceChecked = true;
        setDataSource(asset.path);
    }
    public void setDataSource(String path) throws IOException {
        requireOwner("setDataSource");
        if (state == State.END) afterRelease("setDataSource");
        if (state != State.IDLE) { violations.add("#" + id + " 在 " + state + " 调用 setDataSource"); throw new IllegalStateException("setDataSource in " + state); }
        source = path; state = State.INITIALIZED; note("setDataSource " + path);
    }
    public void prepare() throws IOException {
        requireOwner("prepare");
        if (state == State.END) afterRelease("prepare");
        if (state != State.INITIALIZED && state != State.STOPPED) { violations.add("#" + id + " 在 " + state + " 调用 prepare"); throw new IllegalStateException("prepare in " + state); }
        note("prepare");
        if ("hang".equals(fault)) throw new AssertionError("同步 prepare() 对挂起数据源不会返回");
        if ("io".equals(fault)) { state = State.ERROR; throw new IOException("Prepare failed.: status=0x1"); }
        state = State.PREPARED;
    }
    public void prepareAsync() {
        requireOwner("prepareAsync");
        if (state == State.END) afterRelease("prepareAsync");
        if (state != State.INITIALIZED && state != State.STOPPED) { violations.add("#" + id + " 在 " + state + " 调用 prepareAsync"); throw new IllegalStateException("prepareAsync in " + state); }
        preparedAsync = true; state = State.PREPARING; note("prepareAsync");
        if (hold || "hang".equals(fault)) return;
        if ("io".equals(fault)) post(ERROR, MEDIA_ERROR_IO, 0); else post(PREPARED, 0, 0);
    }
    public void start() {
        requireOwner("start");
        if (state == State.END) afterRelease("start");
        switch (state) {
            case PREPARED: case PAUSED: case COMPLETE:
                transitions++; state = State.STARTED; starts++; note("start"); break;
            case STARTED:
                starts++; note("start（已在播放）"); break;
            default: invalid("start");
        }
    }
    public void pause() {
        requireOwner("pause");
        if (state == State.END) afterRelease("pause");
        switch (state) {
            case STARTED: case PAUSED: case COMPLETE:
                pauses++; state = State.PAUSED; note("pause"); break;
            default: invalid("pause");
        }
    }
    public void stop() {
        requireOwner("stop");
        if (state == State.END) afterRelease("stop");
        switch (state) {
            case PREPARED: case STARTED: case PAUSED: case STOPPED: case COMPLETE:
                state = State.STOPPED; note("stop"); break;
            default: invalid("stop");
        }
    }
    public void setLooping(boolean loop) { usable("setLooping"); looping = loop; note("setLooping " + loop); }
    public boolean isLooping() { return looping; }
    public void setVolume(float left, float right) { usable("setVolume"); volume = left; note("setVolume " + left); }
    public boolean isPlaying() {
        requireOwner("isPlaying");
        if (state == State.END) { violations.add("#" + id + " release 后调用 isPlaying"); throw new IllegalStateException("#" + id + " isPlaying after release"); }
        if (state == State.ERROR) notices.add("#" + id + " 在 ERROR 调用 isPlaying");
        return state == State.STARTED && !outputSuspended;
    }
    public void seekTo(int msec) { usable("seekTo"); note("seekTo " + msec); }
    public int getCurrentPosition() {
        requireOwner("getCurrentPosition");
        if (state != State.STARTED) invalid("getCurrentPosition");
        return positionMs;
    }
    public int getDuration() { return 1000; }
    public void reset() { if (state == State.END) afterRelease("reset"); source = null; state = State.IDLE; note("reset"); }
    public void release() { requireOwner("release"); releases++; note("release" + (state == State.END ? "（重复）" : "")); state = State.END; }
    public void setAudioAttributes(AudioAttributes attributes) {
        requireOwner("setAudioAttributes");
        contentType = attributes.contentType;
        note("setAudioAttributes");
    }
    public void setAudioStreamType(int streamType) { }
    /** Capture already dispatched listeners before the game clears them during replacement. */
    public Runnable capturedCallbacks() {
        OnPreparedListener ready = onPrepared;
        OnErrorListener failed = onError;
        OnCompletionListener done = onCompletion;
        return () -> looper.enqueue(() -> {
            if (ready != null) ready.onPrepared(this);
            if (failed != null) failed.onError(this, MEDIA_ERROR_MALFORMED, 0);
            if (done != null) done.onCompletion(this);
            capturedDeliveries++;
        });
    }
    public int capturedDeliveries;
    public void setOnPreparedListener(OnPreparedListener listener) { requireOwner("setOnPreparedListener"); onPrepared = listener; }
    public void setOnCompletionListener(OnCompletionListener listener) { requireOwner("setOnCompletionListener"); onCompletion = listener; }
    public void setOnErrorListener(OnErrorListener listener) { requireOwner("setOnErrorListener"); onError = listener; }
    public void setOnInfoListener(OnInfoListener listener) { onInfo = listener; }

    /** 测试：投递在途的准备完成。 */
    public void prepared() { post(PREPARED, 0, 0); }
    /** 测试：投递在途的播放完成。 */
    public void complete() { post(COMPLETION, 0, 0); }
    /** 测试：投递在途的错误。 */
    public void error(int what, int extra) { post(ERROR, what, extra); }
    /** 测试：投递在途的信息。 */
    public void info(int what, int extra) { post(INFO, what, extra); }
}
''',
'android/media/AudioAttributes': '''package android.media;

public class AudioAttributes {
    public static final int USAGE_GAME = 14, USAGE_MEDIA = 1, CONTENT_TYPE_MUSIC = 2, CONTENT_TYPE_SPEECH = 1;
    final int contentType;
    private AudioAttributes(int contentType) { this.contentType = contentType; }
    public static class Builder {
        private int contentType;
        public Builder setUsage(int usage) { return this; }
        public Builder setContentType(int type) { contentType = type; return this; }
        public AudioAttributes build() { return new AudioAttributes(contentType); }
    }
}
''',
'android/media/AudioFocusRequest': '''package android.media;

import android.os.Handler;
import android.os.Looper;

public class AudioFocusRequest {
    private final AudioManager.OnAudioFocusChangeListener listener;
    private final Handler handler;

    private AudioFocusRequest(Builder builder) { listener = builder.listener; handler = builder.handler; }
    void deliver(int change) {
        if (listener == null) return;
        Looper target = handler != null ? handler.getLooper() : Looper.main;
        target.enqueue(() -> listener.onAudioFocusChange(change));
    }
    public static class Builder {
        private AudioManager.OnAudioFocusChangeListener listener;
        private Handler handler;
        public Builder(int focusGain) { }
        public Builder setAudioAttributes(AudioAttributes attributes) { return this; }
        public Builder setWillPauseWhenDucked(boolean pause) { return this; }
        public Builder setAcceptsDelayedFocusGain(boolean accept) { return this; }
        public Builder setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener listener) { this.listener = listener; return this; }
        public Builder setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener listener, Handler handler) { this.listener = listener; this.handler = handler; return this; }
        public AudioFocusRequest build() { return new AudioFocusRequest(this); }
    }
}
''',
'android/media/AudioManager': '''package android.media;

/** 假音频焦点：默认授予；记录申请次数，focus() 把焦点变化经申请时的 Handler 异步投递给持有者。 */
public class AudioManager {
    public static final String ACTION_AUDIO_BECOMING_NOISY = "android.media.AUDIO_BECOMING_NOISY";
    public static final int AUDIOFOCUS_NONE = 0, AUDIOFOCUS_GAIN = 1, AUDIOFOCUS_LOSS = -1,
        AUDIOFOCUS_LOSS_TRANSIENT = -2, AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3;
    public static final int AUDIOFOCUS_REQUEST_FAILED = 0, AUDIOFOCUS_REQUEST_GRANTED = 1, AUDIOFOCUS_REQUEST_DELAYED = 2;
    public static final int STREAM_MUSIC = 3;
    /** 测试开关：requestAudioFocus 的返回值。 */
    public static int grant = AUDIOFOCUS_REQUEST_GRANTED;
    /** 测试观测：累计申请焦点的次数。 */
    public static int requests;
    private static AudioFocusRequest owner;

    public interface OnAudioFocusChangeListener { void onAudioFocusChange(int focusChange); }

    public static void clear() { grant = AUDIOFOCUS_REQUEST_GRANTED; requests = 0; owner = null; }
    public static boolean held() { return owner != null; }
    public static void focus(int change) { if (owner != null) owner.deliver(change); }

    public int requestAudioFocus(AudioFocusRequest request) {
        requests++;
        MediaPlayer.log.add("focus request -> " + grant);
        if (grant == AUDIOFOCUS_REQUEST_GRANTED) owner = request;
        return grant;
    }
    public int abandonAudioFocusRequest(AudioFocusRequest request) {
        MediaPlayer.log.add("focus abandon");
        if (owner == request) owner = null;
        return AUDIOFOCUS_REQUEST_GRANTED;
    }
    public int requestAudioFocus(OnAudioFocusChangeListener listener, int stream, int hint) { return requestAudioFocus((AudioFocusRequest)null); }
    public int abandonAudioFocus(OnAudioFocusChangeListener listener) { return abandonAudioFocusRequest(null); }
}
''',
'android/content/Context': '''package android.content;

import android.media.AudioManager;
import android.os.Build;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class Context {
    public static final String AUDIO_SERVICE = "audio";
    public static final int RECEIVER_NOT_EXPORTED = 4;
    public File files = new File(System.getProperty("java.io.tmpdir"));
    public final List<BroadcastReceiver> receivers = new ArrayList<>();
    public File getFilesDir() { return files; }
    public Context getApplicationContext() { return this; }
    public ContentResolver getContentResolver() { return new ContentResolver(); }
    public Object getSystemService(String name) { return new AudioManager(); }
    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) { receivers.add(receiver); }
    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) {
        if (Build.VERSION.SDK_INT < 33) throw new SecurityException("flags require API 33");
        receivers.add(receiver);
    }
    public void unregisterReceiver(BroadcastReceiver receiver) {
        if (!receivers.remove(receiver)) throw new IllegalArgumentException("Receiver not registered");
    }
}
''',
'android/content/ContentResolver': '''package android.content;

import android.content.res.AssetFileDescriptor;
import android.media.MediaExtractor;
import android.net.Uri;
import android.os.CancellationSignal;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ContentResolver {
    public static int imageOpens;
    public static final Map<String, AssetFileDescriptor.PlaybackSource> playbackSources = new ConcurrentHashMap<>();
    public static volatile int warmOpens;
    public static volatile Thread warmThread;
    public InputStream openInputStream(Uri uri) throws FileNotFoundException {
        if (uri.toString().equals("content://test/warm.png")) {
            warmOpens++;
            warmThread = Thread.currentThread();
            return new ByteArrayInputStream(new byte[]{1});
        }
        imageOpens++;
        if (uri.toString().equals("content://test/title.png") || uri.toString().equals("content://test/safe.png"))
            return new ByteArrayInputStream(new byte[]{1});
        throw new FileNotFoundException();
    }
    public AssetFileDescriptor openAssetFileDescriptor(Uri uri, String mode) throws FileNotFoundException { return new AssetFileDescriptor(); }
    public AssetFileDescriptor openAssetFileDescriptor(Uri uri, String mode, CancellationSignal signal) {
        if (Thread.currentThread().getName().equals("HiguVoiceDecoder")) return MediaExtractor.open(uri, signal);
        String path = uri.toString();
        AssetFileDescriptor.PlaybackSource source = playbackSources.get(path);
        if (source == null) source = new AssetFileDescriptor.PlaybackSource(path, 0, -1, 87);
        source.openThread = Thread.currentThread();
        source.signal = signal;
        long deadline = System.nanoTime() + 4_000_000_000L;
        while (source.holdOpen && (source.ignoreCancel || !signal.isCanceled()) && System.nanoTime() < deadline) {
            try { Thread.sleep(1); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); return null; }
        }
        if (signal.isCanceled() && !source.ignoreCancel) return null;
        return new AssetFileDescriptor(source);
    }
}
''',
'android/content/res/AssetFileDescriptor': '''package android.content.res;

import android.media.MediaExtractor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;

public class AssetFileDescriptor implements java.io.Closeable {
    public static final long UNKNOWN_LENGTH = -1;
    public static final class PlaybackSource {
        public final String path;
        public final long offset, declared, size;
        public volatile boolean holdOpen, ignoreCancel, sliceChecked, holdSetup, setupEntered;
        public volatile Thread openThread;
        public volatile CancellationSignal signal;
        public volatile int closes;

        public PlaybackSource(String path, long offset, long declared, long size) {
            this.path = path;
            this.offset = offset;
            this.declared = declared;
            this.size = size;
        }
    }

    public static final java.util.Map<FileDescriptor, PlaybackSource> playbackDescriptors =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final FileDescriptor descriptor = new FileDescriptor();
    private final MediaExtractor.Clip source;
    private final PlaybackSource playback;
    public AssetFileDescriptor() { this((MediaExtractor.Clip)null); }
    public AssetFileDescriptor(MediaExtractor.Clip source) {
        this.source = source;
        playback = null;
        if (source != null) MediaExtractor.descriptors.put(descriptor, source);
    }
    public AssetFileDescriptor(PlaybackSource playback) {
        source = null;
        this.playback = playback;
        playbackDescriptors.put(descriptor, playback);
    }
    public long getStartOffset() { return playback != null ? playback.offset : source == null ? 0 : source.offset; }
    public long getDeclaredLength() { return playback != null ? playback.declared : source == null ? UNKNOWN_LENGTH : source.declared; }
    public long getLength() { return getDeclaredLength() < 0 ? getParcelFileDescriptor().getStatSize() : getDeclaredLength(); }
    public FileDescriptor getFileDescriptor() { return descriptor; }
    public ParcelFileDescriptor getParcelFileDescriptor() {
        return new ParcelFileDescriptor(descriptor, playback != null ? playback.size : source == null ? 1 << 20 : source.statSize);
    }
    public FileInputStream createInputStream() throws IOException { throw new IOException("stub"); }
    public void close() throws IOException {
        if (MediaExtractor.descriptors.remove(descriptor) != null) source.closed++;
        if (playback != null) {
            playbackDescriptors.remove(descriptor);
            playback.closes++;
        }
    }
}
''',
'android/content/BroadcastReceiver': '''package android.content;

public abstract class BroadcastReceiver { public abstract void onReceive(Context context, Intent intent); }
''',
'android/content/Intent': '''package android.content;

public class Intent {
    private final String action;
    public Intent() { this(null); }
    public Intent(String action) { this.action = action; }
    public String getAction() { return action; }
}
''',
'android/content/IntentFilter': '''package android.content;

import java.util.ArrayList;
import java.util.List;

public class IntentFilter {
    public final List<String> actions = new ArrayList<>();
    public IntentFilter() { }
    public IntentFilter(String action) { actions.add(action); }
    public void addAction(String action) { actions.add(action); }
    public boolean hasAction(String action) { return actions.contains(action); }
}
''',
'android/graphics/Bitmap': '''package android.graphics;

public class Bitmap {
    public enum Config { ARGB_8888 }
    private final int w, h;
    public Bitmap() { this(60, 80); }
    public Bitmap(int w, int h) { this.w = w; this.h = h; }
    public static Bitmap createBitmap(int w, int h, Config cfg) { return new Bitmap(w, h); }
    public int getWidth() { return w; }
    public int getHeight() { return h; }
    public Config getConfig() { return Config.ARGB_8888; }
    public int getPixel(int x, int y) { return 0; }
    public void getPixels(int[] pixels, int offset, int stride, int x, int y, int width, int height) { }
    public void setPixel(int x, int y, int color) { }
    public int getAllocationByteCount() { return 1; }
    public void prepareToDraw() { }
    public void recycle() { }
}
''',
'android/graphics/ImageDecoder': '''package android.graphics;

import android.content.ContentResolver;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;

public final class ImageDecoder {
    public static final int ALLOCATOR_SOFTWARE = 1;
    public static final class Source {
        final ContentResolver cr;
        final Uri uri;
        Source(ContentResolver cr, Uri uri) { this.cr = cr; this.uri = uri; }
    }
    public static final class ImageInfo {
        final int w, h;
        ImageInfo(int w, int h) { this.w = w; this.h = h; }
        public android.util.Size getSize() { return new android.util.Size(w, h); }
    }
    public interface OnHeaderDecodedListener {
        void onHeaderDecoded(ImageDecoder decoder, ImageInfo info, Source source);
    }
    private int targetW = 60, targetH = 80;
    public static Source createSource(ContentResolver cr, Uri uri) { return new Source(cr, uri); }
    public static Bitmap decodeBitmap(Source src, OnHeaderDecodedListener listener) throws IOException {
        try (InputStream in = src.cr.openInputStream(src.uri)) {
            if (in == null || in.read() != 1) return null;
        }
        ImageDecoder decoder = new ImageDecoder();
        if (listener != null) listener.onHeaderDecoded(decoder, new ImageInfo(60, 80), src);
        return new Bitmap(decoder.targetW, decoder.targetH);
    }
    public void setTargetSize(int w, int h) { targetW = w; targetH = h; }
    public void setAllocator(int allocator) { }
}
''',
'android/util/Size': '''package android.util;

public final class Size {
    private final int w, h;
    public Size(int w, int h) { this.w = w; this.h = h; }
    public int getWidth() { return w; }
    public int getHeight() { return h; }
}
''',
'android/graphics/BitmapFactory': '''package android.graphics;

public class BitmapFactory {
    public static class Options {
        public boolean inJustDecodeBounds;
        public int outWidth, outHeight;
    }
    public static Bitmap decodeStream(java.io.InputStream stream, Object padding, Options options) {
        if (!options.inJustDecodeBounds) throw new AssertionError("Expected bounds-only prewarm");
        if (decodeStream(stream) != null) {
            options.outWidth = 60;
            options.outHeight = 80;
        }
        return null;
    }
    public static Bitmap decodeStream(java.io.InputStream stream) {
        try { return stream != null && stream.read() == 1 ? new Bitmap() : null; }
        catch (java.io.IOException ex) { return null; }
    }
}
''',
'android/net/Uri': '''package android.net;

public class Uri {
    private final String text;
    public String getScheme() {
        int colon = text.indexOf(':');
        return colon < 0 ? null : text.substring(0, colon);
    }
    private Uri(String text) { this.text = text; }
    public static Uri parse(String text) { return new Uri(text); }
    public String toString() { return text; }
    public String getLastPathSegment() { return text.substring(text.lastIndexOf('/') + 1); }
}
''',
'android/util/LruCache': '''package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(16, 0.75f, true);
    private int size, maxSize;
    public LruCache(int maxSize) { this.maxSize = maxSize; }
    public final V get(K key) { return map.get(key); }
    public final V put(K key, V value) {
        V previous = map.put(key, value);
        if (previous != null) size -= safeSizeOf(key, previous);
        size += safeSizeOf(key, value);
        trimToSize(maxSize);
        return previous;
    }
    public final V remove(K key) { V previous = map.remove(key); if (previous != null) size -= safeSizeOf(key, previous); return previous; }
    public final void evictAll() { trimToSize(-1); }
    protected int sizeOf(K key, V value) { return 1; }
    protected void entryRemoved(boolean evicted, K key, V oldValue, V newValue) { }
    public void trimToSize(int limit) {
        while (size > limit && !map.isEmpty()) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            K k = eldest.getKey();
            V v = eldest.getValue();
            map.remove(k);
            size -= safeSizeOf(k, v);
            entryRemoved(true, k, v, null);
        }
    }
    private int safeSizeOf(K key, V value) { return Math.max(0, sizeOf(key, value)); }
}
''',
'org/json/JSONException': '''package org.json;

public class JSONException extends Exception { public JSONException(String message) { super(message); } }
''',
'org/json/JSONArray': '''package org.json;

import java.util.ArrayList;
import java.util.List;

public class JSONArray {
    private final List<Object> values;
    public JSONArray() { values = new ArrayList<>(); }
    JSONArray(List<Object> values) { this.values = values; }
    public int length() { return values.size(); }
    public JSONArray getJSONArray(int index) throws JSONException {
        if (index < 0 || index >= values.size() || !(values.get(index) instanceof JSONArray)) throw new JSONException("Value at " + index + " is not an array");
        return (JSONArray)values.get(index);
    }
    public String getString(int index) throws JSONException {
        if (index < 0 || index >= values.size()) throw new JSONException("Index " + index + " out of range");
        return String.valueOf(values.get(index));
    }
    public String optString(int index) { return index < 0 || index >= values.size() ? "" : String.valueOf(values.get(index)); }
}
''',
'org/json/JSONObject': '''package org.json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** 只识别模拟帧中的单行字符串图层和可选 URI。 */
public class JSONObject {
    private final Map<String, Object> values = new LinkedHashMap<>();
    public JSONObject() { }
    public static int parses;
    public JSONObject(String source) {
        parses++;
        String layerPrefix = "\\"layers\\":[[";
        int layerStart = source.indexOf(layerPrefix);
        if (layerStart >= 0) {
            layerStart += layerPrefix.length();
            List<Object> row = new ArrayList<>();
            for (String field : source.substring(layerStart, source.indexOf("]]", layerStart)).split(",", -1))
                row.add(field.substring(1, field.length() - 1));
            values.put("layers", new JSONArray(Collections.singletonList(new JSONArray(row))));
        } else if (source.contains("\\"layers\\":[]")) {
            values.put("layers", new JSONArray());
        }
        String warmPrefix = "\\"warmImages\\":[\\"";
        int warmStart = source.indexOf(warmPrefix);
        if (warmStart >= 0) {
            warmStart += warmPrefix.length();
            values.put("warmImages", new JSONArray(Collections.singletonList(source.substring(warmStart, source.indexOf('"', warmStart)))));
        }
        String configPrefix = "\\"_config\\":{";
        int configStart = source.indexOf(configPrefix);
        if (configStart >= 0) {
            int start = configStart + configPrefix.length();
            String config = source.substring(start, source.indexOf('}', start));
            JSONObject parsed = new JSONObject();
            for (String field : config.split(",")) {
                String[] pair = field.split(":", 2);
                String key = pair[0].substring(1, pair[0].length() - 1);
                String value = pair[1];
                if (value.startsWith("[")) {
                    parsed.values.put(key, new JSONArray(Collections.singletonList(value.substring(2, value.length() - 2))));
                } else if ("true".equals(value) || "false".equals(value)) {
                    parsed.values.put(key, Boolean.valueOf(value));
                } else {
                    parsed.values.put(key, Integer.valueOf(value));
                }
            }
            values.put("_config", parsed);
        }
        for (String name : new String[]{"titleArt", "menuSkin"}) {
            String prefix = "\\"" + name + "\\":\\"";
            int begin = source.indexOf(prefix);
            if (begin >= 0) {
                begin += prefix.length();
                values.put(name, source.substring(begin, source.indexOf('"', begin)));
            }
        }
    }
    public JSONArray optJSONArray(String name) {
        Object value = values.get(name);
        return value instanceof JSONArray ? (JSONArray) value : null;
    }
    public int optInt(String key) {
        Object value = opt(key);
        return value instanceof Number ? ((Number)value).intValue() : 0;
    }
    public boolean optBoolean(String name) { return Boolean.TRUE.equals(values.get(name)); }
    public Object opt(String name) { return values.get(name); }
    public Object remove(String name) { return values.remove(name); }
    public Iterator<String> keys() { return values.keySet().iterator(); }
    public boolean isNull(String name) { return values.get(name) == null; }
    public JSONObject put(String name, Object value) throws JSONException { values.put(name, value); return this; }
    public JSONArray getJSONArray(String name) throws JSONException {
        if (!(values.get(name) instanceof JSONArray)) throw new JSONException("No array named " + name);
        return (JSONArray)values.get(name);
    }
    public String optString(String name) { Object value = values.get(name); return value == null ? "" : String.valueOf(value); }
    public String toString() { return values.toString(); }
}
''',
PACKAGE+'TreeData': '''package org.higurashi.aplus.lab;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.util.Locale;

/** Bridge 的协作对象不在媒体测试范围内：只保留构造和 resolve 的最小形态。 */
class TreeData {
    TreeData() { }
    TreeData(Context context, Uri tree) { }
    File prepare() { return null; }
    String resolve(String path) { return "content://test/" + path.replace('\\\\', '/').toLowerCase(Locale.ROOT); }
}
''',
PACKAGE+'DataProfile': '''package org.higurashi.aplus.lab;

final class DataProfile {
    static final String ID = "glm-media";
    private DataProfile() { }
}
''',
PACKAGE+'NativeProbe': '''package org.higurashi.aplus.lab;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** 顶替 native 方法：open 恒返回 1，frame 返回最小画面 JSON，close 空操作；只计数，不加载任何库。 */
final class NativeProbe {
    static int opens, frames, closes, lastOp, lastValue;
    static boolean withArt, withFallback, same, warm, useWarm, moved;
    static String configuration;
    private NativeProbe() { }
    static long open(Object... args) { opens++; return 1; }
    static byte[] renderFrame(Object... args) {
        byte[] payload = frame(args);
        return same ? null : payload;
    }
    static byte[] frame(Object... args) {
        frames++;
        lastOp = (Integer) args[1]; lastValue = (Integer) args[2];
        String art = withArt ? ",\\"titleArt\\":\\"content://test/title.png\\",\\"menuSkin\\":\\"content://test/missing.png\\"" : "";
        String layers = "[]";
        if (withFallback || useWarm) {
            String[] fields = new String[22];
            Arrays.fill(fields, "\\"\\"");
            fields[0] = useWarm ? "\\"content://test/warm.png\\"" : "\\"content://test/missing-mouth.png\\"";
            fields[1] = moved ? "\\"40\\"" : "\\"20\\"";
            fields[7] = "\\"unit_sprite\\"";
            fields[21] = "\\"content://test/safe.png\\"";
            layers = "[[" + String.join(",", fields) + "]]";
        }
        String candidates = warm ? ",\\"warmImages\\":[\\"content://test/warm.png\\"]" : "";
        String config = configuration == null ? "" : ",\\"_config\\":" + configuration;
        return ("{\\"layers\\":" + layers + art + candidates + config + "}").getBytes(StandardCharsets.UTF_8);
    }
    static void close(Object... args) { closes++; }
}
''',
PACKAGE+'MediaTest': '''package org.higurashi.aplus.lab;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Looper;
import android.content.Context;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** 用真实 Bridge 的 sound/active/pause/dispose 驱动假 MediaPlayer，回调只经假 Looper 异步投递。 */
public class MediaTest {
    interface Case { void run() throws Exception; }

    static Constructor<?> newBridge;
    static Method mSound, mActive, mPause, mDispose, mForeground;
    static Field warning;
    static Object bridge;
    static Throwable threw;
    static Boolean async;
    static String title = "";
    static final List<String> problems = new ArrayList<>(), notes = new ArrayList<>();
    static int checks, passed, ok, bad, skipped;
    static long waitedVirtual, waitedReal;

    public static void main(String[] args) {
        try {
            Looper.prepare();
            bind(Class.forName("org.higurashi.aplus.lab.Bridge"));
        } catch (Throwable t) {
            System.out.println("接口不符：" + root(t));
            System.exit(3);
        }
        System.out.println("接口：Bridge(Context,TreeData,File,int) sound(int,int,byte[],float,boolean) active(int) pause(boolean) dispose()"
            + (mForeground != null ? " foreground(boolean)" : "") + "；字段 warning：" + (warning != null ? "有" : "无"));
        try {
            fresh();
            play(0, "probe.ogg", 1f, false);
            boolean alive = active(0);
            settle();
            MediaPlayer first = MediaPlayer.all.isEmpty() ? null : MediaPlayer.all.get(0);
            async = first == null ? null : first.preparedAsync;
            System.out.println("实现：" + (async == null ? "sound 没有创建播放器" : async ? "异步 prepareAsync()" : "同步 prepare()")
                + "；play 后立即 active(0)=" + alive + "；探测后 " + dump());
        } catch (Throwable t) {
            System.out.println("探测失败：" + root(t));
            System.exit(4);
        }
        run("播放、active、音量、停止", MediaTest::smoke);
        run("同槽旧回调隔离", MediaTest::stale);
        run("准备中暂停", MediaTest::preparingPause);
        run("后台不启动", MediaTest::background);
        run("恢复只启一次", MediaTest::resumeOnce);
        run("错误后释放", MediaTest::errorRelease);
        run("准备超时", MediaTest::timeout);
        run("完成回调与 dispose", MediaTest::completion);
        if (Boolean.parseBoolean(args[0])) {
            run("P2.3 音频接口", MediaTest::p23Interface);
            if (hasMethod(bridge.getClass(), "level", float.class, int.class)
                    && hasMethod(bridge.getClass(), "setHistoryOpen", void.class, boolean.class))
                VoiceAudioTest.run();
        }
        System.out.println("合计：" + ok + " 通过，" + bad + " 失败，" + skipped + " 跳过；断言 " + passed + "/" + checks);
        System.exit(bad == 0 ? 0 : 1);
    }

    static void p23Interface() {
        Class<?> type = bridge.getClass();
        check(hasMethod(type, "level", float.class, int.class), "缺少 JNI 浮点接口 level(int)");
        check(hasMethod(type, "pending", boolean.class, int.class), "缺少 JNI 等待接口 pending(int)");
        check(hasMethod(type, "setHistoryOpen", void.class, boolean.class), "缺少 setHistoryOpen(boolean)");
    }

    static boolean hasMethod(Class<?> type, String name, Class<?> result, Class<?> parameter) {
        try { return type.getDeclaredMethod(name, parameter).getReturnType() == result; }
        catch (NoSuchMethodException ex) { return false; }
    }

    static void bind(Class<?> type) throws NoSuchMethodException {
        newBridge = type.getDeclaredConstructor(Context.class, TreeData.class, File.class, int.class);
        mSound = type.getDeclaredMethod("sound", int.class, int.class, byte[].class, float.class, boolean.class);
        mActive = type.getDeclaredMethod("active", int.class);
        mPause = type.getDeclaredMethod("pause", boolean.class);
        mDispose = type.getDeclaredMethod("dispose");
        for (java.lang.reflect.AccessibleObject member : new java.lang.reflect.AccessibleObject[]{newBridge, mSound, mActive, mPause, mDispose})
            member.setAccessible(true);
        try { mForeground = type.getDeclaredMethod("foreground", boolean.class); mForeground.setAccessible(true); }
        catch (NoSuchMethodException e) { mForeground = null; }
        try { warning = type.getDeclaredField("warning"); warning.setAccessible(true); }
        catch (NoSuchFieldException e) { warning = null; }
    }

    // ---- 反射调用：接口抛出的异常记入 threw，不让它逃出用例 ----
    static Object call(Method method, Object... args) {
        try { return method.invoke(bridge, args); }
        catch (InvocationTargetException e) { if (threw == null) threw = e.getCause(); return null; }
        catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }
    static void play(int slot, String uri, float volume, boolean loop) { play(0, slot, uri, volume, loop); }
    static void play(int action, int slot, String uri, float volume, boolean loop) {
        call(mSound, action, slot, uri.getBytes(StandardCharsets.UTF_8), volume, loop);
    }
    static void stop(int slot) { call(mSound, 1, slot, new byte[0], 0f, false); }
    static void volume(int slot, float value) { call(mSound, 2, slot, new byte[0], value, false); }
    static boolean active(int slot) { return Boolean.TRUE.equals(call(mActive, slot)); }
    static void pause(boolean value) { call(mPause, value); }
    static void dispose() { call(mDispose); }
    static void foreground(boolean value) { if (mForeground != null) call(mForeground, value); }
    static String warning() {
        if (warning == null) return null;
        try { return (String)warning.get(bridge); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }

    // ---- 用例框架 ----
    static void run(String name, Case body) {
        title = name; problems.clear(); notes.clear();
        try { fresh(); body.run(); }
        catch (Throwable t) { problems.add("用例异常终止：" + root(t)); }
        if (title == null) return;
        if (problems.isEmpty()) {
            ok++;
            System.out.println("通过 " + name + (notes.isEmpty() ? "" : "（" + String.join("；", notes) + "）"));
        } else {
            bad++;
            System.out.println("失败 " + name);
            for (String problem : problems) System.out.println("    - " + problem);
            System.out.println("    调用记录：" + String.join(" | ", MediaPlayer.log));
        }
    }
    static void skip(String why) { System.out.println("跳过 " + title + "：" + why); skipped++; title = null; }
    static void check(boolean good, String why) { checks++; if (good) passed++; else problems.add(why); }
    static void fresh() throws Exception {
        if (bridge != null) { dispose(); settle(); }
        threw = null;
        android.media.MediaExtractor.clips.clear();
        android.content.ContentResolver.imageOpens = 0;
        android.content.ContentResolver.playbackSources.clear();
        NativeProbe.withArt = NativeProbe.withFallback = NativeProbe.same = NativeProbe.warm = NativeProbe.useWarm = NativeProbe.moved = false;
        android.content.ContentResolver.warmOpens = 0;
        android.content.ContentResolver.warmThread = null;
        NativeProbe.configuration = null;
        org.json.JSONObject.parses = 0;
        MediaPlayer.clear(); Looper.reset(); AudioManager.clear();
        NativeProbe.opens = NativeProbe.frames = NativeProbe.closes = 0;
        Build.VERSION.SDK_INT = Build.VERSION.SDK_INT == 35 ? 26 : 35;
        bridge = newBridge.newInstance(new Context(), new TreeData(), new File(System.getProperty("java.io.tmpdir"), "glm-media-root"), -1);
    }
    static String root(Throwable t) {
        while (t.getCause() != null && (t instanceof InvocationTargetException || t instanceof ExceptionInInitializerError)) t = t.getCause();
        StackTraceElement[] trace = t.getStackTrace();
        return t + (trace.length == 0 ? "" : " @ " + trace[0]);
    }
    static MediaPlayer only(int mark) {
        List<MediaPlayer> made = MediaPlayer.all.subList(Math.min(mark, MediaPlayer.all.size()), MediaPlayer.all.size());
        if (made.size() == 1) return made.get(0);
        check(false, "应新建 1 个播放器，实际 " + made.size() + " 个：" + dump());
        return null;
    }
    /** 让在途的准备完成：异步实现下投递 prepared，同步实现下已经就绪。 */
    static void ready(MediaPlayer p) { if (p != null && p.state == MediaPlayer.State.PREPARING) { p.prepared(); settle(); } }
    static void settle() { for (int i = 0; i < 5; i++) { Looper.drain(); Looper.now += 20; sleep(2); } Looper.drain(); }
    /** 排空队列并推进虚拟时钟（10 ms/轮），直到条件成立或实际时间用完。同时兼容真实计时器。 */
    static boolean await(BooleanSupplier condition, long realMillis) {
        long deadline = System.nanoTime() + realMillis * 1_000_000L, started = System.nanoTime(), virtual = Looper.now;
        while (true) {
            Looper.drain();
            waitedVirtual = Looper.now - virtual; waitedReal = (System.nanoTime() - started) / 1_000_000;
            if (condition.getAsBoolean()) return true;
            if (System.nanoTime() >= deadline) return false;
            Looper.now += 10;
            sleep(1);
        }
    }
    static void sleep(long millis) { try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    static String dump() {
        StringBuilder text = new StringBuilder();
        for (MediaPlayer p : MediaPlayer.all) text.append(p).append(' ');
        return text.length() == 0 ? "无播放器" : text.toString().trim();
    }
    static String trouble() {
        StringBuilder text = new StringBuilder();
        if (threw != null) text.append("接口抛出 ").append(root(threw)).append("；");
        for (String v : MediaPlayer.violations) text.append(v).append("；");
        return text.length() == 0 ? "无异常" : text.toString();
    }

    // ---- 用例。断言只看三处：接口返回值、假播放器记录的调用、是否出现无效调用 ----
    static void smoke() {
        int mark = MediaPlayer.all.size();
        play(1, "voice/a.ogg", 0.8f, false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        ready(a);
        check(a.transitions == 1, "播放后应 start 恰好一次：" + dump());
        check(active(1), "播放后 active(1) 应为 true");
        volume(1, 0.5f);
        settle();
        check(Math.abs(a.volume - 0.5f) < 1e-6, "音量动作后播放器音量应为 0.5，实际 " + a.volume);
        stop(1);
        settle();
        check(a.releases == 1 && !active(1), "停止后应释放恰好一次且 active 为 false：" + dump());
        stop(1);
        settle();
        check(a.releases == 1, "重复停止不应重复释放：" + a.releases + " 次");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void stale() {
        MediaPlayer.hold = Boolean.TRUE.equals(async);
        int mark = MediaPlayer.all.size();
        play(6, "voice/old.ogg", 1f, false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        Runnable delayed = a.capturedCallbacks();
        mark = MediaPlayer.all.size();
        play(6, "voice/new.ogg", 1f, false);
        settle();
        MediaPlayer b = only(mark);
        if (a == null || b == null) return;
        check(await(() -> a.releases > 0, 3000), "同槽覆盖后旧实例未释放：" + dump());
        check(a.releases == 1, "同槽覆盖后旧实例释放 " + a.releases + " 次");
        int oldStarts = a.transitions, newStarts = b.transitions;
        String before = warning();
        delayed.run();
        settle();
        check(a.capturedDeliveries == 1, "抢占前捕获的监听器没有被投递");
        check(a.transitions == oldStarts && a.releases == 1 && b.transitions == newStarts && b.releases == 0,
            "旧实例迟到 prepared/error/completion 回调产生了副作用：" + dump());
        if (warning != null)
            check(Objects.equals(before, warning()), "旧实例迟到错误回调改写了 warning：“" + before + "”→“" + warning()
                + "”（假播放器按“在途回调在 release 后仍投递”建模，AOSP 的 release() 通常已清空监听器）");
        ready(b);
        check(b.transitions == 1 && active(6), "新实例就绪后应启动恰好一次：" + dump());
        newStarts = b.transitions;
        delayed.run();
        settle();
        check(a.capturedDeliveries == 2 && b.transitions == newStarts && b.releases == 0 && active(6) && a.releases == 1,
            "新实例播放中被旧实例迟到回调打断：" + dump());
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void preparingPause() {
        if (!Boolean.TRUE.equals(async)) { skip(async == null ? "探测时 sound 没有创建播放器" : "同步 prepare() 没有“准备中”窗口"); return; }
        MediaPlayer.hold = true;
        int mark = MediaPlayer.all.size();
        play(1, "voice/a.ogg", 1f, false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        check(a.state == MediaPlayer.State.PREPARING, "hold 下应停在 PREPARING：" + a.state);
        pause(true);
        settle();
        check(a.pauses == 0 && MediaPlayer.violations.isEmpty(), "准备中调用了 pause()（Android 规定无效，实例转入 Error 态）：" + trouble());
        ready(a);
        check(a.transitions == 0 && a.state != MediaPlayer.State.STARTED, "后台期间准备完成就启动了播放：" + dump());
        notes.add("后台暂停期间 active(1)=" + active(1));
        pause(false);
        settle();
        check(a.transitions == 1 && active(1), "恢复后启动 " + a.transitions + " 次：" + dump());
        check(threw == null && a.releases == 0 && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void background() {
        MediaPlayer.hold = Boolean.TRUE.equals(async);
        pausedInBackground();
        if (mForeground != null && problems.isEmpty()) notForeground();
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    /** 生命周期暂停期间请求播放：不得申请焦点、不得启动；恢复后恰好启动一次。 */
    static void pausedInBackground() {
        pause(true);
        int mark = MediaPlayer.all.size(), asks = AudioManager.requests;
        play(1, "voice/a.ogg", 1f, false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        ready(a);
        check(a.transitions == 0 && a.state != MediaPlayer.State.STARTED, "pause(true) 期间启动了播放：" + dump());
        check(AudioManager.requests == asks, "pause(true) 期间申请了音频焦点 " + (AudioManager.requests - asks) + " 次");
        pause(true);
        settle();
        check(a.pauses == 0 && MediaPlayer.violations.isEmpty(), "重复 pause(true) 调用了播放器：" + trouble());
        pause(false);
        settle();
        check(a.transitions == 1 && a.state == MediaPlayer.State.STARTED && active(1), "pause(false) 后启动 " + a.transitions + " 次：" + dump());
        stop(1);
        settle();
        check(a.releases == 1 && !active(1), "停止后未释放：" + dump());
    }

    /** 只有 foreground(false)：同样不得申请焦点或启动。 */
    static void notForeground() {
        foreground(false);
        int mark = MediaPlayer.all.size(), asks = AudioManager.requests;
        play(1, "voice/b.ogg", 1f, false);
        settle();
        MediaPlayer b = only(mark);
        if (b == null) { foreground(true); return; }
        ready(b);
        check(b.transitions == 0 && b.state != MediaPlayer.State.STARTED, "foreground(false) 期间启动了播放：" + dump());
        check(AudioManager.requests == asks, "foreground(false) 期间申请了音频焦点 " + (AudioManager.requests - asks) + " 次");
        foreground(true);
        stop(1);
        settle();
        check(b.releases == 1 && !active(1), "停止后未释放：" + dump());
    }

    static void resumeOnce() {
        MediaPlayer.hold = Boolean.TRUE.equals(async);
        pause(true);
        int mark = MediaPlayer.all.size();
        play(1, "voice/a.ogg", 1f, false);
        pause(false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        ready(a);
        check(a.transitions == 1 && a.state == MediaPlayer.State.STARTED && active(1), "恢复后启动 " + a.transitions + " 次：" + dump());
        int calls = a.starts;
        pause(false); pause(false);
        settle();
        check(a.transitions == 1, "重复恢复又启动了播放：状态切换 " + a.transitions + " 次，start 调用 " + calls + "→" + a.starts);
        pause(true);
        settle();
        check(a.pauses == 1 && a.state == MediaPlayer.State.PAUSED && MediaPlayer.violations.isEmpty(), "再次暂停未正确到达播放器：" + dump() + trouble());
        pause(false);
        settle();
        check(a.transitions == 2 && a.state == MediaPlayer.State.STARTED && active(1), "第二轮恢复后启动 " + a.transitions + " 次：" + dump());
        if (AudioManager.held()) {
            int before = a.transitions;
            AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            settle();
            check(a.pauses == 2 && a.state == MediaPlayer.State.PAUSED, "焦点暂失后未暂停：" + dump());
            AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
            AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
            settle();
            check(a.transitions == before + 1, "焦点恢复后启动 " + (a.transitions - before) + " 次，重复 GAIN 只应恢复一次");
            notes.add("含焦点暂失/恢复");
        }
        check(threw == null && a.releases == 0 && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void errorRelease() {
        int mark = MediaPlayer.all.size();
        MediaPlayer.fault = "io";
        play(2, "voice/bad.ogg", 1f, false);
        settle();
        MediaPlayer a = only(mark);
        check(threw == null, "数据源失败时 sound 抛出 " + (threw == null ? "" : root(threw)));
        check(a != null && a.releases == 1 && !active(2), "数据源失败后未释放声道：" + dump());
        MediaPlayer.fault = "";
        MediaPlayer.hold = Boolean.TRUE.equals(async);
        mark = MediaPlayer.all.size();
        play(2, "voice/good.ogg", 1f, false);
        settle();
        MediaPlayer b = only(mark);
        if (b == null) return;
        ready(b);
        check(b.transitions == 1 && active(2), "失败后同槽新音频未播放：" + dump());
        check(a == null || a.releases == 1, "旧实例被重复释放：" + (a == null ? 0 : a.releases) + " 次");
        b.error(MediaPlayer.MEDIA_ERROR_MALFORMED, 0);
        settle();
        check(b.onErrorReturned == Boolean.TRUE, "错误监听缺失或未返回 true（框架会再补发 onCompletion）");
        check(b.releases == 1 && !active(2), "播放中出错后未释放声道：" + dump());
        b.complete();
        settle();
        check(b.releases == 1, "错误后迟到完成回调造成重复释放：" + b.releases + " 次");
        stop(2);
        dispose();
        settle();
        check(b.releases == 1 && (a == null || a.releases == 1), "后续 stop/dispose 造成重复释放：" + dump());
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void timeout() {
        if (!Boolean.TRUE.equals(async)) { skip(async == null ? "探测时 sound 没有创建播放器" : "同步 prepare() 没有超时看门狗可测"); return; }
        MediaPlayer.hold = true;
        MediaPlayer.fault = "hang";
        int mark = MediaPlayer.all.size();
        play(3, "voice/slow.ogg", 1f, false);
        settle();
        MediaPlayer a = only(mark);
        if (a == null) return;
        boolean released = await(() -> a.releases > 0, 8000);
        check(released, "准备挂起 " + waitedVirtual + " ms（虚拟时钟）/ " + waitedReal + " ms（实际）声道仍未释放，没有超时看门狗：" + dump());
        if (!released) return;
        notes.add("挂起后虚拟 " + waitedVirtual + " ms 释放");
        check(a.releases == 1 && !active(3), "超时后声道状态不对：" + dump());
        a.prepared();
        settle();
        check(a.transitions == 0, "超时释放后迟到就绪回调又启动了播放：" + dump());
        MediaPlayer.fault = "";
        mark = MediaPlayer.all.size();
        play(3, "voice/next.ogg", 1f, false);
        settle();
        MediaPlayer b = only(mark);
        if (b == null) return;
        ready(b);
        check(b.transitions == 1 && active(3), "超时后同槽新音频未播放：" + dump());
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    static void completion() {
        MediaPlayer.hold = Boolean.TRUE.equals(async);
        int mark = MediaPlayer.all.size();
        play(0, "bgm/loop.ogg", 1f, true);
        settle();
        MediaPlayer loop = only(mark);
        ready(loop);
        mark = MediaPlayer.all.size();
        play(1, "voice/c.ogg", 1f, false);
        settle();
        MediaPlayer voice = only(mark);
        ready(voice);
        if (loop == null || voice == null) return;
        check(loop.looping && loop.transitions == 1 && voice.transitions == 1 && active(0) && active(1), "循环 BGM 与语音应同时在播：" + dump());
        voice.complete();
        settle();
        check(voice.releases == 1 && !active(1), "非循环音频完成后未释放声道：" + dump());
        check(loop.releases == 0 && active(0), "完成回调波及了其他声道：" + dump());
        voice.complete();
        settle();
        check(voice.releases == 1 && loop.releases == 0, "重复完成回调造成重复释放");
        loop.complete();
        settle();
        check(MediaPlayer.violations.isEmpty() && (loop.releases == 1 || active(0)), "循环轨收到完成回调后既未释放也不再播放：" + dump());
        long closes = NativeProbe.closes;
        dispose();
        settle();
        check(loop.releases == 1 && voice.releases == 1, "dispose 后仍有播放器未释放：" + dump());
        check(NativeProbe.closes == closes + 1, "dispose 应 close 恰好一次，实际 " + (NativeProbe.closes - closes) + " 次");
        check(!active(0) && !active(1), "dispose 后 active 仍为 true");
        pause(true);
        pause(false);
        check(threw == null && MediaPlayer.violations.isEmpty(), "dispose 后的操作异常：" + trouble());
        dispose();
        settle();
        check(NativeProbe.closes == closes + 1 && loop.releases == 1 && voice.releases == 1, "重复 dispose 重复 close 或释放");
    }
}
''',
}


def operate(text):
    """返回 (临时副本源码, 手术说明)。找不到 open/close 声明时拒绝继续。"""
    java, count = re.subn(r'System\s*\.\s*loadLibrary\s*\(\s*"[^"]*"\s*\)\s*;', '/* loadLibrary 已去除 */', text)
    notes = ['去除 loadLibrary %d 处' % count]
    for name, (ret, body) in NATIVE.items():
        pattern = (r'(?P<head>(?:(?:private|protected|public)\s+)?(?:static\s+)?native\s+%s\s+%s\s*\((?P<args>[^()]*)\))\s*;'
                   % (re.escape(ret), name))

        def replace(match):
            names = re.findall(r'[A-Za-z_$][\w$]*(?=\s*(?:,|$))', match.group('args'))
            return re.sub(r'\bnative\s+', '', match.group('head')) + ' { ' + body.format(', '.join(names)) + ' }'

        java, count = re.subn(pattern, replace, java)
        if count > 1 or (count == 0 and name not in {'frame', 'renderFrame'}):
            raise SystemExit('源码中没有唯一的 native %s 声明（找到 %d 处），拒绝猜测' % (name, count))
        notes.append('%s 模拟 %d 处' % (name, count))
    left = sorted(set(re.findall(r'\bnative\s+[\w\[\]]+\s+(\w+)\s*\(', java)))
    notes.append('未模拟的 native：' + ('、'.join(left) if left else '无'))
    return java, notes


def test(source, keep, work):
    """编译并运行一次，返回 (退出码, 输出)。失败时保留临时目录供查看。"""
    raw = source.read_bytes()
    java, notes = operate(raw.decode('utf-8-sig'))
    work.mkdir(parents=True, exist_ok=True)
    dest = Path(tempfile.mkdtemp(prefix='media-', dir=work))
    classes = dest/'classes'
    code, text = 2, ''
    try:
        copy = dest/(PACKAGE+'Bridge.java')
        copy.parent.mkdir(parents=True)
        copy.write_text(java, encoding='utf8', newline='')
        decoder = source.with_name('VoiceEnvelope.java')
        if not decoder.is_file() and b'VoiceEnvelope' in raw:
            decoder = LIVE.with_name('VoiceEnvelope.java')
        sources = [copy, ROOT/'tests/VoiceAudioTest.java']
        if decoder.is_file():
            sources.append(decoder)
        for name, body in STUBS.items():
            path = dest/(name+'.java')
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf8')
            sources.append(path)
        made = subprocess.run(['javac', '--release', '8', '-nowarn', '-encoding', 'UTF-8', '-J-Duser.language=en', '-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8',
                               '-d', str(classes), *map(str, sources)], capture_output=True)
        if made.returncode:
            errors = made.stderr.decode('utf8', 'replace')
            missing = sorted(set(re.findall(r'symbol:\s+(?:class|method|variable|static)\s+(\w+)', errors)))
            text = '编译失败' + ('，缺 stub 或签名不符：' + '、'.join(missing) if missing else '') + '\n' + errors.strip()
        else:
            run = subprocess.run(['java', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
                                  '-Dsun.stdout.encoding=UTF-8', '-Dsun.stderr.encoding=UTF-8',
                                  '-cp', str(classes), 'org.higurashi.aplus.lab.MediaTest', str(source == LIVE or decoder.is_file()).lower()], capture_output=True)
            code = run.returncode
            text = (run.stdout + run.stderr).decode('utf8', 'replace').rstrip()
    except FileNotFoundError as ex:
        text = '找不到可执行文件：%s' % ex.filename
    finally:
        if keep or code != 0:
            text += '\n临时目录：%s' % dest
        else:
            shutil.rmtree(dest, ignore_errors=True)
    return code, '手术：' + '；'.join(notes) + '\n' + text


def show(path):
    try:
        return os.path.relpath(path, ROOT).replace('\\', '/')
    except ValueError:
        return str(path)


def role(path):
    for label, known in (('基线', BASE), ('当前', LIVE)):
        try:
            if path == known.resolve():
                return label
        except OSError:
            pass
    return '指定'


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--source', type=Path, action='append', help='只测这个 Bridge.java（可重复）')
    ap.add_argument('--keep', action='store_true', help='保留临时目录')
    ap.add_argument('--work-dir', type=Path, default=WORK, help='隔离临时编译目录与日志')
    args = ap.parse_args()
    log, codes, seen = [], [], {}

    def say(text=''):
        print(text)
        log.append(text)

    for source in args.source or [BASE, LIVE]:
        try:
            resolved = source.resolve()
            digest = hashlib.sha256(resolved.read_bytes()).hexdigest()[:16]
        except OSError as ex:
            say('======== 指定 %s\n无法读取：%s' % (source, ex))
            codes.append(2)
            continue
        if digest in seen:
            say('======== %s %s\n内容与 %s 相同，跳过' % (role(resolved), show(resolved), seen[digest]))
            continue
        seen[digest] = show(resolved)
        code, text = test(resolved, args.keep, args.work_dir)
        codes.append(code)
        say('======== %s %s  sha256 %s\n%s' % (role(resolved), show(resolved), digest, text))
    args.work_dir.mkdir(parents=True, exist_ok=True)
    (args.work_dir/'media-host.log').write_text('\n'.join(log) + '\n', encoding='utf8')
    sys.exit(max(codes, default=0))


if __name__ == '__main__':
    main()
