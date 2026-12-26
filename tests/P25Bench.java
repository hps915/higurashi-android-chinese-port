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
import java.io.File;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * P2.5 ABBA/BAAB frame benchmark driver (desktop JVM + JNI).
 * Drives the unmodified production paths for both P2.4 baseline and P2.5 current
 * with UiAtlas loaded on BOTH sides and covers all 9 handoff scenarios.
 */
final class P25Bench {
    static int stepMs = 16, warmup = 60, frames = 240, rounds = 3, holdFrames = 1;
    static int uiRounds = 2, uiCycles = 12, uiSteady = 12, atlasLoads = 3, audioPrepareMs = 0;
    static boolean smoke, trace;
    static String only = "";
    static Path data, work;
    static Object atlas;
    static Alloc alloc;
    static long checks;
    static final int BUDGET = 800;
    // Frame record columns (matches frame_bench.py / p25_bench.py).
    static final int W = 0, N = 1, U = 2, D = 3, A = 4, B = 5, C = 6, UP = 7, DC = 8, S = 9,
            AW = 10, AU = 11, AD = 12, AA = 13, COLS = 14;
    static final String CLEARED = "{\"flags\":{\"0\":1,\"1\":1,\"3\":16}}";
    static final String[] SCENARIOS = {
        "reading_static", "typing_isolated", "reading", "reading_hold100", "reading_hold250",
        "typing_hold100", "typing_hold250", "pan", "lip_static", "lip_active", "transition_mask", "force_scene",
        "ui_title", "ui_menu", "ui_config", "ui_config_tabs", "ui_slots", "ui_slots_populated",
        "ui_history", "ui_history_300", "ui_extras", "ui_tips", "ui_tips_page",
        "save_globals_clean", "save_globals_dirty", "audio_concurrency"
    };

    private P25Bench() { }

    // ---- JVMTI agent callbacks ----
    static long hookBound, calls, updates, refreshes, others, bytes, nativeNs, identical;
    static long curCalls, curUpdates, curBytes, curNativeNs, curIdentical;
    static long updateMs, clicks;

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
    }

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

    static final class GcSnap {
        final long count, timeMs;
        GcSnap(long count, long timeMs) { this.count = count; this.timeMs = timeMs; }
        static GcSnap take() {
            long c = 0, t = 0;
            List<GarbageCollectorMXBean> beans = ManagementFactory.getGarbageCollectorMXBeans();
            for (GarbageCollectorMXBean bean : beans) {
                long bc = bean.getCollectionCount(), bt = bean.getCollectionTime();
                if (bc > 0) c += bc;
                if (bt > 0) t += bt;
            }
            return new GcSnap(c, t);
        }
        long countSince(GcSnap earlier) { return count - earlier.count; }
        long timeSince(GcSnap earlier) { return timeMs - earlier.timeMs; }
    }

    static long allocated() { return alloc == null ? 0 : alloc.allocated(); }
    static boolean hookUsable() { return calls > 0 && calls == updates + refreshes + others; }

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
        return "file=" + j.optString("file") + " pc=" + j.optInt("pc") + " ui=" + j.optInt("ui")
                + " wait=" + j.optInt("wait") + " page=" + j.optInt("page") + " typing=" + j.optBoolean("typing")
                + " idle=" + j.optBoolean("idle") + " tick=" + j.optBoolean("tick")
                + " lipOnly=" + j.optBoolean("lipOnlyTick") + " input=" + j.optBoolean("input");
    }

    static String failure(Throwable e) {
        StringBuilder out = new StringBuilder(e.getClass().getSimpleName() + ": " + e.getMessage());
        StackTraceElement[] trace = e.getStackTrace();
        for (int i = 0; i < Math.min(trace.length, 8); i++) out.append("\n    at ").append(trace[i]);
        Throwable cause = e.getCause();
        while (cause != null) { out.append("\n    cause ").append(cause); cause = cause.getCause(); }
        return out.toString();
    }

    static final class Session implements AutoCloseable {
        final MainActivity activity = new MainActivity();
        final Bridge bridge;
        final TreeData tree;
        final View stage;
        final ScenePainter.StageArea area;
        final Canvas canvas = new Canvas();
        final Method install, refresh, onDraw;
        final Field engineSerial, engineFrame, expectedInputDrops, surface, last, uiState;
        final Path saveDir;
        long serial, openNanos, draws, newInterfaces, inputDrops, invalidate, ownGets, lastDrawNs, lastDrawAlloc;
        Object presented = new Object();
        final long[] laneNs = new long[3], laneAlloc = new long[3];
        final long[] record = new long[COLS];

        Session(int checkpoint, String globals) throws Exception {
            Path files = Files.createTempDirectory(work, "files-");
            Path cache = Files.createDirectories(files.resolve("cache"));
            bench.Hooks.filesDir = files.toFile();
            bench.Hooks.cacheDir = cache.toFile();
            saveDir = files.resolve("saves/ep01/" + DataProfile.ID + (checkpoint == -1 ? "/normal" : "/day4"));
            Files.createDirectories(saveDir);
            if (globals != null) Files.write(saveDir.resolve("global.json"), globals.getBytes(StandardCharsets.UTF_8));
            tree = new TreeData(data, cache.resolve("ui-atlas").toFile());
            bench.Hooks.files = tree::lookup;
            long begin = System.nanoTime();
            File engineRoot = data.resolve("StreamingAssets").toFile();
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
        void frame(Touch touch, int index) throws Exception { frame(touch, index, stepMs); }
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

        boolean pageIdle() throws Exception {
            ownGets += 4;
            JSONObject j = (JSONObject) last.get(activity);
            return j != null && j.optInt("ui") == 0 && j.optBoolean("idle") && !j.optBoolean("typing")
                    && j.optBoolean("input") && kind() == GameUiState.Kind.NORMAL;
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
            throw new AssertionError("missing entry " + label + " (" + kind() + ")");
        }
        int entryCount() throws Exception {
            ScenePainter.Interface shown = (ScenePainter.Interface) surface.get(stage);
            return shown == null ? 0 : shown.entries.size();
        }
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
        }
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
        }
    }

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

    static final class Snap {
        long parses, chars, gets, layouts, layoutDraws, linesDrawn, measure, filters, modes, paths,
                bitmaps, decodes, decodeNs, opens, openBytes, players, resolves, draws, invalidate,
                newInterfaces, inputDrops, ownGets, downs, saveLayers;
        GcSnap gc;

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
            c.saveLayers = s.canvas.counts()[Canvas.SAVE_LAYER];
            c.gc = GcSnap.take();
            return c;
        }

        JSONObject minus(Snap earlier, long saveLayersAccum) {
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
            d.put("saveLayers", saveLayersAccum);
            d.put("gcCount", gc.countSince(earlier.gc));
            d.put("gcTimeMs", gc.timeSince(earlier.gc));
            return d;
        }
    }

    interface Target { boolean reached(JSONObject frame); }
    interface Navigation { Bridge.Screen reach(Session s) throws Exception; }
    interface Guard { void check(Session s, int frame) throws Exception; }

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
        if (!target.reached(screen.json)) throw new AssertionError("navigation failed at " + describe(screen.json));
        if (hookBound == 0) throw new AssertionError("JVMTI agent did not bind Bridge.frame");
        return screen;
    }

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
        throw new AssertionError("no lip-only page found within 4000 steps");
    }

    static int remainingGlyphs(JSONObject j) {
        return (int) j.optString("text").codePoints().filter(c -> c != '\r' && c != '\n').count() - j.optInt("visible");
    }

    static boolean activeTyping(JSONObject j) {
        return j.optInt("ui") == 0 && j.optInt("wait") == 2 && j.optBoolean("typing") && j.optBoolean("tick")
                && j.optBoolean("input") && !j.optBoolean("idle") && !j.optBoolean("auto")
                && !j.optBoolean("skip") && !j.optBoolean("forced");
    }

    static final Navigation TITLE = s -> navigate(s, j -> j.optInt("ui") == 1, 6000);
    static final Navigation READING = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_000".equals(j.optString("file"))
            && j.optBoolean("typing") && !j.optBoolean("idle"), 6000);
    static final Navigation READING_STATIC = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_000".equals(j.optString("file"))
            && j.optBoolean("idle") && !j.optBoolean("typing") && !j.optBoolean("tick") && !j.optBoolean("lipOnlyTick"), 6000);
    static final Navigation PAN = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_000".equals(j.optString("file"))
            && j.optInt("pc") == 353 && j.optInt("wait") == 4, 6000);
    static final Navigation PAGE_AFTER_PAN = s -> navigate(s, j -> j.optInt("ui") == 0 && "onik_001".equals(j.optString("file"))
            && j.optBoolean("idle") && !j.optBoolean("typing"), 6000);
    static final Navigation LIP = P25Bench::findLipPage;
    static final Navigation TRANSITION = s -> navigate(s, j -> j.optInt("ui") == 0
            && j.has("transitionProgress") && j.optDouble("transitionProgress", 1) < 1, 6000);

    static JSONArray toArray(long[] buffer, int count) {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < count; i++) {
            JSONArray row = new JSONArray();
            for (int k = 0; k < COLS; k++) row.put(buffer[i * COLS + k]);
            rows.put(row);
        }
        return rows;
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

    static JSONObject loop(String name, int checkpoint, String globals, Navigation navigation,
                           boolean tap, int holdMs, Guard guard, boolean injectLip) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : rounds;
        try {
            int held = holdMs > 0 ? Math.max(1, Math.round((float) holdMs / stepMs)) : 1;
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(checkpoint, globals)) {
                    Bridge.Screen start = navigation.reach(s);
                    if (injectLip) injectOscillatingEnvelope(s.bridge);
                    s.install(start);
                    s.pump(0);
                    Touch touch = tap ? new Touch(s, held) : null;
                    int count = measured ? warmup + frames : Math.max(warmup, frames / 3);
                    long[] buffer = measured ? new long[frames * COLS] : null;
                    long saveLayers = 0;
                    if (measured && round == 1) { out.put("start", describe(s.frameJson())); out.put("openNs", s.openNanos); }
                    Snap before = null;
                    for (int i = 0; i < count; i++) {
                        if (measured && i == warmup) before = Snap.take(s, touch);
                        s.frame(touch, i);
                        if (measured && i >= warmup) {
                            if (s.record[DC] > 0) saveLayers += s.canvas.counts()[Canvas.SAVE_LAYER];
                            System.arraycopy(s.record, 0, buffer, (i - warmup) * COLS, COLS);
                            if (guard != null) guard.check(s, i - warmup);
                        }
                    }
                    if (!measured) continue;
                    JSONObject r = Snap.take(s, touch).minus(before, saveLayers);
                    r.put("frames", toArray(buffer, frames));
                    r.put("end", describe(s.frameJson()));
                    r.put("openNs", s.openNanos);
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    /** Inject a deterministic oscillating VoiceEnvelope (0 -> 0.35 -> 0.90 -> 0.35) into active lip slots. */
    static int injectOscillatingEnvelope(Bridge bridge) throws Exception {
        Class<?> envClass = Class.forName("org.higurashi.aplus.lab.VoiceEnvelope");
        Constructor<?> ctor = envClass.getDeclaredConstructor(float[][].class, int.class);
        ctor.setAccessible(true);
        int windows = 400; // 20 seconds at 50 ms/window
        int batchCount = 1 + (windows - 1 + 7) / 8;
        float[][] batches = new float[batchCount][];
        float[] pattern = {0f, 0.35f, 0.90f, 0.35f};
        batches[0] = new float[]{pattern[0]};
        for (int b = 1; b < batchCount; b++) {
            int start = 1 + (b - 1) * 8;
            int len = Math.min(8, windows - start);
            batches[b] = new float[len];
            for (int j = 0; j < len; j++) batches[b][j] = pattern[(start + j) % pattern.length];
        }
        Object envelope = ctor.newInstance(batches, windows);
        Field slotsField = field(Bridge.class, "slots");
        Object[] slots = (Object[]) slotsField.get(bridge);
        int injected = 0;
        for (Object slot : slots) {
            Field pbField = field(slot.getClass(), "playback");
            Object pb = pbField.get(slot);
            if (pb == null) continue;
            Field lipsField = field(pb.getClass(), "lips");
            if (!lipsField.getBoolean(pb)) continue;
            field(slot.getClass(), "envelope").set(slot, envelope);
            injected++;
        }
        if (injected == 0) throw new AssertionError("lip_active found no active lips playback slot");
        return injected;
    }

    /** Isolated typing: record only pure activeTyping frames (no clicks during measured frames). */
    static JSONObject typingIsolated() {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : rounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(-1, null)) {
                    Bridge.Screen start = navigate(s, j -> "onik_000".equals(j.optString("file"))
                            && activeTyping(j) && remainingGlyphs(j) >= 24 && j.optDouble("window") > 0, 6000);
                    s.install(start);
                    s.pump(0);
                    int target = measured ? frames : Math.max(12, frames / 4);
                    long[] buffer = measured ? new long[target * COLS] : null;
                    Snap before = measured ? Snap.take(s, null) : null;
                    long saveLayers = 0;
                    int collected = 0, guardSteps = 0;
                    while (collected < target && guardSteps++ < target * 10 + 500) {
                        JSONObject j = s.frameJson();
                        if (!activeTyping(j) || remainingGlyphs(j) < 2) {
                            Bridge.Screen next = navigate(s, k -> {
                                String f = k.optString("file");
                                return ("onik_000".equals(f) || "onik_001".equals(f))
                                        && activeTyping(k) && remainingGlyphs(k) >= 24 && k.optDouble("window") > 0;
                            }, 2000);
                            s.install(next);
                            s.pump(0);
                            continue;
                        }
                        s.frame(null, collected);
                        if (measured) {
                            if (s.record[DC] > 0) saveLayers += s.canvas.counts()[Canvas.SAVE_LAYER];
                            System.arraycopy(s.record, 0, buffer, collected * COLS, COLS);
                        }
                        collected++;
                    }
                    if (collected < target) throw new AssertionError("typing_isolated collected only " + collected + "/" + target);
                    if (!measured) continue;
                    JSONObject r = Snap.take(s, null).minus(before, saveLayers);
                    r.put("frames", toArray(buffer, collected)).put("openNs", s.openNanos);
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    /** Transition mask/fade scenario: measure real transitionProgress < 1 frames across transitions. */
    static JSONObject transitionMask() {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : rounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(-1, null)) {
                    Bridge.Screen start = TRANSITION.reach(s);
                    boolean hasMask = start.mask != null;
                    s.install(start);
                    s.pump(0);
                    int maxFrames = smoke ? 16 : Math.min(frames, 120);
                    long[] buffer = new long[maxFrames * COLS];
                    long saveLayers = 0;
                    int collected = 0;
                    Snap before = Snap.take(s, null);
                    for (int i = 0; i < maxFrames; i++) {
                        s.frame(null, i);
                        if (s.record[DC] > 0) saveLayers += s.canvas.counts()[Canvas.SAVE_LAYER];
                        System.arraycopy(s.record, 0, buffer, collected * COLS, COLS);
                        collected++;
                        JSONObject j = s.frameJson();
                        if (!j.has("transitionProgress") || j.optDouble("transitionProgress", 1) >= 1) break;
                    }
                    if (collected == 0) throw new AssertionError("transition_mask captured 0 frames");
                    if (!measured) continue;
                    JSONObject r = Snap.take(s, null).minus(before, saveLayers);
                    r.put("frames", toArray(buffer, collected)).put("openNs", s.openNanos).put("hasMask", hasMask);
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    static JSONObject typingHold(int holdMs, int minRemaining) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int heldFrames = (holdMs - 1) / stepMs;
        int measuredFrames = smoke ? Math.max(frames, heldFrames + 2) : Math.max(frames, heldFrames + 4);
        try {
            if (heldFrames == 0 || measuredFrames <= heldFrames)
                throw new AssertionError("holdMs=" + holdMs + " invalid for stepMs=" + stepMs);
            String controlStart = null;
            int controlGlyphs = 0;
            int[] controlVisible = new int[heldFrames];
            int measuredRounds = smoke ? 1 : rounds;
            for (int round = 0; round <= measuredRounds; round++) {
                boolean held = round != 0;
                try (Session s = new Session(-1, null)) {
                    Bridge.Screen start = navigate(s, j -> {
                        String f = j.optString("file");
                        boolean okFile = holdMs <= 100 ? "onik_000".equals(f)
                                : ("onik_000".equals(f) || "onik_001".equals(f));
                        return okFile && activeTyping(j) && remainingGlyphs(j) >= minRemaining
                                && j.optDouble("window") > 0;
                    }, 12000);
                    Method resetClock = MainActivity.class.getDeclaredMethod("resetClock");
                    resetClock.setAccessible(true);
                    resetClock.invoke(s.activity);
                    s.install(start);
                    s.pump(0);
                    s.draw();
                    JSONObject initial = s.frameJson();
                    String identity = describe(initial) + " visible=" + initial.optInt("visible")
                            + " remaining=" + remainingGlyphs(initial) + " textHash=" + initial.optString("text").hashCode();
                    if (held && !identity.equals(controlStart))
                        throw new AssertionError("typing hold start mismatch: " + identity);
                    int visible = initial.optInt("visible"), drawnVisible = visible;
                    int glyphFrames = 0, drawFrames = 0, updateFrames = 0, noUpdates = 0, maxNoUpdate = 0;
                    long[] buffer = held ? new long[measuredFrames * COLS] : null;
                    long begin = SystemClock.uptimeMillis(), clockAtDown = updateMs, clicksAtDown = clicks;
                    long saveLayers = 0;
                    Snap before = Snap.take(s, null);
                    Touch point = new Touch(s, 1);
                    if (held) s.touch(MotionEvent.ACTION_DOWN, point.x, point.y);
                    long actualHoldMs = 0, logicMs = 0, holdUpdates = 0;
                    int count = held ? measuredFrames : Math.max(heldFrames + 1, warmup);
                    for (int i = 0; i < count; i++) {
                        int elapsed = stepMs;
                        if (i == heldFrames) {
                            int toUp = holdMs - heldFrames * stepMs;
                            SystemClock.advance(toUp);
                            actualHoldMs = SystemClock.uptimeMillis() - begin;
                            logicMs = updateMs - clockAtDown;
                            if (actualHoldMs != holdMs || clicks != clicksAtDown)
                                throw new AssertionError("click or bad clock before UP: holdMs=" + actualHoldMs);
                            checks++;
                            if (held) s.touch(MotionEvent.ACTION_UP, point.x, point.y);
                            elapsed -= toUp;
                        }
                        long layoutDraws = StaticLayout.draws;
                        s.frame(null, i, elapsed);
                        if (held) {
                            if (s.record[DC] > 0) saveLayers += s.canvas.counts()[Canvas.SAVE_LAYER];
                            System.arraycopy(s.record, 0, buffer, i * COLS, COLS);
                        }
                        JSONObject j = (JSONObject) s.last.get(s.activity);
                        if (j.optInt("ui") != 0 || j.optInt("pc") != initial.optInt("pc")
                                || !j.optString("text").equals(initial.optString("text")))
                            throw new AssertionError("typing hold crossed line boundary: " + describe(j));
                        checks++;
                        if (i >= heldFrames) continue;
                        if (!activeTyping(j) || j.optInt("visible") < drawnVisible)
                            throw new AssertionError("typing stopped or regressed during hold: " + describe(j));
                        int offered = j.optInt("visible");
                        if (!held) controlVisible[i] = offered;
                        if (StaticLayout.draws > layoutDraws && offered > drawnVisible) { drawnVisible = offered; glyphFrames++; }
                        if (s.record[DC] > 0) drawFrames++;
                        holdUpdates += s.record[UP];
                        if (s.record[UP] > 0) { updateFrames++; noUpdates = 0; }
                        else maxNoUpdate = Math.max(maxNoUpdate, ++noUpdates);
                    }
                    if (!held) {
                        if (drawnVisible <= visible || logicMs <= 0 || holdUpdates == 0)
                            throw new AssertionError("control hold saw no progress: " + identity);
                        controlStart = identity;
                        controlGlyphs = drawnVisible - visible;
                        continue;
                    }
                    if (clicks - clicksAtDown != 1 || ((JSONObject) s.last.get(s.activity)).optBoolean("typing"))
                        throw new AssertionError("UP must submit exactly 1 click and finish typing");
                    checks++;
                    JSONObject r = Snap.take(s, null).minus(before, saveLayers);
                    r.put("touchDowns", 1).put("frames", toArray(buffer, measuredFrames)).put("openNs", s.openNanos);
                    r.put("typingHold", new JSONObject().put("start", identity).put("remainingGlyphs", remainingGlyphs(initial))
                            .put("frames", heldFrames).put("elapsedMs", actualHoldMs).put("logicMs", logicMs)
                            .put("newGlyphs", drawnVisible - visible).put("glyphFrames", glyphFrames).put("drawFrames", drawFrames)
                            .put("updates", holdUpdates).put("updateFrames", updateFrames).put("maxNoUpdateRun", maxNoUpdate)
                            .put("controlNewGlyphs", controlGlyphs).put("controlVisible", Arrays.toString(controlVisible))
                            .put("upClicks", clicks - clicksAtDown));
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    static final class PanGuard implements Guard {
        JSONArray sample;
        @Override public void check(Session s, int frame) throws Exception {
            if (s.record[UP] == 0) throw new AssertionError("pan frame had no update at " + frame);
            JSONObject j = s.frameJson();
            if (!"onik_000".equals(j.optString("file")) || j.optInt("pc") != 353 || j.optInt("wait") != 4
                    || !j.optBoolean("timedMotion") || !j.optBoolean("tick"))
                throw new AssertionError("pan left motion state: " + describe(j));
            checks++;
            if (frame % 16 != 0) return;
            JSONArray layers = j.optJSONArray("layers");
            if (sample != null && layers != null) {
                int moved = 0;
                for (int i = 0; i < sample.length() && i < layers.length(); i++) {
                    JSONArray a = sample.optJSONArray(i), b = layers.optJSONArray(i);
                    if (a != null && b != null && (a.optDouble(1) != b.optDouble(1) || a.optDouble(2) != b.optDouble(2))) moved++;
                }
                if (moved == 0) throw new AssertionError("pan layers stationary over 16 frames");
            }
            sample = layers;
        }
    }

    static final class StaticGuard implements Guard {
        @Override public void check(Session s, int frame) throws Exception {
            if (s.record[C] != 0 || s.record[DC] != 0)
                throw new AssertionError("reading_static expected 0 JNI/draws at frame " + frame
                        + " calls=" + s.record[C] + " draws=" + s.record[DC]);
            checks++;
        }
    }

    static final class LipGuard implements Guard {
        final boolean expectActivity;
        int page = Integer.MIN_VALUE, pc = -1, drawsSeen;
        String file = "";
        LipGuard(boolean expectActivity) { this.expectActivity = expectActivity; }
        @Override public void check(Session s, int frame) throws Exception {
            JSONObject j = s.frameJson();
            if (page == Integer.MIN_VALUE) { page = j.optInt("page"); file = j.optString("file"); pc = j.optInt("pc"); }
            if (j.optInt("page") != page || !file.equals(j.optString("file")) || j.optInt("pc") != pc
                    || j.optInt("ui") != 0 || !j.optBoolean("idle"))
                throw new AssertionError("lip page changed: " + describe(j));
            if (s.record[DC] > 0) drawsSeen++;
            checks++;
        }
    }

    interface UiHook { void prepare(Session s) throws Exception; void duringSteady(Session s, int i) throws Exception; }
    interface Surface { String kind(); String origin(); void enter(Session s) throws Exception; void exit(Session s) throws Exception; }
    static final String BACK = "<back>", TITLE_KINDS = "TITLE|TITLE_SCREEN";
    static final int SETTLE_FRAMES = 900;

    static String[][] steps(String... spec) {
        String[][] out = new String[spec.length][];
        for (int i = 0; i < spec.length; i++) {
            int colon = spec[i].indexOf(':');
            out[i] = new String[]{spec[i].substring(0, colon), spec[i].substring(colon + 1)};
        }
        return out;
    }
    static boolean atKind(Session s, String kinds) throws Exception {
        GameUiState.Kind kind = s.kind();
        return kind != null && Arrays.asList(kinds.split("[|]")).contains(kind.name());
    }
    static void settle(Session s, String kinds, int limit) throws Exception {
        for (int i = 0; i < limit && !atKind(s, kinds); i++) s.frame(null, i);
        if (!atKind(s, kinds)) throw new AssertionError("failed to reach " + kinds + " from " + s.kind());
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

    static JSONObject ui(String name, String globals, Navigation navigation, Surface target, UiHook hook) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : uiRounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(-1, globals)) {
                    s.install(navigation.reach(s));
                    s.pump(0);
                    if (hook != null) hook.prepare(s);
                    int cycles = measured ? uiCycles : Math.max(2, uiCycles / 4);
                    int steady = measured ? uiSteady : Math.max(3, uiSteady / 4);
                    JSONArray openNs = new JSONArray(), openDrawNs = new JSONArray(), openCalls = new JSONArray(),
                            openAlloc = new JSONArray(), refreshNs = new JSONArray(), drawNs = new JSONArray(),
                            calls = new JSONArray(), steadyAlloc = new JSONArray(), entryCounts = new JSONArray();
                    long[] openKinds = new long[Canvas.KINDS], steadyKinds = new long[Canvas.KINDS];
                    long openBlits = 0, openArea = 0, openText = 0, steadyBlits = 0, steadyArea = 0, steadyText = 0;
                    GcSnap gcBefore = GcSnap.take();
                    for (int c = 0; c < cycles; c++) {
                        long o0 = System.nanoTime(), a0 = allocated();
                        s.resetTapDraws();
                        if (target != null) { target.enter(s); settle(s, target.kind(), SETTLE_FRAMES); }
                        long openNanos = System.nanoTime() - o0, openAllocation = allocated() - a0;
                        int callCount = s.draw();
                        long openDrawNanos = s.tapDrawNs + s.lastDrawNs, openDrawAllocation = s.tapDrawAlloc + s.lastDrawAlloc;
                        int openCallCount = callCount + s.tapDrawCalls;
                        add(openKinds, s.canvas.counts()); add(openKinds, s.tapKinds);
                        openBlits += s.canvas.blitCount + s.tapDrawBlits;
                        openArea += s.canvas.blitArea + s.tapDrawArea;
                        openText += s.canvas.textChars + s.tapDrawText;
                        entryCounts.put(s.entryCount());
                        for (int i = 0; i < steady; i++) {
                            if (hook != null) hook.duringSteady(s, i);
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
                    GcSnap gcAfter = GcSnap.take();
                    JSONObject r = new JSONObject();
                    r.put("cycles", cycles).put("steadyPerCycle", steady);
                    r.put("openNs", openNs).put("openDrawNs", openDrawNs).put("openCalls", openCalls).put("openAlloc", openAlloc);
                    r.put("refreshNs", refreshNs).put("drawNs", drawNs).put("calls", calls).put("steadyAlloc", steadyAlloc);
                    r.put("entries", entryCounts);
                    r.put("openKinds", kindsTotal(openKinds)).put("steadyKinds", kindsTotal(steadyKinds));
                    r.put("openBlits", openBlits).put("openBlitArea", openArea).put("openTextChars", openText);
                    r.put("steadyBlits", steadyBlits).put("steadyBlitArea", steadyArea).put("steadyTextChars", steadyText);
                    r.put("gcCount", gcAfter.countSince(gcBefore)).put("gcTimeMs", gcAfter.timeSince(gcBefore));
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    static JSONObject saveGlobalsTest(boolean dirty) {
        JSONObject out = new JSONObject();
        JSONArray roundsJson = new JSONArray();
        int measuredRounds = smoke ? 1 : rounds;
        try {
            for (int round = 0; round <= measuredRounds; round++) {
                boolean measured = round > 0;
                try (Session s = new Session(-1, null)) {
                    Bridge.Screen start = PAGE_AFTER_PAN.reach(s);
                    s.install(start);
                    s.pump(0);
                    // Flush baseline state directly via native op=10 (returns {}, not a full Screen)
                    // without pausing the session before clean/dirty measurement.
                    Method frameNative = Bridge.class.getDeclaredMethod("frame", long.class, int.class, int.class);
                    frameNative.setAccessible(true);
                    long ptr = field(Bridge.class, "pointer", long.class).getLong(s.bridge);
                    frameNative.invoke(s.bridge, ptr, 10, 0);
                    Path globalJson = s.saveDir.resolve("global.json");
                    if (dirty) {
                        // Advance through new lines to dirty global read flags before flushing.
                        for (int k = 0; k < 5; k++) {
                            Bridge.Screen sc = s.step(1, 0);
                            s.pump(16);
                            for (int step = 0; step < 30 && !sc.json.optBoolean("idle"); step++) {
                                sc = s.step(0, 50);
                                s.pump(50);
                            }
                        }
                        SystemClock.advance(2100);
                    }
                    long beforeSize = Files.isRegularFile(globalJson) ? Files.size(globalJson) : -1;
                    long beforeMtime = Files.isRegularFile(globalJson) ? Files.getLastModifiedTime(globalJson).toMillis() : -1;
                    curNativeNs = 0;
                    GcSnap gcBefore = GcSnap.take();
                    long t0 = System.nanoTime();
                    s.bridge.suspendGame();
                    long flushNs = System.nanoTime() - t0;
                    GcSnap gcAfter = GcSnap.take();
                    long afterSize = Files.isRegularFile(globalJson) ? Files.size(globalJson) : -1;
                    long afterMtime = Files.isRegularFile(globalJson) ? Files.getLastModifiedTime(globalJson).toMillis() : -1;
                    if (!measured) continue;
                    long[] row = new long[COLS];
                    row[W] = flushNs; row[N] = curNativeNs > 0 ? curNativeNs : flushNs; row[C] = 1;
                    JSONArray rows = new JSONArray();
                    JSONArray r0 = new JSONArray();
                    for (int k = 0; k < COLS; k++) r0.put(row[k]);
                    rows.put(r0);
                    JSONObject r = new JSONObject();
                    r.put("frames", rows).put("openNs", s.openNanos).put("flushNs", flushNs)
                            .put("fileWritten", afterMtime != beforeMtime || afterSize != beforeSize)
                            .put("gcCount", gcAfter.countSince(gcBefore)).put("gcTimeMs", gcAfter.timeSince(gcBefore));
                    roundsJson.put(r);
                }
            }
        } catch (Throwable e) {
            out.put("error", failure(e));
        }
        out.put("rounds", roundsJson);
        return out;
    }

    static JSONObject loadAtlas() {
        JSONObject out = new JSONObject();
        try {
            Class<?> type = Class.forName("org.higurashi.aplus.lab.UiAtlas");
            Method load = type.getDeclaredMethod("load", TreeData.class);
            Path cacheRoot = Files.createDirectories(work.resolve("atlas-cache"));
            int count = smoke ? 1 : atlasLoads;
            JSONArray coldArr = new JSONArray(), warmArr = new JSONArray();
            Object lastAtlas = null;
            for (int i = 0; i < count; i++) {
                Path dir = cacheRoot.resolve("run-" + i);
                Files.createDirectories(dir);
                TreeData tree = new TreeData(data, dir.toFile());
                long b = System.nanoTime();
                load.invoke(null, tree);
                coldArr.put(System.nanoTime() - b);
                b = System.nanoTime();
                lastAtlas = load.invoke(null, tree);
                warmArr.put(System.nanoTime() - b);
            }
            atlas = lastAtlas;
            Field images = type.getDeclaredField("images");
            images.setAccessible(true);
            out.put("present", true);
            out.put("coldNsRuns", coldArr);
            out.put("warmNsRuns", warmArr);
            out.put("coldNs", coldArr.getLong(coldArr.length() - 1));
            out.put("warmNs", warmArr.getLong(warmArr.length() - 1));
            out.put("images", (long) ((Map<?, ?>) images.get(lastAtlas)).size());
        } catch (ClassNotFoundException e) {
            out.put("present", false);
        } catch (Exception | LinkageError e) {
            out.put("present", true);
            out.put("error", failure(e));
        }
        return out;
    }

    static JSONObject forceScene() throws Exception {
        JSONObject result = new JSONObject();
        JSONArray samples = new JSONArray();
        for (int round = 0; round < rounds; round++) {
            try (Session s = new Session(-1,null)) {
                JSONObject j = READING_STATIC.reach(s).json;
                int startPage = j.optInt("page"), changes = 0;
                int serial = j.optInt("transitionSerial");
                long total = 0;
                JSONArray cuts = new JSONArray();
                long decodes = BitmapFactory.decodes;
                GcSnap gc = GcSnap.take();
                for (int pulse = 0; pulse < 2500 && j.optInt("page")-startPage < 100; pulse++) {
                    if (j.optInt("ui")!=0) throw new AssertionError("unexpected mandatory screen");
                    if (!j.optBoolean("forced") && j.optBoolean("input") && j.optBoolean("canSkip"))
                        s.step(12,1);
                    long start = System.nanoTime();
                    j = s.step(0,stepMs).json;
                    long elapsed = System.nanoTime()-start;
                    total += elapsed;
                    int next = j.optInt("transitionSerial");
                    if (next!=serial) {
                        ++changes;
                        cuts.put(elapsed);
                        serial=next;
                    }
                }
                if (j.optInt("page")-startPage < 100 || changes == 0)
                    throw new AssertionError("force scene benchmark failed to cover 100 pages and a scene change");
                JSONObject released = s.step(12,0).json;
                if (released.optBoolean("forced")) throw new AssertionError("force release did not take effect");
                samples.put(new JSONObject().put("pages",j.optInt("page")-startPage).put("cuts",changes)
                        .put("totalNs",total).put("cutNs",cuts).put("decodeCalls",BitmapFactory.decodes-decodes)
                        .put("gcCount",GcSnap.take().countSince(gc)));
            }
        }
        return result.put("rounds",samples);
    }

    static JSONObject scenario(String name) throws Exception {
        checks = 0;
        JSONObject result;
        switch (name) {
            case "reading_static":
                result = loop(name, -1, null, READING_STATIC, false, 0, new StaticGuard(), false);
                break;
            case "typing_isolated":
                result = typingIsolated();
                break;
            case "reading":
                result = loop(name, -1, null, READING, true, stepMs, null, false);
                break;
            case "reading_hold100":
                result = loop(name, -1, null, READING, true, 100, null, false);
                break;
            case "reading_hold250":
                result = loop(name, -1, null, READING, true, 250, null, false);
                break;
            case "typing_hold100":
                result = typingHold(100, 24);
                break;
            case "typing_hold250":
                result = typingHold(250, 40);
                break;
            case "pan":
                result = loop(name, -1, null, PAN, false, 0, new PanGuard(), false);
                break;
            case "lip_static":
                result = loop(name, 2, null, LIP, false, 0, new LipGuard(false), false);
                break;
            case "lip_active":
                result = loop(name, 2, null, LIP, false, 0, new LipGuard(true), true);
                break;
            case "force_scene":
                result = forceScene();
                break;
            case "transition_mask":
                result = transitionMask();
                break;
            case "ui_title":
                result = ui(name, CLEARED, TITLE, null, null);
                break;
            case "ui_menu":
                result = ui(name, null, PAGE_AFTER_PAN, MENU, null);
                break;
            case "ui_config":
                result = ui(name, null, PAGE_AFTER_PAN, CONFIG, null);
                break;
            case "ui_config_tabs":
                result = ui(name, null, PAGE_AFTER_PAN, CONFIG, new UiHook() {
                    final String[] tabs = {"阅读", "画面与操作", "音量与语音"};
                    @Override public void prepare(Session s) { }
                    @Override public void duringSteady(Session s, int i) throws Exception {
                        if (i > 0 && i % 3 == 0) {
                            String tab = tabs[(i / 3) % tabs.length];
                            if (s.entryPointOrNull(tab) != null) s.tap(tab);
                        }
                    }
                });
                break;
            case "ui_slots":
                result = ui(name, null, PAGE_AFTER_PAN, SLOTS, null);
                break;
            case "ui_slots_populated":
                result = ui(name, null, PAGE_AFTER_PAN, SLOTS, new UiHook() {
                    @Override public void prepare(Session s) throws Exception {
                        for (int slot = 1; slot <= 10; slot++) s.step(3, slot);
                    }
                    @Override public void duringSteady(Session s, int i) { }
                });
                break;
            case "ui_history":
                result = ui(name, null, PAGE_AFTER_PAN, HISTORY, null);
                break;
            case "ui_history_300":
                result = ui(name, null, PAGE_AFTER_PAN, HISTORY, new UiHook() {
                    final JSONArray rows = buildHistoryRows(300);
                    final JSONArray voices = buildHistoryVoices(300);
                    @Override public void prepare(Session s) { }
                    @Override public void duringSteady(Session s, int i) throws Exception {
                        if (i == 0) {
                            field(MainActivity.class, "historyRows").set(s.activity, rows);
                            field(MainActivity.class, "historyVoices").set(s.activity, voices);
                            field(MainActivity.class, "historyScroll").setFloat(s.activity, i * 120f);
                            Method inv = s.stage.getClass().getDeclaredMethod("invalidateSurface");
                            inv.setAccessible(true);
                            inv.invoke(s.stage);
                        } else {
                            field(MainActivity.class, "historyScroll").setFloat(s.activity, (i % 8) * 1400f);
                        }
                    }
                });
                break;
            case "ui_extras":
                result = ui(name, CLEARED, TITLE, EXTRAS, null);
                break;
            case "ui_tips":
                result = ui(name, CLEARED, TITLE, TIPS, null);
                break;
            case "ui_tips_page":
                result = ui(name, CLEARED, TITLE, TIPS, new UiHook() {
                    @Override public void prepare(Session s) { }
                    @Override public void duringSteady(Session s, int i) throws Exception {
                        if (i == 2 && s.entryPointOrNull("下一页") != null) s.tap("下一页");
                        else if (i == 5 && s.entryPointOrNull("上一页") != null) s.tap("上一页");
                    }
                });
                break;
            case "save_globals_clean":
                result = saveGlobalsTest(false);
                break;
            case "save_globals_dirty":
                result = saveGlobalsTest(true);
                break;
            case "audio_concurrency": {
                long prev = bench.Hooks.soundMs;
                bench.Hooks.soundMs = 1500;
                try {
                    result = loop(name, -1, null, READING, true, stepMs, null, false);
                } finally {
                    bench.Hooks.soundMs = prev;
                }
                break;
            }
            default:
                throw new IllegalArgumentException(name);
        }
        result.put("checks", checks);
        return result;
    }

    static JSONArray buildHistoryRows(int n) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < n; i++) a.put("历史记录排版测试条目 #" + (i + 1) + " —— 用于测量长列表滚动与裁剪性能。");
        return a;
    }
    static JSONArray buildHistoryVoices(int n) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < n; i++) a.put(i % 3 == 0);
        return a;
    }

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
                case "--ui-rounds": uiRounds = Integer.parseInt(args[++i]); break;
                case "--ui-cycles": uiCycles = Integer.parseInt(args[++i]); break;
                case "--ui-steady": uiSteady = Integer.parseInt(args[++i]); break;
                case "--atlas-loads": atlasLoads = Integer.parseInt(args[++i]); break;
                case "--audio-prepare-ms": audioPrepareMs = Integer.parseInt(args[++i]); break;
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
        if (smoke) { rounds = 1; warmup = 6; frames = 16; uiRounds = 1; uiCycles = 2; uiSteady = 6; atlasLoads = 1; }
        bench.Hooks.frameMs = stepMs;
        try { alloc = new Alloc(); bench.Hooks.alloc = alloc; } catch (Exception | LinkageError e) { alloc = null; bench.Hooks.alloc = null; }

        JSONObject report = new JSONObject();
        JSONObject environment = new JSONObject();
        environment.put("java", System.getProperty("java.version"));
        environment.put("stepMs", (long) stepMs);
        environment.put("warmupFrames", (long) warmup);
        environment.put("frames", (long) frames);
        environment.put("rounds", (long) rounds);
        environment.put("uiRounds", (long) uiRounds);
        environment.put("uiCycles", (long) uiCycles);
        environment.put("uiSteady", (long) uiSteady);
        environment.put("atlasLoads", (long) atlasLoads);
        environment.put("audioPrepareMs", (long) audioPrepareMs);
        environment.put("stageWidth", (long) bench.Hooks.stageWidth);
        environment.put("stageHeight", (long) bench.Hooks.stageHeight);
        environment.put("density", (double) bench.Hooks.density);
        environment.put("allocSupported", alloc != null);
        environment.put("realDecode", bench.Hooks.realDecode);
        environment.put("smoke", smoke);
        report.put("environment", environment);

        JSONObject atlasReport = loadAtlas();
        report.put("atlas", atlasReport);
        if (atlasReport.optBoolean("present") && atlasReport.has("error")) atlas = null;

        Set<String> selected = new java.util.HashSet<String>(Arrays.asList(only.isEmpty() ? SCENARIOS : only.split(",")));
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
        if (!hookUsable()) ok = false;
        report.put("ok", ok);
        System.out.println("BENCH_JSON_BEGIN");
        System.out.println(report.toString());
        System.out.println("BENCH_JSON_END");
        System.out.flush();
        if (!ok) System.exit(3);
    }
}
