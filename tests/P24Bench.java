package org.higurashi.aplus.lab;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuffXfermode;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.StaticLayout;
import android.view.MotionEvent;
import android.view.View;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 第一章帧基准驱动（桌面 JVM）。跑的是未经改动的生产路径：MainActivity 的真实 Stage 与调度、Bridge 的真实
 * step（JSON 解析与位图查找）、ScenePainter、FrameControls/GameUiState，以及按本侧源码编译的 JNI 库。
 * 这里只做五件事：反射接线、按固定节拍推进假时钟、注入触摸、读计数器、接收 JVMTI 代理报告的每次 JNI 帧。
 * 计时只用于两个源码版本之间的相对对照；本机没有 Android 渲染、SAF 与 MediaPlayer，不能据此推断手机帧率。
 *
 * 用法：P24Bench <HigurashiEp01_Data> <隔离工作目录> [--rounds N] [--warmup N] [--frames N] [--step ms]
 *       [--hold frames] [--ui-rounds N] [--ui-cycles N] [--ui-steady N] [--only a,b] [--smoke]
 *       [--stage WxH@density] [--no-decode]
 */
final class P24Bench {
    static int stepMs = 16, warmup = 60, frames = 300, rounds = 5, holdFrames = 1, uiRounds = 2, uiCycles = 30, uiSteady = 20;
    static boolean smoke, trace;
    static String only = "";
    static Path data, work;
    static Object atlas;
    static Alloc alloc;
    static long checks;
    static final int BUDGET = 800;
    /** 显示帧记录的列：游戏队列、原生、UI 队列、绘制、其他队列的纳秒；字节；JNI 调用；更新；绘制调用；逐字节相同帧；四段分配量。 */
    static final int W = 0, N = 1, U = 2, D = 3, A = 4, B = 5, C = 6, UP = 7, DC = 8, S = 9, AW = 10, AU = 11, AD = 12, AA = 13, COLS = 14;
    static final String CLEARED = "{\"flags\":{\"0\":1,\"1\":1,\"3\":16}}";

    private P24Bench() { }

    // ---- JVMTI 代理回调：生产 Bridge.frame 的每一次调用 ----
    static long hookBound, calls, updates, refreshes, others, bytes, nativeNs, identical;
    static long curCalls, curUpdates, curBytes, curNativeNs, curIdentical;
    static long updateMs, clicks;
    static long[] byteSink;
    static int sinkAt;

    public static void onFrame(int op, int value, int byteCount, long nanos, boolean same) {
        hookBound++;
        long count = byteCount < 0 ? 0 : byteCount;
        calls++;
        curCalls++;
        bytes += count;
        curBytes += count;
        nativeNs += nanos;
        curNativeNs += nanos;
        if (op == 0) { updates++; curUpdates++; updateMs += value; }
        else if (op == 22 || op == 23) refreshes++;
        else others++;
        if (op == 1) clicks++;
        if (same) { identical++; curIdentical++; }
        if (byteSink != null && sinkAt < byteSink.length) byteSink[sinkAt++] = count;
    }

    /** 线程分配量探针（HotSpot 的 com.sun.management.ThreadMXBean）；不可用时为 null。 */
    static final class Alloc implements bench.Hooks.AllocProbe {
        private final Object bean;
        private final Method allocated;
        private final long id = Thread.currentThread().getId();

        Alloc() throws Exception {
            Class<?> type = Class.forName("com.sun.management.ThreadMXBean");
            Object mx = ManagementFactory.getThreadMXBean();
            if (!type.isInstance(mx)) throw new IllegalStateException("no com.sun.management.ThreadMXBean");
            Method supported = type.getMethod("isThreadAllocatedMemorySupported");
            Method enabled = type.getMethod("isThreadAllocatedMemoryEnabled");
            if (!((Boolean) supported.invoke(mx))) throw new IllegalStateException("thread allocation counters unsupported");
            if (!((Boolean) enabled.invoke(mx))) type.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(mx, true);
            allocated = type.getMethod("getThreadAllocatedBytes", long.class);
            bean = mx;
        }

        @Override public long allocated() {
            try { return (Long) allocated.invoke(bean, id); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
    }

    static long allocated() { return alloc == null ? 0 : alloc.allocated(); }

    /** JVMTI 代理是否真的挂上了生产 Bridge.frame：每次 JNI 调用都应经过 onFrame。 */
    static boolean hookUsable() { return calls > 0 && calls == updates + refreshes + others; }

    /** 先按名字、再按类型在继承链上找字段；两者都找不到才算生产结构变了。 */
    static Field field(Class<?> owner, String name, Class<?>... types) throws NoSuchFieldException {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException ignored) { }
        }
        for (Class<?> type : types)
            for (Class<?> c = owner; c != null; c = c.getSuperclass())
                for (Field f : c.getDeclaredFields())
                    if (f.getType() == type) { f.setAccessible(true); return f; }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    static String describe(JSONObject j) {
        if (j == null) return "no-frame";
        return "file=" + j.optString("file") + " pc=" + j.optInt("pc") + " ui=" + j.optInt("ui") + " wait=" + j.optInt("wait")
                + " page=" + j.optInt("page") + " typing=" + j.optBoolean("typing") + " idle=" + j.optBoolean("idle")
                + " tick=" + j.optBoolean("tick") + " input=" + j.optBoolean("input");
    }

    static String failure(Throwable e) {
        StringBuilder out = new StringBuilder(e.getClass().getSimpleName() + ": " + e.getMessage());
        StackTraceElement[] trace = e.getStackTrace();
        for (int i = 0; i < Math.min(trace.length, 8); i++) out.append("\n    at ").append(trace[i]);
        Throwable cause = e.getCause();
        while (cause != null) { out.append("\n    cause ").append(cause); cause = cause.getCause(); }
        java.util.List<String> logs = bench.Hooks.logs;
        if (!logs.isEmpty()) {
            out.append("\n    生产自测日志末尾:");
            for (int i = Math.max(0, logs.size() - 12); i < logs.size(); i++) out.append("\n    ").append(logs.get(i));
        }
        return out.toString();
    }

    /** 一次独立的原生会话加一个接好线的 MainActivity。 */
    static final class Session implements AutoCloseable {
        final MainActivity activity = new MainActivity();
        final Bridge bridge;
        final TreeData tree;
        final View stage;
        final ScenePainter.StageArea area;
        final Canvas canvas = new Canvas();
        final Method install, refresh, onDraw;
        final Field engineSerial, engineFrame, expectedInputDrops, surface, last, uiState;
        long serial, openNanos, draws, newInterfaces, inputDrops, invalidate, ownGets, lastDrawNs, lastDrawAlloc;
        Object presented = new Object();
        final long[] laneNs = new long[3], laneAlloc = new long[3];
        final long[] record = new long[COLS];

        Session(int checkpoint, String globals) throws Exception {
            Path files = Files.createTempDirectory(work, "files-");
            Path cache = Files.createDirectories(files.resolve("cache"));
            bench.Hooks.filesDir = files.toFile();
            bench.Hooks.cacheDir = cache.toFile();
            Path saves = files.resolve("saves/ep01/" + DataProfile.ID + (checkpoint == -1 ? "/normal" : "/day4"));
            Files.createDirectories(saves);
            if (globals != null) Files.write(saves.resolve("global.json"), globals.getBytes(StandardCharsets.UTF_8));
            tree = new TreeData(data, cache.resolve("ui-atlas").toFile());
            bench.Hooks.files = tree::lookup;
            long begin = System.nanoTime();
            // 生产 Bridge 把 File.getPath() 原样交给引擎。Windows 上它是反斜杠路径，引擎按 '/' 截取数据目录时会得到 "."，
            // 于是到进程当前目录找 ./tips.json；tests/frame_bench.py 因此把数据目录的 tips.json 复制进该侧的当前目录。
            File engineRoot = data.resolve("StreamingAssets").toFile();
            if (trace) System.out.println("TRACE engineRoot=" + engineRoot.getPath());
            bridge = new Bridge(activity, tree, engineRoot, checkpoint);
            openNanos = System.nanoTime() - begin;
            Class<?> stageClass = Class.forName("org.higurashi.aplus.lab.MainActivity$Stage");
            Constructor<?> constructor = stageClass.getDeclaredConstructor(MainActivity.class);
            constructor.setAccessible(true);
            stage = (View) constructor.newInstance(activity);
            field(MainActivity.class, "stage", stageClass).set(activity, stage);
            field(MainActivity.class, "worker", Handler.class).set(activity, new Handler());
            field(MainActivity.class, "bridge", Bridge.class).set(activity, bridge);
            field(MainActivity.class, "running", boolean.class).setBoolean(activity, true);
            field(MainActivity.class, "active", boolean.class).setBoolean(activity, true);
            field(MainActivity.class, "windowFocused", boolean.class).setBoolean(activity, true);
            try {
                Field prepared = field(MainActivity.class, "preparedAtlas");
                if (atlas != null) prepared.set(activity, atlas);
            } catch (NoSuchFieldException ignored) { }
            engineSerial = field(MainActivity.class, "engineSerial", long.class);
            engineFrame = field(MainActivity.class, "engineFrame", Bridge.Screen.class);
            expectedInputDrops = field(MainActivity.class, "expectedInputDrops", long.class);
            surface = field(stageClass, "surface");
            last = field(MainActivity.class, "last", JSONObject.class);
            uiState = field(MainActivity.class, "ui", GameUiState.class);
            install = MainActivity.class.getDeclaredMethod("install", Bridge.Screen.class, long.class);
            install.setAccessible(true);
            refresh = MainActivity.class.getDeclaredMethod("refresh");
            refresh.setAccessible(true);
            Method resize = stageClass.getDeclaredMethod("resizeArea");
            resize.setAccessible(true);
            onDraw = stageClass.getDeclaredMethod("onDraw", Canvas.class);
            onDraw.setAccessible(true);
            area = (ScenePainter.StageArea) field(stageClass, "area").get(stage);
            resize.invoke(stage);
        }

        @Override public void close() {
            try { field(MainActivity.class, "running", boolean.class).setBoolean(activity, false); } catch (Exception ignored) { }
            stage.retired = true;
            Looper.named("view-animations").clear();
            bridge.dispose();
        }

        /** 不经 Activity 的直接步进：只用于不计入测量的准备阶段。 */
        Bridge.Screen step(int op, int value) throws Exception {
            Bridge.Screen screen = bridge.step(op, value);
            engineFrame.set(activity, screen);
            engineSerial.setLong(activity, ++serial);
            return screen;
        }

        void drain() { Looper.drain(SystemClock.uptimeMillis(), null, null, BUDGET); }

        void pump(long ms) { SystemClock.advance(ms); drain(); }

        void install(Bridge.Screen screen) throws Exception {
            engineFrame.set(activity, screen);
            engineSerial.setLong(activity, ++serial);
            install.invoke(activity, screen, serial);
            refresh.invoke(activity);
        }

        JSONObject frameJson() throws Exception { ownGets++; return (JSONObject) last.get(activity); }

        GameUiState.Kind kind() throws Exception {
            GameUiState state = (GameUiState) uiState.get(activity);
            return state == null ? null : state.current().kind;
        }

        void touch(int action, float x, float y) {
            stage.onTouchEvent(new MotionEvent(action, x, y, SystemClock.uptimeMillis()));
        }

        /** 一个显示帧：节拍 → 触摸 → 结算各队列 → 脏则 onDraw。 */
        void frame(Touch touch, int index) throws Exception {
            frame(touch, index, stepMs);
        }

        void frame(Touch touch, int index, int elapsedMs) throws Exception {
            SystemClock.advance(elapsedMs);
            long now = SystemClock.uptimeMillis();
            curCalls = curUpdates = curBytes = curNativeNs = curIdentical = 0;
            Arrays.fill(laneNs, 0L);
            Arrays.fill(laneAlloc, 0L);
            if (touch != null) touch.before(this, index);
            Looper.drain(now, laneNs, laneAlloc, BUDGET);
            long drawNs = 0, drawAlloc = 0;
            int drawCalls = 0;
            if (stage.dirty) { drawCalls = draw(); drawNs = lastDrawNs; drawAlloc = lastDrawAlloc; }
            Object shown = surface.get(stage);
            if (shown != presented) { presented = shown; newInterfaces++; }
            invalidate = stage.invalidateCount;
            inputDrops = expectedInputDrops.getLong(activity);
            record[W] = laneNs[0]; record[N] = curNativeNs; record[U] = laneNs[1]; record[D] = drawNs; record[A] = laneNs[2];
            record[B] = curBytes; record[C] = curCalls; record[UP] = curUpdates; record[DC] = drawCalls; record[S] = curIdentical;
            record[AW] = laneAlloc[0]; record[AU] = laneAlloc[1]; record[AD] = drawAlloc; record[AA] = laneAlloc[2];
        }

        /** 无条件绘制一帧，返回绘制调用数。 */
        int draw() throws Exception {
            stage.dirty = false;
            draws++;
            canvas.reset();
            long d0 = System.nanoTime(), a0 = allocated();
            onDraw.invoke(stage, canvas);
            lastDrawNs = System.nanoTime() - d0;
            lastDrawAlloc = allocated() - a0;
            return (int) canvas.total;
        }

        /** 最近一帧安装的阅读页是否停在等待点击。 */
        boolean pageIdle() throws Exception {
            ownGets += 4;
            JSONObject j = (JSONObject) last.get(activity);
            return j != null && j.optInt("ui") == 0 && j.optBoolean("idle") && !j.optBoolean("typing") && j.optBoolean("input")
                    && kind() == GameUiState.Kind.NORMAL;
        }

        float[] entryPointOrNull(String label) throws Exception {
            ScenePainter.Interface shown = (ScenePainter.Interface) surface.get(stage);
            if (shown != null)
                for (ScenePainter.Entry entry : shown.entries)
                    if (label.equals(entry.label) && entry.action != null)
                        return new float[]{area.left + area.scale * entry.bounds.centerX(),
                                area.top + area.scale * entry.bounds.centerY()};
            return null;
        }

        float[] entryPoint(String label) throws Exception {
            float[] point = entryPointOrNull(label);
            if (point != null) return point;
            throw new AssertionError("舞台上没有可用入口「" + label + "」（当前 " + kind() + "）");
        }

        int entryCount() throws Exception {
            ScenePainter.Interface shown = (ScenePainter.Interface) surface.get(stage);
            return shown == null ? 0 : shown.entries.size();
        }

        /** 按下与抬起各占一帧，抬起后结算完再返回。本侧若要到绘制时才组合界面（P2.3），查找入口前先按真实顺序画一帧，这一次绘制计入打开成本。 */
        void tap(String label) throws Exception {
            float[] point = entryPointOrNull(label);
            if (point == null) {
                accountTapDraw(draw());
                point = entryPoint(label);
            }
            SystemClock.advance(stepMs);
            touch(MotionEvent.ACTION_DOWN, point[0], point[1]);
            drain();
            SystemClock.advance(stepMs);
            touch(MotionEvent.ACTION_UP, point[0], point[1]);
            drain();
            if (trace) System.out.println("TRACE tap " + label + " -> " + kind() + " " + describe((JSONObject) last.get(activity)));
        }

        /** tap() 里为了看清界面而多画的那几帧：时间、分配、绘制调用与种类都算进“打开”。 */
        void resetTapDraws() {
            tapDrawNs = tapDrawAlloc = tapDrawBlits = tapDrawArea = tapDrawText = 0;
            tapDrawCalls = 0;
            Arrays.fill(tapKinds, 0L);
        }

        void accountTapDraw(int callCount) {
            tapDrawNs += lastDrawNs; tapDrawAlloc += lastDrawAlloc; tapDrawCalls += callCount;
            add(tapKinds, canvas.counts());
            tapDrawBlits += canvas.blitCount; tapDrawArea += canvas.blitArea; tapDrawText += canvas.textChars;
        }

        long tapDrawNs, tapDrawAlloc, tapDrawBlits, tapDrawArea, tapDrawText;
        int tapDrawCalls;
        final long[] tapKinds = new long[Canvas.KINDS];

        void back() throws Exception {
            SystemClock.advance(stepMs);
            activity.onBackPressed();
            drain();
            if (trace) System.out.println("TRACE back -> " + kind());
        }
    }

    /** 阅读页上的点击：页面空闲时在空白处按下，hold 帧后抬起。 */
    static final class Touch {
        final int hold;
        final float x, y;
        boolean down;
        int upAt;
        long downs;

        Touch(Session s, int holdFrames) {
            hold = Math.max(1, holdFrames);
            x = s.area.left + s.area.scale * s.area.logicalWidth * .35f;
            y = s.area.top + s.area.scale * 240f;
        }

        void before(Session s, int index) throws Exception {
            if (down) {
                if (index >= upAt) { s.touch(MotionEvent.ACTION_UP, x, y); down = false; }
            } else if (s.record[UP] == 0 && s.pageIdle()) {
                s.touch(MotionEvent.ACTION_DOWN, x, y);
                down = true;
                upAt = index + hold;
                downs++;
            }
        }
    }

    /** 某一时刻的全局计数器快照；两次快照之差就是一个测量窗口的工作量。 */
    static final class Snap {
        long parses, chars, gets, layouts, layoutDraws, linesDrawn, measure, filters, modes, paths, bitmaps, decodes,
                decodeNs, opens, openBytes, players, resolves, draws, invalidate, newInterfaces, inputDrops, ownGets, downs;

        static Snap take(Session s, Touch touch) {
            Snap c = new Snap();
            c.parses = JSONObject.parses; c.chars = JSONObject.chars; c.gets = JSONObject.gets;
            c.layouts = StaticLayout.built; c.layoutDraws = StaticLayout.draws; c.linesDrawn = StaticLayout.linesDrawn;
            c.measure = Paint.measureCalls; c.filters = ColorMatrixColorFilter.created; c.modes = PorterDuffXfermode.created;
            c.paths = android.graphics.Path.operations; c.bitmaps = Bitmap.created; c.decodes = BitmapFactory.decodes;
            c.decodeNs = bench.Hooks.decodeNanos; c.opens = bench.Hooks.opens; c.openBytes = bench.Hooks.openBytes;
            c.players = android.media.MediaPlayer.getStartedCount(); c.resolves = TreeData.resolves;
            c.draws = s.draws; c.invalidate = s.invalidate; c.newInterfaces = s.newInterfaces; c.inputDrops = s.inputDrops;
            c.ownGets = s.ownGets; c.downs = touch == null ? 0 : touch.downs;
            return c;
        }

        JSONObject minus(Snap earlier) {
            JSONObject d = new JSONObject();
            d.put("parses", parses - earlier.parses);
            d.put("parseChars", chars - earlier.chars);
            d.put("jsonGets", gets - earlier.gets - (ownGets - earlier.ownGets));
            d.put("layoutsBuilt", layouts - earlier.layouts);
            d.put("layoutDraws", layoutDraws - earlier.layoutDraws);
            d.put("layoutLinesOffered", linesDrawn - earlier.linesDrawn);
            d.put("textMeasures", measure - earlier.measure);
            d.put("colorFilters", filters - earlier.filters);
            d.put("xfermodes", modes - earlier.modes);
            d.put("pathOps", paths - earlier.paths);
            d.put("bitmaps", bitmaps - earlier.bitmaps);
            d.put("decodes", decodes - earlier.decodes);
            d.put("decodeNs", decodeNs - earlier.decodeNs);
            d.put("imageOpens", opens - earlier.opens);
            d.put("imageOpenBytes", openBytes - earlier.openBytes);
            d.put("soundsStarted", players - earlier.players);
            d.put("safResolves", resolves - earlier.resolves);
            d.put("draws", draws - earlier.draws);
            d.put("invalidateCalls", invalidate - earlier.invalidate);
            d.put("newInterfaces", newInterfaces - earlier.newInterfaces);
            d.put("inputDrops", inputDrops - earlier.inputDrops);
            d.put("touchDowns", downs - earlier.downs);
            return d;
        }
    }

    interface Target { boolean reached(JSONObject frame); }

    interface Navigation { Bridge.Screen reach(Session s) throws Exception; }

    interface Guard { void check(Session s, int frame) throws Exception; }

    /** 新会话的第一帧之后按 100 ms 步长推进到目标；准备阶段不计入任何测量。 */
    static Bridge.Screen navigate(Session s, Target target, int limit) throws Exception {
        Bridge.Screen screen = s.step(0, 0);
        s.pump(stepMs);
        for (int i = 0; i < limit && !target.reached(screen.json); i++) {
            JSONObject j = screen.json;
            int ui = j.optInt("ui");
            if (ui == 0) {
                boolean idle = j.optBoolean("idle") && !j.optBoolean("typing");
                screen = idle ? s.step(1, 0) : s.step(0, 100);
                s.pump(100);
            } else {
                screen = s.step(2, ui == 7 || ui == 2 ? 1 : 0);
                s.pump(stepMs);
            }
        }
        if (!target.reached(screen.json)) throw new AssertionError("准备阶段没有到达目标，停在 " + describe(screen.json));
        if (hookBound == 0) throw new AssertionError("JVMTI 代理没有挂钩 Bridge.frame，帧字节数不可得");
        return screen;
    }

    /** 第四日隔离点之后第一张“只因为口型语音还在逐帧更新”的页面：关掉口型开关后 tick 变 false。 */
    static Bridge.Screen findLipPage(Session s) throws Exception {
        Bridge.Screen screen = s.step(0, 0);
        s.pump(stepMs);
        for (int i = 0; i < 4000; i++) {
            JSONObject j = screen.json;
            int ui = j.optInt("ui");
            if (ui != 0) {
                screen = s.step(2, ui == 7 || ui == 2 ? 1 : 0);
                s.pump(stepMs);
                continue;
            }
            if (j.optBoolean("idle") && !j.optBoolean("typing")) {
                if (j.optBoolean("tick")) {
                    Bridge.Screen off = s.step(19, 0);
                    boolean lipOnly = !off.json.optBoolean("tick");
                    Bridge.Screen on = s.step(19, 1);
                    if (lipOnly) return on;
                    screen = on;
                }
                screen = s.step(1, 0);
            } else screen = s.step(0, 100);
            s.pump(100);
        }
        throw new AssertionError("第四日隔离点之后 4000 步内没有口型语音页");
    }

    static final Navigation TITLE = s -> navigate(s, j -> j.optInt("ui") == 1, 6000);
    static final Navigation READING = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_000".equals(j.optString("file"))
            && j.optBoolean("typing") && !j.optBoolean("idle"), 6000);
    static final Navigation PAN = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_000".equals(j.optString("file"))
            && j.optInt("pc") == 353 && j.optInt("wait") == 4, 6000);
    static final Navigation PAGE_AFTER_PAN = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_001".equals(j.optString("file"))
            && j.optBoolean("idle") && !j.optBoolean("typing"), 6000);
    static final Navigation LIP = P24Bench::findLipPage;

    static final int TYPING_HOLD_MS = 100;

    static int remainingGlyphs(JSONObject j) {
        return (int) j.optString("text").codePoints().filter(c -> c != '\r' && c != '\n').count() - j.optInt("visible");
    }

    static boolean activeTyping(JSONObject j) {
        return j.optInt("ui") == 0 && j.optInt("wait") == 2 && j.optBoolean("typing") && j.optBoolean("tick")
                && j.optBoolean("input") && !j.optBoolean("idle") && !j.optBoolean("auto")
                && !j.optBoolean("skip") && !j.optBoolean("forced");
    }

    static String typingStart(JSONObject j) {
        return describe(j) + " visible=" + j.optInt("visible") + " remaining=" + remainingGlyphs(j)
                + " textHash=" + j.optString("text").hashCode();
    }

    static void sameTypingLine(Session s, JSONObject start, JSONObject j) throws Exception {
        s.ownGets += 9;
        if (j.optInt("ui") != 0 || s.kind() != GameUiState.Kind.NORMAL || j.optInt("pc") != start.optInt("pc")
                || j.optInt("page") != start.optInt("page") || !j.optString("file").equals(start.optString("file"))
                || !j.optString("text").equals(start.optString("text")))
            throw new AssertionError("打字按住或松手越过了起始文本：" + describe(j));
        checks++;
    }

    /** 先空手确认更新需求，再由新会话从同一条未打完的点击等待文本执行真实舞台短按。 */
    static JSONObject typingHold() throws Exception {
        int heldFrames = (TYPING_HOLD_MS - 1) / stepMs;
        int measuredFrames = smoke ? Math.max(frames, heldFrames + 1) : frames;
        if (heldFrames == 0 || measuredFrames <= heldFrames)
            throw new AssertionError("typing_hold100 需要 100ms 内至少一个显示节拍，并预留一帧处理 UP");
        JSONArray roundsJson = new JSONArray();
        JSONObject out = new JSONObject().put("rounds", roundsJson);
        String controlStart = null;
        int controlGlyphs = 0;
        int[] controlVisible = new int[heldFrames];
        for (int round = 0; round <= rounds; round++) {
            boolean held = round != 0;
            try (Session s = new Session(-1, null)) {
                Bridge.Screen start = navigate(s, j -> "onik_000".equals(j.optString("file")) && activeTyping(j)
                        && remainingGlyphs(j) >= 24 && j.optDouble("window") > 0, 6000);
                Method resetClock = MainActivity.class.getDeclaredMethod("resetClock");
                resetClock.setAccessible(true);
                resetClock.invoke(s.activity);
                s.install(start);
                s.pump(0);
                s.draw();
                JSONObject initial = s.frameJson();
                if (!activeTyping(initial) || remainingGlyphs(initial) < 24 || s.kind() != GameUiState.Kind.NORMAL)
                    throw new AssertionError("DOWN 前没有足够未打完且需要更新的文本：" + describe(initial));
                checks++;
                String identity = typingStart(initial);
                if (held && !identity.equals(controlStart)) throw new AssertionError("触摸和空手的打字起点不同：" + identity);
                int visible = initial.optInt("visible"), drawnVisible = visible;
                int glyphFrames = 0, drawFrames = 0, updateFrames = 0, noUpdates = 0, maxNoUpdate = 0;
                long[] buffer = held ? new long[measuredFrames * COLS] : null;
                long begin = SystemClock.uptimeMillis(), clockAtDown = updateMs, clicksAtDown = clicks;
                Snap before = Snap.take(s, null);
                Touch point = new Touch(s, 1);
                if (held) s.touch(MotionEvent.ACTION_DOWN, point.x, point.y);
                long holdMs = 0, logicMs = 0, holdUpdates = 0;
                int count = held ? measuredFrames : Math.max(heldFrames + 1, warmup);
                for (int i = 0; i < count; i++) {
                    int elapsed = stepMs;
                    if (i == heldFrames) {
                        // UP 可以落在两次显示节拍之间。剩余时间照常走到下一次显示节拍。
                        int toUp = TYPING_HOLD_MS - heldFrames * stepMs;
                        SystemClock.advance(toUp);
                        holdMs = SystemClock.uptimeMillis() - begin;
                        logicMs = updateMs - clockAtDown;
                        if (holdMs != TYPING_HOLD_MS || clicks != clicksAtDown)
                            throw new AssertionError("松手前出现点击推进或触摸时间不是 100ms");
                        checks++;
                        if (held) s.touch(MotionEvent.ACTION_UP, point.x, point.y);
                        elapsed -= toUp;
                    }
                    long layoutDraws = StaticLayout.draws;
                    s.frame(null, i, elapsed);
                    if (held) System.arraycopy(s.record, 0, buffer, i * COLS, COLS);
                    JSONObject j = (JSONObject) s.last.get(s.activity);
                    sameTypingLine(s, initial, j);
                    if (i >= heldFrames) continue;
                    s.ownGets += 11;
                    if (!activeTyping(j) || j.optInt("visible") < drawnVisible)
                        throw new AssertionError("按住窗口的文本应仍在打字且前缀不得回退：" + describe(j));
                    checks++;
                    int offered = j.optInt("visible");
                    if (!held) controlVisible[i] = offered;
                    if (StaticLayout.draws > layoutDraws && offered > drawnVisible) { drawnVisible = offered; glyphFrames++; }
                    if (s.record[DC] > 0) drawFrames++;
                    long updatesOnFrame = s.record[UP];
                    holdUpdates += updatesOnFrame;
                    if (updatesOnFrame > 0) { updateFrames++; noUpdates = 0; }
                    else maxNoUpdate = Math.max(maxNoUpdate, ++noUpdates);
                }
                if (!held) {
                    if (drawnVisible <= visible || logicMs <= 0 || holdUpdates == 0)
                        throw new AssertionError("空手对照未在相同 100ms 窗口提交新字符或逻辑更新：" + identity);
                    controlStart = identity;
                    controlGlyphs = drawnVisible - visible;
                    checks++;
                    continue;
                }
                s.ownGets++;
                if (clicks - clicksAtDown != 1 || ((JSONObject) s.last.get(s.activity)).optBoolean("typing"))
                    throw new AssertionError("UP 必须恰好提交一次点击并补完当前文本，实际点击数=" + (clicks - clicksAtDown));
                checks++;
                JSONObject r = Snap.take(s, null).minus(before);
                r.put("touchDowns", 1).put("frames", toArray(buffer, measuredFrames)).put("openNs", s.openNanos);
                r.put("typingHold", new JSONObject().put("start", identity).put("remainingGlyphs", remainingGlyphs(initial))
                        .put("frames", heldFrames).put("elapsedMs", holdMs).put("logicMs", logicMs)
                        .put("newGlyphs", drawnVisible - visible).put("glyphFrames", glyphFrames).put("drawFrames", drawFrames)
                        .put("updates", holdUpdates).put("updateFrames", updateFrames).put("maxNoUpdateRun", maxNoUpdate)
                        .put("controlNewGlyphs", controlGlyphs).put("controlVisible", Arrays.toString(controlVisible))
                        .put("upClicks", clicks - clicksAtDown));
                roundsJson.put(r);
            }
        }
        return out;
    }

    /** 四层运镜：每帧都必须有引擎更新且一直在途；每 16 帧抽样比较图层坐标，四层里必须有在动的。 */
    static final class PanGuard implements Guard {
        JSONArray sample;

        @Override public void check(Session s, int frame) throws Exception {
            if (s.record[UP] == 0) throw new AssertionError("运镜中出现了没有引擎更新的显示帧（第 " + frame + " 帧）");
            JSONObject j = s.frameJson();
            s.ownGets += 5;
            if (!"onik_000".equals(j.optString("file")) || j.optInt("pc") != 353 || j.optInt("wait") != 4
                    || !j.optBoolean("timedMotion") || !j.optBoolean("tick"))
                throw new AssertionError("运镜中途离开在途状态：" + describe(j));
            checks++;
            if (frame % 16 != 0) return;
            JSONArray layers = j.optJSONArray("layers");
            if (layers == null || layers.length() < 4)
                throw new AssertionError("运镜帧少于四层：" + (layers == null ? 0 : layers.length()));
            if (sample != null) {
                int moved = 0;
                for (int i = 0; i < sample.length() && i < layers.length(); i++) {
                    JSONArray a = sample.optJSONArray(i), b = layers.optJSONArray(i);
                    if (a != null && b != null && (a.optDouble(1) != b.optDouble(1) || a.optDouble(2) != b.optDouble(2))) moved++;
                }
                if (moved == 0) throw new AssertionError("运镜抽样：相隔 16 帧四层坐标都没有变化");
            }
            sample = layers;
            checks++;
        }
    }

    /** 静止口型页：整段测量里页面、脚本位置都不变，一直是等待点击。 */
    static final class LipGuard implements Guard {
        int page = Integer.MIN_VALUE, pc = -1;
        String file = "";

        @Override public void check(Session s, int frame) throws Exception {
            JSONObject j = s.frameJson();
            s.ownGets += 5;
            if (page == Integer.MIN_VALUE) { page = j.optInt("page"); file = j.optString("file"); pc = j.optInt("pc"); }
            if (j.optInt("page") != page || !file.equals(j.optString("file")) || j.optInt("pc") != pc
                    || j.optInt("ui") != 0 || !j.optBoolean("idle"))
                throw new AssertionError("静止口型页发生翻页或离开：" + describe(j));
            checks++;
        }
    }

    static void requireUpdateFrame(Session s, String file) throws Exception {
        if (s.record[UP] == 0) return;
        JSONObject j = s.frameJson();
        s.ownGets++;
        if (j.optInt("ui") != 0 || !file.equals(j.optString("file")))
            throw new AssertionError("阅读中途离开 " + file + "：" + describe(j));
        checks++;
    }

    static JSONArray toArray(long[] buffer, int frames) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < frames; i++) {
            JSONArray row = new JSONArray();
            for (int k = 0; k < COLS; k++) row.put(buffer[i * COLS + k]);
            rows.put(row);
        }
        return rows;
    }

    /** 循环类场景：第 0 轮整体丢弃（JIT 预热），之后每轮新会话、先丢 warmup 帧再测 frames 帧。 */
    static JSONObject loop(String name, int checkpoint, String globals, Navigation navigation, boolean tap, Guard guard) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : rounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(checkpoint, globals)) {
                    Bridge.Screen start = navigation.reach(s);
                    s.install(start);
                    s.pump(0);
                    Touch touch = tap ? new Touch(s, holdFrames) : null;
                    int count = measured ? warmup + frames : Math.max(warmup, frames / 3);
                    long[] buffer = measured ? new long[frames * COLS] : null;
                    if (measured && round == 1) { out.put("start", describe(s.frameJson())); out.put("openNs", s.openNanos); }
                    Snap before = null;
                    for (int i = 0; i < count; i++) {
                        if (measured && i == warmup) before = Snap.take(s, touch);
                        s.frame(touch, i);
                        if (measured && i >= warmup) {
                            System.arraycopy(s.record, 0, buffer, (i - warmup) * COLS, COLS);
                            if (guard != null) guard.check(s, i - warmup);
                        }
                    }
                    if (!measured) continue;
                    JSONObject r = Snap.take(s, touch).minus(before);
                    r.put("frames", toArray(buffer, frames));
                    r.put("end", describe(s.frameJson()));
                    r.put("openNs", s.openNanos);
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {  // 断言失败也记为该场景的错误，驱动继续跑其余场景
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    interface Surface { String kind(); String origin(); void enter(Session s) throws Exception; void exit(Session s) throws Exception; }

    /** 退出步骤里的“返回键”：每进入一层（一次点击）对应一次返回键，回到来源页面。 */
    static final String BACK = "<back>";
    /** 标题页：首次打开与从附加内容返回时引擎给出的种类可能不同（P2.3 返回后是 TITLE_SCREEN），两者都算到位。 */
    static final String TITLE_KINDS = "TITLE|TITLE_SCREEN";
    /** 每一步之后等待界面到位的上限：有些界面要等引擎跑完一串定时过渡（附加内容先黑屏 500 ms；从附加内容回标题
     *  是连续几段淡入淡出，实测 240 帧不够）才出现。上限只影响失败时多久报错，到位即停。 */
    static final int SETTLE_FRAMES = 900;

    /** 一步 = 入口文字（或 BACK）+ 点击后应到达的界面种类（多个用 | 分开）。 */
    static String[][] steps(String... spec) {
        String[][] out = new String[spec.length][];
        for (int i = 0; i < spec.length; i++) {
            int colon = spec[i].indexOf(':');
            out[i] = new String[]{spec[i].substring(0, colon), spec[i].substring(colon + 1)};
        }
        return out;
    }

    static void run(Session s, String[][] spec) throws Exception {
        for (String[] step : spec) {
            if (BACK.equals(step[0])) s.back(); else s.tap(step[0]);
            settle(s, step[1], SETTLE_FRAMES);
        }
    }

    static Surface surface(String kind, String origin, String[][] enter, String[][] exit) {
        return new Surface() {
            @Override public String kind() { return kind; }
            @Override public String origin() { return origin; }
            @Override public void enter(Session s) throws Exception { run(s, enter); }
            @Override public void exit(Session s) throws Exception { run(s, exit); }
        };
    }

    static final Surface MENU = surface("GAME_MENU", "NORMAL", steps("菜单:GAME_MENU"), steps(BACK + ":NORMAL"));
    static final Surface CONFIG = surface("CONFIG", "NORMAL", steps("菜单:GAME_MENU", "设置:CONFIG"),
            steps(BACK + ":GAME_MENU", BACK + ":NORMAL"));
    static final Surface SLOTS = surface("SAVE_LOAD", "NORMAL", steps("菜单:GAME_MENU", "存档／读档:SAVE_LOAD"),
            steps(BACK + ":GAME_MENU", BACK + ":NORMAL"));
    static final Surface HISTORY = surface("HISTORY", "NORMAL", steps("历史:HISTORY"), steps(BACK + ":NORMAL"));
    static final Surface EXTRAS = surface("EXTRAS", TITLE_KINDS, steps("附加内容:EXTRAS"), steps("返回标题:" + TITLE_KINDS));
    static final Surface TIPS = surface("TIPS", TITLE_KINDS, steps("附加内容:EXTRAS", "查看提示:TIPS"),
            steps("返回:EXTRAS", "返回标题:" + TITLE_KINDS));

    static boolean atKind(Session s, String kinds) throws Exception {
        GameUiState.Kind kind = s.kind();
        return kind != null && Arrays.asList(kinds.split("[|]")).contains(kind.name());
    }

    /** 按显示帧推进，直到舞台处于指定界面之一；这段时间计入调用方正在测量的窗口。 */
    static void settle(Session s, String kinds, int limit) throws Exception {
        for (int i = 0; i < limit && !atKind(s, kinds); i++) {
            s.frame(null, i);
            if (trace && i % 40 == 39)
                System.out.println("TRACE settle#" + (i + 1) + " " + s.kind() + " " + describe(s.frameJson())
                        + " calls=" + s.record[C] + " updates=" + s.record[UP] + " draws=" + s.record[DC]);
        }
        GameUiState.Kind kind = s.kind();
        if (trace) {
            StringBuilder keys = new StringBuilder();
            JSONObject j = s.frameJson();
            for (java.util.Iterator<String> it = j.keys(); it.hasNext(); ) { String key = it.next(); if (j.opt(key) instanceof Boolean) keys.append(key).append('=').append(j.opt(key)).append(' '); }
            System.out.println("TRACE settle " + kinds + " -> " + kind + " " + describe(j) + " booleans: " + keys);
        }
        if (!atKind(s, kinds))
            throw new AssertionError("界面没有在 " + limit + " 帧内到达 " + kinds + "，当前 " + kind + "：" + describe(s.frameJson()));
    }

    static void add(long[] totals, int[] source) {
        for (int i = 0; i < totals.length && i < source.length; i++) totals[i] += source[i];
    }

    static void add(long[] totals, long[] source) {
        for (int i = 0; i < totals.length && i < source.length; i++) totals[i] += source[i];
    }

    static JSONObject kindsTotal(long[] totals) {
        JSONObject o = new JSONObject();
        for (int i = 0; i < Canvas.KINDS; i++) o.put(Canvas.NAMES[i], totals[i]);
        return o;
    }

    /** 界面类场景：每轮新会话到达来源页面，再做若干次“进入 → 首次绘制 → 若干次刷新+绘制 → 退出”。 */
    static JSONObject ui(String name, String globals, Navigation navigation, Surface target) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : uiRounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(-1, globals)) {
                    s.install(navigation.reach(s));
                    s.pump(0);
                    int cycles = measured ? uiCycles : Math.max(2, uiCycles / 5);
                    int steady = measured ? uiSteady : Math.max(3, uiSteady / 4);
                    JSONArray openNs = new JSONArray(), openDrawNs = new JSONArray(), openCalls = new JSONArray(),
                            openAlloc = new JSONArray(), refreshNs = new JSONArray(), drawNs = new JSONArray(),
                            calls = new JSONArray(), steadyAlloc = new JSONArray(), entryCounts = new JSONArray();
                    long[] openKinds = new long[Canvas.KINDS], steadyKinds = new long[Canvas.KINDS];
                    long openBlits = 0, openArea = 0, openText = 0, steadyBlits = 0, steadyArea = 0, steadyText = 0;
                    for (int c = 0; c < cycles; c++) {
                        long o0 = System.nanoTime(), a0 = allocated();
                        s.resetTapDraws();
                        if (target != null) { target.enter(s); settle(s, target.kind(), SETTLE_FRAMES); }
                        long openNanos = System.nanoTime() - o0, openAllocation = allocated() - a0;
                        GameUiState.Kind kind = s.kind();
                        if (target != null && (kind == null || !target.kind().equals(kind.name())))
                            throw new AssertionError("进入 " + name + " 后舞台是 " + kind + "，应为 " + target.kind());
                        checks++;
                        int callCount = s.draw();
                        // 打开的绘制成本 = 点击期间为看清界面多画的帧（本侧若在绘制时才组合界面）+ 进入后的首次绘制
                        long openDrawNanos = s.tapDrawNs + s.lastDrawNs, openDrawAllocation = s.tapDrawAlloc + s.lastDrawAlloc;
                        int openCallCount = callCount + s.tapDrawCalls;
                        add(openKinds, s.canvas.counts());
                        add(openKinds, s.tapKinds);
                        openBlits += s.canvas.blitCount + s.tapDrawBlits;
                        openArea += s.canvas.blitArea + s.tapDrawArea;
                        openText += s.canvas.textChars + s.tapDrawText;
                        entryCounts.put(s.entryCount());
                        for (int i = 0; i < steady; i++) {
                            long r0 = System.nanoTime(), ra0 = allocated();
                            s.refresh.invoke(s.activity);
                            long refreshNanos = System.nanoTime() - r0, refreshAllocation = allocated() - ra0;
                            callCount = s.draw();
                            add(steadyKinds, s.canvas.counts());
                            steadyBlits += s.canvas.blitCount; steadyArea += s.canvas.blitArea; steadyText += s.canvas.textChars;
                            if (measured) {
                                refreshNs.put(refreshNanos); drawNs.put(s.lastDrawNs); calls.put(callCount);
                                steadyAlloc.put(refreshAllocation + s.lastDrawAlloc);
                            }
                        }
                        if (measured) {
                            openNs.put(openNanos); openDrawNs.put(openDrawNanos); openCalls.put(openCallCount);
                            openAlloc.put(openAllocation + openDrawAllocation);
                        }
                        if (target != null) { target.exit(s); settle(s, target.origin(), SETTLE_FRAMES); }
                        s.draw();
                    }
                    if (!measured) continue;
                    JSONObject r = new JSONObject();
                    r.put("cycles", cycles); r.put("steadyPerCycle", steady);
                    r.put("openNs", openNs); r.put("openDrawNs", openDrawNs); r.put("openCalls", openCalls); r.put("openAlloc", openAlloc);
                    r.put("refreshNs", refreshNs); r.put("drawNs", drawNs); r.put("calls", calls); r.put("steadyAlloc", steadyAlloc);
                    r.put("entries", entryCounts);
                    r.put("openKinds", kindsTotal(openKinds)); r.put("steadyKinds", kindsTotal(steadyKinds));
                    r.put("openBlits", openBlits); r.put("openBlitArea", openArea); r.put("openTextChars", openText);
                    r.put("steadyBlits", steadyBlits); r.put("steadyBlitArea", steadyArea); r.put("steadyTextChars", steadyText);
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {  // 断言失败也记为该场景的错误，驱动继续跑其余场景
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    /** 仅当本侧源码带 UiAtlas（P24）时存在：冷加载（校验 101 MB 源并写缓存）与随后的缓存加载。 */
    static JSONObject loadAtlas() {
        JSONObject out = new JSONObject();
        try {
            Class<?> type = Class.forName("org.higurashi.aplus.lab.UiAtlas");
            Method load = type.getDeclaredMethod("load", TreeData.class);
            Path cache = Files.createDirectories(work.resolve("atlas-cache"));
            TreeData tree = new TreeData(data, cache.toFile());
            long begin = System.nanoTime();
            Object first = load.invoke(null, tree);
            long cold = System.nanoTime() - begin;
            begin = System.nanoTime();
            Object second = load.invoke(null, tree);
            long warm = System.nanoTime() - begin;
            atlas = second;
            Field images = type.getDeclaredField("images");
            images.setAccessible(true);
            out.put("present", true);
            out.put("coldNs", cold);
            out.put("warmNs", warm);
            out.put("images", (long) ((Map<?, ?>) images.get(second)).size());
        } catch (ClassNotFoundException e) {
            out.put("present", false);
        } catch (Exception | LinkageError e) {
            out.put("present", true);
            out.put("error", failure(e));
        }
        return out;
    }

    static JSONObject scenario(String name) throws Exception {
        checks = 0;
        JSONObject result;
        switch (name) {
            case "pan": result = loop(name, -1, null, PAN, false, new PanGuard()); break;
            case "reading":
                holdFrames = 1;
                result = loop(name, -1, null, READING, true, (s, f) -> requireUpdateFrame(s, "onik_000"));
                break;
            case "reading_hold100":
                holdFrames = Math.max(1, Math.round(100f / stepMs));
                result = loop(name, -1, null, READING, true, (s, f) -> requireUpdateFrame(s, "onik_000"));
                break;
            case "typing_hold100": result = typingHold(); break;
            case "lip_static": result = loop(name, 2, null, LIP, false, new LipGuard()); break;
            case "ui_title": result = ui(name, CLEARED, TITLE, null); break;
            case "ui_menu": result = ui(name, null, PAGE_AFTER_PAN, MENU); break;
            case "ui_config": result = ui(name, null, PAGE_AFTER_PAN, CONFIG); break;
            case "ui_slots": result = ui(name, null, PAGE_AFTER_PAN, SLOTS); break;
            case "ui_history": result = ui(name, null, PAGE_AFTER_PAN, HISTORY); break;
            case "ui_extras": result = ui(name, CLEARED, TITLE, EXTRAS); break;
            case "ui_tips": result = ui(name, CLEARED, TITLE, TIPS); break;
            default: throw new IllegalArgumentException(name);
        }
        result.put("checks", checks);
        return result;
    }

    static final String[] SCENARIOS = {"pan", "reading", "reading_hold100", "typing_hold100", "lip_static", "ui_title", "ui_menu",
            "ui_config", "ui_slots", "ui_history", "ui_extras", "ui_tips"};

    public static void main(String[] args) throws Exception {
        data = Paths.get(args[0]).toAbsolutePath().normalize();
        work = Paths.get(args[1]).toAbsolutePath().normalize();
        Files.createDirectories(work);
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--rounds": rounds = Integer.parseInt(args[++i]); break;
                case "--warmup": warmup = Integer.parseInt(args[++i]); break;
                case "--frames": frames = Integer.parseInt(args[++i]); break;
                case "--step": stepMs = Integer.parseInt(args[++i]); break;
                case "--hold": holdFrames = Integer.parseInt(args[++i]); break;
                case "--ui-rounds": uiRounds = Integer.parseInt(args[++i]); break;
                case "--ui-cycles": uiCycles = Integer.parseInt(args[++i]); break;
                case "--ui-steady": uiSteady = Integer.parseInt(args[++i]); break;
                case "--only": only = args[++i]; break;
                case "--smoke": smoke = true; break;
                case "--trace": trace = true; break;
                case "--no-decode": bench.Hooks.realDecode = false; break;
                case "--stage": {
                    String value = args[++i];
                    bench.Hooks.stageWidth = Integer.parseInt(value.substring(0, value.indexOf('x')));
                    bench.Hooks.stageHeight = Integer.parseInt(value.substring(value.indexOf('x') + 1, value.indexOf('@')));
                    bench.Hooks.density = Float.parseFloat(value.substring(value.indexOf('@') + 1));
                    break;
                }
                default: throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (smoke) { rounds = 1; warmup = 6; frames = 16; uiRounds = 1; uiCycles = 2; uiSteady = 3; }
        bench.Hooks.frameMs = stepMs;
        try { alloc = new Alloc(); bench.Hooks.alloc = alloc; } catch (Exception | LinkageError e) { alloc = null; bench.Hooks.alloc = null; }

        JSONObject report = new JSONObject();
        JSONObject environment = new JSONObject();
        environment.put("java", System.getProperty("java.version"));
        environment.put("stepMs", (long) stepMs);
        environment.put("warmupFrames", (long) warmup);
        environment.put("frames", (long) frames);
        environment.put("rounds", (long) rounds);
        environment.put("holdFrames", (long) holdFrames);
        environment.put("uiRounds", (long) uiRounds);
        environment.put("uiCycles", (long) uiCycles);
        environment.put("uiSteady", (long) uiSteady);
        environment.put("stageWidth", (long) bench.Hooks.stageWidth);
        environment.put("stageHeight", (long) bench.Hooks.stageHeight);
        environment.put("density", (double) bench.Hooks.density);
        environment.put("allocSupported", alloc != null);
        environment.put("realDecode", bench.Hooks.realDecode);
        environment.put("soundMs", bench.Hooks.soundMs);
        environment.put("smoke", smoke);
        report.put("environment", environment);
        JSONObject atlasReport = loadAtlas();
        report.put("atlas", atlasReport);
        if (atlasReport.optBoolean("present") && atlasReport.has("error")) atlas = null;

        Set<String> selected = new java.util.HashSet<String>(java.util.Arrays.asList(only.isEmpty() ? SCENARIOS : only.split(",")));
        JSONObject scenarios = new JSONObject();
        boolean ok = !atlasReport.has("error");
        for (String name : SCENARIOS) {
            if (!selected.contains(name)) continue;
            JSONObject result;
            try { result = scenario(name); }
            catch (Throwable e) { result = new JSONObject(); result.put("error", failure(e)); }
            scenarios.put(name, result);
            if (result.has("error") || result.optJSONArray("rounds") == null || result.optJSONArray("rounds").length() == 0) ok = false;
        }
        report.put("scenarios", scenarios);
        report.put("jniFrames", calls);
        report.put("hookBound", hookBound);
        report.put("hookUsable", hookUsable());
        if (!hookUsable()) ok = false;  // 没有 JVMTI 钩子就没有帧字节数与原生耗时，结果不可信
        report.put("ok", ok);
        System.out.println("BENCH_JSON_BEGIN");
        System.out.println(report.toString());
        System.out.println("BENCH_JSON_END");
        System.out.flush();
        if (!ok) System.exit(3);
    }
}
