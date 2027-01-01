"""P2.4 帧基准的 Android 框架桌面替身。只由 tests/frame_bench.py 写进当次新建的隔离目录后编译，
不进入 APK，也不改动 android/ 生产源码。

生产 Java（MainActivity、Bridge、ScenePainter 等）按 android.jar 原样编译；运行时由这些类顶替
Android 框架。它们只做三件事：维持生产代码的控制流、按假时钟排队、统计实际工作量。
栅格化、真实字体排版、MediaPlayer 与 PCM 全部缺失，所以这里的任何耗时都只用于两个源码版本之间的
相对对照，不能换算成手机帧率。键是“包路径/类名”，值是 Java 源码；不要对这些字符串做格式化。"""

STUBS = {}

STUBS['bench/Hooks'] = r'''package bench;

/** 替身与驱动 P24Bench 之间的接缝：会话目录、URI → 本地文件、分配计量探针与全局计数。 */
public final class Hooks {
    public interface Lookup { java.nio.file.Path lookup(String uri); }
    public interface AllocProbe { long allocated(); }
    public static Lookup files;
    public static AllocProbe alloc;
    public static java.io.File filesDir, cacheDir;
    /** BitmapFactory 是否真的解码像素（桌面 ImageIO）；false 时只读文件头。 */
    public static boolean realDecode = true;
    /** 已开始的非循环声音多久后结束；0 表示永不结束。 */
    public static long soundMs = 0;
    public static int stageWidth = 2400, stageHeight = 1080;
    public static float density = 3f;
    public static long frameMs = 16;
    public static long decodeCount, decodeNanos, opens, openBytes, players, descriptors, toasts;
    public static final java.util.List<String> logs = new java.util.ArrayList<String>();
    private Hooks() { }
    public static void reset() {
        decodeCount = decodeNanos = opens = openBytes = players = descriptors = toasts = 0;
    }
}
'''

STUBS['android/os/SystemClock'] = r'''package android.os;

/** 假时钟：只由基准的显示节拍推进（每帧 frameMs）。三个读数同源，保证引擎步长与媒体时序一致。 */
public final class SystemClock {
    private static long now = 1000;
    private SystemClock() { }
    public static long uptimeMillis() { return now; }
    public static long elapsedRealtime() { return now; }
    public static long elapsedRealtimeNanos() { return now * 1000000L; }
    public static long currentThreadTimeMillis() { return now; }
    public static void sleep(long ms) { throw new UnsupportedOperationException("bench clock"); }
    public static void advance(long ms) { now += ms; }
    public static void reset() { now = 1000; }
}
'''

STUBS['android/os/Looper'] = r'''package android.os;

import java.util.ArrayList;
import java.util.List;

/** 每个Looper一条按到期时间排序的作业队列：游戏线程、UI线程、播放器线程各一条，基准在每帧结算。 */
public final class Looper {
    private static final List<Looper> ALL = new ArrayList<Looper>();
    private static final Looper GAME = named("game");
    private static final Looper UI = named("ui");
    final List<Handler.Job> queue = new ArrayList<Handler.Job>();
    final int lane;
    final String name;

    private Looper(String name) {
        this.name = name;
        this.lane = "game".equals(name) ? 0 : "ui".equals(name) ? 1 : 2;
        synchronized (ALL) { ALL.add(this); }
    }

    public static synchronized Looper named(String name) {
        for (Looper looper : ALL) if (looper.name.equals(name)) return looper;
        return new Looper(name);
    }

    public static Looper myLooper() { return GAME; }
    public static Looper getMainLooper() { return UI; }
    public static Looper prepare() { return GAME; }
    public static void loop() { }
    public Thread getThread() { return Thread.currentThread(); }
    public boolean isCurrentThread() { return true; }
    public void quit() { }
    public boolean quitSafely() { return true; }
    public void clear() { synchronized (this) { queue.clear(); } }
    @Override public String toString() { return "Looper(" + name + ")"; }

    /** 结算所有已到期的作业并反复扫描，直到各队列静止。laneNanos/laneAlloc 可为 null。 */
    public static void drain(long now, long[] laneNanos, long[] laneAlloc, int budget) {
        int remaining = budget;
        for (;;) {
            boolean ran = false;
            List<Looper> snapshot;
            synchronized (ALL) { snapshot = new ArrayList<Looper>(ALL); }
            for (Looper looper : snapshot) {
                Handler.Job job;
                while ((job = looper.poll(now)) != null) {
                    long n0 = System.nanoTime();
                    long a0 = bench.Hooks.alloc == null || laneAlloc == null ? 0 : bench.Hooks.alloc.allocated();
                    Handler.execute(job);
                    if (laneNanos != null) {
                        laneNanos[looper.lane] += System.nanoTime() - n0;
                        if (bench.Hooks.alloc != null && laneAlloc != null)
                            laneAlloc[looper.lane] += bench.Hooks.alloc.allocated() - a0;
                    }
                    ran = true;
                    if (--remaining <= 0) throw new IllegalStateException("bench: message queues never settle");
                }
            }
            if (!ran) return;
        }
    }

    private synchronized Handler.Job poll(long now) {
        return queue.isEmpty() || queue.get(0).when > now ? null : queue.remove(0);
    }
}
'''

STUBS['android/os/Handler'] = r'''package android.os;

public class Handler {
    public interface Callback { boolean handleMessage(Message message); }

    static final class Job {
        final Handler handler;
        final Runnable run;
        final Object token;
        final long when;
        final long order;

        Job(Handler handler, Runnable run, Object token, long when, long order) {
            this.handler = handler; this.run = run; this.token = token; this.when = when; this.order = order;
        }
    }

    private static Handler current;
    private static long order;
    private final Looper looper;
    private final Callback callback;

    public Handler() { this(Looper.myLooper(), null); }
    public Handler(Callback callback) { this(Looper.myLooper(), callback); }
    public Handler(Looper looper) { this(looper, null); }
    public Handler(Looper looper, Callback callback) {
        this.looper = looper == null ? Looper.myLooper() : looper;
        this.callback = callback;
    }

    public Looper getLooper() { return looper; }

    private boolean enqueue(Runnable run, Object token, long when, boolean front) {
        Job job = new Job(this, run, token, when, front ? --order : ++order);
        synchronized (looper) {
            java.util.List<Job> queue = looper.queue;
            int at = queue.size();
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).when > when || (front && queue.get(i).when >= when)) { at = i; break; }
            }
            queue.add(at, job);
        }
        return true;
    }

    public boolean post(Runnable run) { return postDelayed(run, 0); }
    public boolean post(Runnable run, Object token) { return postAtTime(run, token, SystemClock.uptimeMillis()); }
    public boolean postDelayed(Runnable run, long delay) {
        return postAtTime(run, null, SystemClock.uptimeMillis() + Math.max(0, delay));
    }
    public boolean postAtFrontOfQueue(Runnable run) { return enqueue(run, null, 0, true); }
    public boolean postAtTime(Runnable run, long time) { return postAtTime(run, null, time); }
    public boolean postAtTime(Runnable run, Object token, long time) { return enqueue(run, token, time, false); }

    public boolean hasCallbacks(Runnable run) {
        synchronized (looper) { for (Job job : looper.queue) if (job.run == run) return true; }
        return false;
    }

    public void removeCallbacks(Runnable run) { removeCallbacks(run, null); }

    public void removeCallbacks(Runnable run, Object token) {
        synchronized (looper) {
            looper.queue.removeIf(job -> job.run == run && (token == null || job.token == token));
        }
    }

    public void removeCallbacksAndMessages(Object token) {
        synchronized (looper) {
            if (token == null) looper.queue.clear();
            else looper.queue.removeIf(job -> job.token == token);
        }
    }

    public void removeMessages(int what) { }
    public boolean hasMessages(int what) { return false; }
    public boolean dispatchMessage(Message message) { return true; }

    static void execute(Job job) {
        Handler prior = current;
        current = job.handler;
        try { job.run.run(); } finally { current = prior; }
    }

    /** 正在运行的作业所属的Handler：框架回调应回到创建它的线程。 */
    public static Handler currentLane() {
        return current != null ? current : new Handler(Looper.named("caller"));
    }
}
'''

STUBS['android/os/Message'] = r'''package android.os;

public class Message {
    public int what, arg1, arg2;
    public Object obj;
    public Handler target;
    public Runnable callback;
    public Bundle getData() { return new Bundle(); }
    public Bundle peekData() { return null; }
    public void sendToTarget() { if (target != null && callback != null) target.post(callback); }
}
'''

STUBS['android/os/Bundle'] = r'''package android.os;

public final class Bundle {
    public boolean isEmpty() { return true; }
    public int size() { return 0; }
    public String getString(String key) { return null; }
    public void putString(String key, String value) { }
    public Bundle() { }
}
'''

STUBS['android/os/HandlerThread'] = r'''package android.os;

/** 不真正启动线程；它的Looper由基准在每帧结算，等价于生产里独立线程上的回调队列。 */
public class HandlerThread extends Thread {
    private Looper looper;

    public HandlerThread(String name) { super(name); }
    public HandlerThread(String name, int priority) { super(name); }

    @Override public synchronized void start() { }
    @Override public void run() { }

    public Looper getLooper() {
        if (looper == null) looper = Looper.named(getName());
        return looper;
    }

    public boolean quit() { return true; }
    public boolean quitSafely() { return true; }
}
'''

STUBS['android/os/Build'] = r'''package android.os;

public final class Build {
    public static final String ID = "bench", DISPLAY = "bench", PRODUCT = "bench", DEVICE = "bench",
            BOARD = "bench", MANUFACTURER = "bench", BRAND = "bench", MODEL = "bench", BOOTLOADER = "bench",
            HARDWARE = "bench", FINGERPRINT = "bench", TAGS = "release", TYPE = "user", HOST = "bench";
    public static final String[] SUPPORTED_ABIS = {"arm64-v8a"};
    public static final String[] SUPPORTED_32_BIT_ABIS = {};
    public static final String[] SUPPORTED_64_BIT_ABIS = {"arm64-v8a"};

    public static class VERSION {
        public static int SDK_INT = 35;
        public static final String RELEASE = "15", CODENAME = "REL", SECURITY_PATCH = "2025-01-01";
        public static String RELEASE_OR_CODENAME = "15";
        private VERSION() { }
    }

    private Build() { }
}
'''

STUBS['android/os/CancellationSignal'] = r'''package android.os;

public final class CancellationSignal {
    public interface OnCancelListener { void onCancel(); }

    private boolean cancelled;
    private OnCancelListener listener;

    public void cancel() {
        cancelled = true;
        OnCancelListener current = listener;
        listener = null;
        if (current != null) current.onCancel();
    }

    public boolean isCanceled() { return cancelled; }

    public void setOnCancelListener(OnCancelListener value) {
        if (cancelled && value != null) value.onCancel();
        else listener = value;
    }

    public void throwIfCanceled() { }
}
'''

STUBS['android/os/ParcelFileDescriptor'] = r'''package android.os;

import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

/** 由真实本地只读文件支撑的描述符；Bridge 与 VoiceEnvelope 只用到偏移、长度和 stat 大小。 */
public final class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY = 0x10000000, MODE_WRITE_ONLY = 0x20000000, MODE_READ_WRITE = 0x30000000;
    private static final Map<FileDescriptor, ParcelFileDescriptor> OPEN = new IdentityHashMap<FileDescriptor, ParcelFileDescriptor>();
    private final FileDescriptor descriptor;
    private final long size;
    private final Path source;
    private Closeable owner;

    private ParcelFileDescriptor(FileDescriptor descriptor, long size, Path source) {
        this.descriptor = descriptor; this.size = size; this.source = source;
        synchronized (OPEN) { OPEN.put(descriptor, this); }
    }

    public FileDescriptor getFileDescriptor() { return descriptor; }
    public long getStatSize() { return size; }
    public Path source() { return source; }

    public static ParcelFileDescriptor of(FileDescriptor descriptor) {
        synchronized (OPEN) { return OPEN.get(descriptor); }
    }

    public static ParcelFileDescriptor open(File file, int mode) throws FileNotFoundException {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            ParcelFileDescriptor pfd = new ParcelFileDescriptor(in.getFD(), file.length(), file.toPath());
            pfd.owner = in;
            return pfd;
        } catch (IOException e) { throw new FileNotFoundException(file.toString()); }
    }

    @Override public void close() throws IOException {
        synchronized (OPEN) { OPEN.remove(descriptor); }
        if (owner != null) { owner.close(); owner = null; }
    }
}
'''

STUBS['android/content/SharedPreferences'] = r'''package android.content;

import java.util.Map;
import java.util.Set;

public interface SharedPreferences {
    interface Editor {
        Editor putString(String key, String value);
        Editor putInt(String key, int value);
        Editor putLong(String key, long value);
        Editor putBoolean(String key, boolean value);
        Editor remove(String key);
        Editor clear();
        boolean commit();
        void apply();
    }
    Map<String, ?> getAll();
    String getString(String key, String defValue);
    int getInt(String key, int defValue);
    long getLong(String key, long defValue);
    float getFloat(String key, float defValue);
    boolean getBoolean(String key, boolean defValue);
    boolean contains(String key);
    Editor edit();
}
'''

STUBS['android/content/Context'] = r'''package android.content;

import java.io.File;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 应用上下文替身：目录由基准会话指定，音频服务只有一个单例，广播注册只做登记。 */
public class Context {
    public static final String AUDIO_SERVICE = "audio";
    public static final int RECEIVER_NOT_EXPORTED = 4, MODE_PRIVATE = 0;
    private static final Set<BroadcastReceiver> REGISTERED =
            Collections.newSetFromMap(new IdentityHashMap<BroadcastReceiver, Boolean>());

    public Context() { }
    public Context getApplicationContext() { return this; }

    public Object getSystemService(String name) {
        if (AUDIO_SERVICE.equals(name)) {
            if (android.media.AudioManager.instance == null) android.media.AudioManager.instance = new android.media.AudioManager(true);
            return android.media.AudioManager.instance;
        }
        return null;
    }

    public File getFilesDir() { return bench.Hooks.filesDir; }
    public File getCacheDir() { return bench.Hooks.cacheDir; }
    public File getNoBackupFilesDir() { return bench.Hooks.filesDir; }
    public ContentResolver getContentResolver() { return ContentResolver.instance; }
    public android.content.res.Resources getResources() { return new android.content.res.Resources(); }
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) { REGISTERED.add(receiver); return null; }
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) { REGISTERED.add(receiver); return null; }

    public void unregisterReceiver(BroadcastReceiver receiver) {
        if (!REGISTERED.remove(receiver)) throw new IllegalArgumentException("Receiver not registered");
    }

    public void sendBroadcast(Intent intent) { }
    public void startActivity(Intent intent) { }
    public void startActivity(Intent intent, android.os.Bundle options) { }
    public void startForegroundService(Intent intent) { }
    public SharedPreferences getPreferences(int mode) { throw new UnsupportedOperationException("bench: preferences"); }
}
'''

STUBS['android/content/ContentResolver'] = r'''package android.content;

import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** content:// URI 一律回到基准的本地只读数据目录；打开次数与读取字节数计入 Hooks。 */
public class ContentResolver {
    public java.io.OutputStream openOutputStream(android.net.Uri uri,String mode) throws java.io.FileNotFoundException { throw new java.io.FileNotFoundException(); }
    public static ContentResolver instance = new ContentResolver();
    public static final int SIGNAL_ABORT = 1;
    /** 桌面没有可持久化的授权：基准直接把数据目录交给 TreeData 替身。 */
    public void takePersistableUriPermission(Uri uri, int modeFlags) { }
    public void releasePersistableUriPermission(Uri uri, int modeFlags) { }

    public InputStream openInputStream(Uri uri) throws FileNotFoundException {
        Path path = local(uri);
        bench.Hooks.opens++;
        try {
            bench.Hooks.openBytes += Files.size(path);
            return Files.newInputStream(path);
        } catch (IOException e) { throw new FileNotFoundException(uri.toString()); }
    }

    public AssetFileDescriptor openAssetFileDescriptor(Uri uri, String mode) throws FileNotFoundException {
        return openAssetFileDescriptor(uri, mode, null);
    }

    public AssetFileDescriptor openAssetFileDescriptor(Uri uri, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        Path path = local(uri);
        bench.Hooks.descriptors++;
        try {
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(path.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
            return new AssetFileDescriptor(pfd, 0L, Files.size(path));
        } catch (IOException e) { throw new FileNotFoundException(uri.toString()); }
    }

    public ParcelFileDescriptor openFileDescriptor(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(local(uri).toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    public ParcelFileDescriptor openFileDescriptor(Uri uri, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        return openFileDescriptor(uri, mode);
    }

    private static Path local(Uri uri) throws FileNotFoundException {
        Path path = bench.Hooks.files == null ? null : bench.Hooks.files.lookup(uri.toString());
        if (path == null) throw new FileNotFoundException(uri.toString());
        return path;
    }
}
'''

STUBS['android/content/res/AssetFileDescriptor'] = r'''package android.content.res;

import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

public class AssetFileDescriptor implements Closeable {
    public static final long UNKNOWN_LENGTH = -1;
    private final ParcelFileDescriptor pfd;
    private final long startOffset;
    private final long declaredLength;

    public AssetFileDescriptor(ParcelFileDescriptor pfd, long startOffset, long length) {
        this.pfd = pfd; this.startOffset = startOffset; this.declaredLength = length;
    }

    public ParcelFileDescriptor getParcelFileDescriptor() { return pfd; }
    public java.io.FileDescriptor getFileDescriptor() { return pfd.getFileDescriptor(); }
    public long getStartOffset() { return startOffset; }
    public long getDeclaredLength() { return declaredLength; }
    public long getLength() { return declaredLength != UNKNOWN_LENGTH ? declaredLength : pfd.getStatSize() - startOffset; }
    public InputStream createInputStream() throws IOException { return new FileInputStream(getFileDescriptor()); }
    @Override public void close() throws IOException { pfd.close(); }
    @Override public String toString() { return "AssetFileDescriptor"; }
}
'''

STUBS['android/content/res/Resources'] = r'''package android.content.res;

public class Resources {
    public static class Theme { }
    public int getIdentifier(String name,String type,String pkg) { return 0; }
    public android.graphics.drawable.Drawable getDrawable(int id,Theme theme) { return null; }
    public android.util.DisplayMetrics getDisplayMetrics() { return new android.util.DisplayMetrics(); }
    public float getDimension(int id) { return 0; }
    public int getDimensionPixelSize(int id) { return 0; }
    public int getDimensionPixelOffset(int id) { return 0; }
    public String getString(int id) { return ""; }
    public String getString(int id, Object... args) { return ""; }
    public AssetManager getAssets() { return new AssetManager(); }
}
'''

STUBS['android/content/res/AssetManager'] = r'''package android.content.res;

public final class AssetManager {
    public String[] list(String path) { return new String[0]; }
    public java.io.InputStream open(String fileName) throws java.io.IOException {
        throw new java.io.FileNotFoundException(fileName);
    }
}
'''

STUBS['android/content/BroadcastReceiver'] = r'''package android.content;

public abstract class BroadcastReceiver {
    public abstract void onReceive(Context context, Intent intent);
    public boolean isInitialStickyBroadcast() { return false; }
    public final void abortBroadcast() { }
    public final boolean isOrderedBroadcast() { return false; }
}
'''

STUBS['android/content/Intent'] = r'''package android.content;

public class Intent {
    public Intent addCategory(String name) { return this; }
    public static final String ACTION_OPEN_DOCUMENT_TREE = "android.intent.action.OPEN_DOCUMENT_TREE",
            ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT", ACTION_VIEW = "android.intent.action.VIEW",
            ACTION_MAIN = "android.intent.action.MAIN";
    public static final int FLAG_GRANT_READ_URI_PERMISSION = 0x00000001, FLAG_GRANT_WRITE_URI_PERMISSION = 0x00000002,
            FLAG_GRANT_PERSISTABLE_URI_PERMISSION = 0x00000040, FLAG_GRANT_PREFIX_URI_PERMISSION = 0x00000080,
            FLAG_ACTIVITY_NEW_TASK = 0x10000000;
    private String action;
    private android.net.Uri data;

    public Intent() { }
    public Intent(String action) { this.action = action; }
    public Intent(Context context, Class<?> type) { }
    public Intent(String action, android.net.Uri data) { this.action = action; this.data = data; }
    public Intent setAction(String value) { action = value; return this; }
    public String getAction() { return action; }
    public Intent setData(android.net.Uri value) { data = value; return this; }
    public android.net.Uri getData() { return data; }
    public Intent addFlags(int flags) { return this; }
    public Intent setFlags(int flags) { return this; }
    public int getFlags() { return 0; }
    public Intent setType(String type) { return this; }
    public Intent putExtra(String name, String value) { return this; }
    public Intent putExtra(String name, int value) { return this; }
    public Intent putExtras(Intent other) { return this; }
    public String getStringExtra(String name) { return null; }
    public int getIntExtra(String name, int fallback) { return fallback; }
    @Override public String toString() { return "Intent(" + action + ")"; }
}
'''

STUBS['android/content/IntentFilter'] = r'''package android.content;

public class IntentFilter {
    public IntentFilter() { }
    public IntentFilter(String action) { }
    public IntentFilter(String action, String dataType) { }
    public void addAction(String action) { }
    public void addDataType(String type) { }
    public void addCategory(String category) { }
    public boolean hasAction(String action) { return false; }
    public boolean matchAction(String action) { return false; }
    public int countActions() { return 0; }
}
'''

STUBS['android/app/Activity'] = r'''package android.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;

/** Activity 替身：基准直接构造 MainActivity 并用反射接线，不经 onCreate。 */
public class Activity extends Context {
    public String getPackageName() { return "org.higurashi.aplus.lab"; }
    public android.content.res.Resources.Theme getTheme() { return null; }
    public static final int RESULT_OK = -1, RESULT_CANCELED = 0, RESULT_FIRST_USER = 1;
    public static final int SCREEN_ORIENTATION_UNSPECIFIED = -1, SCREEN_ORIENTATION_LANDSCAPE = 0,
            SCREEN_ORIENTATION_SENSOR_LANDSCAPE = 6, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS = 1;

    public Activity() { }
    public boolean isFinishing() { return false; }
    public boolean isDestroyed() { return false; }
    public void onBackPressed() { }
    public void onWindowFocusChanged(boolean hasFocus) { }
    protected void onCreate(Bundle state) { }
    protected void onStart() { }
    protected void onRestart() { }
    protected void onResume() { }
    protected void onPause() { }
    protected void onStop() { }
    public void onTrimMemory(int level) { }
    protected void onDestroy() { }
    public void runOnUiThread(Runnable job) { new android.os.Handler(android.os.Looper.getMainLooper()).post(job); }
    public android.view.Window getWindow() { return new android.view.Window(); }
    public void setContentView(View view) { }
    public void setContentView(View view, android.view.ViewGroup.LayoutParams params) { }
    public void addContentView(View view, android.view.ViewGroup.LayoutParams params) { }
    public View findViewById(int id) { return null; }
    public void finish() { }
    public void recreate() { }
    public boolean hasWindowFocus() { return true; }
    public Intent getIntent() { return new Intent(); }
    public void setRequestedOrientation(int orientation) { }
    public int getRequestedOrientation() { return 0; }
    public SharedPreferences getPreferences(int mode) { throw new UnsupportedOperationException("bench: preferences"); }
    public void startActivityForResult(Intent intent, int code) { }
    public void startActivityForResult(Intent intent, int code, Bundle options) { }
    public void startActivity(Intent intent) { }
    public void startActivity(Intent intent, Bundle options) { }
    protected void onActivityResult(int requestCode, int resultCode, Intent data) { }
}
'''

STUBS['android/view/ViewGroup'] = r'''package android.view;

import android.content.Context;
import android.util.AttributeSet;

public class ViewGroup extends View {
    public static class LayoutParams {
        public int width = -1, height = -2;
        public LayoutParams() { }
        public LayoutParams(int width, int height) { this.width = width; this.height = height; }
    }
    public ViewGroup(Context context) { super(context); }
    public ViewGroup(Context context, AttributeSet attrs) { super(context); }
    public void addView(View child) { }
    public void addView(View child, LayoutParams params) { }
    public void removeView(View child) { }
    public void removeAllViews() { }
    public int getChildCount() { return 0; }
    public View getChildAt(int index) { return null; }
    public void setMotionEventSplittingEnabled(boolean split) { }
    public void requestLayout() { }
    public void bringToFront() { }
}
'''

STUBS['android/util/AttributeSet'] = r'''package android.util;

public interface AttributeSet {
    String getAttributeValue(String namespace, String name);
}
'''

STUBS['android/view/View'] = r'''package android.view;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;

/** View 替身：invalidate 只置脏位，由基准在每帧末尾按需调用 onDraw；动画回调进入按时间排序的队列。 */
public class View {
    public static final int SYSTEM_UI_FLAG_LOW_PROFILE = 1, SYSTEM_UI_FLAG_HIDE_NAVIGATION = 2,
            SYSTEM_UI_FLAG_FULLSCREEN = 4, SYSTEM_UI_FLAG_LAYOUT_STABLE = 0x100,
            SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION = 0x200, SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN = 0x400,
            SYSTEM_UI_FLAG_IMMERSIVE = 0x800, SYSTEM_UI_FLAG_IMMERSIVE_STICKY = 0x1000, SYSTEM_UI_FLAG_VISIBLE = 0;
    public static final int IMPORTANT_FOR_ACCESSIBILITY_AUTO = 0, IMPORTANT_FOR_ACCESSIBILITY_YES = 1,
            IMPORTANT_FOR_ACCESSIBILITY_NO = 2, IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS = 4;
    public static final int LAYER_TYPE_NONE = 0, LAYER_TYPE_SOFTWARE = 1, LAYER_TYPE_HARDWARE = 2;
    public static final int VISIBLE = 0, INVISIBLE = 4, GONE = 8, NO_ID = -1;
    private static final Looper ANIMATIONS = Looper.named("view-animations");
    protected final Context context;
    private final Handler handler = new Handler(ANIMATIONS);
    /** 基准计数：invalidate 次数、待绘制脏位；会话关闭后拒绝一切投递。 */
    public long invalidateCount;
    public boolean dirty, retired;

    public View(Context context) { this.context = context; }
    public Context getContext() { return context; }
    public Resources getResources() { return context.getResources(); }
    public int getWidth() { return bench.Hooks.stageWidth; }
    public int getHeight() { return bench.Hooks.stageHeight; }
    public int getMeasuredWidth() { return getWidth(); }
    public int getMeasuredHeight() { return getHeight(); }
    public Display getDisplay() { return null; }

    public void invalidate() { if (!retired) { dirty = true; invalidateCount++; } }
    public void postInvalidate() { invalidate(); }
    public void postInvalidate(int l, int t, int r, int b) { invalidate(); }
    public void postInvalidateOnAnimation() { invalidate(); }
    public boolean isDirty() { return dirty; }
    public void requestLayout() { }
    public void forceLayout() { }
    public boolean isLayoutRequested() { return false; }

    public boolean removeCallbacks(Runnable job) { if (retired) return false; handler.removeCallbacks(job); return true; }
    /** 下一次动画帧：到期时间恰好是一帧之后（真实 API 返回 void）。 */
    public void postOnAnimation(Runnable job) { if (!retired) handler.postDelayed(job, bench.Hooks.frameMs); }
    public boolean postOnAnimationDelayed(Runnable job, long delay) {
        if (retired) return false;
        return handler.postDelayed(job, bench.Hooks.frameMs + Math.max(0, delay));
    }
    public boolean postDelayed(Runnable job, long delay) { if (retired) return false; return handler.postDelayed(job, delay); }
    public boolean post(Runnable job) { if (retired) return false; return handler.post(job); }
    public boolean postAtTime(Runnable job, long time) { if (retired) return false; return handler.postAtTime(job, time); }

    public void setSystemUiVisibility(int flags) { }
    public int getSystemUiVisibility() { return 0; }
    public void setBackgroundColor(int color) { }
    public void setBackground(android.graphics.drawable.Drawable drawable) { }
    public void setOnClickListener(OnClickListener listener) { }
    protected void onAttachedToWindow() { }
    protected void onDetachedFromWindow() { }
    public void setBackgroundResource(int id) { }
    public void setImportantForAccessibility(int mode) { }
    public int getImportantForAccessibility() { return IMPORTANT_FOR_ACCESSIBILITY_AUTO; }
    public void setContentDescription(CharSequence description) { }
    public CharSequence getContentDescription() { return null; }
    /** 无障碍在桌面基准里不展开；Stage 覆写后只是调用 super。 */
    public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) { }
    public boolean performAccessibilityAction(int action, android.os.Bundle arguments) { return false; }
    public void setLayerType(int type, Paint paint) { }
    public int getLayerType() { return LAYER_TYPE_NONE; }
    public void setAlpha(float alpha) { }
    public float getAlpha() { return 1f; }
    public void setVisibility(int visibility) { }
    public int getVisibility() { return VISIBLE; }
    public void setEnabled(boolean enabled) { }
    public boolean isEnabled() { return true; }
    public void setClickable(boolean clickable) { }
    public void setFocusable(boolean focusable) { }
    public void setFocusableInTouchMode(boolean focusable) { }
    public boolean isFocusable() { return false; }
    public boolean requestFocus() { return false; }
    public void clearFocus() { }
    public boolean hasFocus() { return false; }
    public boolean hasWindowFocus() { return !retired; }
    public boolean isAttachedToWindow() { return !retired; }
    public boolean isPressed() { return false; }
    public void setPressed(boolean pressed) { }
    public void cancelLongPress() { }
    public ViewTreeObserver getViewTreeObserver() { return new ViewTreeObserver(); }
    public void setOnApplyWindowInsetsListener(OnApplyWindowInsetsListener listener) { }
    public WindowInsets requestApplyInsets() { return null; }
    public int getPaddingLeft() { return 0; }
    public int getPaddingTop() { return 0; }
    public int getPaddingRight() { return 0; }
    public int getPaddingBottom() { return 0; }
    public void setPadding(int l, int t, int r, int b) { }
    public Object getTag() { return null; }
    public void setTag(Object tag) { }
    public int getId() { return NO_ID; }
    public void setId(int id) { }
    public View getParent() { return null; }
    public void bringToFront() { }
    public boolean onTouchEvent(MotionEvent event) { return false; }
    public boolean onGenericMotionEvent(MotionEvent event) { return false; }
    public boolean dispatchTouchEvent(MotionEvent event) { return onTouchEvent(event); }
    public boolean dispatchGenericMotionEvent(MotionEvent event) { return onGenericMotionEvent(event); }
    protected void onSizeChanged(int w, int h, int oldw, int oldh) { }
    protected void onDraw(Canvas canvas) { }
    protected void onLayout(boolean changed, int l, int t, int r, int b) { }
    protected void onMeasure(int widthSpec, int heightSpec) { }
    public void layout(int l, int t, int r, int b) { }
    public void measure(int widthSpec, int heightSpec) { }
    public float getX() { return 0; }
    public float getY() { return 0; }
    public float getTranslationX() { return 0; }
    public float getTranslationY() { return 0; }
    public void setTranslationX(float x) { }
    public void setTranslationY(float y) { }
    public void setElevation(float elevation) { }
    public float getElevation() { return 0; }
    public boolean performClick() { return false; }
    public void playSoundEffect(int effect) { }
    public boolean isHardwareAccelerated() { return true; }
    public void setWillNotDraw(boolean willNotDraw) { }
    public boolean willNotDraw() { return false; }
    public void requestDisallowInterceptTouchEvent(boolean disallow) { }
    public boolean requestRectangleOnScreen(Rect rectangle) { return false; }
    public void getLocationOnScreen(int[] location) { location[0] = 0; location[1] = 0; }
    public void getLocationInWindow(int[] location) { location[0] = 0; location[1] = 0; }

    public interface OnTouchListener { boolean onTouch(View v, MotionEvent event); }
    public interface OnClickListener { void onClick(View v); }
    public interface OnGenericMotionListener { boolean onGenericMotion(View v, MotionEvent event); }
    public interface OnApplyWindowInsetsListener { WindowInsets onApplyWindowInsets(View v, WindowInsets insets); }
}
'''

STUBS['android/view/ViewTreeObserver'] = r'''package android.view;

public final class ViewTreeObserver {
    public interface OnPreDrawListener { boolean onPreDraw(); }
    public interface OnGlobalLayoutListener { void onGlobalLayout(); }
    public interface OnScrollChangedListener { void onScrollChanged(); }
    public boolean isAlive() { return true; }
    public void addOnPreDrawListener(OnPreDrawListener listener) { }
    public void removeOnPreDrawListener(OnPreDrawListener listener) { }
    public void addOnGlobalLayoutListener(OnGlobalLayoutListener listener) { }
    public void removeOnGlobalLayoutListener(OnGlobalLayoutListener listener) { }
}
'''

STUBS['android/view/Window'] = r'''package android.view;

public class Window {
    private WindowManager.LayoutParams attrs = new WindowManager.LayoutParams();
    public WindowManager.LayoutParams getAttributes() { return attrs; }
    public void setAttributes(WindowManager.LayoutParams value) { attrs=value; }
    public void setDecorFitsSystemWindows(boolean enabled) { }
    public static final int FEATURE_NO_TITLE = 1, FEATURE_ACTION_BAR = 8;
    public View getDecorView() { return new View(null); }
    public void addFlags(int flags) { }
    public void clearFlags(int flags) { }
    public void setFlags(int flags, int mask) { }
    public void setStatusBarColor(int color) { }
    public void setNavigationBarColor(int color) { }
}
'''

STUBS['android/view/WindowInsets'] = r'''package android.view;

public final class WindowInsets {
    public static final class Type {
        public static final int STATUS_BARS = 1, NAVIGATION_BARS = 2, CAPTION_BAR = 4, SYSTEM_GESTURES = 8,
                MANDATORY_SYSTEM_GESTURES = 16, TAPPABLE_ELEMENT = 32, DISPLAY_CUTOUT = 64;
        private Type() { }
        public static int statusBars() { return STATUS_BARS; }
        public static int navigationBars() { return NAVIGATION_BARS; }
        public static int systemBars() { return STATUS_BARS | NAVIGATION_BARS | CAPTION_BAR; }
        public static int systemGestures() { return SYSTEM_GESTURES; }
        public static int mandatorySystemGestures() { return MANDATORY_SYSTEM_GESTURES; }
        public static int displayCutout() { return DISPLAY_CUTOUT; }
        public static int tappableElement() { return TAPPABLE_ELEMENT; }
        public static int captionBar() { return CAPTION_BAR; }
    }
    public WindowInsets() { }
    public android.graphics.Insets getInsets(int typeMask) { return android.graphics.Insets.NONE; }
    public android.graphics.Insets getInsetsIgnoringVisibility(int typeMask) { return android.graphics.Insets.NONE; }
    public boolean isVisible(int typeMask) { return false; }
    public DisplayCutout getDisplayCutout() { return null; }
    public WindowInsets consumeSystemWindowInsets() { return this; }
    public WindowInsets consumeDisplayCutout() { return this; }
    public boolean isConsumed() { return false; }
}
'''

STUBS['android/view/DisplayCutout'] = r'''package android.view;

public final class DisplayCutout {
    public int getSafeInsetLeft() { return 0; }
    public int getSafeInsetTop() { return 0; }
    public int getSafeInsetRight() { return 0; }
    public int getSafeInsetBottom() { return 0; }
}
'''

STUBS['android/view/Display'] = r'''package android.view;

public final class Display {
    public static final int DEFAULT_DISPLAY = 0, STATE_ON = 1, ROTATION_0 = 0, ROTATION_90 = 1,
            ROTATION_180 = 2, ROTATION_270 = 3;
    public float getRefreshRate() { return 60f; }
    public int getDisplayId() { return DEFAULT_DISPLAY; }
    public int getState() { return STATE_ON; }
    public boolean isValid() { return true; }
    public int getRotation() { return ROTATION_0; }
}
'''

STUBS['android/view/MotionEvent'] = r'''package android.view;

public final class MotionEvent {
    public static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2, ACTION_CANCEL = 3, ACTION_OUTSIDE = 4,
            ACTION_POINTER_DOWN = 5, ACTION_POINTER_UP = 6, ACTION_HOVER_MOVE = 7, ACTION_SCROLL = 8,
            ACTION_HOVER_ENTER = 9, ACTION_HOVER_EXIT = 10, ACTION_BUTTON_PRESS = 11, ACTION_BUTTON_RELEASE = 12;
    public static final int BUTTON_PRIMARY = 1, BUTTON_SECONDARY = 2, BUTTON_TERTIARY = 4, BUTTON_BACK = 8,
            BUTTON_FORWARD = 16;
    public static final int AXIS_X = 0, AXIS_Y = 1, AXIS_PRESSURE = 2, AXIS_SIZE = 3, AXIS_TOUCH_MAJOR = 4,
            AXIS_TOUCH_MINOR = 5, AXIS_VSCROLL = 9, AXIS_HSCROLL = 10;
    public static final int TOOL_TYPE_FINGER = 1, TOOL_TYPE_MOUSE = 3;
    private final int action, index, id, count;
    private final float x, y;
    private final long time, downTime;

    public MotionEvent(int action, float x, float y, long time) { this(action, 0, x, y, time, 1, time); }

    public MotionEvent(int action, int index, float x, float y, long time, int id, long downTime) {
        this.action = action; this.index = index; this.x = x; this.y = y; this.time = time;
        this.id = id; this.count = 1; this.downTime = downTime;
    }

    public int getActionMasked() { return action; }
    public int getActionIndex() { return index; }
    public int getAction() { return action; }
    public int getPointerId(int index) { return id; }
    public int getPointerCount() { return count; }
    public int findPointerIndex(int id) { return id == this.id ? 0 : -1; }
    public float getX(int index) { return x; }
    public float getY(int index) { return y; }
    public float getX() { return x; }
    public float getY() { return y; }
    public float getRawX() { return x; }
    public float getRawY() { return y; }
    public long getEventTime() { return time; }
    public long getDownTime() { return downTime; }
    public int getActionButton() {
        return action == ACTION_BUTTON_PRESS || action == ACTION_BUTTON_RELEASE ? BUTTON_SECONDARY : 0;
    }
    public int getButtonState() { return 0; }
    public int getMetaState() { return 0; }
    public int getFlags() { return 0; }
    public int getSource() { return 0x1002; }
    public int getDeviceId() { return 0; }
    public int getToolType(int index) { return TOOL_TYPE_FINGER; }
    public float getAxisValue(int axis) { return axis == AXIS_VSCROLL ? -1f : 0f; }
    public float getPressure(int index) { return 1f; }
    public float getSize(int index) { return 1f; }
    public void offsetLocation(float x, float y) { }
    public void recycle() { }
    @Override public String toString() { return "MotionEvent(" + action + ")"; }
}
'''

STUBS['android/util/DisplayMetrics'] = r'''package android.util;

public class DisplayMetrics {
    public static final int DENSITY_DEFAULT = 160, DENSITY_MEDIUM = 160, DENSITY_HIGH = 240, DENSITY_XHIGH = 320,
            DENSITY_XXHIGH = 480, DENSITY_XXXHIGH = 640;
    public float density = bench.Hooks.density;
    public int densityDpi = (int) (bench.Hooks.density * 160);
    public int widthPixels = bench.Hooks.stageWidth, heightPixels = bench.Hooks.stageHeight;
    public float scaledDensity = bench.Hooks.density, xdpi = 420f, ydpi = 420f;
    public DisplayMetrics() { }
}
'''

STUBS['android/util/Log'] = r'''package android.util;

/** 生产自测日志只留最近若干条供失败归因，不输出。 */
public final class Log {
    public static final int VERBOSE = 2, DEBUG = 3, INFO = 4, WARN = 5, ERROR = 6, ASSERT = 7;
    public static long lines;
    private Log() { }

    private static int record(int level, String tag, String message, Throwable error) {
        lines++;
        if (bench.Hooks.logs.size() < 400)
            bench.Hooks.logs.add(tag + "/" + level + ": " + message + (error == null ? "" : " " + error));
        return 0;
    }

    public static int v(String tag, String msg) { return record(VERBOSE, tag, msg, null); }
    public static int v(String tag, String msg, Throwable tr) { return record(VERBOSE, tag, msg, tr); }
    public static int d(String tag, String msg) { return record(DEBUG, tag, msg, null); }
    public static int d(String tag, String msg, Throwable tr) { return record(DEBUG, tag, msg, tr); }
    public static int i(String tag, String msg) { return record(INFO, tag, msg, null); }
    public static int i(String tag, String msg, Throwable tr) { return record(INFO, tag, msg, tr); }
    public static int w(String tag, String msg) { return record(WARN, tag, msg, null); }
    public static int w(String tag, String msg, Throwable tr) { return record(WARN, tag, msg, tr); }
    public static int w(String tag, Throwable tr) { return record(WARN, tag, "", tr); }
    public static int e(String tag, String msg) { return record(ERROR, tag, msg, null); }
    public static int e(String tag, String msg, Throwable tr) { return record(ERROR, tag, msg, tr); }
    public static int wtf(String tag, String msg) { return record(ASSERT, tag, msg, null); }
    public static int wtf(String tag, Throwable tr) { return record(ASSERT, tag, "", tr); }
    public static String getStackTraceString(Throwable tr) {
        java.io.StringWriter out = new java.io.StringWriter();
        if (tr != null) tr.printStackTrace(new java.io.PrintWriter(out));
        return out.toString();
    }
    public static boolean isLoggable(String tag, int level) { return false; }
}
'''

STUBS['android/util/LruCache'] = r'''package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** 与 Android 同语义的 LRU：访问序链表、sizeOf 预算、淘汰回调。 */
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map;
    private int size;
    private int maxSize;
    private int putCount, createCount, evictionCount, hitCount, missCount;

    public LruCache(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize <= 0");
        this.maxSize = maxSize;
        map = new LinkedHashMap<K, V>(0, 0.75f, true);
    }

    protected int sizeOf(K key, V value) { return 1; }
    protected V create(K key) { return null; }
    protected void entryRemoved(boolean evicted, K key, V oldValue, V newValue) { }

    private int safeSizeOf(K key, V value) {
        int result = sizeOf(key, value);
        if (result < 0) throw new IllegalStateException("Negative size: " + key + "=" + value);
        return result;
    }

    public final V get(K key) {
        V mapValue = map.get(key);
        if (mapValue != null) { hitCount++; return mapValue; }
        missCount++;
        V createdValue = create(key);
        if (createdValue == null) return null;
        createCount++;
        mapValue = map.put(key, createdValue);
        if (mapValue != null) { map.put(key, mapValue); return mapValue; }
        size += safeSizeOf(key, createdValue);
        trimToSize(maxSize);
        return createdValue;
    }

    public final V put(K key, V value) {
        if (value == null) throw new NullPointerException("key == null || value == null");
        V previous;
        synchronized (this) {
            previous = map.put(key, value);
            if (previous != null) size -= safeSizeOf(key, previous); else putCount++;
            size += safeSizeOf(key, value);
        }
        if (previous != null) entryRemoved(false, key, previous, value);
        trimToSize(maxSize);
        return previous;
    }

    public final V remove(K key) {
        V previous;
        synchronized (this) {
            previous = map.remove(key);
            if (previous != null) size -= safeSizeOf(key, previous);
        }
        if (previous != null) entryRemoved(false, key, previous, null);
        return previous;
    }

    public void resize(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize <= 0");
        synchronized (this) { this.maxSize = maxSize; }
        trimToSize(maxSize);
    }

    private void trimToSize(int max) {
        for (;;) {
            K key;
            V value;
            synchronized (this) {
                if (size <= max || map.isEmpty()) return;
                Map.Entry<K, V> toEvict = map.entrySet().iterator().next();
                key = toEvict.getKey();
                value = toEvict.getValue();
                map.remove(key);
                size -= safeSizeOf(key, value);
                evictionCount++;
            }
            entryRemoved(true, key, value, null);
        }
    }

    public final void evictAll() {
        trimToSize(-1);
        synchronized (this) { size = 0; }
    }

    public final synchronized int size() { return size; }
    public final synchronized int maxSize() { return maxSize; }
    public final synchronized int hitCount() { return hitCount; }
    public final synchronized int missCount() { return missCount; }
    public final synchronized int putCount() { return putCount; }
    public final synchronized int evictionCount() { return evictionCount; }
    public final synchronized int createCount() { return createCount; }
    public final synchronized Map<K, V> snapshot() { return new LinkedHashMap<K, V>(map); }
}
'''

STUBS['android/widget/Toast'] = r'''package android.widget;

/** 生产在帧里弹出的提示只计数，不显示。 */
public class Toast {
    public static final int LENGTH_SHORT = 0, LENGTH_LONG = 1;
    private Toast() { }
    public static Toast makeText(android.content.Context context, CharSequence text, int duration) {
        bench.Hooks.toasts++;
        if (text != null && bench.Hooks.logs.size() < 400) bench.Hooks.logs.add("Toast: " + text);
        return new Toast();
    }
    public void show() { }
    public void cancel() { }
    public void setGravity(int gravity, int x, int y) { }
    public void setDuration(int duration) { }
    public int getDuration() { return LENGTH_SHORT; }
    public void setText(CharSequence text) { }
}
'''

STUBS['android/net/Uri'] = r'''package android.net;

import java.util.Locale;

public class Uri implements Comparable<Uri> {
    public static final Uri EMPTY = new Uri("");
    private final String text;
    private final String scheme;

    private Uri(String text) {
        this.text = text;
        int colon = text.indexOf(':');
        scheme = colon > 0 ? text.substring(0, colon).toLowerCase(Locale.ROOT) : null;
    }

    public static Uri parse(String uriString) { return new Uri(uriString); }
    public String getScheme() { return scheme; }
    public String getAuthority() { return null; }
    public String getPath() { return null; }
    public String getQuery() { return null; }
    public String getFragment() { return null; }
    public String getLastPathSegment() { return null; }
    public String getQueryParameter(String key) { return null; }
    public boolean isAbsolute() { return scheme != null; }
    public boolean isRelative() { return scheme == null; }
    public Uri buildUpon() { return this; }
    @Override public String toString() { return text; }
    @Override public boolean equals(Object other) { return other instanceof Uri && ((Uri) other).text.equals(text); }
    @Override public int hashCode() { return text.hashCode(); }
    public int compareTo(Uri other) { return text.compareTo(other.text); }
}
'''

STUBS['android/graphics/Bitmap'] = r'''package android.graphics;

import android.util.DisplayMetrics;

/** 位图替身只保留尺寸与分配量；像素不保留（计数画布不读像素）。 */
public final class Bitmap {
    public enum CompressFormat { PNG, WEBP_LOSSY, WEBP_LOSSLESS, JPEG }
    public boolean compress(CompressFormat format,int quality,java.io.OutputStream output) { return false; }
    public enum Config { ALPHA_8, RGB_565, ARGB_4444, ARGB_8888, RGBA_F16, HARDWARE }
    public enum Scale { CROP_TO_RECT, FIT_XY, INSIDE, CENTER, CENTER_CROP, CENTER_INSIDE }
    public static long created, allocationBytes, recycledCount;
    public final int width, height;
    private final Config config;
    private boolean recycled;

    private Bitmap(int width, int height, Config config) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("width and height must be > 0");
        this.width = width; this.height = height; this.config = config;
        created++;
        allocationBytes += (long) width * height * bytesPerPixel(config);
    }

    private static int bytesPerPixel(Config config) {
        switch (config) {
            case ALPHA_8: return 1;
            case RGB_565: case ARGB_4444: return 2;
            default: return 4;
        }
    }

    public static Bitmap createBitmap(int[] colors, int width, int height, Config config) {
        return new Bitmap(width, height, config == null ? Config.ARGB_8888 : config);
    }
    public static Bitmap createBitmap(int width, int height, Config config) { return new Bitmap(width, height, config); }
    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height) {
        return new Bitmap(width, height, source.config);
    }
    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height, Matrix matrix, boolean filter) {
        return new Bitmap(width, height, source.config);
    }
    public static Bitmap createBitmap(DisplayMetrics display, int[] colors, int width, int height, Config config) {
        return createBitmap(colors, width, height, config);
    }
    public static Bitmap createScaledBitmap(Bitmap source, int width, int height, boolean filter) {
        return new Bitmap(width, height, source.config);
    }
    public static Bitmap createBitmap(Bitmap source) { return new Bitmap(source.width, source.height, source.config); }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getAllocationByteCount() { return width * height * bytesPerPixel(config); }
    public int getByteCount() { return getAllocationByteCount(); }
    public int getRowBytes() { return width * bytesPerPixel(config); }
    public Config getConfig() { return config; }
    public boolean hasAlpha() { return config != Config.RGB_565; }
    public void setHasAlpha(boolean hasAlpha) { }
    public void prepareToDraw() { }
    public void recycle() { recycled = true; recycledCount++; }
    public boolean isRecycled() { return recycled; }
    public Bitmap copy(Config config, boolean isMutable) { return new Bitmap(width, height, config); }
    public void setDensity(int density) { }
    public int getScaledWidth(DisplayMetrics metrics) { return width; }
    public int getScaledHeight(DisplayMetrics metrics) { return height; }
    public boolean isPremultiplied() { return true; }
    public void setPremultiplied(boolean premultiplied) { }
}
'''

STUBS['android/graphics/BitmapFactory'] = r'''package android.graphics;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/** 解码替身：realDecode 时由桌面 ImageIO 真正解码像素后丢弃（只留尺寸），否则只读文件头。 */
public final class BitmapFactory {
    public static Bitmap decodeFile(String path) {
        try (java.io.InputStream input = new java.io.FileInputStream(path)) { return decodeStream(input); }
        catch (IOException e) { return null; }
    }
    public static final class Options {
        public Bitmap.Config inPreferredConfig;
        public boolean inJustDecodeBounds, inMutable, inPurgeable, inInputShareable, inPreferQualityOverSpeed, inScaled;
        public int inSampleSize, inDensity, inTargetDensity, outWidth, outHeight;
        public String outMimeType;
    }
    public static long decodes, headerOnly, failures;

    private BitmapFactory() { }

    public static Bitmap decodeStream(InputStream in) { return decodeStream(in, null, null); }

    public static Bitmap decodeStream(InputStream in, Rect outPadding, Options opts) {
        if (in == null) return null;
        decodes++;
        bench.Hooks.decodeCount++;
        long start = System.nanoTime();
        try {
            InputStream buffered = in.markSupported() ? in : new BufferedInputStream(in, 1 << 16);
            int width, height;
            if (bench.Hooks.realDecode && !(opts != null && opts.inJustDecodeBounds)) {
                BufferedImage image = ImageIO.read(buffered);
                if (image == null) { failures++; return null; }
                width = image.getWidth();
                height = image.getHeight();
                image.flush();
            } else {
                headerOnly++;
                ImageInputStream stream = ImageIO.createImageInputStream(buffered);
                if (stream == null) { failures++; return null; }
                try {
                    Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
                    if (!readers.hasNext()) { failures++; return null; }
                    ImageReader reader = readers.next();
                    try {
                        reader.setInput(stream, true, true);
                        width = reader.getWidth(0);
                        height = reader.getHeight(0);
                    } finally { reader.dispose(); }
                } finally { stream.close(); }
            }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (IOException | RuntimeException e) {
            failures++;
            return null;
        } finally {
            bench.Hooks.decodeNanos += System.nanoTime() - start;
            try { in.close(); } catch (IOException ignored) { }
        }
    }
}
'''

STUBS['android/graphics/Rect'] = r'''package android.graphics;

public final class Rect {
    public int left, top, right, bottom;

    public Rect() { }
    public Rect(int left, int top, int right, int bottom) { set(left, top, right, bottom); }
    public Rect(Rect r) { set(r); }
    public void set(int left, int top, int right, int bottom) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
    }
    public void set(Rect r) { left = r.left; top = r.top; right = r.right; bottom = r.bottom; }
    public void setEmpty() { left = top = right = bottom = 0; }
    public boolean isEmpty() { return left >= right || top >= bottom; }
    public int width() { return right - left; }
    public int height() { return bottom - top; }
    public int centerX() { return (left + right) >> 1; }
    public int centerY() { return (top + bottom) >> 1; }
    public boolean contains(int x, int y) { return x >= left && x < right && y >= top && y < bottom; }
    public void offset(int dx, int dy) { left += dx; top += dy; right += dx; bottom += dy; }
    public void inset(int dx, int dy) { left += dx; top += dy; right -= dx; bottom -= dy; }
    public void union(int l, int t, int r, int b) {
        if (isEmpty()) { left = l; top = t; right = r; bottom = b; return; }
        if (l < left) left = l;
        if (t < top) top = t;
        if (r > right) right = r;
        if (b > bottom) bottom = b;
    }
    public boolean intersects(int l, int t, int r, int b) { return this.left < r && t < this.bottom && l < this.right && this.top < b; }
    public boolean intersect(int l, int t, int r, int b) {
        int nl = Math.max(left, l), nt = Math.max(top, t), nr = Math.min(right, r), nb = Math.min(bottom, b);
        if (nl >= nr || nt >= nb) return false;
        left = nl; top = nt; right = nr; bottom = nb;
        return true;
    }
    @Override public String toString() { return "Rect(" + left + ", " + top + " - " + right + ", " + bottom + ")"; }
}
'''

STUBS['android/graphics/RectF'] = r'''package android.graphics;

public class RectF {
    public float left, top, right, bottom;

    public RectF() { }
    public RectF(float left, float top, float right, float bottom) { set(left, top, right, bottom); }
    public RectF(RectF r) { set(r); }
    public RectF(Rect r) { set(r); }
    public void set(float left, float top, float right, float bottom) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
    }
    public void set(RectF src) { left = src.left; top = src.top; right = src.right; bottom = src.bottom; }
    public void set(Rect src) { left = src.left; top = src.top; right = src.right; bottom = src.bottom; }
    public void setEmpty() { left = top = right = bottom = 0; }
    public boolean isEmpty() { return left >= right || top >= bottom; }
    public float width() { return right - left; }
    public float height() { return bottom - top; }
    public float centerX() { return (left + right) * .5f; }
    public float centerY() { return (top + bottom) * .5f; }
    public boolean contains(float x, float y) { return x >= left && x < right && y >= top && y < bottom; }
    public void offset(float dx, float dy) { left += dx; top += dy; right += dx; bottom += dy; }
    public void inset(float dx, float dy) { left += dx; top += dy; right -= dx; bottom -= dy; }
    public void union(float l, float t, float r, float b) {
        if (isEmpty()) { left = l; top = t; right = r; bottom = b; return; }
        if (l < left) left = l;
        if (t < top) top = t;
        if (r > right) right = r;
        if (b > bottom) bottom = b;
    }
    public boolean intersects(float l, float t, float r, float b) {
        return this.left < r && t < this.bottom && l < this.right && this.top < b;
    }
    public void sort() {
        if (left > right) { float t = left; left = right; right = t; }
        if (top > bottom) { float t = top; top = bottom; bottom = t; }
    }
    @Override public String toString() { return "RectF(" + left + ", " + top + " - " + right + ", " + bottom + ")"; }
}
'''

STUBS['android/graphics/Point'] = r'''package android.graphics;

public final class Point {
    public int x, y;
    public Point() { }
    public Point(int x, int y) { this.x = x; this.y = y; }
    public void set(int x, int y) { this.x = x; this.y = y; }
}
'''

STUBS['android/graphics/Insets'] = r'''package android.graphics;

public final class Insets {
    public static final Insets NONE = new Insets(0, 0, 0, 0);
    public final int left, top, right, bottom;
    private Insets(int left, int top, int right, int bottom) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
    }
    public static Insets of(int left, int top, int right, int bottom) { return new Insets(left, top, right, bottom); }
}
'''

STUBS['android/graphics/Color'] = r'''package android.graphics;

public final class Color {
    public static final int BLACK = 0xFF000000, DKGRAY = 0xFF444444, GRAY = 0xFF888888, LTGRAY = 0xFFCCCCCC,
            WHITE = 0xFFFFFFFF, RED = 0xFFFF0000, GREEN = 0xFF00FF00, BLUE = 0xFF0000FF, YELLOW = 0xFFFFFF00,
            CYAN = 0xFF00FFFF, MAGENTA = 0xFFFF00FF, TRANSPARENT = 0;
    private Color() { }
    public static int argb(int alpha, int red, int green, int blue) {
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }
    public static int rgb(int red, int green, int blue) { return argb(255, red, green, blue); }
    public static int alpha(int color) { return (color >>> 24) & 0xFF; }
    public static int red(int color) { return (color >> 16) & 0xFF; }
    public static int green(int color) { return (color >> 8) & 0xFF; }
    public static int blue(int color) { return color & 0xFF; }
    public static int parseColor(String colorString) { return 0xFF000000; }
}
'''

STUBS['android/graphics/ColorMatrix'] = r'''package android.graphics;

public class ColorMatrix {
    private final float[] m = new float[20];

    public ColorMatrix() { reset(); }
    public ColorMatrix(float[] src) { System.arraycopy(src, 0, m, 0, 20); }
    public void set(float[] src) { System.arraycopy(src, 0, m, 0, 20); }
    public float[] getArray() { return m; }
    public void reset() {
        java.util.Arrays.fill(m, 0);
        m[0] = m[6] = m[12] = m[18] = 1;
    }
    public void set(ColorMatrix src) { System.arraycopy(src.m, 0, m, 0, 20); }
    public void setScale(float rScale, float gScale, float bScale, float aScale) {
        java.util.Arrays.fill(m, 0);
        m[0] = rScale; m[6] = gScale; m[12] = bScale; m[18] = aScale;
    }
    public void setRotate(int axis, float degrees) {
        reset();
        double radians = degrees * Math.PI / 180;
        float cosine = (float) Math.cos(radians), sine = (float) Math.sin(radians);
        switch (axis) {
            case 0: m[6] = cosine; m[7] = sine; m[11] = -sine; m[12] = cosine; break;
            case 1: m[0] = cosine; m[1] = sine; m[10] = sine; m[12] = cosine; break;
            case 2: m[0] = cosine; m[5] = -sine; m[6] = sine; m[11] = cosine; break;
            default: break;
        }
    }
    public void setConcat(ColorMatrix a, ColorMatrix b) {
        float[] tmp = new float[20];
        float[] bm = b.m;
        for (int j = 0; j < 4; j++) {
            for (int i = 0; i < 5; i++) {
                tmp[j * 5 + i] = bm[j * 5] * a.m[i] + bm[j * 5 + 1] * a.m[5 + i] + bm[j * 5 + 2] * a.m[10 + i]
                        + bm[j * 5 + 3] * a.m[15 + i] + (i == 4 ? bm[j * 5 + 4] : 0);
            }
        }
        System.arraycopy(tmp, 0, m, 0, 20);
    }
    public void preConcat(ColorMatrix other) { setConcat(this, other); }
    public void postConcat(ColorMatrix other) { setConcat(other, this); }
    public void setSaturation(float sat) {
        reset();
        float invSat = 1 - sat;
        float r = 0.213f * invSat, g = 0.715f * invSat, b = 0.072f * invSat;
        m[0] = r + sat; m[1] = g; m[2] = b;
        m[5] = r; m[6] = g + sat; m[7] = b;
        m[10] = r; m[11] = g; m[12] = b + sat;
    }
}
'''

STUBS['android/graphics/ColorFilter'] = r'''package android.graphics;

public class ColorFilter {
}
'''

STUBS['android/graphics/ColorMatrixColorFilter'] = r'''package android.graphics;

public class ColorMatrixColorFilter extends ColorFilter {
    public static long created;
    public ColorMatrixColorFilter(ColorMatrix matrix) { this(matrix.getArray()); }
    public ColorMatrixColorFilter(float[] array) { created++; }
}
'''

STUBS['android/graphics/PorterDuffColorFilter'] = r'''package android.graphics;

public class PorterDuffColorFilter extends ColorFilter {
    public PorterDuffColorFilter(int color, PorterDuff.Mode mode) { }
}
'''

STUBS['android/graphics/PorterDuff'] = r'''package android.graphics;

public final class PorterDuff {
    private PorterDuff() { }
    public enum Mode {
        CLEAR(0), SRC(1), DST(2), SRC_OVER(3), DST_OVER(4), SRC_IN(5), DST_IN(6), SRC_OUT(7), DST_OUT(8),
        SRC_ATOP(9), DST_ATOP(10), XOR(11), DARKEN(16), LIGHTEN(17), MULTIPLY(18), SCREEN(19), ADD(20), OVERLAY(23);
        final int nativeInt;
        Mode(int nativeInt) { this.nativeInt = nativeInt; }
    }
}
'''

STUBS['android/graphics/Xfermode'] = r'''package android.graphics;

public class Xfermode {
}
'''

STUBS['android/graphics/PorterDuffXfermode'] = r'''package android.graphics;

public class PorterDuffXfermode extends Xfermode {
    public static long created;
    public PorterDuffXfermode(PorterDuff.Mode mode) { created++; }
}
'''

STUBS['android/graphics/Path'] = r'''package android.graphics;

public class Path {
    public enum Direction { CW, CCW }
    public enum FillType { WINDING, EVEN_ODD, INVERSE_WINDING, INVERSE_EVEN_ODD }
    public static long operations;
    public Path() { }
    public Path(Path src) { }
    public void reset() { }
    public void rewind() { }
    public void close() { operations++; }
    public boolean isEmpty() { return true; }
    public void moveTo(float x, float y) { operations++; }
    public void lineTo(float x, float y) { operations++; }
    public void rLineTo(float dx, float dy) { operations++; }
    public void quadTo(float x1, float y1, float x2, float y2) { operations++; }
    public void cubicTo(float x1, float y1, float x2, float y2, float x3, float y3) { operations++; }
    public void arcTo(RectF oval, float startAngle, float sweepAngle) { operations++; }
    public void arcTo(RectF oval, float startAngle, float sweepAngle, boolean forceMoveTo) { operations++; }
    public void addRect(RectF rect, Direction dir) { operations++; }
    public void addRect(float left, float top, float right, float bottom, Direction dir) { operations++; }
    public void addOval(RectF oval, Direction dir) { operations++; }
    public void addCircle(float x, float y, float radius, Direction dir) { operations++; }
    public void addArc(RectF oval, float startAngle, float sweepAngle) { operations++; }
    public void addRoundRect(RectF rect, float rx, float ry, Direction dir) { operations++; }
    public void addPath(Path src) { operations++; }
    public void addPath(Path src, float dx, float dy) { operations++; }
    public void addPath(Path src, Matrix matrix) { operations++; }
    public void offset(float dx, float dy) { }
    public void set(Path src) { }
    public void setLastPoint(float dx, float dy) { }
    public void transform(Matrix matrix) { }
    public void computeBounds(RectF out, boolean exact) { out.setEmpty(); }
    public FillType getFillType() { return FillType.WINDING; }
    public void setFillType(FillType type) { }
}
'''

STUBS['android/graphics/Matrix'] = r'''package android.graphics;

public class Matrix {
    public Matrix() { }
    public Matrix(Matrix src) { }
    public void reset() { }
    public void set(Matrix src) { }
    public boolean setConcat(Matrix a, Matrix b) { return true; }
    public boolean preConcat(Matrix other) { return true; }
    public boolean postConcat(Matrix other) { return true; }
    public void setTranslate(float dx, float dy) { }
    public void setScale(float sx, float sy) { }
    public void setRotate(float degrees) { }
    public boolean preTranslate(float dx, float dy) { return true; }
    public boolean postTranslate(float dx, float dy) { return true; }
    public boolean preScale(float sx, float sy) { return true; }
    public boolean postScale(float sx, float sy) { return true; }
    public boolean preRotate(float degrees) { return true; }
    public boolean postRotate(float degrees) { return true; }
    public boolean mapRect(RectF dst) { return true; }
    public boolean mapRect(RectF dst, RectF src) { dst.set(src); return true; }
    public void mapPoints(float[] pts) { }
    public boolean getValues(float[] values) { return true; }
    public boolean invert(Matrix inverse) { return true; }
    public boolean isIdentity() { return true; }
}
'''

STUBS['android/graphics/Typeface'] = r'''package android.graphics;

public class Typeface {
    public static final int NORMAL = 0, BOLD = 1, ITALIC = 2, BOLD_ITALIC = 3;
    public static final Typeface DEFAULT = new Typeface(), DEFAULT_BOLD = new Typeface(), SANS_SERIF = new Typeface(),
            SERIF = new Typeface(), MONOSPACE = new Typeface();
    private Typeface() { }
    public static Typeface create(String familyName, int style) { return DEFAULT; }
    public static Typeface create(Typeface family, int style) { return family; }
    public static Typeface defaultFromStyle(int style) { return DEFAULT; }
    public int getStyle() { return NORMAL; }
    public final boolean isBold() { return false; }
    public final boolean isItalic() { return false; }
}
'''

STUBS['android/animation/Animator'] = r'''package android.animation;
public class Animator {
    public interface AnimatorListener { void onAnimationStart(Animator a); void onAnimationEnd(Animator a); void onAnimationCancel(Animator a); void onAnimationRepeat(Animator a); }
    public void addListener(AnimatorListener listener) { }
    public Animator setDuration(long duration) { return this; }
    public void cancel() { }
    public void start() { }
}'''
STUBS['android/animation/AnimatorListenerAdapter'] = r'''package android.animation;
public class AnimatorListenerAdapter implements Animator.AnimatorListener {
    public void onAnimationStart(Animator a) { }
    public void onAnimationEnd(Animator a) { }
    public void onAnimationCancel(Animator a) { }
    public void onAnimationRepeat(Animator a) { }
}'''
STUBS['android/animation/ValueAnimator'] = r'''package android.animation;
public class ValueAnimator extends Animator {
    public interface AnimatorUpdateListener { void onAnimationUpdate(ValueAnimator a); }
    private float value;
    public static ValueAnimator ofFloat(float... values) { ValueAnimator a=new ValueAnimator(); a.value=values.length==0?0:values[values.length-1]; return a; }
    public Object getAnimatedValue() { return value; }
    public ValueAnimator setDuration(long duration) { return this; }
    public void setInterpolator(android.animation.TimeInterpolator i) { }
    public void addUpdateListener(AnimatorUpdateListener l) { }
}'''
STUBS['android/animation/TimeInterpolator'] = r'''package android.animation;
public interface TimeInterpolator { float getInterpolation(float input); }'''
STUBS['android/view/animation/DecelerateInterpolator'] = r'''package android.view.animation;
public class DecelerateInterpolator implements android.animation.TimeInterpolator {
    public float getInterpolation(float input) { return input; }
}'''

STUBS['android/graphics/Canvas'] = r'''package android.graphics;

/** 计数画布：记录绘制调用的种类与次数、请求的位图填充面积，并跟踪平移、缩放与裁剪矩形（不含旋转）。 */
public class Canvas {
    public static final int DRAW_COLOR = 0, SAVE = 1, SAVE_LAYER = 2, RESTORE = 3, RESTORE_TO_COUNT = 4,
            TRANSLATE = 5, SCALE = 6, ROTATE = 7, CLIP_RECT = 8, CLIP_PATH = 9, DRAW_BITMAP = 10, DRAW_RECT = 11,
            DRAW_LINE = 12, DRAW_TEXT = 13, DRAW_PATH = 14, DRAW_ARC = 15, DRAW_OVAL = 16, DRAW_CIRCLE = 17,
            DRAW_ROUND_RECT = 18, DRAW_POINT = 19, CONCAT = 20, SKEW = 21, CLIP_OUT = 22, KINDS = 23;
    public static final String[] NAMES = {
        "drawColor", "save", "saveLayer", "restore", "restoreToCount", "translate", "scale", "rotate", "clipRect",
        "clipPath", "drawBitmap", "drawRect", "drawLine", "drawText", "drawPath", "drawArc", "drawOval", "drawCircle",
        "drawRoundRect", "drawPoint", "concat", "skew", "clipOut"};
    /** 本画布自 reset() 以来的调用总数、位图绘制次数与请求填充面积（逻辑像素²）、文本字符数。 */
    public long total, blitCount, blitArea, textChars;
    private final int[] counts = new int[KINDS];
    private float tx, ty, sx = 1, sy = 1;
    private float[] clip;
    private final java.util.ArrayList<float[]> stack = new java.util.ArrayList<float[]>();

    public Canvas() { }
    public Canvas(Bitmap bitmap) { }
    public int[] counts() { return counts; }
    private void count(int kind) { counts[kind]++; total++; }
    private float[] state() { return new float[]{tx, ty, sx, sy, clip == null ? Float.NaN : clip[0],
            clip == null ? Float.NaN : clip[1], clip == null ? Float.NaN : clip[2], clip == null ? Float.NaN : clip[3]}; }
    private void restore(float[] s) {
        tx = s[0]; ty = s[1]; sx = s[2]; sy = s[3];
        clip = Float.isNaN(s[4]) ? null : new float[]{s[4], s[5], s[6], s[7]};
    }
    private void blit(Bitmap bitmap, RectF dst) {
        long area = dst != null ? (long) Math.max(0, dst.width()) * (long) Math.max(0, dst.height())
                : bitmap == null ? 0 : (long) bitmap.getWidth() * bitmap.getHeight();
        blitCount++;
        blitArea += area;
    }
    /** 逻辑坐标矩形是否与当前裁剪相交（忽略旋转）。 */
    public boolean visible(float l, float t, float r, float b) {
        if (clip == null) return true;
        return l * sx + tx < clip[2] && t * sy + ty < clip[3] && clip[0] < r * sx + tx && clip[1] < b * sy + ty;
    }
    public void reset() {
        java.util.Arrays.fill(counts, 0); total = blitCount = blitArea = textChars = 0;
        tx = ty = 0; sx = sy = 1; clip = null; stack.clear();
    }

    public void drawColor(int color) { count(DRAW_COLOR); }
    public void drawARGB(int a, int r, int g, int b) { count(DRAW_COLOR); }
    public int save() { count(SAVE); stack.add(state()); return stack.size(); }
    public int saveLayer(RectF bounds, Paint paint) { count(SAVE_LAYER); stack.add(state()); return stack.size(); }
    public int saveLayer(float left, float top, float right, float bottom, Paint paint) { return saveLayer(null, paint); }
    public int saveLayerAlpha(RectF bounds, int alpha) { return saveLayer(bounds, null); }
    public int saveLayerAlpha(float left, float top, float right, float bottom, int alpha) { return saveLayer(null, null); }
    public int getSaveCount() { return stack.size() + 1; }
    public void restore() {
        count(RESTORE);
        if (!stack.isEmpty()) restore(stack.remove(stack.size() - 1));
    }
    public void restoreToCount(int saveCount) {
        count(RESTORE_TO_COUNT);
        while (stack.size() + 1 > Math.max(1, saveCount) && !stack.isEmpty()) restore(stack.remove(stack.size() - 1));
    }
    public void translate(float dx, float dy) { count(TRANSLATE); tx += sx * dx; ty += sy * dy; }
    public void scale(float x, float y) { count(SCALE); sx *= x; sy *= y; }
    public void rotate(float degrees) { count(ROTATE); }
    public void rotate(float degrees, float px, float py) { count(ROTATE); }
    public void skew(float x, float y) { count(SKEW); }
    public void concat(Matrix matrix) { count(CONCAT); }
    public void setMatrix(Matrix matrix) { count(CONCAT); }
    public boolean clipRect(float left, float top, float right, float bottom) {
        count(CLIP_RECT);
        float l = left * sx + tx, t = top * sy + ty, r = right * sx + tx, b = bottom * sy + ty;
        if (sx < 0) { float x = l; l = r; r = x; }
        if (sy < 0) { float y = t; t = b; b = y; }
        clip = clip == null ? new float[]{l, t, r, b}
                : new float[]{Math.max(clip[0], l), Math.max(clip[1], t), Math.min(clip[2], r), Math.min(clip[3], b)};
        return clip[0] < clip[2] && clip[1] < clip[3];
    }
    public boolean clipRect(RectF rect) { return clipRect(rect.left, rect.top, rect.right, rect.bottom); }
    public boolean clipRect(Rect rect) { return clipRect(rect.left, rect.top, rect.right, rect.bottom); }
    public boolean clipRect(int left, int top, int right, int bottom) { return clipRect((float) left, top, right, bottom); }
    public boolean clipPath(Path path) { count(CLIP_PATH); return true; }
    public boolean clipOutPath(Path path) { count(CLIP_OUT); return true; }
    public boolean clipOutRect(float left, float top, float right, float bottom) { count(CLIP_OUT); return true; }
    public boolean clipOutRect(RectF rect) { return clipOutRect(rect.left, rect.top, rect.right, rect.bottom); }
    public boolean clipOutRect(Rect rect) { return clipOutRect(rect.left, rect.top, rect.right, rect.bottom); }
    public boolean getClipBounds(Rect bounds) {
        if (clip == null) return false;
        bounds.set((int) clip[0], (int) clip[1], (int) clip[2], (int) clip[3]);
        return true;
    }
    public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) { count(DRAW_BITMAP); blit(bitmap, dst); }
    public void drawBitmap(Bitmap bitmap, float left, float top, Paint paint) {
        count(DRAW_BITMAP);
        blit(bitmap, new RectF(left, top, left + bitmap.getWidth(), top + bitmap.getHeight()));
    }
    public void drawBitmap(Bitmap bitmap, Matrix matrix, Paint paint) {
        count(DRAW_BITMAP);
        blit(bitmap, new RectF(0, 0, bitmap.getWidth(), bitmap.getHeight()));
    }
    public void drawRect(RectF rect, Paint paint) { count(DRAW_RECT); }
    public void drawRect(float left, float top, float right, float bottom, Paint paint) { count(DRAW_RECT); }
    public void drawLine(float startX, float startY, float stopX, float stopY, Paint paint) { count(DRAW_LINE); }
    public void drawPoint(float x, float y, Paint paint) { count(DRAW_POINT); }
    public void drawPoints(float[] pts, int offset, int count, Paint paint) { count(DRAW_POINT); }
    public void drawPoints(float[] pts, Paint paint) { count(DRAW_POINT); }
    public void drawText(String text, float x, float y, Paint paint) {
        count(DRAW_TEXT);
        if (text != null) textChars += text.length();
    }
    public void drawText(CharSequence text, int start, int end, float x, float y, Paint paint) {
        count(DRAW_TEXT);
        textChars += Math.max(0, end - start);
    }
    public void drawText(char[] text, int index, int count, float x, float y, Paint paint) {
        count(DRAW_TEXT);
        textChars += Math.max(0, count);
    }
    public void drawText(String text, int start, int end, float x, float y, Paint paint) {
        count(DRAW_TEXT);
        if (text != null) textChars += Math.max(0, Math.min(end, text.length()) - start);
    }
    public void drawTextOnPath(String text, Path path, float hOffset, float vOffset, Paint paint) { count(DRAW_TEXT); }
    public void drawTextRun(CharSequence text, int start, int end, int contextStart, int contextEnd,
                            float x, float y, boolean isRtl, Paint paint) {
        count(DRAW_TEXT);
        textChars += Math.max(0, end - start);
    }
    public void drawTextRun(char[] text, int index, int count, int contextIndex, int contextCount,
                            float x, float y, boolean isRtl, Paint paint) {
        count(DRAW_TEXT);
        textChars += Math.max(0, count);
    }
    public void drawPath(Path path, Paint paint) { count(DRAW_PATH); }
    public void drawArc(float left, float top, float right, float bottom, float startAngle, float sweepAngle,
                        boolean useCenter, Paint paint) {
        count(DRAW_ARC);
    }
    public void drawArc(RectF oval, float startAngle, float sweepAngle, boolean useCenter, Paint paint) { count(DRAW_ARC); }
    public void drawOval(RectF oval, Paint paint) { count(DRAW_OVAL); }
    public void drawOval(float left, float top, float right, float bottom, Paint paint) { count(DRAW_OVAL); }
    public void drawCircle(float cx, float cy, float radius, Paint paint) { count(DRAW_CIRCLE); }
    public void drawRoundRect(RectF rect, float rx, float ry, Paint paint) { count(DRAW_ROUND_RECT); }
    public void drawRoundRect(float left, float top, float right, float bottom, float rx, float ry, Paint paint) {
        count(DRAW_ROUND_RECT);
    }
    public int getDensity() { return (int) (bench.Hooks.density * 160); }
    public void setDensity(int density) { }
    public int getWidth() { return bench.Hooks.stageWidth; }
    public int getHeight() { return bench.Hooks.stageHeight; }
    public boolean isHardwareAccelerated() { return true; }
}
'''

STUBS['android/graphics/Paint'] = r'''package android.graphics;

/** Paint 替身：保留影响排版决策的状态；measureText 用“CJK 一字宽、ASCII 半字宽”的模型估算。 */
public class Paint {
    public Shader setShader(Shader value) { return value; }
    public enum Style { FILL, STROKE, FILL_AND_STROKE }
    public enum Cap { BUTT, ROUND, SQUARE }
    public enum Join { MITER, ROUND, BEVEL }
    public enum Align { LEFT, CENTER, RIGHT }
    public static final int ANTI_ALIAS_FLAG = 1, FILTER_BITMAP_FLAG = 2, DITHER_FLAG = 4, STRIKE_THRU_TEXT_FLAG = 8,
            UNDERLINE_TEXT_FLAG = 16, FAKE_BOLD_TEXT_FLAG = 32, LINEAR_TEXT_FLAG = 64, SUBPIXEL_TEXT_FLAG = 128,
            DEV_KERN_TEXT_FLAG = 256, LCD_RENDER_TEXT_FLAG = 512, EMBEDDED_BITMAP_TEXT_FLAG = 1024;
    public static long measureCalls;
    public int flags;
    float textSize = 12f;
    Typeface typeface;
    public Style style = Style.FILL;
    public Align align = Align.LEFT;
    public Cap cap = Cap.BUTT;
    public Join join = Join.MITER;
    public float strokeWidth = 1f, strokeMiter = 4f;
    public int color = 0xFF000000;
    public int alpha = 255;
    public ColorFilter colorFilter;
    public Xfermode xfermode;
    public float shadowRadius, shadowDx, shadowDy;
    public int shadowColor;
    public boolean filterBitmap, dither, antiAlias, linearText, subpixelText, fakeBoldText, strikeThruText, underlineText;

    public Paint() { this(0); }
    public Paint(int flags) { this.flags = flags; applyFlags(); }
    public Paint(Paint other) { set(other); }

    private void applyFlags() {
        antiAlias = (flags & ANTI_ALIAS_FLAG) != 0;
        filterBitmap = (flags & FILTER_BITMAP_FLAG) != 0;
        dither = (flags & DITHER_FLAG) != 0;
        strikeThruText = (flags & STRIKE_THRU_TEXT_FLAG) != 0;
        underlineText = (flags & UNDERLINE_TEXT_FLAG) != 0;
        fakeBoldText = (flags & FAKE_BOLD_TEXT_FLAG) != 0;
        linearText = (flags & LINEAR_TEXT_FLAG) != 0;
        subpixelText = (flags & SUBPIXEL_TEXT_FLAG) != 0;
    }

    public int getFlags() { return flags; }
    public void setFlags(int flags) { this.flags = flags; applyFlags(); }
    public void set(Paint other) {
        flags = other.flags; textSize = other.textSize; typeface = other.typeface; style = other.style;
        align = other.align; cap = other.cap; join = other.join; strokeWidth = other.strokeWidth;
        strokeMiter = other.strokeMiter; color = other.color; alpha = other.alpha; colorFilter = other.colorFilter;
        xfermode = other.xfermode; shadowRadius = other.shadowRadius; shadowDx = other.shadowDx; shadowDy = other.shadowDy;
        shadowColor = other.shadowColor;
        filterBitmap = other.filterBitmap; dither = other.dither; antiAlias = other.antiAlias; linearText = other.linearText;
        subpixelText = other.subpixelText; fakeBoldText = other.fakeBoldText; strikeThruText = other.strikeThruText;
        underlineText = other.underlineText;
    }
    public void reset() {
        flags = 0; textSize = 12f; typeface = null; style = Style.FILL; align = Align.LEFT; cap = Cap.BUTT;
        join = Join.MITER; strokeWidth = 1f; strokeMiter = 4f; color = 0xFF000000; alpha = 255; colorFilter = null;
        xfermode = null; shadowRadius = 0; shadowDx = 0; shadowDy = 0; shadowColor = 0;
        filterBitmap = dither = antiAlias = linearText = subpixelText = fakeBoldText = strikeThruText = underlineText = false;
    }
    public boolean isAntiAlias() { return antiAlias; }
    public void setAntiAlias(boolean value) { antiAlias = value; }
    public boolean isDither() { return dither; }
    public void setDither(boolean value) { dither = value; }
    public boolean isFilterBitmap() { return filterBitmap; }
    public void setFilterBitmap(boolean value) { filterBitmap = value; }
    public boolean isLinearText() { return linearText; }
    public void setLinearText(boolean value) { linearText = value; }
    public boolean isSubpixelText() { return subpixelText; }
    public void setSubpixelText(boolean value) { subpixelText = value; }
    public boolean isUnderlineText() { return underlineText; }
    public void setUnderlineText(boolean value) { underlineText = value; }
    public boolean isStrikeThruText() { return strikeThruText; }
    public void setStrikeThruText(boolean value) { strikeThruText = value; }
    public boolean isFakeBoldText() { return fakeBoldText; }
    public void setFakeBoldText(boolean value) { fakeBoldText = value; }
    public Style getStyle() { return style; }
    public void setStyle(Style value) { style = value; }
    public Cap getStrokeCap() { return cap; }
    public void setStrokeCap(Cap value) { cap = value; }
    public Join getStrokeJoin() { return join; }
    public void setStrokeJoin(Join value) { join = value; }
    public float getStrokeWidth() { return strokeWidth; }
    public void setStrokeWidth(float value) { strokeWidth = value; }
    public float getStrokeMiter() { return strokeMiter; }
    public void setStrokeMiter(float value) { strokeMiter = value; }
    public int getColor() { return color; }
    public void setColor(int value) { color = value; }
    public int getAlpha() { return alpha; }
    public void setAlpha(int value) { alpha = Math.max(0, Math.min(255, value)); }
    public float getTextSize() { return textSize; }
    public void setTextSize(float value) { textSize = Math.max(0, value); }
    public Typeface getTypeface() { return typeface; }
    /** 真实 API 返回刚设置的 Typeface（链式调用）。 */
    public Typeface setTypeface(Typeface value) { typeface = value; return value; }
    public Align getTextAlign() { return align; }
    public void setTextAlign(Align value) { align = value; }
    public Xfermode getXfermode() { return xfermode; }
    public Xfermode setXfermode(Xfermode value) { Xfermode prior = xfermode; xfermode = value; return prior; }
    public ColorFilter getColorFilter() { return colorFilter; }
    public ColorFilter setColorFilter(ColorFilter value) { ColorFilter prior = colorFilter; colorFilter = value; return prior; }
    public void setShadowLayer(float radius, float dx, float dy, int value) {
        shadowRadius = radius; shadowDx = dx; shadowDy = dy; shadowColor = value;
    }
    public void clearShadowLayer() { shadowRadius = 0; }
    public boolean hasShadow() { return shadowRadius > 0; }

    public static float charWidth(int codePoint, float size) {
        if (codePoint == ' ') return size * .25f;
        if (codePoint < 0x2E80) return size * (codePoint < 0x30 ? .4f : .55f);
        return size;
    }

    public float measureText(String text) {
        measureCalls++;
        float width = 0;
        if (text != null) {
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                width += charWidth(cp, textSize);
                i += Character.charCount(cp);
            }
        }
        return width;
    }
    public float measureText(CharSequence text, int start, int end) {
        measureCalls++;
        float width = 0;
        for (int i = start; i < end && i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            width += charWidth(cp, textSize);
            i += Character.charCount(cp);
        }
        return width;
    }
    public float measureText(String text, int start, int end) { return measureText((CharSequence) text, start, end); }
    public float measureText(char[] text, int index, int count) {
        measureCalls++;
        float width = 0;
        for (int i = 0; i < count; i++) width += charWidth(text[index + i], textSize);
        return width;
    }
    public int breakText(String text, boolean measureForwards, float maxWidth, float[] measured) {
        if (text == null) return 0;
        return breakText((CharSequence) text, 0, text.length(), measureForwards, maxWidth, measured);
    }
    public int breakText(CharSequence text, int start, int end, boolean measureForwards, float maxWidth, float[] measured) {
        measureCalls++;
        int index = measureForwards ? start : end, limit = measureForwards ? end : start, step = measureForwards ? 1 : -1;
        float width = 0, last = 0;
        while (index != limit) {
            int cp = Character.codePointAt(text, index);
            float next = width + charWidth(cp, textSize);
            if (next > maxWidth) break;
            width = last = next;
            index += step * Character.charCount(cp);
        }
        if (measured != null && measured.length > 0) measured[0] = last;
        return Math.abs(index - (measureForwards ? start : end));
    }
    public int breakText(char[] text, int index, int count, float maxWidth, float[] measured) {
        measureCalls++;
        float width = 0, last = 0;
        int done = 0;
        while (done < count) {
            float next = width + charWidth(text[index + done], textSize);
            if (next > maxWidth) break;
            width = last = next;
            done++;
        }
        if (measured != null && measured.length > 0) measured[0] = last;
        return done;
    }
    public float ascent() { return -textSize * .93f; }
    public float descent() { return textSize * .24f; }
    public float getFontMetrics(FontMetrics metrics) {
        if (metrics != null) {
            metrics.top = -textSize * 1.05f; metrics.ascent = ascent(); metrics.descent = descent();
            metrics.bottom = textSize * .3f; metrics.leading = 0;
        }
        return textSize * 1.17f;
    }
    public int getTextWidths(String text, float[] widths) {
        int n = 0;
        for (int i = 0; i < text.length() && n < widths.length; ) {
            int cp = text.codePointAt(i);
            widths[n++] = charWidth(cp, textSize);
            i += Character.charCount(cp);
        }
        return n;
    }
    public static final class FontMetrics { public float top, ascent, bottom, descent, leading; }
    public static final class FontMetricsInt { public int top, ascent, bottom, descent, leading; }
}
'''

STUBS['android/text/TextPaint'] = r'''package android.text;

import android.graphics.Paint;

public class TextPaint extends Paint {
    public int linkColor;
    public int[] drawableState;

    public TextPaint() { super(); }
    public TextPaint(int flags) { super(flags); }
    public TextPaint(Paint other) { super(other); }
}
'''

STUBS['android/text/Layout'] = r'''package android.text;

import android.graphics.Canvas;

/** 排版替身的公共部分：行表由子类算出；draw 只把与当前裁剪相交的行计入文本绘制。 */
public class Layout {
    public enum Alignment { ALIGN_NORMAL, ALIGN_OPPOSITE, ALIGN_CENTER }
    public static final int BREAK_STRATEGY_SIMPLE = 0, BREAK_STRATEGY_HIGH_QUALITY = 1, BREAK_STRATEGY_BALANCED = 2;
    public static final int HYPHENATION_FREQUENCY_NONE = 0, HYPHENATION_FREQUENCY_NORMAL = 1,
            HYPHENATION_FREQUENCY_FULL = 2, HYPHENATION_FREQUENCY_NORMAL_FAST = 3, HYPHENATION_FREQUENCY_FULL_FAST = 4;
    protected final CharSequence text;
    protected final TextPaint paint;
    protected final int width;
    protected int[] lineStart = new int[1], lineEnd = new int[1];
    protected int lineHeight, ascentHeight, start;
    protected Alignment alignment = Alignment.ALIGN_NORMAL;

    public Layout(CharSequence text, TextPaint paint, int width) {
        this.text = text; this.paint = paint; this.width = width;
    }

    public void draw(Canvas canvas) { }
    public CharSequence getText() { return text; }
    public TextPaint getPaint() { return paint; }
    public int getWidth() { return width; }
    public int getEllipsizedWidth() { return width; }
    public int getLineCount() { return lineStart.length; }
    public int getHeight() { return getLineCount() == 0 ? 0 : getLineBottom(getLineCount() - 1); }
    public int getLineTop(int line) { return line * lineHeight; }
    public int getLineBottom(int line) { return (line + 1) * lineHeight; }
    public int getLineBaseline(int line) { return line * lineHeight + ascentHeight; }
    public int getLineAscent(int line) { return -ascentHeight; }
    public int getLineDescent(int line) { return lineHeight - ascentHeight; }
    public int getLineStart(int line) { return start + lineStart[line]; }
    public int getLineEnd(int line) { return start + lineEnd[line]; }
    public int getLineVisibleEnd(int line) { return getLineEnd(line); }
    public float getLineLeft(int line) {
        return alignment == Alignment.ALIGN_OPPOSITE ? width - getLineWidth(line) : 0;
    }
    public float getLineRight(int line) {
        return alignment == Alignment.ALIGN_CENTER ? (width + getLineWidth(line)) / 2
                : alignment == Alignment.ALIGN_OPPOSITE ? width : getLineWidth(line);
    }
    public float getLineMax(int line) { return getLineRight(line) - getLineLeft(line); }
    public float getLineWidth(int line) { return paint.measureText(text, getLineStart(line), getLineEnd(line)); }
    public int getLineForOffset(int offset) {
        int last = start + lineEnd[lineEnd.length - 1];
        offset = Math.max(start, Math.min(last, offset));
        int high = getLineCount(), low = -1;
        while (high - low > 1) {
            int guess = (high + low) >> 1;
            if (start + lineStart[guess] > offset) high = guess; else low = guess;
        }
        return Math.max(0, low);
    }
    public int getLineForVertical(int vertical) {
        int high = getLineCount(), low = -1;
        while (high - low > 1) {
            int guess = (high + low) >> 1;
            if (getLineTop(guess) > vertical) high = guess; else low = guess;
        }
        return Math.max(0, low);
    }
    public float getPrimaryHorizontal(int offset) {
        int line = getLineForOffset(offset);
        return getLineLeft(line) + paint.measureText(text, getLineStart(line), Math.max(getLineStart(line), offset));
    }
    public float getSecondaryHorizontal(int offset) { return getPrimaryHorizontal(offset); }
    public boolean getLineContainsTab(int line) { return false; }
    public int getEllipsisCount(int line) { return 0; }
    public int getEllipsisStart(int line) { return 0; }
    public int getLineEllipsisOffset(int line) { return 0; }
    public TextUtils.TruncateAt getEllipsize() { return null; }
    public boolean isAlignmentNormal() { return alignment == Alignment.ALIGN_NORMAL; }
    public void increaseWidthTo(int wid) { }
}
'''

STUBS['android/text/StaticLayout'] = r'''package android.text;

import android.graphics.Canvas;
import android.text.Layout.Alignment;

/** StaticLayout 替身：贪心断行加固定行高，提供稳定的行表与计数；它不是 Android 真实排版开销的模型。 */
public class StaticLayout extends Layout {
    public static long built, draws, linesDrawn;

    public StaticLayout(CharSequence source, int bufStart, int bufEnd, TextPaint paint, int outerWidth) {
        super(source, paint, outerWidth);
        built++;
        start = Math.max(0, Math.min(bufStart, source.length()));
        int end = Math.max(start, Math.min(bufEnd, source.length()));
        lineHeight = Math.max(1, (int) Math.ceil(-paint.ascent() + paint.descent()));
        ascentHeight = Math.max(0, (int) Math.round(-paint.ascent()));
        java.util.ArrayList<int[]> lines = new java.util.ArrayList<int[]>();
        int at = start;
        while (at < end || lines.isEmpty()) {
            int from = at;
            float x = 0;
            boolean any = false;
            while (at < end) {
                int cp = Character.codePointAt(source, at);
                int size = Character.charCount(cp);
                if (cp == '\n') { at += size; break; }
                float w = android.graphics.Paint.charWidth(cp, paint.getTextSize());
                if (any && x + w > outerWidth) break;
                x += w;
                at += size;
                any = true;
            }
            lines.add(new int[]{from - start, at - start});
            if (from == at) break;
        }
        lineStart = new int[lines.size()];
        lineEnd = new int[lines.size()];
        for (int i = 0; i < lines.size(); i++) { lineStart[i] = lines.get(i)[0]; lineEnd[i] = lines.get(i)[1]; }
    }

    @Override public void draw(Canvas canvas) {
        draws++;
        int count = getLineCount();
        linesDrawn += count;
        for (int i = 0; i < count; i++) {
            float left = getLineLeft(i), right = getLineRight(i);
            if (!canvas.visible(left, getLineTop(i), Math.max(left + 1, right), getLineBottom(i))) continue;
            canvas.drawText(text, getLineStart(i), getLineEnd(i), left, getLineBaseline(i), paint);
        }
    }

    public static final class Builder {
        private final CharSequence source;
        private final int bufStart, bufEnd, outerWidth;
        private final TextPaint paint;
        private Alignment alignment = Alignment.ALIGN_NORMAL;

        private Builder(CharSequence source, int start, int end, TextPaint paint, int width) {
            this.source = source; bufStart = start; bufEnd = end; this.paint = paint; outerWidth = width;
        }
        public static Builder obtain(CharSequence source, int start, int end, TextPaint paint, int width) {
            return new Builder(source, start, end, paint, width);
        }
        public Builder setIncludePad(boolean includePad) { return this; }
        public Builder setLineSpacing(float add, float mult) { return this; }
        public Builder setAlignment(Alignment value) { alignment = value; return this; }
        public Builder setBreakStrategy(int strategy) { return this; }
        public Builder setHyphenationFrequency(int frequency) { return this; }
        public Builder setJustificationInterval(int interval) { return this; }
        public Builder setMaxLines(int maxLines) { return this; }
        public Builder setEllipsize(TextUtils.TruncateAt where) { return this; }
        public Builder setAddLastLineLineSpacing(boolean value) { return this; }
        public Builder setUseLineSpacingFromFallbacks(boolean value) { return this; }
        public StaticLayout build() {
            StaticLayout layout = new StaticLayout(source, bufStart, bufEnd, paint, outerWidth);
            layout.alignment = alignment == null ? Alignment.ALIGN_NORMAL : alignment;
            return layout;
        }
    }
}
'''

STUBS['android/text/TextUtils'] = r'''package android.text;

public final class TextUtils {
    public enum TruncateAt { START, MIDDLE, END, MARQUEE }
    private TextUtils() { }
    public static boolean isEmpty(CharSequence str) { return str == null || str.length() == 0; }
    public static boolean equals(CharSequence a, CharSequence b) {
        if (a == b) return true;
        if (a == null || b == null || a.length() != b.length()) return false;
        for (int i = 0; i < a.length(); i++) if (a.charAt(i) != b.charAt(i)) return false;
        return true;
    }
    public static CharSequence ellipsize(CharSequence text, TextPaint p, float avail, TruncateAt where) {
        return text == null ? "" : text.toString();
    }
    public static String stringOrNull(CharSequence str) { return str == null ? null : str.toString(); }
    public static void getChars(CharSequence s, int start, int end, char[] dest, int destoff) {
        for (int i = start; i < end; i++) dest[destoff++] = s.charAt(i);
    }
    public static int indexOf(CharSequence s, char ch, int start) {
        for (int i = Math.max(0, start); i < s.length(); i++) if (s.charAt(i) == ch) return i;
        return -1;
    }
    public static boolean isDigitsOnly(CharSequence str) {
        for (int i = 0; i < str.length(); i++) if (!Character.isDigit(str.charAt(i))) return false;
        return true;
    }
    public static int getOffsetBefore(CharSequence text, int offset) { return Math.max(0, offset - 1); }
    public static int getOffsetAfter(CharSequence text, int offset) { return Math.min(text.length(), offset + 1); }
}
'''

STUBS['android/media/AudioAttributes'] = r'''package android.media;

public final class AudioAttributes {
    public static final int USAGE_UNKNOWN = 0, USAGE_MEDIA = 1, USAGE_VOICE_COMMUNICATION = 2, USAGE_GAME = 14,
            CONTENT_TYPE_UNKNOWN = 0, CONTENT_TYPE_SPEECH = 1, CONTENT_TYPE_MUSIC = 2, CONTENT_TYPE_MOVIE = 3,
            CONTENT_TYPE_SONIFICATION = 4;
    private AudioAttributes() { }
    public static final class Builder {
        public Builder() { }
        public Builder setUsage(int usage) { return this; }
        public Builder setContentType(int contentType) { return this; }
        public Builder setFlags(int flags) { return this; }
        public Builder setLegacyStreamType(int streamType) { return this; }
        public AudioAttributes build() { return new AudioAttributes(); }
    }
}
'''

STUBS['android/media/AudioFormat'] = r'''package android.media;

public final class AudioFormat {
    public static final int ENCODING_INVALID = 0, ENCODING_DEFAULT = 1, ENCODING_PCM_16BIT = 2, ENCODING_PCM_8BIT = 3,
            ENCODING_PCM_FLOAT = 4, CHANNEL_INVALID = 0, CHANNEL_OUT_DEFAULT = 1, CHANNEL_OUT_MONO = 4,
            CHANNEL_OUT_STEREO = 12, CHANNEL_OUT_FRONT_LEFT = 2, CHANNEL_OUT_FRONT_RIGHT = 8,
            CHANNEL_OUT_FRONT_CENTER = 16, CHANNEL_OUT_LOW_FREQUENCY = 32;
    private AudioFormat() { }
}
'''

STUBS['android/media/MediaFormat'] = r'''package android.media;

public final class MediaFormat {
    public static final String KEY_MIME = "mime", KEY_CHANNEL_COUNT = "channel-count", KEY_SAMPLE_RATE = "sample-rate",
            KEY_PCM_ENCODING = "pcm-encoding", KEY_DURATION = "durationUs", KEY_MAX_INPUT_SIZE = "max-input-size";
    private MediaFormat() { }
    public static MediaFormat createAudioFormat(String mime, int sampleRate, int channelCount) { return new MediaFormat(); }
    public final void setString(String name, String value) { }
    public final void setInteger(String name, int value) { }
    public final String getString(String name) { throw new NullPointerException(name); }
    public final int getInteger(String name) { throw new NullPointerException(name); }
    public final boolean containsKey(String name) { return false; }
}
'''

STUBS['android/media/MediaDataSource'] = r'''package android.media;

public abstract class MediaDataSource implements java.io.Closeable {
    public abstract int readAt(long position, byte[] buffer, int offset, int size) throws java.io.IOException;
    public abstract long getSize() throws java.io.IOException;
}
'''

STUBS['android/media/MediaExtractor'] = r'''package android.media;

/** 永远报告零条音轨：VoiceEnvelope 得不到 PCM，因此口型帧保持静止。 */
public final class MediaExtractor {
    public static long created;
    public MediaExtractor() { created++; }
    public void setDataSource(String path) { }
    public void setDataSource(java.io.FileDescriptor fd) { }
    public void setDataSource(java.io.FileDescriptor fd, long offset, long length) { }
    public void setDataSource(MediaDataSource dataSource) { }
    public int getTrackCount() { return 0; }
    public MediaFormat getTrackFormat(int index) { throw new IndexOutOfBoundsException(); }
    public void selectTrack(int index) { }
    public void unselectTrack(int index) { }
    public void release() { }
    public boolean advance() { return false; }
    public long getSampleTime() { return -1; }
    public int getSampleTrackIndex() { return -1; }
    public int getSampleFlags() { return 0; }
    public int readSampleData(java.nio.ByteBuffer byteBuf, int offset) { return -1; }
    public void seekTo(long timeUs, int mode) { }
}
'''

STUBS['android/media/MediaCodec'] = r'''package android.media;

public final class MediaCodec {
    public static final int INFO_TRY_AGAIN_LATER = -1;
    public static final int CONFIGURE_FLAG_ENCODE = 1, BUFFER_FLAG_CODEC_CONFIG = 2, BUFFER_FLAG_END_OF_STREAM = 4;
    private MediaCodec() { }
    /** 桌面没有解码器：只有零音轨以外的路径才会走到这里；其余成员只为链接存在。 */
    public static MediaCodec createDecoderByType(String type) { throw new UnsupportedOperationException("bench: no codec"); }
    public void configure(MediaFormat format, android.view.Surface surface, MediaCrypto crypto, int flags) {
        throw new UnsupportedOperationException("bench: no codec");
    }
    public void start() { throw new UnsupportedOperationException("bench: no codec"); }
    public void stop() { throw new UnsupportedOperationException("bench: no codec"); }
    public void release() { }
    public int dequeueInputBuffer(long timeoutUs) { return INFO_TRY_AGAIN_LATER; }
    public int dequeueOutputBuffer(BufferInfo info, long timeoutUs) { return INFO_TRY_AGAIN_LATER; }
    public MediaFormat getOutputFormat() { throw new UnsupportedOperationException("bench: no codec"); }
    public MediaFormat getOutputFormat(int index) { throw new UnsupportedOperationException("bench: no codec"); }
    public java.nio.ByteBuffer getInputBuffer(int index) { return null; }
    public java.nio.ByteBuffer getOutputBuffer(int index) { return null; }
    public void queueInputBuffer(int index, int offset, int size, long presentationTimeUs, int flags) { }
    public void releaseOutputBuffer(int index, boolean render) { }
    public static final class BufferInfo { public int size, flags, offset; public long presentationTimeUs; }
}
'''

STUBS['android/media/MediaCrypto'] = r'''package android.media;

/** 占位类型：桌面没有解码器，VoiceEnvelope 不会构造它。 */
public final class MediaCrypto {
    private MediaCrypto() { }
}
'''

STUBS['android/view/Surface'] = r'''package android.view;

/** 占位类型：桌面没有 Surface，只作为 MediaCodec.configure 的参数类型出现。 */
public final class Surface {
    private Surface() { }
}
'''

STUBS['android/view/accessibility/AccessibilityNodeInfo'] = r'''package android.view.accessibility;

/** 占位类型：无障碍在桌面基准里不展开，Stage 的覆写只调用 super。 */
public class AccessibilityNodeInfo {
    public AccessibilityNodeInfo() { }
    public static final class AccessibilityAction {
        public final int id;
        public AccessibilityAction(int actionId, CharSequence label) { id = actionId; }
    }
    public void addAction(AccessibilityAction action) { }
}
'''

STUBS['android/media/MediaPlayer'] = r'''package android.media;

import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 播放器替身：按生产的状态机回调，回调回到创建它的播放器线程队列；非循环声音按假时钟在 soundMs 后结束。 */
public class MediaPlayer {
    public interface OnPreparedListener { void onPrepared(MediaPlayer mp); }
    public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
    public interface OnErrorListener { boolean onError(MediaPlayer mp, int what, int extra); }
    public interface OnSeekCompleteListener { void onSeekComplete(MediaPlayer mp); }
    public interface OnInfoListener { boolean onInfo(MediaPlayer mp, int what, int extra); }
    public interface OnBufferingUpdateListener { void onBufferingUpdate(MediaPlayer mp, int percent); }
    public static final int MEDIA_ERROR_UNKNOWN = 1, MEDIA_ERROR_SERVER_DIED = 100,
            MEDIA_ERROR_NOT_VALID_FOR_PROGRESSIVE_PLAYBACK = 200, MEDIA_ERROR_IO = -1004,
            MEDIA_ERROR_MALFORMED = -1007, MEDIA_ERROR_UNSUPPORTED = -1010, MEDIA_ERROR_TIMED_OUT = -110;
    private enum State { IDLE, PREPARING, PREPARED, STARTED, PAUSED, STOPPED, PLAYBACK_COMPLETED, END }
    private static long started;
    private State state = State.IDLE;
    private final Handler lane = Handler.currentLane();
    private Path source;
    private boolean looping, released;
    private long startAt, pauseAt;
    private OnPreparedListener onPrepared;
    private OnCompletionListener onCompletion;
    private OnErrorListener onError;
    private OnSeekCompleteListener onSeekComplete;
    private OnInfoListener onInfo;
    private OnBufferingUpdateListener onBufferingUpdate;

    public MediaPlayer() { bench.Hooks.players++; }
    public static long getStartedCount() { return started; }
    public void setAudioAttributes(AudioAttributes attributes) { }
    public void setOnPreparedListener(OnPreparedListener listener) { onPrepared = listener; }
    public void setOnCompletionListener(OnCompletionListener listener) { onCompletion = listener; }
    public void setOnErrorListener(OnErrorListener listener) { onError = listener; }
    public void setOnSeekCompleteListener(OnSeekCompleteListener listener) { onSeekComplete = listener; }
    public void setOnInfoListener(OnInfoListener listener) { onInfo = listener; }
    public void setOnBufferingUpdateListener(OnBufferingUpdateListener listener) { onBufferingUpdate = listener; }

    public void setDataSource(android.content.Context context, android.net.Uri uri) throws IOException {
        source = bench.Hooks.files == null ? null : bench.Hooks.files.lookup(uri.toString());
        if (source == null) throw new IOException("bench: missing " + uri);
    }
    public void setDataSource(FileDescriptor fd) throws IOException {
        ParcelFileDescriptor pfd = ParcelFileDescriptor.of(fd);
        source = pfd == null ? null : pfd.source();
        if (source == null) throw new IOException("bench: unknown descriptor");
    }
    public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException { setDataSource(fd); }
    public void setDataSource(String path) throws IOException { source = Paths.get(path); }

    public void prepareAsync() {
        state = State.PREPARING;
        Path file = source;
        if (file != null && Files.isRegularFile(file)) {
            lane.post(() -> {
                if (released || state != State.PREPARING) return;
                state = State.PREPARED;
                if (onPrepared != null) onPrepared.onPrepared(this);
            });
        } else {
            lane.post(() -> {
                if (released || state != State.PREPARING) return;
                state = State.IDLE;
                if (onError != null) onError.onError(this, MEDIA_ERROR_UNKNOWN, 0);
            });
        }
    }

    public void start() {
        if (state != State.PREPARED && state != State.PAUSED && state != State.PLAYBACK_COMPLETED) return;
        startAt = state == State.PAUSED ? SystemClock.uptimeMillis() - pauseAt : SystemClock.uptimeMillis();
        state = State.STARTED;
        started++;
        if (looping || bench.Hooks.soundMs <= 0) return;
        final long end = startAt + bench.Hooks.soundMs;
        lane.postDelayed(() -> {
            if (released || state != State.STARTED || SystemClock.uptimeMillis() < end) return;
            state = State.PLAYBACK_COMPLETED;
            if (onCompletion != null) onCompletion.onCompletion(this);
        }, Math.max(0, end - SystemClock.uptimeMillis()));
    }

    public void stop() { if (state != State.END) state = State.STOPPED; }
    public void pause() {
        if (state == State.STARTED) { pauseAt = SystemClock.uptimeMillis() - startAt; state = State.PAUSED; }
    }
    public void release() { released = true; state = State.END; }
    public void reset() { state = State.IDLE; source = null; }
    public void setVolume(float leftVolume, float rightVolume) { }
    public void setLooping(boolean value) { looping = value; }
    public boolean isLooping() { return looping; }
    public boolean isPlaying() { return state == State.STARTED; }
    public int getCurrentPosition() {
        return state == State.STARTED ? (int) (SystemClock.uptimeMillis() - startAt) : (int) Math.max(0, pauseAt);
    }
    public int getDuration() { return (int) bench.Hooks.soundMs; }
    public void seekTo(int msec) {
        if (onSeekComplete != null) lane.post(() -> { if (!released) onSeekComplete.onSeekComplete(this); });
    }
    public void setAudioSessionId(int audioSessionId) { }
    public int getAudioSessionId() { return 0; }
    public void setNextMediaPlayer(MediaPlayer next) { }
}
'''

STUBS['android/media/AudioFocusRequest'] = r'''package android.media;

public final class AudioFocusRequest {
    public static long requested, abandoned;
    private AudioFocusRequest() { }
    public static final class Builder {
        public Builder(int focusGain) { }
        public Builder setAudioAttributes(AudioAttributes attributes) { return this; }
        public Builder setWillPauseWhenDucked(boolean willPauseWhenDucked) { return this; }
        public Builder setAcceptsDelayedFocusGain(boolean acceptDelayedFocusGain) { return this; }
        public Builder setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener listener) { return this; }
        public Builder setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener listener, android.os.Handler handler) {
            return this;
        }
        public AudioFocusRequest build() { return new AudioFocusRequest(); }
    }
}
'''

STUBS['android/media/AudioManager'] = r'''package android.media;

/** 音频焦点恒为已获得：基准不模拟来电、失焦与设备切换。 */
public class AudioManager {
    public interface OnAudioFocusChangeListener { void onAudioFocusChange(int focusChange); }
    public static AudioManager instance;
    public static final String ACTION_AUDIO_BECOMING_NOISY = "android.media.AUDIO_BECOMING_NOISY";
    public static final int AUDIOFOCUS_NONE = 0, AUDIOFOCUS_GAIN = 1, AUDIOFOCUS_GAIN_TRANSIENT = 2,
            AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK = 3, AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE = 4, AUDIOFOCUS_LOSS = -1,
            AUDIOFOCUS_LOSS_TRANSIENT = -2, AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3, AUDIOFOCUS_REQUEST_GRANTED = 1,
            AUDIOFOCUS_REQUEST_FAILED = 0, STREAM_MUSIC = 3;
    private AudioManager() { }
    public AudioManager(boolean unused) { }
    public int requestAudioFocus(AudioFocusRequest request) { AudioFocusRequest.requested++; return AUDIOFOCUS_REQUEST_GRANTED; }
    public int abandonAudioFocusRequest(AudioFocusRequest request) { AudioFocusRequest.abandoned++; return AUDIOFOCUS_REQUEST_GRANTED; }
}
'''

STUBS['android/view/WindowManager'] = '''package android.view;
public interface WindowManager {
    final class LayoutParams {
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES=1;
        public int layoutInDisplayCutoutMode;
    }
}
'''
STUBS['android/graphics/Shader'] = '''package android.graphics;
public class Shader {
    public enum TileMode { CLAMP, REPEAT, MIRROR }
}
'''
STUBS['android/graphics/LinearGradient'] = '''package android.graphics;
public class LinearGradient extends Shader {
    public LinearGradient(float x0,float y0,float x1,float y1,int a,int b,TileMode mode) { }
}
'''

STUBS['android/graphics/drawable/Drawable'] = '''package android.graphics.drawable;
public class Drawable { }
'''
