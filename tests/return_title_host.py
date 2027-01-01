"""Focused Windows Stage + real chapter-one JNI regression; no APK/device actions."""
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
public class HandlerThread extends Thread { public HandlerThread(String name) { super(name); } }''',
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
    public static void next(int lane) {
        Job job=queues.get(lane).removeFirst();
        SystemClock.advance(job.delay);
        job.run.run();
    }
    public static void drain(int lane) {
        for (int i=0; size(lane)>0; ++i) {
            if (i==100) throw new AssertionError("queue never settles: " + lane);
            next(lane);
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
import org.json.JSONObject;

final class Bridge implements AutoCloseable {
    static final int REFRESH=22,HISTORY_POLL=23;
    private final long ptr;
    private final Path data;
    private final boolean compact;
    private JSONObject config;
    private Screen last;
    boolean rejectTitle;
    int titleCalls,ticks,leftCalls;
    JSONObject titleReceipt;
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
    Bridge(Path data,Path dir,boolean compact) {
        this.compact=compact;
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
    Screen step(int op,int value) throws Exception {
        if (op==0) ticks++;
        if (op==1) leftCalls++;
        if (op==18) titleCalls++;
        int dispatch=op==18 && rejectTitle ? REFRESH : op;
        byte[] packet=compact ? renderFrame(ptr,dispatch,value) : frame(ptr,dispatch,value);
        if (packet==null && dispatch==op) {
            if (last==null || (op!=0 && op!=REFRESH && op!=HISTORY_POLL))
                throw new AssertionError("missing action or initial JNI frame");
            return last;
        }
        if (packet==null) packet=frame(ptr,dispatch,value); // Rejected-op injection only.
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
        if (op==18) {
            if (rejectTitle) json.put("returned",false);
            titleReceipt=json;
        }
        last=new Screen(json);
        return last;
    }
    void foreground(boolean value) { }
    void pause(boolean value) { }
    void suspendGame() { frame(ptr,10,0); }
    void setAudioFrameListener(Runnable r) { }
    void setHistoryOpen(boolean value) { }
    void movie(Consumer<Boolean> listener) { }
    void dispose() { close(); }
    @Override public void close() { close(ptr); }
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


def run():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--source', type=Path, default=ROOT, help='higu-runtime or its P2.3 rollback snapshot')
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
            try:
                result = subprocess.run(argv, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            except OSError as error:
                print(error, file=log, flush=True)
                raise
            output = result.stdout.decode('utf8', errors='replace')
            print(output, end='')
            print(output, end='', file=log, flush=True)
            result.check_returncode()

        if args.dll is None:
            # Use an ASCII, literal local include for chapter one only, shared by the two snapshots.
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
        # Compile the unmodified host and painter exactly against Android APIs. The test's Bridge
        # marshals real desktop JNI frames, omitting only Android media and bitmap I/O.
        host_bridge = write(gen, PACKAGE + '/Bridge', BRIDGE)
        tree = write(gen, PACKAGE + '/TreeData', '''package org.higurashi.aplus.lab;
class TreeData {
    TreeData(android.content.Context c, android.net.Uri u) { }
    ChapterRegistry.Entry profile() { return ChapterRegistry.forChapter(1); }
    String scriptWarning() { return ""; }
    String variantLabel() { return ""; }
    String runtimeDataId() { return profile().dataId; }
    java.io.File prepare() { throw new AssertionError("unexpected SAF"); }
}''')
        inputs = [host_bridge, tree]
        p24 = (java/'UiAtlas.java').is_file()
        if p24:
            inputs.append(write(gen, PACKAGE+'/UiAtlas', '''package org.higurashi.aplus.lab;
final class UiAtlas {
    static UiAtlas chineseEp08(UiAtlas own,UiAtlas donor) { return own; }
    static UiAtlas load(TreeData t) { throw new AssertionError("unexpected atlas preparation"); }
    static boolean verifyCache(TreeData t) { throw new AssertionError("unexpected atlas verification"); }
    android.graphics.Bitmap get(String group,String name) { throw new AssertionError("unexpected atlas lookup"); }
}'''))
        command('javac', '-J-Dfile.encoding=UTF-8', '--release', '8', '-encoding', 'UTF-8', '-cp', sdk, '-d', classes, *inputs,
                *(java/(n + '.java') for n in ('MainActivity','GameUiState','FrameControls','ScenePainter','DataProfile','ChapterRegistry','SaveArchive')))
        stubs = write_shims(gen, STUBS)
        command('javac', '--release', '8', '-encoding', 'UTF-8', '-d', shims, *stubs)
        cp = os.pathsep.join(map(str,(shims,classes,sdk)))
        command('javac', '--release', '8', '-encoding', 'UTF-8', '-cp', cp, '-d', classes, ROOT/'tests/ReturnTitle.java')
        command('java', '-Xcheck:jni', '-cp', cp, 'org.higurashi.aplus.lab.ReturnTitle', dll, data, out,
                'p24' if p24 else 'legacy')


def write_shims(gen, platform):
    stubs = [write(gen,k,v) for k,v in platform.items()]
    stubs += [write(gen,'org/json/Parser',JSON)]
    stubs += [write(gen,'org/json/JSONObject','''package org.json;
import java.util.Map;
public class JSONObject {
    private final Map<String,Object> map;
    public JSONObject(String text) { map=((JSONObject)new Parser(text).value()).map; }
    JSONObject(Map<String,Object> map) { this.map=map; }
    public JSONObject put(String s,boolean v) { return put(s,Boolean.valueOf(v)); }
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
}'''), write(gen,'org/json/JSONArray','''package org.json;
import java.util.List;
public class JSONArray {
    private final List<Object> list;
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


if __name__ == '__main__':
    run()
