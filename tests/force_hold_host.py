"""Standalone Windows Stage + real chapter-one JNI test for 3-finger forced skip.
Supports running against both the unmodified P2.4 rollback baseline (failing-first)
and the fixed higu-runtime source tree. No APK/device actions.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'org/higurashi/aplus/lab'
BUILD = ROOT / 'build'

STUBS = {
    'android/app/Activity': '''package android.app;
public class Activity extends android.content.Context {
    public boolean isFinishing() { return false; }
    public void onBackPressed() { throw new AssertionError("unexpected Activity Back"); }
    public void onWindowFocusChanged(boolean focused) { }
    protected void onResume() { }
    protected void onPause() { }
    protected void onDestroy() { }
    public android.view.Window getWindow() { return new android.view.Window(); }
    public void runOnUiThread(Runnable job) { android.os.Handler.enqueue(android.os.Handler.UI, job, false, 0); }
}''',
    'android/content/Context': '''package android.content;
public class Context {
    public android.content.res.Resources getResources() { return new android.content.res.Resources(); }
    public java.io.File getFilesDir() { return null; }
}''',
    'android/content/res/Resources': '''package android.content.res;
public class Resources {
    public android.util.DisplayMetrics getDisplayMetrics() { return new android.util.DisplayMetrics(); }
}''',
    'android/util/DisplayMetrics': '''package android.util;
public class DisplayMetrics { public float density = 1; }''',
    'android/os/SystemClock': '''package android.os;
public class SystemClock {
    private static long now=100;
    public static long uptimeMillis() { return now; }
    public static long elapsedRealtimeNanos() { return now*1000000; }
    public static void advance(long ms) { now += ms; }
}''',
    'android/os/HandlerThread': '''package android.os;
public class HandlerThread extends Thread {
    public HandlerThread(String name) { super(name); }
    public boolean quitSafely() { return true; }
}''',
    'android/os/Handler': '''package android.os;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
public class Handler {
    public static final int WORK=0, UI=1, ANIMATION=2;
    private static final class Job {
        final Runnable run;
        final long delay;
        Job(Runnable run,long delay) { this.run=run; this.delay=delay; }
    }
    private static final List<ArrayDeque<Job>> queues=Arrays.asList(new ArrayDeque<>(),new ArrayDeque<>(),new ArrayDeque<>());
    public static void enqueue(int lane,Runnable run,boolean first,long delay) {
        if (first) queues.get(lane).addFirst(new Job(run,delay)); else queues.get(lane).addLast(new Job(run,delay));
    }
    public static void remove(int lane,Runnable run) { queues.get(lane).removeIf(j -> j.run == run); }
    public static int size(int lane) { return queues.get(lane).size(); }
    public static void clearAll() { for (ArrayDeque<Job> q : queues) q.clear(); }
    public static void next(int lane) {
        Job job=queues.get(lane).removeFirst();
        SystemClock.advance(job.delay);
        job.run.run();
    }
    public static void drain(int lane) {
        for (int i=0; size(lane)>0; ++i) {
            if (i==200) throw new AssertionError("queue never settles: " + lane);
            next(lane);
        }
    }
    public static void drainWorkAndUi() {
        for (int i=0; size(WORK)>0 || size(UI)>0; ++i) {
            if (i==200) throw new AssertionError("work/ui never settles");
            if (size(WORK)>0) next(WORK);
            else next(UI);
        }
    }
    public boolean post(Runnable job) { enqueue(WORK,job,false,0); return true; }
    public boolean postAtFrontOfQueue(Runnable job) { enqueue(WORK,job,true,0); return true; }
}''',
    'android/view/Window': '''package android.view;
public class Window { public View getDecorView() { return new View(null); } }''',
    'android/view/View': '''package android.view;
import android.content.Context;
import android.os.Handler;
public class View {
    private final Context context;
    public View(Context c) { context=c; }
    public android.content.res.Resources getResources() { return context.getResources(); }
    public static int width=1100, height=480;
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public android.view.Display getDisplay() { return null; }
    public void setSystemUiVisibility(int flags) { }
    public void setBackgroundColor(int color) { }
    public void setImportantForAccessibility(int mode) { }
    public void setContentDescription(CharSequence description) { }
    public void invalidate() { }
    public boolean removeCallbacks(Runnable job) { Handler.remove(Handler.ANIMATION,job); return true; }
    public void postOnAnimation(Runnable job) { Handler.enqueue(Handler.ANIMATION,job,false,16); }
    public boolean postDelayed(Runnable job,long delay) { Handler.enqueue(Handler.ANIMATION,job,false,delay); return true; }
    public boolean onTouchEvent(MotionEvent e) { return false; }
    protected void onSizeChanged(int w,int h,int oldW,int oldH) { }
}''',
    'android/view/Display': '''package android.view;
public class Display { public float getRefreshRate() { return 60; } }''',
    'android/view/MotionEvent': '''package android.view;
public class MotionEvent {
    public static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3,
            ACTION_POINTER_DOWN=5,ACTION_POINTER_UP=6;
    private final int action,index;
    private final int[] ids;
    private final float[] x,y;
    private final long time;
    public MotionEvent(int action,float x,float y,long time) {
        this(action,0,new int[]{1},new float[]{x},new float[]{y},time);
    }
    public MotionEvent(int action,int index,int[] ids,float[] x,float[] y,long time) {
        this.action=action; this.index=index; this.ids=ids.clone(); this.x=x.clone(); this.y=y.clone(); this.time=time;
    }
    public int getActionMasked() { return action; }
    public int getActionIndex() { return index; }
    public int getPointerId(int index) { return ids[index]; }
    public int getPointerCount() { return ids.length; }
    public int findPointerIndex(int id) {
        for (int i=0;i<ids.length;++i) if (ids[i]==id) return i;
        return -1;
    }
    public float getX(int index) { return x[index]; }
    public float getY(int index) { return y[index]; }
    public long getEventTime() { return time; }
}''',
    'android/graphics/Rect': 'package android.graphics; public class Rect { }',
    'android/graphics/Path': 'package android.graphics; public class Path { }',
    'android/graphics/RectF': '''package android.graphics;
public class RectF {
    public float left,top,right,bottom;
    public RectF() { }
    public RectF(float l,float t,float r,float b) { set(l,t,r,b); }
    public void set(float l,float t,float r,float b) { left=l; top=t; right=r; bottom=b; }
    public void setEmpty() { set(0,0,0,0); }
    public boolean isEmpty() { return left>=right || top>=bottom; }
    public float width() { return right-left; }
    public float height() { return bottom-top; }
    public boolean contains(float x,float y) { return x>=left && x<right && y>=top && y<bottom; }
    public float centerX() { return (left+right)*.5f; }
    public float centerY() { return (top+bottom)*.5f; }
}''',
    'android/graphics/Paint': '''package android.graphics;
public class Paint {
    public Paint(int flags) { }
    public void setColor(int color) { }
    public Typeface setTypeface(Typeface face) { return face; }
    public void setTextSize(float size) { }
    public void setShadowLayer(float radius,float x,float y,int color) { }
    public float measureText(String s) { return 20 * s.length(); }
}''',
    'android/text/TextPaint': '''package android.text;
public class TextPaint extends android.graphics.Paint { public TextPaint(int flags) { super(flags); } }''',
    'android/text/StaticLayout': '''package android.text;
public class StaticLayout {
    public static final class Builder {
        public static Builder obtain(CharSequence s,int start,int end,TextPaint p,int width) { return new Builder(); }
        public Builder setIncludePad(boolean includePad) { return this; }
        public Builder setLineSpacing(float add,float mult) { return this; }
        public StaticLayout build() { return new StaticLayout(); }
    }
    public int getHeight() { return 24; }
}''',
    'android/graphics/Typeface': '''package android.graphics;
public class Typeface { public static final Typeface SERIF=new Typeface(); }''',
    'android/graphics/PorterDuff': '''package android.graphics;
public class PorterDuff { public enum Mode { DST_IN } }''',
    'android/graphics/Xfermode': '''package android.graphics;
public class Xfermode { }''',
    'android/graphics/PorterDuffXfermode': '''package android.graphics;
public class PorterDuffXfermode extends Xfermode { public PorterDuffXfermode(PorterDuff.Mode mode) { } }''',
    'android/graphics/ColorFilter': '''package android.graphics;
public class ColorFilter { }''',
    'android/graphics/ColorMatrixColorFilter': '''package android.graphics;
public class ColorMatrixColorFilter extends ColorFilter {
    public ColorMatrixColorFilter(float[] m) { }
    public ColorMatrixColorFilter(ColorMatrix m) { }
}''',
    'android/graphics/ColorMatrix': '''package android.graphics;
public class ColorMatrix {
    public void setScale(float r,float g,float b,float a) { }
    public void setSaturation(float s) { }
}''',
    'android/widget/Toast': '''package android.widget;
public class Toast {
    public static Toast makeText(android.content.Context c,CharSequence s,int duration) { return new Toast(); }
    public void show() { }
}''',
}

BRIDGE = '''package org.higurashi.aplus.lab;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class Bridge implements AutoCloseable {
    static final int REFRESH=22,HISTORY_POLL=23;
    private final long ptr;
    private final Path data;
    private JSONObject config;
    private Screen last;
    int ticks,leftCalls,forceOnCalls,forceOffCalls,suspendCalls,disposeCalls,readSkipCalls,skipUnreadCalls;
    boolean refuseForce;
    Integer overrideUi;
    Boolean overrideCanSkip,overrideInput,overrideTick,overrideLoaded;
    Long overrideUiRequestId;
    JSONArray overrideChoices;
    String overrideLayers;
    boolean simulateScriptClear;
    private native long open(byte[] root,byte[] dir,byte[] id,int level,int chapter);
    private native byte[] frame(long ptr,int op,int value);
    private native byte[] renderFrame(long ptr,int op,int value);
    private native void close(long ptr);
    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private byte[] resolve(byte[] path) {
        Path source=data.resolve(new String(path,StandardCharsets.UTF_8).replace('\\\\','/'));
        return bytes(source.toUri().toString());
    }
    private void sound(int op,int slot,byte[] path,float volume,boolean loop) { }
    private boolean active(int slot) { return false; }
    private boolean pending(int slot) { return false; }
    private float level(int slot) { return 0; }
    Bridge(Path data,Path dir) {
        this.data=data.toAbsolutePath();
        ptr=open(bytes(this.data.toString()),bytes(dir.toAbsolutePath().toString()),bytes(DataProfile.ID),2,1);
        if (ptr==0) throw new AssertionError("JNI open failed");
    }
    Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError("unexpected Android startup"); }
    Bridge(Context c,TreeData tree,File root,int checkpoint,int chapter,String dataId) { throw new AssertionError("unexpected Android startup"); }
    String imageDiagnostics() { return ""; }
    void trimImages() { }
    void setDisplayHeight(int px) { }
    static final class Screen {
        final JSONObject json;
        final boolean deferred=false;
        final Bitmap skin=null,mask=null,titleArt=null,menuSkin=null;
        final Bitmap[] bitmaps=new Bitmap[0],previous=new Bitmap[0],masks=new Bitmap[0];
        final int[] bitmapW=new int[0],bitmapH=new int[0],prevW=new int[0],prevH=new int[0];
        Screen(JSONObject json) { this.json=json; }
    }
    void clearOverrides() {
        overrideUi=null; overrideCanSkip=null; overrideInput=null; overrideTick=null; overrideLoaded=null;
        overrideUiRequestId=null; overrideChoices=null; overrideLayers=null; refuseForce=false; simulateScriptClear=false;
    }
    void resetCounts() { ticks=leftCalls=forceOnCalls=forceOffCalls=suspendCalls=readSkipCalls=skipUnreadCalls=0; }
    Screen step(int op,int value) throws Exception {
        if (op==0) ticks++;
        if (op==1) leftCalls++;
        if (op==9) readSkipCalls++;
        if (op==35) skipUnreadCalls++;
        if (op==12) {
            if (value!=0) forceOnCalls++; else forceOffCalls++;
        }
        int dispatch=op;
        if (op==12 && value!=0 && refuseForce) dispatch=REFRESH;
        byte[] packet=frame(ptr,dispatch,value);
        if (packet==null) throw new AssertionError("missing JNI frame for op=" + op);
        JSONObject json=new JSONObject(new String(packet,StandardCharsets.UTF_8));
        JSONObject next=(JSONObject)json.remove("_config");
        if (next!=null) config=next;
        if (config!=null) {
            java.util.Iterator<String> keys=config.keys();
            while (keys.hasNext()) {
                String key=keys.next();
                json.put(key,config.opt(key));
            }
        }
        if (simulateScriptClear) {
            frame(ptr,12,0);
            json.put("forced",false);
        }
        if (overrideUi!=null) json.put("ui",overrideUi.intValue());
        if (overrideUiRequestId!=null) json.put("uiRequestId",overrideUiRequestId.longValue());
        if (overrideChoices!=null) json.put("choices",overrideChoices);
        if (overrideCanSkip!=null) json.put("canSkip",overrideCanSkip.booleanValue());
        if (overrideInput!=null) json.put("input",overrideInput.booleanValue());
        if (overrideTick!=null) json.put("tick",overrideTick.booleanValue());
        if (overrideLoaded!=null) json.put("loaded",overrideLoaded.booleanValue());
        last=new Screen(json);
        return last;
    }
    Screen rawRefresh() throws Exception { return step(REFRESH,0); }
    void nativeForceClear() { frame(ptr,12,0); }
    void foreground(boolean value) { }
    void pause(boolean value) { }
    void suspendGame() { suspendCalls++; frame(ptr,10,0); }
    void setAudioFrameListener(Runnable r) { }
    void setHistoryOpen(boolean value) { }
    void movie(Consumer<Boolean> listener) { }
    private boolean closed;
    void dispose() { disposeCalls++; close(); }
    @Override public void close() { if (closed) return; closed=true; close(ptr); }
}
'''

FORCE_HOLD_JAVA = r'''package org.higurashi.aplus.lab;

import android.os.Handler;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class ForceHold {
    private static int checks, failures;
    private static final List<String> failLines = new ArrayList<>();
    private final Path data, savesRoot;

    ForceHold(Path data, Path savesRoot) {
        this.data = data;
        this.savesRoot = savesRoot;
    }

    private static boolean check(boolean ok, String label) {
        checks++;
        if (ok) return true;
        failures++;
        String line = "FAIL: " + label;
        failLines.add(line);
        System.out.println(line);
        return false;
    }

    private static void scenario(String name) {
        System.out.println("=== " + name + " ===");
    }

    private static Field field(Object target, String name) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + target.getClass());
    }

    private static final class Harness implements AutoCloseable {
        final MainActivity activity = new MainActivity();
        final Bridge bridge;
        final View stage;
        final Path saves;
        final Map<Integer, float[]> touches = new LinkedHashMap<>();
        long serial = 1;

        Harness(Path data, Path savesRoot) throws Exception {
            Handler.clearAll();
            View.width = 1100;
            View.height = 480;
            saves = Files.createTempDirectory(savesRoot, "fh-saves-");
            bridge = new Bridge(data, saves);
            Bridge.Screen screen = bridge.step(Bridge.REFRESH, 0);
            Class<?> type = Class.forName(MainActivity.class.getName() + "$Stage");
            Constructor<?> ctor = type.getDeclaredConstructor(MainActivity.class);
            ctor.setAccessible(true);
            stage = (View) ctor.newInstance(activity);
            set("stage", stage);
            set("worker", new Handler());
            set("bridge", bridge);
            set("running", true);
            set("active", true);
            set("windowFocused", true);
            set("engineFrame", screen);
            set("engineSerial", 1L);
            install(screen, 1);
            call("refresh");
            drain();
        }

        Object get(String name) throws Exception { return field(activity, name).get(activity); }
        void set(String name, Object value) throws Exception { field(activity, name).set(activity, value); }
        Object getStage(String name) throws Exception { return field(stage, name).get(stage); }
        void setStage(String name, Object value) throws Exception { field(stage, name).set(stage, value); }
        GameUiState ui() throws Exception { return (GameUiState) get("ui"); }
        JSONObject last() throws Exception { return (JSONObject) get("last"); }
        long wantedHold() throws Exception { return (Long) get("wantedHold"); }
        long engineHold() throws Exception { return (Long) get("engineHold"); }
        boolean forceAllowed() throws Exception { return (Boolean) get("forceAllowed"); }
        boolean forced() throws Exception { return last() != null && last().optBoolean("forced"); }
        boolean skipping() throws Exception { return last() != null && last().optBoolean("skip"); }
        long nextSerial() throws Exception {
            long s = (Long) get("engineSerial") + 1;
            set("engineSerial", s);
            return s;
        }
        Object call(String name, Class<?>[] types, Object... args) throws Exception {
            Method m = MainActivity.class.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(activity, args);
        }
        Object call(String name) throws Exception { return call(name, new Class<?>[0]); }
        void install(Bridge.Screen s, long ser) throws Exception {
            call("install", new Class<?>[]{Bridge.Screen.class, long.class}, s, ser);
        }
        void push(GameUiState.Kind k) throws Exception {
            call("push", new Class<?>[]{GameUiState.Kind.class}, k);
        }
        void pop() throws Exception { call("pop"); }
        void refresh() throws Exception { call("refresh"); }
        void drain() { Handler.drainWorkAndUi(); }
        void stepTick() {
            if (Handler.size(Handler.ANIMATION) > 0) Handler.next(Handler.ANIMATION);
            drain();
        }
        void pushSyntheticFrame(Bridge.Screen screen) throws Exception {
            long s = nextSerial();
            set("engineFrame", screen);
            install(screen, s);
            refresh();
            drain();
        }
        void resize(int w, int h) throws Exception {
            int oldW = View.width, oldH = View.height;
            View.width = w;
            View.height = h;
            Method m = stage.getClass().getDeclaredMethod("onSizeChanged", int.class, int.class, int.class, int.class);
            m.setAccessible(true);
            m.invoke(stage, w, h, oldW, oldH);
            drain();
        }
        float[] stagePoint(float fracX, float fracY) throws Exception {
            ScenePainter.StageArea a = (ScenePainter.StageArea) getStage("area");
            return new float[]{a.left + a.width * fracX, a.top + a.height * fracY};
        }
        private MotionEvent build(int action, int activeId) {
            int[] ids = new int[touches.size()];
            float[] xs = new float[touches.size()], ys = new float[touches.size()];
            int i = 0, idx = 0;
            for (Map.Entry<Integer, float[]> e : touches.entrySet()) {
                ids[i] = e.getKey();
                xs[i] = e.getValue()[0];
                ys[i] = e.getValue()[1];
                if (ids[i] == activeId) idx = i;
                i++;
            }
            return new MotionEvent(action, idx, ids, xs, ys, SystemClock.uptimeMillis());
        }
        void down(int id, float x, float y) {
            SystemClock.advance(16);
            boolean first = touches.isEmpty();
            touches.put(id, new float[]{x, y});
            stage.onTouchEvent(build(first ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN, id));
        }
        void move(int id, float x, float y) {
            SystemClock.advance(16);
            touches.put(id, new float[]{x, y});
            stage.onTouchEvent(build(MotionEvent.ACTION_MOVE, id));
        }
        void up(int id) {
            SystemClock.advance(16);
            MotionEvent e = build(touches.size() == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP, id);
            stage.onTouchEvent(e);
            touches.remove(id);
        }
        void cancel() {
            SystemClock.advance(16);
            MotionEvent e = touches.isEmpty()
                ? new MotionEvent(MotionEvent.ACTION_CANCEL, 0, 0, SystemClock.uptimeMillis())
                : build(MotionEvent.ACTION_CANCEL, touches.keySet().iterator().next());
            stage.onTouchEvent(e);
            touches.clear();
        }
        void holdThreeInside() throws Exception {
            float[] p1 = stagePoint(0.25f, 0.45f), p2 = stagePoint(0.45f, 0.45f), p3 = stagePoint(0.65f, 0.45f);
            down(1, p1[0], p1[1]);
            down(2, p2[0], p2[1]);
            down(3, p3[0], p3[1]);
            drain();
        }
        void liftAll() {
            List<Integer> ids = new ArrayList<>(touches.keySet());
            for (int i = ids.size() - 1; i >= 0; i--) up(ids.get(i));
            drain();
        }
        int activeCount() throws Exception {
            Object controls = getStage("controls");
            @SuppressWarnings("unchecked")
            Map<Integer, ?> active = (Map<Integer, ?>) field(controls, "active").get(controls);
            return active.size();
        }
        void clearSessionQuiet() throws Exception {
            call("clearSession");
            drain();
        }
        @Override public void close() {
            try { bridge.close(); } catch (Exception ignored) { }
            Handler.clearAll();
        }
    }

    private static String sceneSignature(JSONObject j) {
        JSONArray layers = j.optJSONArray("layers");
        StringBuilder sb = new StringBuilder();
        sb.append(j.optString("file")).append("|tr=").append(j.optInt("transitionSerial")).append('|');
        if (layers != null) {
            for (int i = 0; i < layers.length(); i++) {
                JSONArray item = layers.optJSONArray(i);
                if (item != null) sb.append(item.optString(7)).append(':').append(item.optString(0)).append(';');
            }
        }
        return sb.toString();
    }

    private void runScenarios1And2() throws Exception {
        scenario("S1+S2+S9: real Ch1 3-finger hold across text, DrawScene/DrawSceneWithMask & consecutive transitions");
        try (Harness h = new Harness(data, savesRoot)) {
            int startPc = h.last().optInt("pc");
            int startPage = h.last().optInt("page");
            String startScene = sceneSignature(h.last());
            h.holdThreeInside();
            check(h.forced(), "S1: 3-finger hold activates forced=true on real Ch1 frame");
            check(h.wantedHold() != 0, "S1: wantedHold != 0 after 3-finger hold");
            check(h.bridge.forceOnCalls == 1, "S1: single op=12(1) engages hold, got " + h.bridge.forceOnCalls);

            int sceneChanges = 0, pageChanges = 0, transitionSeen = 0, dropSeen = 0;
            String prevScene = startScene;
            int prevPage = startPage;
            boolean everStoppedBeforeTransition = false, loggedDrop = false;
            for (int i = 0; i < 160; i++) {
                if (h.ui().current().kind != GameUiState.Kind.NORMAL) break;
                if (Handler.size(Handler.ANIMATION) == 0) {
                    everStoppedBeforeTransition = true;
                    break;
                }
                h.stepTick();
                JSONObject j = h.last();
                if (j.optBoolean("canSkip") && j.optBoolean("input") && j.optInt("ui") == 0) {
                    if (!j.optBoolean("forced")) {
                        dropSeen++;
                        if (!loggedDrop) {
                            loggedDrop = true;
                            System.out.printf("  first-drop: i=%d file=%s pc=%d page=%d wait=%d canSkip=%s input=%s tick=%s forced=%s%n",
                                    i, j.optString("file"), j.optInt("pc"), j.optInt("page"), j.optInt("wait"),
                                    j.optBoolean("canSkip"), j.optBoolean("input"), j.optBoolean("tick"), j.optBoolean("forced"));
                        }
                    }
                }
                if (j.has("transitionProgress")) transitionSeen++;
                String sig = sceneSignature(j);
                if (!sig.equals(prevScene)) {
                    sceneChanges++;
                    prevScene = sig;
                }
                if (j.optInt("page") != prevPage) {
                    pageChanges++;
                    prevPage = j.optInt("page");
                }
                if (sceneChanges >= 3 && pageChanges >= 3 && i >= 120) break;
            }
            System.out.printf("  info: ticks=%d pc %d->%d page %d->%d pageChanges=%d sceneChanges=%d transitions=%d droppedForced=%d active=%d forced=%s%n",
                    h.bridge.ticks, startPc, h.last().optInt("pc"), startPage, h.last().optInt("page"),
                    pageChanges, sceneChanges, transitionSeen, dropSeen, h.activeCount(), h.forced());
            check(!everStoppedBeforeTransition, "S1/S2: tick clock must not stall while holding 3 fingers");
            check(pageChanges >= 2, "S1/S2: script advances through multiple pages while holding 3 fingers, got " + pageChanges);
            check(sceneChanges >= 1, "S1: real scene change occurred during forced skip, got " + sceneChanges);
            check(sceneChanges >= 2 || pageChanges >= 5, "S2: multiple consecutive transitions occurred, scenes=" + sceneChanges + " pages=" + pageChanges);
            check(dropSeen == 0, "S1/S2: forced stayed true on all skippable ui=0 frames, drops=" + dropSeen);
            check(h.activeCount() == 3, "S1/S2: all 3 active pointers survived real transitions, got " + h.activeCount());
            check(h.bridge.leftCalls == 0, "S9: zero duplicate left-clicks during forced skip transitions, got " + h.bridge.leftCalls);
            h.liftAll();
            check(!h.forced() && h.wantedHold() == 0, "S1/S2: lifting all fingers cleanly stops forced skip");
            check(h.bridge.leftCalls == 0, "S9: lifting after 3-finger hold emits zero left-clicks");
        }
    }

    private void runScenario3() throws Exception {
        scenario("S3: ui=0 transitions, SetValidityOfSkipping(F->T), SetValidityOfInput(F->T), ui=0->ui!=0->ui=0, loaded=true, OOB pointer");
        // S3a: SetValidityOfSkipping(FALSE) -> TRUE (settled tick=false on return)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            check(h.forced(), "S3a: initial hold forced=true");
            int onBefore = h.bridge.forceOnCalls, offBefore = h.bridge.forceOffCalls;
            h.bridge.simulateScriptClear = true;
            h.bridge.overrideCanSkip = false;
            h.bridge.overrideTick = false;
            Bridge.Screen dis = h.bridge.rawRefresh();
            h.pushSyntheticFrame(dis);
            check(!h.forced(), "S3a: forced is false while canSkip=false");
            check(h.activeCount() == 3, "S3a: active pointers kept while canSkip=false");
            check(h.bridge.forceOnCalls == onBefore, "S3a: must not send op=12(1) while canSkip=false");
            check(h.wantedHold() != 0, "S3a: wantedHold retained while canSkip=false");

            // Now SetValidityOfSkipping(TRUE): canSkip returns true, native forceSkip_ is STILL false, tick=false (settled Wait::Click)!
            h.bridge.simulateScriptClear = false;
            h.bridge.nativeForceClear();
            h.bridge.overrideCanSkip = true;
            h.bridge.overrideTick = false;
            Bridge.Screen re = h.bridge.rawRefresh();
            check(!re.json.optBoolean("forced") && re.json.optBoolean("canSkip"), "S3a: setup confirms native forced=false right after SetValidityOfSkipping(TRUE)");
            h.pushSyntheticFrame(re);
            check(h.forced(), "S3a: re-engaged forced=true after SetValidityOfSkipping(TRUE) even when tick=false");
            check(h.bridge.forceOnCalls == onBefore + 1, "S3a: exactly one re-engage op=12(1) sent, delta=" + (h.bridge.forceOnCalls - onBefore));
            check(h.bridge.leftCalls == 0, "S3a/S9: zero left-clicks during SetValidityOfSkipping(F->T)");
            // Lifting 3 -> 2 must immediately stop.
            h.up(3); h.drain();
            check(!h.forced() && h.wantedHold() == 0, "S3a: 3->2 stops re-engaged hold");
            check(h.bridge.forceOffCalls > offBefore, "S3a: op=12(0) sent on 3->2");
            h.liftAll();
        }

        // S3b: SetValidityOfInput(FALSE) -> TRUE (with tick=true re-engage path)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            check(h.forced(), "S3b: initial hold forced=true");
            int onBefore = h.bridge.forceOnCalls;
            h.bridge.simulateScriptClear = true;
            h.bridge.overrideInput = false;
            h.bridge.overrideTick = true;
            h.pushSyntheticFrame(h.bridge.rawRefresh());
            check(!h.forced() && h.activeCount() == 3, "S3b: forced=false and 3 pointers kept while input=false");
            check(h.bridge.forceOnCalls == onBefore, "S3b: no op=12(1) while input=false");

            h.bridge.simulateScriptClear = false;
            h.bridge.nativeForceClear();
            h.bridge.overrideInput = true;
            h.bridge.overrideTick = true;
            Bridge.Screen re = h.bridge.rawRefresh();
            h.pushSyntheticFrame(re);
            check(h.forced(), "S3b: re-engaged forced=true after SetValidityOfInput(TRUE)");
            check(h.bridge.forceOnCalls == onBefore + 1, "S3b: single op=12(1) on SetValidityOfInput(TRUE), delta=" + (h.bridge.forceOnCalls - onBefore));
            h.liftAll();
        }

        // S3c: ui=0 -> ui=6 (CHOICE) -> ui=0 (install changed=true)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            check(h.forced(), "S3c: initial hold forced=true");
            int onBefore = h.bridge.forceOnCalls;
            h.bridge.simulateScriptClear = true;
            h.bridge.overrideUi = 6;
            h.bridge.overrideUiRequestId = 9001L;
            h.bridge.overrideChoices = new JSONArray("[\"A\",\"B\"]");
            h.pushSyntheticFrame(h.bridge.rawRefresh());
            check(h.ui().current().kind == GameUiState.Kind.CHOICE, "S3c: entered CHOICE");
            check(!h.forced(), "S3c: forced released behind CHOICE");
            check(h.activeCount() == 3, "S3c: 3 active pointers survived ui=0->ui=6");
            check(h.wantedHold() != 0, "S3c: wantedHold retained during CHOICE");

            h.bridge.clearOverrides();
            h.bridge.nativeForceClear();
            h.pushSyntheticFrame(h.bridge.rawRefresh());
            check(h.ui().current().kind == GameUiState.Kind.NORMAL, "S3c: returned to NORMAL");
            check(h.forced(), "S3c: re-engaged forced=true after ui=6->ui=0");
            check(h.bridge.forceOnCalls == onBefore + 1, "S3c: single re-engage op=12(1), delta=" + (h.bridge.forceOnCalls - onBefore));
            check(h.bridge.leftCalls == 0, "S3c/S9: zero left-clicks across ui=0->6->0");
            h.liftAll();
        }

        // S3d: loaded=true (install changed=true)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            check(h.forced(), "S3d: initial hold forced=true");
            int onBefore = h.bridge.forceOnCalls;
            h.bridge.nativeForceClear();
            h.bridge.overrideLoaded = true;
            h.pushSyntheticFrame(h.bridge.rawRefresh());
            h.bridge.clearOverrides();
            check(h.activeCount() == 3, "S3d: 3 active pointers survived loaded=true install(changed=true)");
            check(h.forced(), "S3d: forced re-engaged after loaded=true");
            check(h.bridge.forceOnCalls == onBefore + 1, "S3d: single re-engage op=12(1) after load, delta=" + (h.bridge.forceOnCalls - onBefore));
            h.liftAll();
        }

        // S3e: zero retry spin if native persistently refuses FORCE_SKIP(1) on same frame (both settled and ticking)
        try (Harness h = new Harness(data, savesRoot)) {
            h.bridge.refuseForce = true;
            h.holdThreeInside();
            h.refresh(); h.drain();
            h.refresh(); h.drain();
            int firstAttempts = h.bridge.forceOnCalls;
            check(firstAttempts == 1, "S3e: at most 1 FORCE_SKIP(1) attempt without retry spin (settled), got " + firstAttempts);
            h.bridge.overrideTick = true;
            h.pushSyntheticFrame(h.bridge.rawRefresh());
            for (int i = 0; i < 4; i++) h.stepTick();
            check(h.bridge.forceOnCalls == 1, "S3e: at most 1 FORCE_SKIP(1) attempt without retry spin (ticking), got " + h.bridge.forceOnCalls);
            h.liftAll();
        }
        // S3g: no spurious WORK runnable when transitioning UI without an active hold
        try (Harness h = new Harness(data, savesRoot)) {
            check(Handler.size(Handler.WORK) == 0, "S3g: clean WORK queue before transitions");
            h.push(GameUiState.Kind.GAME_MENU);
            check(Handler.size(Handler.WORK) == 0, "S3g: push(GAME_MENU) with no hold posts 0 WORK jobs, got " + Handler.size(Handler.WORK));
            h.pop();
            check(Handler.size(Handler.WORK) == 0, "S3g: pop(GAME_MENU) with no hold posts 0 WORK jobs");
            h.call("confirm", new Class<?>[]{String.class, String.class, String.class, Runnable.class},
                    "T", "S", "Y", (Runnable) () -> {});
            check(Handler.size(Handler.WORK) == 0, "S3g: confirm() with no hold posts 0 WORK jobs, got " + Handler.size(Handler.WORK));
            h.call("dismissConfirmation", new Class<?>[]{boolean.class}, false);
            check(Handler.size(Handler.WORK) == 0, "S3g: dismissConfirmation() with no hold posts 0 WORK jobs");
            h.bridge.overrideUi = 6;
            h.bridge.overrideUiRequestId = 9002L;
            h.bridge.overrideChoices = new JSONArray("[\"A\"]");
            Bridge.Screen choice = h.bridge.rawRefresh();
            long s = h.nextSerial();
            h.set("engineFrame", choice);
            h.install(choice, s);
            h.refresh();
            check(Handler.size(Handler.WORK) == 0, "S3g: install(changed) with no hold posts 0 WORK jobs, got " + Handler.size(Handler.WORK));
            h.bridge.clearOverrides();
        }

        // S3f: out-of-bounds 3rd/4th pointer ignored instead of wiping live pointers 1 & 2 (or 1,2,3)
        try (Harness h = new Harness(data, savesRoot)) {
            h.resize(1280, 480); // creates wide letterbox bars on left & right
            ScenePainter.StageArea a = (ScenePainter.StageArea) h.getStage("area");
            check(a.left > 10, "S3f: letterbox bar exists left=" + a.left);
            float[] p1 = h.stagePoint(0.25f, 0.5f), p2 = h.stagePoint(0.55f, 0.5f), p3 = h.stagePoint(0.75f, 0.5f);
            h.down(1, p1[0], p1[1]);
            h.down(2, p2[0], p2[1]);
            h.down(3, 5, 240); // outside area in left letterbox
            h.drain();
            check(h.activeCount() == 2, "S3f: OOB 3rd pointer ignored without wiping pointers 1&2, got " + h.activeCount());
            check(!h.forced(), "S3f: OOB 3rd pointer does not trigger hold");
            h.up(3);
            h.down(3, p3[0], p3[1]); // now inside area
            h.drain();
            check(h.activeCount() == 3 && h.forced(), "S3f: valid 3rd pointer engages hold with retained 1&2");
            h.down(4, 5, 240); // 4th palm OOB
            h.drain();
            check(h.activeCount() == 3 && h.forced(), "S3f: OOB 4th pointer does not break active 3-finger hold");
            h.liftAll();
        }
    }

    private void runScenario4() throws Exception {
        scenario("S4: menu/dialog state refresh, onSizeChanged, surface redraw, dialog dismiss, busy command");
        // S4a: onSizeChanged
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            int offBefore = h.bridge.forceOffCalls;
            h.resize(1280, 720);
            check(h.activeCount() == 3 && h.forced(), "S4a: onSizeChanged keeps 3 pointers and forced=true");
            check(h.bridge.forceOffCalls == offBefore, "S4a: onSizeChanged does not release engine hold");
            h.liftAll();
            check(!h.forced() && h.bridge.leftCalls == 0, "S4a/S9: lift after onSizeChanged emits zero left-clicks");
        }
        // S4b: Surface redraw
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            h.setStage("surfaceDirty", true);
            h.refresh(); h.drain();
            check(h.activeCount() == 3 && h.forced(), "S4b: surface redraw keeps 3 pointers and forced=true");
            h.liftAll();
        }
        // S4c: Game menu push/pop
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            int onBefore = h.bridge.forceOnCalls;
            h.push(GameUiState.Kind.GAME_MENU);
            h.refresh(); h.drain();
            check(h.ui().current().kind == GameUiState.Kind.GAME_MENU, "S4c: pushed GAME_MENU");
            check(!h.forced() && h.activeCount() == 3, "S4c: GAME_MENU releases forced skip while keeping 3 pointers");
            h.pop();
            h.drain();
            check(h.ui().current().kind == GameUiState.Kind.NORMAL && h.forced(), "S4c: pop GAME_MENU re-engages forced=true");
            check(h.bridge.forceOnCalls == onBefore + 1, "S4c: pop GAME_MENU sends one op=12(1)");
            h.liftAll();
            check(!h.forced() && h.bridge.leftCalls == 0, "S4c/S9: lift emits zero left-clicks");
        }
        // S4d: Confirmation dialog open/dismiss
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            int onBefore = h.bridge.forceOnCalls;
            h.call("confirm", new Class<?>[]{String.class, String.class, String.class, Runnable.class},
                    "T", "S", "Y", (Runnable) () -> {});
            h.drain();
            check(h.get("prompt") != null && !h.forced() && h.activeCount() == 3, "S4d: confirm releases forced skip and keeps 3 pointers");
            h.call("dismissConfirmation", new Class<?>[]{boolean.class}, false);
            h.drain();
            check(h.get("prompt") == null && h.forced(), "S4d: dismissConfirmation re-engages forced=true");
            check(h.bridge.forceOnCalls == onBefore + 1, "S4d: dismissConfirmation sends one op=12(1)");
            h.liftAll();
            check(!h.forced() && h.bridge.leftCalls == 0, "S4d/S9: lift emits zero left-clicks");
        }
        // S4e: HOST_MENU (accepting=false -> true)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            int onBefore = h.bridge.forceOnCalls;
            h.push(GameUiState.Kind.HOST_MENU);
            h.refresh(); h.drain();
            check(!h.forced() && h.activeCount() == 3, "S4e: HOST_MENU releases forced skip and keeps 3 pointers");
            h.pop();
            h.drain();
            check(h.forced(), "S4e: dismissing HOST_MENU re-engages forced=true");
            check(h.bridge.forceOnCalls == onBefore + 1, "S4e: dismissing HOST_MENU sends one op=12(1)");
            h.liftAll();
            check(!h.forced() && h.bridge.leftCalls == 0, "S4e/S9: lift emits zero left-clicks");
        }
        // S4f: Busy command (SAVE_LIST op=16)
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            int onBefore = h.bridge.forceOnCalls;
            Method cmd = MainActivity.class.getDeclaredMethod("command", int.class, int.class);
            cmd.setAccessible(true);
            check((Boolean) cmd.invoke(h.activity, 16, 0), "S4f: SAVE_LIST command accepted");
            check(h.activeCount() == 3, "S4f: command busy keeps 3 active pointers");
            h.drain();
            check(h.forced(), "S4f: forced re-engages after command completes");
            check(h.bridge.forceOnCalls == onBefore + 1, "S4f: single op=12(1) after command");
            h.liftAll();
            check(!h.forced() && h.bridge.leftCalls == 0, "S4f/S9: lift emits zero left-clicks");
        }
    }

    private void runScenario5() throws Exception {
        scenario("S5: 3->2 immediate stop; 2->3 across changed page/ui.revision() immediate re-enable");
        try (Harness h = new Harness(data, savesRoot)) {
            h.holdThreeInside();
            check(h.forced(), "S5: initial 3-finger hold forced=true");
            int offBefore = h.bridge.forceOffCalls;
            h.up(3);
            h.drain();
            check(!h.forced() && h.wantedHold() == 0 && h.engineHold() == 0, "S5: 3->2 immediately stops forced skip");
            check(h.bridge.forceOffCalls > offBefore, "S5: 3->2 sends op=12(0)");

            // Change ui.revision() and page while fingers 1 & 2 stay down.
            h.push(GameUiState.Kind.GAME_MENU); h.refresh(); h.drain();
            h.pop(); h.drain();
            if (h.ui().current().kind == GameUiState.Kind.NORMAL) {
                h.bridge.step(1, 0); // advance real page while 2 fingers held
            }
            int leftBeforePress = h.bridge.leftCalls;
            Bridge.Screen next = h.bridge.rawRefresh();
            h.pushSyntheticFrame(next);
            check(h.activeCount() == 2 && !h.forced(), "S5: 2 fingers remain active across revision/page change without holding");

            float[] p3 = h.stagePoint(0.70f, 0.45f);
            h.down(3, p3[0], p3[1]);
            h.drain();
            check(h.forced() && h.activeCount() == 3, "S5: 2->3 across changed page & ui.revision() immediately re-enables forced=true");
            check(h.bridge.leftCalls == leftBeforePress, "S5/S9: zero left-clicks");
            h.liftAll();
        }
    }

    private void runScenario6() throws Exception {
        scenario("S6: ACTION_CANCEL, focus loss, onPause, clearSession, onDestroy -> clean zero state");
        String[] modes = {"cancel", "unfocus", "pause", "clearSession", "destroy"};
        for (String mode : modes) {
            try (Harness h = new Harness(data, savesRoot)) {
                h.holdThreeInside();
                check(h.forced() && h.activeCount() == 3, "S6(" + mode + "): active 3-finger hold");
                int offBefore = h.bridge.forceOffCalls, suspendBefore = h.bridge.suspendCalls;
                switch (mode) {
                    case "cancel":
                        h.cancel();
                        h.drain();
                        break;
                    case "unfocus":
                        h.activity.onWindowFocusChanged(false);
                        h.drain();
                        break;
                    case "pause":
                        h.activity.onPause();
                        h.drain();
                        break;
                    case "clearSession":
                        h.clearSessionQuiet();
                        break;
                    case "destroy":
                        h.activity.onDestroy();
                        h.drain();
                        break;
                }
                check(h.activeCount() == 0, "S6(" + mode + "): active pointers cleared to 0, got " + h.activeCount());
                check(h.wantedHold() == 0, "S6(" + mode + "): wantedHold cleared to 0");
                check(h.engineHold() == 0, "S6(" + mode + "): engineHold cleared to 0");
                if ("pause".equals(mode)) {
                    check(h.bridge.suspendCalls > suspendBefore, "S6(pause): suspendGame called");
                } else if ("clearSession".equals(mode) || "destroy".equals(mode)) {
                    check(h.bridge.disposeCalls >= 1, "S6(" + mode + "): bridge disposed");
                    continue;
                } else {
                    check(!h.forced(), "S6(" + mode + "): forced=false");
                    check(h.bridge.forceOffCalls > offBefore, "S6(" + mode + "): op=12(0) sent");
                }
                if ("unfocus".equals(mode)) {
                    h.activity.onWindowFocusChanged(true);
                    h.drain();
                } else if ("pause".equals(mode)) {
                    h.activity.onResume();
                    h.drain();
                }
                check(!h.forced() && h.wantedHold() == 0, "S6(" + mode + "): no stuck skip after recovery");
                // Ghost pointer check: sending only 2 fresh fingers must NOT trigger hold.
                h.touches.clear();
                float[] p1 = h.stagePoint(0.3f, 0.5f), p2 = h.stagePoint(0.6f, 0.5f);
                h.down(11, p1[0], p1[1]);
                h.down(12, p2[0], p2[1]);
                h.drain();
                check(!h.forced() && h.activeCount() == 2, "S6(" + mode + "): no ghost pointer after recovery");
                h.liftAll();
                check(h.bridge.leftCalls == 0, "S6(" + mode + "): zero spurious left-clicks");
            }
        }
    }

    private void runScenario7() throws Exception {
        scenario("S7: 1/2 fingers never trigger hold; tap, 2-finger right-click, swipe history unchanged");
        try (Harness h = new Harness(data, savesRoot)) {
            float[] p1 = h.stagePoint(0.4f, 0.5f), p2 = h.stagePoint(0.5f, 0.5f);
            // Single tap advances
            h.down(1, p1[0], p1[1]);
            h.up(1);
            h.drain();
            check(h.bridge.leftCalls == 1 && h.bridge.forceOnCalls == 0, "S7: single tap emits 1 left-click, 0 force holds");

            // Quick 2-finger tap opens HIDDEN_WINDOW (right-click)
            h.bridge.resetCounts();
            h.down(1, p1[0], p1[1]);
            h.down(2, p2[0], p2[1]);
            h.up(2);
            h.up(1);
            h.drain();
            check(h.ui().current().kind == GameUiState.Kind.HIDDEN_WINDOW, "S7: quick 2-finger tap triggers right-click");
            check(h.bridge.forceOnCalls == 0 && h.bridge.leftCalls == 0, "S7: 2-finger tap emits 0 force holds & 0 left-clicks");
            h.down(1, p1[0], p1[1]); h.up(1); h.drain();
            check(h.ui().current().kind == GameUiState.Kind.NORMAL, "S7: tap restores NORMAL from HIDDEN_WINDOW");

            // Slow 2-finger hold never triggers hold or right-click
            h.bridge.resetCounts();
            h.down(1, p1[0], p1[1]);
            h.down(2, p2[0], p2[1]);
            SystemClock.advance(300);
            h.drain();
            check(!h.forced() && h.bridge.forceOnCalls == 0, "S7: slow 2-finger hold never triggers forced skip");
            h.up(2); h.up(1); h.drain();
            check(h.ui().current().kind == GameUiState.Kind.NORMAL && h.bridge.leftCalls == 0, "S7: slow 2-finger lift does not tap or right-click");

            // Vertical swipe opens history
            h.bridge.resetCounts();
            h.down(1, p1[0], p1[1]);
            h.move(1, p1[0], p1[1] - 80);
            h.up(1);
            h.drain();
            check(h.ui().current().kind == GameUiState.Kind.HISTORY, "S7: vertical swipe opens HISTORY");
            check(h.bridge.forceOnCalls == 0 && h.bridge.leftCalls == 0, "S7: swipe emits 0 force holds & 0 left-clicks");
        }
    }

    private void runScenario8() throws Exception {
        scenario("S8: separation from op=9 (READ_SKIP) and op=35 (SKIP_UNREAD)");
        try (Harness h = new Harness(data, savesRoot)) {
            Method cmd = MainActivity.class.getDeclaredMethod("command", int.class, int.class);
            cmd.setAccessible(true);
            cmd.invoke(h.activity, 9, 0); h.drain();
            cmd.invoke(h.activity, 35, 0); h.drain();
            check(!h.skipping() && !h.forced(), "S8: both read-skip and forced-skip start false");

            // 3-finger hold turns forced=true while skip stays false
            h.holdThreeInside();
            check(h.forced() && !h.skipping(), "S8: 3-finger hold sets forced=true, skip=false");

            // Toggling op=35 (SKIP_UNREAD) and op=9(0) cannot cancel active 3-finger hold
            cmd.invoke(h.activity, 35, 1); h.drain();
            check(h.forced() && h.last().optBoolean("skipUnread"), "S8: toggling skipUnread=1 keeps 3-finger hold active");
            cmd.invoke(h.activity, 35, 0); h.drain();
            check(h.forced() && !h.last().optBoolean("skipUnread"), "S8: toggling skipUnread=0 keeps 3-finger hold active");
            cmd.invoke(h.activity, 9, 0); h.drain();
            check(h.forced(), "S8: op=9(0) cannot cancel 3-finger hold");

            // Release 3->2 stops forced without setting skip
            h.up(3); h.drain();
            check(!h.forced() && !h.skipping(), "S8: 3->2 stops forced, skip stays false");
            h.liftAll();

            // Toggling op=9(1) / op=35(1) cannot fake forced=true
            cmd.invoke(h.activity, 35, 1); h.drain();
            cmd.invoke(h.activity, 9, 1); h.drain();
            check(!h.forced(), "S8: op=9(1)/op=35(1) cannot fake forced=true without 3 fingers");
            cmd.invoke(h.activity, 9, 0); h.drain();
            cmd.invoke(h.activity, 35, 0); h.drain();
            check(!h.forced() && !h.skipping(), "S8: clean reset");
        }
    }

    public static void main(String[] args) throws Exception {
        System.load(Paths.get(args[0]).toAbsolutePath().toString());
        Path data = Paths.get(args[1]).toAbsolutePath();
        Path out = Paths.get(args[2]).toAbsolutePath();
        ForceHold suite = new ForceHold(data, out);
        suite.runScenarios1And2();
        suite.runScenario3();
        suite.runScenario4();
        suite.runScenario5();
        suite.runScenario6();
        suite.runScenario7();
        suite.runScenario8();
        System.out.printf("SUMMARY: %d checks, %d failures%n", checks, failures);
        if (failures > 0) {
            throw new AssertionError(failures + " force-hold check(s) failed");
        }
        System.out.println("PASS ForceHold all 9 scenarios");
    }
}
'''

JSON = r'''package org.json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
final class Parser {
    private final String text;
    private int pos;
    Parser(String text) { this.text=text; }
    private char next() {
        while (pos<text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        return text.charAt(pos++);
    }
    private void expect(char ch) { if (next()!=ch) throw new IllegalArgumentException("JSON at " + pos); }
    Object value() {
        char c=next();
        switch (c) {
            case '{': {
                Map<String,Object> map=new LinkedHashMap<>();
                if (next()=='}') return new JSONObject(map);
                pos--;
                do { expect('"'); String key=string(); expect(':'); map.put(key,value()); c=next(); } while (c==',');
                if (c!='}') throw new IllegalArgumentException("JSON object at " + pos);
                return new JSONObject(map);
            }
            case '[': {
                List<Object> list=new ArrayList<>();
                if (next()==']') return new JSONArray(list);
                pos--;
                do { list.add(value()); c=next(); } while (c==',');
                if (c!=']') throw new IllegalArgumentException("JSON array at " + pos);
                return new JSONArray(list);
            }
            case '"': return string();
            default:
                int start=pos-1;
                while (pos<text.length() && ",]} \n\r\t".indexOf(text.charAt(pos))<0) pos++;
                String word=text.substring(start,pos);
                if (word.equals("true")) return true;
                if (word.equals("false")) return false;
                if (word.equals("null")) return null;
                if (word.indexOf('.')<0 && word.indexOf('e')<0 && word.indexOf('E')<0) return Long.valueOf(word);
                return Double.valueOf(word);
        }
    }
    private String string() {
        StringBuilder s=new StringBuilder();
        for (;;) {
            char c=text.charAt(pos++);
            if (c=='"') return s.toString();
            if (c=='\\') {
                c=text.charAt(pos++);
                switch (c) {
                    case 'u': c=(char)Integer.parseInt(text.substring(pos,pos+4),16); pos+=4; break;
                    case 'n': c='\n'; break;
                    case 'r': c='\r'; break;
                    case 't': c='\t'; break;
                    case 'f': c='\f'; break;
                    case 'b': c='\b'; break;
                    case '"': case '\\': case '/': break;
                    default: throw new IllegalArgumentException("JSON escape at " + pos);
                }
            }
            s.append(c);
        }
    }
}
'''


def write(base, name, content):
    path = base / (name + '.java')
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding='utf8')
    return path


def write_shims(gen, platform):
    stubs = [write(gen, k, v) for k, v in platform.items()]
    stubs += [write(gen, 'org/json/Parser', JSON)]
    stubs += [write(gen, 'org/json/JSONObject', '''package org.json;
import java.util.Map;
public class JSONObject {
    private final Map<String,Object> map;
    public JSONObject(String text) { map=((JSONObject)new Parser(text).value()).map; }
    JSONObject(Map<String,Object> map) { this.map=map; }
    public JSONObject put(String s,boolean v) { return put(s,Boolean.valueOf(v)); }
    public JSONObject put(String s,int v) { return put(s,Integer.valueOf(v)); }
    public JSONObject put(String s,long v) { return put(s,Long.valueOf(v)); }
    public JSONObject put(String s,Object v) { map.put(s,v); return this; }
    public Object remove(String s) { return map.remove(s); }
    public java.util.Iterator<String> keys() { return map.keySet().iterator(); }
    public boolean has(String s) { return map.containsKey(s); }
    public Object opt(String s) { return map.get(s); }
    public boolean optBoolean(String s) { return optBoolean(s,false); }
    public boolean optBoolean(String s,boolean d) { Object v=map.get(s); return v instanceof Boolean ? (Boolean)v : d; }
    public double optDouble(String s,double d) { Object v=map.get(s); return v instanceof Number ? ((Number)v).doubleValue() : d; }
    public int optInt(String s) { return optInt(s,0); }
    public int optInt(String s,int d) { return (int)optLong(s,d); }
    public long optLong(String s) { return optLong(s,0); }
    public long optLong(String s,long d) { Object v=map.get(s); return v instanceof Number ? ((Number)v).longValue() : d; }
    public String optString(String s) { return optString(s,""); }
    public String optString(String s,String d) { Object v=map.get(s); return v!=null ? v.toString() : d; }
    public JSONArray optJSONArray(String s) { Object v=map.get(s); return v instanceof JSONArray ? (JSONArray)v : null; }
    public JSONObject optJSONObject(String s) { Object v=map.get(s); return v instanceof JSONObject ? (JSONObject)v : null; }
}'''), write(gen, 'org/json/JSONArray', '''package org.json;
import java.util.List;
public class JSONArray {
    private final List<Object> list;
    public JSONArray(String text) { list=((JSONArray)new Parser(text).value()).list; }
    JSONArray(List<Object> list) { this.list=list; }
    public Object opt(int i) { return get(i); }
    private Object get(int i) { return i>=0 && i<list.size() ? list.get(i) : null; }
    public int length() { return list.size(); }
    public JSONArray optJSONArray(int i) { Object v=get(i); return v instanceof JSONArray ? (JSONArray)v : null; }
    public int optInt(int i) { return optInt(i,0); }
    public int optInt(int i,int d) { return (int)optDouble(i,d); }
    public double optDouble(int i,double d) { Object v=get(i); return v instanceof Number ? ((Number)v).doubleValue() : d; }
    public JSONObject optJSONObject(int i) { Object v=get(i); return v instanceof JSONObject ? (JSONObject)v : null; }
    public String optString(int i) { Object v=get(i); return v!=null ? v.toString() : ""; }
    public boolean optBoolean(int i) { return Boolean.TRUE.equals(get(i)); }
}''')]
    return stubs


def run():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--source', type=Path, default=ROOT, help='higu-runtime or its P2.4 rollback snapshot')
    ap.add_argument('--data', type=Path, required=True, help='local chapter-one StreamingAssets')
    ap.add_argument('--dll', type=Path, help='optional already built matching desktop JNI')
    ap.add_argument('--out', type=Path, required=True, help='new directory under higu-runtime/build')
    args = ap.parse_args()
    source, data, out = (p.resolve() for p in (args.source, args.data, args.out))
    if not out.is_relative_to(BUILD) or not data.is_dir() or out.exists():
        ap.error('expected chapter-one data and a new isolated build directory')
    out.mkdir(parents=True)
    kit = ROOT / 'local/android-tools/downloads'
    sdk = kit / 'platform-35_r02/extracted/android-35/android.jar'
    classes, shims, gen = (out / n for n in ('classes', 'shims', 'shim-source'))
    dll = args.dll.resolve() if args.dll else out / 'higu.dll'
    env = dict(os.environ)
    env['PATH'] = os.pathsep.join(['C:/msys64/mingw64/bin', env['PATH']])

    with (out / 'run.log').open('x', encoding='utf8') as log:
        def command(*argv):
            argv = [str(a) for a in argv]
            print(subprocess.list2cmdline(argv), file=log, flush=True)
            argv[0] = shutil.which(argv[0], path=env['PATH']) or argv[0]
            result = subprocess.run(argv, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            output = result.stdout.decode('utf8', errors='replace')
            print(output, end='')
            print(output, end='', file=log, flush=True)
            result.check_returncode()

        if args.dll is None:
            generated = out / 'profiles.h'
            generated.write_text('#include "mgfile.h"\n#include <stdexcept>\n'
                                 'inline const mg::Opcodes& profileFor(int c) {\n'
                                 ' if (c != 1) throw std::invalid_argument("unsupported chapter");\n'
                                 ' return mg::mgOpcodes();\n}\n', encoding='ascii')
            native = source / 'runtime/mg/src'
            names = 'script memory util scene text assets json game commands save mgfile chapter_profile log_stderr'.split()
            rel = lambda p: os.path.relpath(p, ROOT.parent)
            jdk = Path(env['JAVA_HOME'])
            command('g++', '-std=c++17', '-O2', '-shared', '-static', '-I', jdk/'include', '-I', jdk/'include/win32',
                    '-I', rel(native), '-I', rel(out), rel(source/'android/jni/bridge.cpp'),
                    *(rel(native / (n + '.cpp')) for n in names), '-o', rel(dll))

        java = source / 'android/java' / PACKAGE
        inputs = [
            write(gen, PACKAGE + '/Bridge', BRIDGE),
            write(gen, PACKAGE + '/TreeData', '''package org.higurashi.aplus.lab;
class TreeData {
    TreeData(android.content.Context c, android.net.Uri u) { }
    ChapterRegistry.Entry profile() { return ChapterRegistry.forChapter(1); }
    String scriptWarning() { return ""; }
    String variantLabel() { return ""; }
    String runtimeDataId() { return profile().dataId; }
    java.io.File prepare() { throw new AssertionError("unexpected SAF"); }
}'''),
            write(gen, PACKAGE + '/UiAtlas', '''package org.higurashi.aplus.lab;
final class UiAtlas {
    static UiAtlas chineseEp08(UiAtlas own,UiAtlas donor) { return own; }
    static UiAtlas load(TreeData t) { throw new AssertionError("unexpected atlas preparation"); }
    static boolean verifyCache(TreeData t) { throw new AssertionError("unexpected atlas verification"); }
    android.graphics.Bitmap get(String group,String name) { throw new AssertionError("unexpected atlas lookup"); }
}'''),
        ]
        command('javac', '-J-Dfile.encoding=UTF-8', '--release', '8', '-encoding', 'UTF-8', '-cp', sdk, '-d', classes, *inputs,
                *(java/(n + '.java') for n in ('MainActivity', 'GameUiState', 'FrameControls', 'ScenePainter', 'DataProfile', 'ChapterRegistry', 'SaveArchive')))
        stubs = write_shims(gen, STUBS)
        command('javac', '--release', '8', '-encoding', 'UTF-8', '-d', shims, *stubs)
        cp = os.pathsep.join(map(str, (shims, classes, sdk)))
        test_src = write(gen, PACKAGE + '/ForceHold', FORCE_HOLD_JAVA)
        command('javac', '--release', '8', '-encoding', 'UTF-8', '-cp', cp, '-d', classes, test_src)
        command('java', '-Xcheck:jni', '-cp', cp, 'org.higurashi.aplus.lab.ForceHold', dll, data, out)


if __name__ == '__main__':
    run()
