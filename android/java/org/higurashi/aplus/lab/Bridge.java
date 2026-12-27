package org.higurashi.aplus.lab;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// The game looper owns slot assignment and JNI. The player looper owns every MediaPlayer call.
final class Bridge {
    static { System.loadLibrary("higu"); }
    private native long open(byte[] root, byte[] save, byte[] identity, int checkpoint, int chapter);
    private native byte[] frame(long pointer, int op, int value);
    private native byte[] renderFrame(long pointer, int op, int value);
    private native void close(long pointer);
    static final int REFRESH = 22, HISTORY_POLL = 23;
    private static final int VOICE_FIRST = 6, SHARED_VOICE_SE = 14, HISTORY_FIRST = 22, SLOT_COUNT = 24;
    private static final long PREPARE_MS = 4000, DECODE_MS = 4000, POSITION_SAMPLE_MS = 25;
    private static final Handler PLAYER = createPlayerHandler();
    private static final ThreadPoolExecutor SOURCE_OPENS = workers("HiguMediaOpen", 2, SLOT_COUNT);
    private static final ThreadPoolExecutor VOICE_DECODERS =
            workers("HiguVoiceDecoder", 2, SHARED_VOICE_SE - VOICE_FIRST + 1);
    private static final ThreadPoolExecutor CANCELLERS = workers("HiguMediaCancel", 4, SLOT_COUNT * 2);
    private static final int WARM_IMAGES = 3, WARM_BYTES = 8 * 1024 * 1024;
    private static final ThreadPoolExecutor IMAGE_WARMER = workers("HiguImageWarmup", 1, 4);

    private enum State { IDLE, PREPARING, READY, STARTED, PAUSED }

    private static final class Slot {
        final int index;
        long generation;
        Playback playback;
        VoiceDecode decode;
        VoiceEnvelope envelope;

        Slot(int index) { this.index = index; }
        boolean history() { return index >= HISTORY_FIRST; }
    }

    private static Handler createPlayerHandler() {
        HandlerThread thread = new HandlerThread("HiguMediaPlayer");
        thread.start();
        return new Handler(thread.getLooper());
    }

    private static ThreadPoolExecutor workers(String name, int count, int capacity) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(count, count, 20, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity), runnable -> {
                    Thread thread = new Thread(runnable, name);
                    thread.setDaemon(true);
                    return thread;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static void cancelSignal(CancellationSignal signal) {
        // CancellationSignal.cancel can call a remote provider.
        try {
            CANCELLERS.execute(() -> {
                try { signal.cancel(); } catch (RuntimeException ignored) { }
            });
        } catch (RejectedExecutionException ignored) {
            // Retirement still prevents the worker from handing off results or resources.
        }
    }

    private final Context context;
    private final TreeData tree;
    private final Handler gameHandler = new Handler(Looper.myLooper());
    private final AudioManager audioManager;
    private final Slot[] slots = new Slot[SLOT_COUNT];
    private AudioFocusRequest focusRequest;
    private long focusGeneration;
    private volatile boolean foreground = true;
    private boolean paused, registered, hasFocus, transientLoss, muted, disposed, historyOpen;
    private Consumer<Boolean> movieFocus;
    private Runnable audioFrameListener;
    private boolean audioFrameQueued;
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))
                gameHandler.post(() -> { if (!disposed) muteUntilUserAction(); });
        }
    };
    private long pointer;
    private String warning = "";
    final int chapter;
    final String dataId;
    private Object lastArt, lastBgSet;

    Bridge(Context context, TreeData tree, File root, int checkpoint) {
        this(context, tree, root, checkpoint, 1, DataProfile.ID);
    }

    Bridge(Context context, TreeData tree, File root, int checkpoint, int chapter, String dataId) {
        this.context = context;
        this.tree = tree;
        this.chapter = chapter;
        this.dataId = dataId;
        if (chapter < 1 || chapter > 8) throw new IllegalArgumentException("unsupported chapter: " + chapter);
        if (checkpoint >= 0 && chapter != 1) throw new IllegalArgumentException("day4 checkpoint only supports Ep01");
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot(i);
        audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        File dir = new File(context.getFilesDir(), "saves/ep0" + chapter + "/" + dataId + (checkpoint == -1 ? "/normal" : "/day4"));
        try {
            pointer = open(bytes(root.getPath()), bytes(dir.getPath()), bytes(dataId), checkpoint, chapter);
            listenForRouteChanges();
        } catch (RuntimeException | Error ex) { dispose(); throw ex; }
    }

    int chapter() { return chapter; }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    private byte[] resolve(byte[] raw) { return bytes(tree.resolve(text(raw))); }
    private static AudioAttributes attributes(boolean voice) {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(voice ? AudioAttributes.CONTENT_TYPE_SPEECH : AudioAttributes.CONTENT_TYPE_MUSIC).build();
    }

    void foreground(boolean value) { foreground = value; }
    void setAudioFrameListener(Runnable listener) { audioFrameListener = listener; }

    private boolean historySuspended() { return historyOpen && (!foreground || paused || transientLoss); }
    private void audioStateChanged() {
        if (audioFrameListener == null || audioFrameQueued || disposed) return;
        audioFrameQueued = gameHandler.post(() -> {
            audioFrameQueued = false;
            if (audioFrameListener != null && !disposed) audioFrameListener.run();
        });
    }
    private boolean canPlay() { return foreground && !paused && !muted && !transientLoss && !disposed; }
    private boolean canPlay(Slot slot) { return canPlay() && movieFocus == null && slot.history() == historyOpen; }

    private boolean current(Playback playback) {
        return !disposed && playback.slot.generation == playback.generation && playback.slot.playback == playback;
    }

    private void cancelDecode(Slot slot) {
        VoiceDecode task = slot.decode;
        if (task == null) return;
        slot.decode = null;
        task.cancelled = true;
        gameHandler.removeCallbacks(task.timeout);
        if (!VOICE_DECODERS.remove(task)) cancelSignal(task.signal);
    }

    private void release(Slot slot) {
        Playback playback = slot.playback;
        slot.playback = null;
        ++slot.generation;
        slot.envelope = null;
        cancelDecode(slot);
        if (playback != null) {
            gameHandler.removeCallbacks(playback.timeout);
            playback.retire();
        }
    }

    private final class VoiceDecode implements Runnable {
        final Playback playback;
        final CancellationSignal signal = new CancellationSignal();
        final long deadline = SystemClock.elapsedRealtime() + DECODE_MS;
        final Runnable timeout = this::expire;
        volatile boolean cancelled;
        private volatile VoiceEnvelope latest;

        VoiceDecode(Playback playback) { this.playback = playback; }

        private void expire() {
            Slot slot = playback.slot;
            if (slot.decode == this) cancelDecode(slot);
        }

        private boolean withinDeadline() {
            return !cancelled && !signal.isCanceled() && SystemClock.elapsedRealtime() < deadline;
        }

        private void publish(VoiceEnvelope envelope) {
            if (envelope != null && withinDeadline()) latest = envelope;
        }

        // The render poll pulls the latest prefix, without a game-looper message for each batch.
        void acceptPrefix() {
            VoiceEnvelope envelope = latest;
            Slot slot = playback.slot;
            if (envelope != null && withinDeadline() && current(playback) && slot.decode == this)
                slot.envelope = envelope;
        }

        @Override public void run() {
            try {
                if (withinDeadline())
                    publish(VoiceEnvelope.decode(context.getContentResolver(), playback.uri, signal, deadline, this::publish));
            } catch (IOException | RuntimeException ignored) {
                // A provider or codec can fail independently of the audible MediaPlayer.
            }
            if (cancelled) return;
            gameHandler.post(() -> {
                Slot slot = playback.slot;
                if (!current(playback) || slot.decode != this) return;
                acceptPrefix();
                gameHandler.removeCallbacks(timeout);
                slot.decode = null;
            });
        }
    }

    private void decodeVoice(Playback playback) {
        if (!playback.content) return;
        Slot slot = playback.slot;
        VoiceDecode task = new VoiceDecode(playback);
        slot.decode = task;
        try {
            VOICE_DECODERS.execute(task);
            if (!gameHandler.postDelayed(task.timeout, DECODE_MS)) cancelDecode(slot);
        } catch (RejectedExecutionException ex) {
            cancelDecode(slot);
        }
    }

    private boolean requestFocus() {
        if (!canPlay()) return false;
        if (hasFocus) return true;
        if (audioManager == null) return false;
        long generation = ++focusGeneration;
        try {
            AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes(false)).setWillPauseWhenDucked(true)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(change -> {
                        if (focusGeneration == generation) focusChanged(change);
                    }, gameHandler).build();
            hasFocus = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            focusRequest = hasFocus ? request : null;
        } catch (RuntimeException ex) { hasFocus = false; }
        return hasFocus;
    }

    private void abandonFocus() {
        AudioFocusRequest request = focusRequest;
        focusRequest = null;
        ++focusGeneration;
        transientLoss = hasFocus = false;
        if (request != null) {
            try { audioManager.abandonAudioFocusRequest(request); } catch (RuntimeException ignored) { }
        }
    }


    private static final long NO_POSITION = Long.MIN_VALUE;

    private final class Playback {
        final Slot slot;
        final long generation;
        final Uri uri;
        final boolean loop, speech, lips, content;
        final long deadline = SystemClock.elapsedRealtime() + PREPARE_MS;
        final long clockBase = SystemClock.elapsedRealtime();
        final Runnable timeout = this::timedOut;

        private final CancellationSignal openSignal = new CancellationSignal();
        private final AtomicReference<AssetFileDescriptor> source = new AtomicReference<>();
        private final CountDownLatch sourceClaimed = new CountDownLatch(1);
        private final Runnable openTask = this::openSource;
        private final Runnable controlTask = this::applyControls;
        private final Runnable sampleTask = this::samplePosition;

        private volatile State state = State.PREPARING;
        private volatile boolean retired, opening, ownerEntered, wantPlay;
        private volatile float volume;
        private volatile long packedPosition = NO_POSITION;
        // These fields are confined to PLAYER, including in framework callbacks.
        private MediaPlayer player;
        private float appliedVolume = -1;

        Playback(Slot slot, Uri uri, float volume, boolean loop, boolean speech, boolean lips) {
            this.slot = slot;
            generation = slot.generation;
            this.uri = uri;
            this.volume = volume;
            this.loop = loop;
            this.speech = speech;
            this.lips = lips;
            content = "content".equals(uri.getScheme());
            wantPlay = canPlay(slot) && hasFocus;
        }

        private boolean post(Runnable work) {
            return PLAYER.postAtTime(work, this, SystemClock.uptimeMillis());
        }

        boolean load() {
            if (!content) return post(() -> prepare(null));
            try {
                SOURCE_OPENS.execute(openTask);
                return true;
            } catch (RejectedExecutionException ex) {
                return false;
            }
        }

        private boolean preparing() {
            return !retired && state == State.PREPARING && SystemClock.elapsedRealtime() < deadline;
        }

        boolean occupied() {
            State observed = state;
            return !retired && observed != State.IDLE &&
                    (observed != State.PREPARING || SystemClock.elapsedRealtime() < deadline);
        }

        private void timedOut() {
            if (current(this) && state == State.PREPARING) {
                warning = "音频准备超时 · 声道 " + slot.index;
                release(slot);
            }
        }

        private void openSource() {
            try {
                opening = true;
                try {
                    if (!preparing()) return;
                    AssetFileDescriptor file = context.getContentResolver().openAssetFileDescriptor(uri, "r", openSignal);
                    if (file == null) throw new IOException("Missing audio descriptor");
                    source.set(file);
                } finally {
                    opening = false;
                }
                if (preparing()) {
                    if (!post(this::prepareOpened)) throw new IOException("Player looper unavailable");
                    // The bounded open pool also limits descriptors waiting for the player.
                    sourceClaimed.await(Math.max(0L, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (preparing()) finished("音频不可用 · 声道 " + slot.index);
            } catch (IOException | RuntimeException ex) {
                if (preparing()) finished("音频不可用 · 声道 " + slot.index);
            } finally {
                closeSource(source.getAndSet(null));
            }
        }

        private void prepareOpened() {
            AssetFileDescriptor file = source.getAndSet(null);
            sourceClaimed.countDown();
            if (file != null) prepare(file);
        }

        private void prepare(AssetFileDescriptor file) {
            // A detached request either never creates a player or releases it on
            // this looper once the current call returns.
            ownerEntered = true;
            try {
                if (!preparing()) return;
                MediaPlayer instance = player = new MediaPlayer();
                instance.setAudioAttributes(attributes(speech));
                instance.setOnPreparedListener(ready -> {
                    if (ready != player || !preparing()) return;
                    try {
                        ready.setLooping(loop);
                        if (!preparing()) return;
                        state = State.READY;
                        gameHandler.removeCallbacks(timeout);
                        applyControls();
                    } catch (RuntimeException ex) {
                        endOnPlayer("音频启动失败 · 声道 " + slot.index);
                    }
                });
                instance.setOnCompletionListener(done -> {
                    if (done == player && !retired) endOnPlayer(null);
                });
                instance.setOnErrorListener((failed, what, extra) -> {
                    if (failed == player && !retired && (state != State.PREPARING || preparing()))
                        endOnPlayer("音频解码失败 · " + what);
                    return true;
                });
                if (!preparing()) return;
                if (file == null) instance.setDataSource(context, uri);
                else setSource(instance, file);
                closeSource(file);
                file = null;
                if (preparing()) instance.prepareAsync();
            } catch (IOException | RuntimeException ex) {
                closeSource(file);
                file = null;
                if (preparing()) endOnPlayer("音频不可用 · 声道 " + slot.index);
            } finally {
                closeSource(file);
                if (retired) closePlayer();
            }
        }

        private void finished(String message) {
            gameHandler.post(() -> {
                if (!current(this)) return;
                if (message != null) warning = message;
                release(slot);
            });
        }

        private void endOnPlayer(String message) {
            state = State.IDLE;
            packedPosition = NO_POSITION;
            finished(message);
            closePlayer();
        }

        private void closePlayer() {
            MediaPlayer old = player;
            player = null;
            if (old == null) return;
            try {
                old.setOnPreparedListener(null);
                old.setOnCompletionListener(null);
                old.setOnErrorListener(null);
            } catch (RuntimeException ignored) { }
            try { old.release(); } catch (RuntimeException ignored) { }
        }

        void retire() {
            retired = true;
            PLAYER.removeCallbacksAndMessages(this);
            sourceClaimed.countDown();
            if (content && !SOURCE_OPENS.remove(openTask) && opening) cancelSignal(openSignal);
            if (ownerEntered) PLAYER.post(this::closePlayer);
        }

        void play(boolean value) {
            if (wantPlay == value) return;
            wantPlay = value;
            queueControls();
        }

        void volume(float value) {
            volume = value;
            queueControls();
        }

        private void queueControls() {
            PLAYER.removeCallbacks(controlTask, this);
            post(controlTask);
        }

        private boolean allowed() { return !retired && wantPlay && foreground; }

        private void applyControls() {
            if (retired || state == State.IDLE || state == State.PREPARING) return;
            try {
                float target = volume;
                if (target != appliedVolume) {
                    player.setVolume(target, target);
                    appliedVolume = target;
                }
                if (allowed() && state != State.STARTED) {
                    player.start();
                    state = State.STARTED;
                    if (lips) gameHandler.post(() -> {
                        if (current(this) && state == State.STARTED && canPlay(slot) && hasFocus &&
                                (lastScreen == null || !lastScreen.json.optBoolean("tick"))) audioStateChanged();
                    });
                } else if (!allowed() && state == State.STARTED && !retired) {
                    player.pause();
                    state = State.PAUSED;
                    packedPosition = NO_POSITION;
                }
            } catch (RuntimeException ex) {
                endOnPlayer("音频启动失败 · 声道 " + slot.index);
                return;
            }
            if (lips) {
                PLAYER.removeCallbacks(sampleTask, this);
                samplePosition();
            }
        }

        private void samplePosition() {
            if (!allowed() || state != State.STARTED || volume <= 0) {
                packedPosition = NO_POSITION;
                return;
            }
            long last = packedPosition;
            long now = SystemClock.elapsedRealtime();
            if (last == NO_POSITION || now - (clockBase + (last >>> 32)) >= POSITION_SAMPLE_MS) {
                int ms = -1;
                try { if (player.isPlaying()) ms = player.getCurrentPosition(); }
                catch (RuntimeException ignored) { }
                long delta = now - clockBase;
                packedPosition = delta >= 0 && delta <= 0x7fffffffL
                        ? (delta << 32) | (ms & 0xffffffffL) : NO_POSITION;
            }
            PLAYER.postAtTime(sampleTask, this, SystemClock.uptimeMillis() + POSITION_SAMPLE_MS);
        }
    }

    private static void closeSource(AssetFileDescriptor file) {
        if (file == null) return;
        try { file.close(); } catch (IOException | RuntimeException ignored) { }
    }

    private static void setSource(MediaPlayer player, AssetFileDescriptor file) throws IOException {
        long offset = file.getStartOffset(), length = file.getDeclaredLength();
        if (offset < 0) throw new IOException("Invalid asset offset");
        if (length == AssetFileDescriptor.UNKNOWN_LENGTH) {
            if (offset == 0) {
                player.setDataSource(file.getFileDescriptor());
                return;
            }
            android.os.ParcelFileDescriptor pfd = file.getParcelFileDescriptor();
            if (pfd == null) throw new IOException("Missing file descriptor for offset asset");
            long size = pfd.getStatSize();
            if (size <= offset) throw new IOException("Cannot determine length of offset asset");
            length = size - offset;
        }
        if (length <= 0 || length > Long.MAX_VALUE - offset) throw new IOException("Invalid asset length");
        player.setDataSource(file.getFileDescriptor(), offset, length);
    }


    private void sound(int action, int index, byte[] path, float volume, boolean loop) {
        if (index < 0 || index >= slots.length || disposed || action < 0 || action > 4) return;
        boolean lips = action == 3;
        if ((lips && (index < VOICE_FIRST || index > SHARED_VOICE_SE))
                || (action == 4 && index != SHARED_VOICE_SE)) return;
        Slot slot = slots[index];
        float gain = Float.isFinite(volume) ? Math.max(0, Math.min(1, volume)) : 0;
        if (action == 2) {
            if (slot.playback != null) slot.playback.volume(gain);
            return;
        }
        release(slot);
        if (action == 1 || muted || (slot.history() && !historyOpen)) return;
        if (path == null || path.length == 0) { warning = "未找到音频 · 声道 " + index; return; }
        if (canPlay(slot) && !requestFocus()) { warning = "音频焦点暂不可用"; return; }

        // Only action 3 owns a mouth envelope. Slot 14 is SE0 for action 0.
        boolean speech = slot.history() || action == 4 || lips ||
                (index >= VOICE_FIRST && index < SHARED_VOICE_SE);
        Playback playback = new Playback(slot, Uri.parse(text(path)), gain, loop, speech, lips);
        slot.playback = playback;
        if (!gameHandler.postDelayed(playback.timeout, PREPARE_MS) || !playback.load()) {
            release(slot);
            warning = "音频不可用 · 声道 " + index;
        } else if (lips) decodeVoice(playback);
    }

    private boolean active(int index) {
        if (index < 0 || index >= slots.length) return false;
        Slot slot = slots[index];
        Playback playback = slot.playback;
        if (playback == null || !playback.occupied()) return false;
        // The history queue retains ownership during resumable pauses.
        if (slot.history()) return historyOpen && !muted && !disposed;
        State state = playback.state;
        return canPlay(slot) && hasFocus && (state == State.PREPARING || state == State.STARTED);
    }

    private boolean pending(int index) {
        if (index < 0 || index >= slots.length || muted || disposed) return false;
        Slot slot = slots[index];
        Playback playback = slot.playback;
        return playback != null && playback.occupied() && (!slot.history() || historyOpen)
                && (hasFocus || !canPlay(slot));
    }

    private float level(int index) {
        if (index < VOICE_FIRST || index > SHARED_VOICE_SE) return 0;
        Slot slot = slots[index];
        Playback playback = slot.playback;
        if (playback == null || !playback.lips) return 0;
        if (slot.decode != null) slot.decode.acceptPrefix();
        long packed = playback.packedPosition;
        if (packed == NO_POSITION) return 0;
        long at = playback.clockBase + (packed >>> 32);
        int ms = (int) packed;
        return slot.envelope != null && playback.state == State.STARTED && canPlay(slot) && hasFocus &&
                playback.volume > 0 &&
                SystemClock.elapsedRealtime() - at < 4 * POSITION_SAMPLE_MS
                ? slot.envelope.at(ms) : 0;
    }

    private void pauseSlots(int first, int end) {
        for (int i = first; i < end; i++) {
            Playback playback = slots[i].playback;
            if (playback != null) playback.play(false);
        }
    }

    private void resumeSlots() {
        if (!canPlay() || movieFocus != null) return;
        int first = historyOpen ? HISTORY_FIRST : 0;
        int end = historyOpen ? slots.length : HISTORY_FIRST;
        boolean requested = false;
        for (int i = first; i < end; i++) {
            Slot slot = slots[i];
            Playback playback = slot.playback;
            if (playback == null || !playback.occupied()) continue;
            if (!requested) {
                requestFocus();
                requested = true;
            }
            if (hasFocus) playback.play(true);
            else if (i >= VOICE_FIRST) release(slot);
        }
    }

    void setHistoryOpen(boolean value) {
        if (disposed || historyOpen == value) return;
        historyOpen = value;
        if (value) {
            pauseSlots(0, HISTORY_FIRST);
        } else {
            for (int i = HISTORY_FIRST; i < slots.length; i++) release(slots[i]);
            resumeSlots();
        }
    }

    private void muteUntilUserAction() {
        muted = true;
        pauseSlots(0, slots.length);
        abandonFocus();
        for (int i = VOICE_FIRST; i < slots.length; i++) release(slots[i]);
        if (movieFocus != null) movieFocus.accept(false);
        warning = "声音已暂停，可在菜单恢复";
        audioStateChanged();
    }

    private void focusChanged(int change) {
        if (disposed || paused || muted || !foreground) return;
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (!transientLoss) return;
            transientLoss = false;
            hasFocus = true;
            if (movieFocus != null) movieFocus.accept(true); else resumeSlots();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                   change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            transientLoss = true;
            hasFocus = false;
            pauseSlots(0, slots.length);
            if (movieFocus != null) movieFocus.accept(false);
        } else {
            if (change == AudioManager.AUDIOFOCUS_LOSS) muteUntilUserAction();
            return;
        }
        audioStateChanged();
    }

    private void listenForRouteChanges() {
        if (registered || disposed) return;
        try {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (android.os.Build.VERSION.SDK_INT >= 33) context.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else context.registerReceiver(noisyReceiver, filter);
            registered = true;
        } catch (RuntimeException ignored) { }
    }
    void pause(boolean value) {
        if (disposed || paused == value) return;
        paused = value;
        if (paused) {
            if (registered) {
                try { context.unregisterReceiver(noisyReceiver); } catch (IllegalArgumentException ignored) { }
                registered = false;
            }
            pauseSlots(0, slots.length); abandonFocus();
        } else {
            listenForRouteChanges();
            if (movieFocus != null) movieFocus.accept(requestFocus()); else resumeSlots();
        }
    }
    void movie(Consumer<Boolean> listener) {
        movieFocus = listener;
        if (listener != null) { pauseSlots(0, slots.length); listener.accept(requestFocus()); }
        else resumeSlots();
    }
    void suspendGame() {
        pause(true);
        if (pointer != 0) frame(pointer,10,0);
    }
    void dispose() {
        if (disposed) return;
        disposed = true; movieFocus = null; audioFrameListener = null;
        pause(true);
        for (Slot slot : slots) release(slot);
        trimImages();
        lastScreen = null; lastFrame = null; frameConfig = null;
        configKeys = EMPTY_KEYS; configValues = EMPTY_VALUES;
        visible.clear(); missingImages.clear(); warmRejected.clear();
        if (pointer != 0) {
            try { frame(pointer,10,0); } finally { close(pointer); pointer = 0; }
        }
    }

    private static final int IMAGE_CACHE_BYTES = 40 * 1024 * 1024;
    private static final int MISSING_IMAGE_CAP = 64;
    private static final String[] EMPTY_KEYS = new String[0];
    private static final Object[] EMPTY_VALUES = new Object[0];
    // The current frame pins its own images independently of the LRU.
    private HashMap<String,Bitmap> visible = new HashMap<>();
    private final LruCache<String,Bitmap> cache = new LruCache<String,Bitmap>(IMAGE_CACHE_BYTES) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getAllocationByteCount(); }
    };
    private static Map<String,Boolean> imageMisses() {
        return new LinkedHashMap<String,Boolean>(MISSING_IMAGE_CAP, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String,Boolean> eldest) {
                return size() > MISSING_IMAGE_CAP;
            }
        };
    }
    private final Map<String,Boolean> missingImages = imageMisses(), warmRejected = imageMisses();
    private final Map<String,FutureTask<Bitmap>> warmImages = new HashMap<>();
    // Written only on the game looper; the diagnosis panel may read while it is busy.
    private volatile long syncImages, syncImageNanos, maxSyncImageNanos, warmedImages, deferredImages;
    private byte[] lastFrame;
    // Only the game looper replaces this configuration. Screen consumers read its values.
    private JSONObject frameConfig;
    private String[] configKeys = EMPTY_KEYS;
    private Object[] configValues = EMPTY_VALUES;
    private Screen lastScreen;

    private Bitmap warmImage(String path) {
        Uri uri = Uri.parse(path);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, options);
        } catch (IOException | RuntimeException ignored) { return null; }
        if (options.outWidth <= 0 || options.outHeight <= 0 ||
                (long) options.outWidth * options.outHeight > WARM_BYTES / 4) return null;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            Bitmap result = BitmapFactory.decodeStream(in);
            if (result == null) return null;
            if (result.getAllocationByteCount() > WARM_BYTES) {
                result.recycle();
                return null;
            }
            result.prepareToDraw();
            return result;
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    private static void cancelWarm(FutureTask<Bitmap> task) {
        task.cancel(false);
        IMAGE_WARMER.remove(task);
    }

    void trimImages() {
        for (FutureTask<Bitmap> task : warmImages.values()) cancelWarm(task);
        warmImages.clear();
        cache.evictAll();
    }

    String imageDiagnostics() {
        long count = syncImages;
        return String.format(java.util.Locale.ROOT,
                "图像解码：同步 %d 次 · 平均/峰值 %.1f/%.1f ms · 后台完成 %d · 快进保留画面 %d 帧",
                count, count == 0 ? 0.0 : syncImageNanos / (count * 1e6), maxSyncImageNanos / 1e6,
                warmedImages, deferredImages);
    }

    private boolean readyImage(String uri) {
        return uri.isEmpty() || visible.containsKey(uri) || missingImages.containsKey(uri) || cache.get(uri) != null;
    }

    private void collectWarm() {
        for (Iterator<Map.Entry<String,FutureTask<Bitmap>>> it = warmImages.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String,FutureTask<Bitmap>> work = it.next();
            if (!work.getValue().isDone()) continue;
            String uri = work.getKey();
            it.remove();
            if (readyImage(uri)) continue;
            try {
                Bitmap b = work.getValue().get();
                if (b != null) { cache.put(uri,b); ++warmedImages; }
                else warmRejected.put(uri,Boolean.TRUE);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException ignored) {
                warmRejected.put(uri,Boolean.TRUE);
            }
        }
    }

    private void warmCandidate(ArrayList<String> order, String uri) {
        if (order.size() < WARM_IMAGES && !readyImage(uri) && !warmRejected.containsKey(uri) &&
                !order.contains(uri)) order.add(uri);
    }

    private void prewarm(JSONArray candidates, ArrayList<String> order) {
        if (order == null) {
            if (warmImages.isEmpty() && candidates == null) return;
            order = new ArrayList<>(WARM_IMAGES);
        }
        for (int i = 0; candidates != null && i < candidates.length() && order.size() < WARM_IMAGES; ++i)
            warmCandidate(order,candidates.optString(i));
        for (Iterator<Map.Entry<String,FutureTask<Bitmap>>> it = warmImages.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String,FutureTask<Bitmap>> work = it.next();
            // Retire queued stale work. A provider read in progress may complete and seed the LRU.
            if (!order.contains(work.getKey()) && IMAGE_WARMER.remove(work.getValue())) {
                work.getValue().cancel(false);
                it.remove();
            }
        }
        for (String uri : order) {
            if (warmImages.size() >= WARM_IMAGES) break;
            if (warmImages.containsKey(uri)) continue;
            FutureTask<Bitmap> task = new FutureTask<>(() -> warmImage(uri));
            try {
                IMAGE_WARMER.execute(task);
                warmImages.put(uri,task);
            } catch (RejectedExecutionException ignored) { return; }
        }
    }

    private boolean needForSkip(String uri, ArrayList<String> demand) {
        if (readyImage(uri) || warmRejected.containsKey(uri)) return false;
        warmCandidate(demand,uri);
        return true;
    }

    private boolean needsSkipImages(JSONObject j, JSONArray layers, ArrayList<String> demand) throws JSONException {
        boolean pending = false;
        // Order matters: keep the active background/characters ahead of chrome and speculation.
        for (int i = 0; i < layers.length(); ++i) {
            JSONArray layer = layers.getJSONArray(i);
            String uri = layer.optString(0);
            if (uri.isEmpty() || missingImages.containsKey(uri) || warmRejected.containsKey(uri)) uri = layer.optString(21);
            pending |= needForSkip(uri,demand);
            pending |= needForSkip(layer.optString(9),demand);
            pending |= needForSkip(layer.optString(11),demand);
        }
        for (String key : CHROME) pending |= needForSkip(j.optString(key),demand);
        return pending;
    }

    private Bitmap takeWarm(String uri) {
        FutureTask<Bitmap> task = warmImages.remove(uri);
        if (task == null) return null;
        if (!task.isDone()) { cancelWarm(task); return null; }
        try {
            Bitmap b = task.get();
            if (b != null) ++warmedImages;
            return b;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException ignored) { return null; }
    }

    private Bitmap image(String uri, HashMap<String,Bitmap> next, boolean reportFailure) {
        if (uri.isEmpty()) return null;
        if (next.containsKey(uri)) return next.get(uri);
        Bitmap b = visible.get(uri);
        if (b == null && !visible.containsKey(uri)) {
            // Move ownership between cache (off-screen) and visible (pinned) so active
            // backgrounds/skins do not shrink the LRU budget for lip-sync variants or transitions.
            b = cache.remove(uri);
            if (b == null && !missingImages.containsKey(uri)) {
                b = takeWarm(uri);
                if (b == null) {
                    long started = System.nanoTime();
                    try (InputStream in = context.getContentResolver().openInputStream(Uri.parse(uri))) {
                    b = BitmapFactory.decodeStream(in);
                    if (b != null) b.prepareToDraw();
                    else {
                        missingImages.put(uri, Boolean.TRUE);
                        if (reportFailure) warning = "图片解码失败";
                    }
                } catch (IOException | RuntimeException ex) {
                    missingImages.put(uri, Boolean.TRUE);
                    if (reportFailure) warning = "图片不可读";
                    } finally {
                        long elapsed = System.nanoTime() - started;
                        syncImageNanos += elapsed;
                        maxSyncImageNanos = Math.max(maxSyncImageNanos,elapsed);
                        ++syncImages;
                    }
                }
            }
        }
        next.put(uri,b);
        return b;
    }

    private static final String[] CHROME = {"skin", "maskUri", "titleArt", "menuSkin"};
    private static final class Images {
        final String[] uris;
        final Bitmap[] bitmaps, previous, masks, chrome;
        Images(int count) {
            uris = new String[CHROME.length + count * 4];
            bitmaps = new Bitmap[count]; previous = new Bitmap[count]; masks = new Bitmap[count];
            chrome = new Bitmap[CHROME.length];
        }

        boolean matches(JSONObject j, JSONArray layers) throws JSONException {
            if (bitmaps.length != layers.length()) return false;
            for (int i = 0; i < CHROME.length; ++i)
                if (!uris[i].equals(j.optString(CHROME[i]))) return false;
            for (int i = 0; i < layers.length(); ++i) {
                JSONArray layer = layers.getJSONArray(i);
                int key = CHROME.length + i * 4;
                if (!uris[key].equals(layer.optString(0)) || !uris[key + 1].equals(layer.optString(21)) ||
                        !uris[key + 2].equals(layer.optString(9)) || !uris[key + 3].equals(layer.optString(11))) return false;
            }
            return true;
        }
    }

    private Images images(JSONObject j, JSONArray layers) throws JSONException {
        if (lastScreen != null && lastScreen.images.matches(j, layers)) return lastScreen.images;
        Images images = new Images(layers.length());
        HashMap<String,Bitmap> next = new HashMap<>();
        for (int i = 0; i < CHROME.length; ++i) {
            images.uris[i] = j.optString(CHROME[i]);
            images.chrome[i] = image(images.uris[i], next, true);
        }
        for (int i = 0; i < layers.length(); ++i) {
            JSONArray layer = layers.getJSONArray(i);
            int key = CHROME.length + i * 4;
            images.uris[key] = layer.optString(0);
            images.uris[key + 1] = layer.optString(21);
            images.uris[key + 2] = layer.optString(9);
            images.uris[key + 3] = layer.optString(11);
            Bitmap primary = image(images.uris[key], next, false);
            images.bitmaps[i] = primary != null ? primary : image(images.uris[key + 1], next, false);
            images.previous[i] = image(images.uris[key + 2], next, true);
            images.masks[i] = image(images.uris[key + 3], next, true);
        }
        for (Map.Entry<String,Bitmap> entry : visible.entrySet()) {
            String oldUri = entry.getKey();
            Bitmap oldBitmap = entry.getValue();
            if (oldBitmap != null && !next.containsKey(oldUri) && oldBitmap.getAllocationByteCount() <= IMAGE_CACHE_BYTES)
                cache.put(oldUri, oldBitmap);
        }
        visible = next;
        return images;
    }

    static final class Screen {
        final JSONObject json;
        final Bitmap[] bitmaps, previous, masks;
        final Bitmap skin, mask, titleArt, menuSkin;
        private final Images images;
        final boolean deferred;
        Screen(JSONObject json, Images images, boolean deferred) {
            this.json = json;
            this.deferred = deferred;
            this.images = images;
            bitmaps = images.bitmaps; previous = images.previous; masks = images.masks;
            skin = images.chrome[0]; mask = images.chrome[1]; titleArt = images.chrome[2]; menuSkin = images.chrome[3];
        }
    }

    Screen step(int op, int value) throws JSONException {
        if (op == 15) {
            muted = false;
            resumeSlots();
            op = REFRESH;
            value = 0;
        } else if (op == HISTORY_POLL && historySuspended()) {
            // Focus may have changed after the UI scheduled the poll.
            op = REFRESH;
            value = 0;
        }
        byte[] frame = renderFrame(pointer, op, value);
        boolean suspended = historySuspended();
        if (!warmImages.isEmpty()) collectWarm();
        if (frame == null && lastScreen != null && !lastScreen.deferred && lastScreen.json.optBoolean("muted") == muted &&
                lastScreen.json.optBoolean("historyPaused") == suspended && warning.isEmpty() &&
                lastScreen.json.optString("warning").isEmpty()) return lastScreen;
        boolean reused = frame == null && lastScreen != null && !lastScreen.deferred;
        if (frame != null) lastFrame = frame;
        if (lastFrame == null) throw new IllegalStateException("Missing initial game frame");
        JSONObject j = new JSONObject(text(lastFrame));
        JSONObject updatedConfig = (JSONObject) j.remove("_config");
        if (updatedConfig != null) {
            frameConfig = updatedConfig;
            ArrayList<String> keys = new ArrayList<>();
            ArrayList<Object> values = new ArrayList<>();
            for (Iterator<String> it = updatedConfig.keys(); it.hasNext();) {
                String key = it.next();
                keys.add(key);
                values.add(updatedConfig.opt(key));
            }
            configKeys = keys.toArray(new String[0]);
            configValues = values.toArray();
            Object art = updatedConfig.opt("art");
            Object bgSet = updatedConfig.opt("background");
            if (!java.util.Objects.equals(art, lastArt) || !java.util.Objects.equals(bgSet, lastBgSet)) {
                missingImages.clear();
                warmRejected.clear();
                visible.entrySet().removeIf(entry -> entry.getValue() == null);
                lastArt = art;
                lastBgSet = bgSet;
            }
        }
        for (int i = 0; i < configKeys.length; ++i) j.put(configKeys[i], configValues[i]);
        j.put("muted",muted);
        j.put("historyPaused",suspended);
        JSONArray layers = j.getJSONArray("layers");
        if (lastScreen != null && j.optBoolean("forced") && j.optInt("ui") == 0 &&
                !lastScreen.images.matches(j,layers)) {
            ArrayList<String> demand = new ArrayList<>(WARM_IMAGES);
            if (needsSkipImages(j,layers,demand)) {
                ++deferredImages;
                prewarm(j.optJSONArray("warmImages"),demand);
                j.put("warning",warning); warning = "";
                lastScreen = new Screen(j,lastScreen.images,true);
                return lastScreen;
            }
        }
        Images images = reused ? lastScreen.images : images(j, layers);
        if (!reused) {
            for (int i = 0; i < layers.length(); ++i) {
                if (images.bitmaps[i] != null) continue;
                String name = layers.getJSONArray(i).optString(7);
                if (!name.equals("black") && !name.equals("white") && !name.isEmpty())
                    warning = "图片不可用 · " + name;
            }
            prewarm(j.optJSONArray("warmImages"),null);
        }
        j.put("warning",warning); warning = "";
        lastScreen = new Screen(j, images,false);
        return lastScreen;
    }
}
