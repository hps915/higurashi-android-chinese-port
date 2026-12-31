"""Host geometry & visual regression test for the production MainActivity.LauncherSurface."""
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parent
PACKAGE = "org/higurashi/aplus/lab"


def prepare_bg_png(webp_path, out_png):
    try:
        from PIL import Image
        Image.open(webp_path).convert("RGBA").save(out_png)
        return str(out_png)
    except Exception:
        return None


def main():
    helpers = runpy.run_path(str(TESTS / "return_title_host.py"))
    graphics = runpy.run_path(str(TESTS / "P24UiGraphics.py"))
    provider = runpy.run_path(str(TESTS / "storage_host.py"))["STUBS"]
    shims = {**helpers["STUBS"], **provider}
    shims.pop(PACKAGE + "/StorageTest", None)
    for group, pkg in (("GRAPHICS", "android/graphics"), ("TEXT", "android/text")):
        shims.update({f"{pkg}/{name}": body for name, body in graphics[group].items()})

    # Extend Paint, Typeface, LinearGradient, Canvas, AlertDialog, and View stubs cleanly for LauncherSurface.
    shims["android/graphics/LinearGradient"] = """package android.graphics;
public class LinearGradient extends Shader {
    public final float x0,y0,x1,y1;
    public final int c0,c1;
    public LinearGradient(float x0,float y0,float x1,float y1,int c0,int c1,TileMode tile) {
        this.x0=x0; this.y0=y0; this.x1=x1; this.y1=y1; this.c0=c0; this.c1=c1;
    }
}"""
    shims["android/graphics/Typeface"] = shims["android/graphics/Typeface"].replace(
        "public static final Typeface SERIF=new Typeface(), DEFAULT=new Typeface(), MONOSPACE=new Typeface();",
        "public static final int NORMAL=0;\n"
        "    public static final Typeface SERIF=new Typeface(), DEFAULT=new Typeface(), MONOSPACE=new Typeface();\n"
        "    public static Typeface create(Typeface family, int style) { return family==null ? DEFAULT : family; }",
    )
    shims["android/graphics/Paint"] = shims["android/graphics/Paint"].replace(
        "public void setShadowLayer(float radius,float dx,float dy,int value) { }",
        "public void setShadowLayer(float radius,float dx,float dy,int value) { }\n"
        "    public void clearShadowLayer() { }",
    ).replace(
        "public Typeface setTypeface(Typeface face) { return face; }",
        "Typeface face=Typeface.DEFAULT;\n    public Typeface setTypeface(Typeface f) { face=f==null?Typeface.DEFAULT:f; return face; }",
    )
    shims["android/graphics/Canvas"] = """package android.graphics;
import java.awt.BasicStroke;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
public class Canvas {
    private Graphics2D g;
    private int w,h;
    public final List<String> drawnTexts=new ArrayList<>();
    public final List<float[]> drawnRects=new ArrayList<>();
    public void attach(Graphics2D g,int w,int h) { this.g=g; this.w=w; this.h=h; }
    private static java.awt.Color awt(int argb) {
        return new java.awt.Color((argb>>>16)&255,(argb>>>8)&255,argb&255,(argb>>>24)&255);
    }
    private void applyPaint(Paint p) {
        if (p.shader instanceof LinearGradient) {
            LinearGradient lg=(LinearGradient)p.shader;
            g.setPaint(new GradientPaint(lg.x0,lg.y0,awt(lg.c0),lg.x1,lg.y1,awt(lg.c1),false));
        } else {
            g.setColor(awt(p.color));
        }
        g.setStroke(new BasicStroke(Math.max(1f,p.stroke)));
    }
    public void drawRect(float l,float t,float r,float b,Paint p) {
        drawnRects.add(new float[]{l,t,r,b,p.color});
        if (g==null) return;
        applyPaint(p);
        if (p.style==Paint.Style.STROKE) g.drawRect(Math.round(l),Math.round(t),Math.round(r-l),Math.round(b-t));
        else g.fillRect(Math.round(l),Math.round(t),Math.round(r-l),Math.round(b-t));
    }
    public void drawRoundRect(RectF rect,float rx,float ry,Paint p) {
        if (g==null) return;
        applyPaint(p);
        RoundRectangle2D shape=new RoundRectangle2D.Float(rect.left,rect.top,rect.width(),rect.height(),rx*2,ry*2);
        if (p.style==Paint.Style.STROKE) g.draw(shape); else g.fill(shape);
    }
    public void drawText(String text,float x,float y,Paint p) {
        drawnTexts.add(text);
        if (g==null) return;
        g.setFont(p.font());
        g.setColor(awt(p.color));
        float drawX=x;
        if (p.align==Paint.Align.CENTER) drawX=x-p.measureText(text)*0.5f;
        else if (p.align==Paint.Align.RIGHT) drawX=x-p.measureText(text);
        g.drawString(text,drawX,y);
    }
    public void drawOval(RectF r,Paint p) { }
    public int save() { return 0; }
    public void restore() { }
    public void translate(float x,float y) { }
    public void rotate(float deg) { }
    public void scale(float x,float y) { }
    public void clipRect(float l,float t,float r,float b) { }
    public void restoreToCount(int n) { }
    public void drawBitmap(Bitmap b,Rect src,RectF dst,Paint p) { }
    public void drawPath(Path path,Paint p) { }
}"""
    shims["android/app/AlertDialog"] = """package android.app;
import android.content.DialogInterface;
public class AlertDialog {
    public static AlertDialog last;
    public String title, message, positiveLabel, negativeLabel, neutralLabel;
    private DialogInterface.OnDismissListener dismiss;
    public void setOnDismissListener(DialogInterface.OnDismissListener l) { dismiss=l; }
    public void dismiss() { if (dismiss!=null) dismiss.onDismiss(null); }
    public void show() { last=this; }
    public static class Builder {
        private final AlertDialog d=new AlertDialog();
        public Builder(android.content.Context c) { }
        public Builder setTitle(CharSequence s) { d.title=s==null?null:s.toString(); return this; }
        public Builder setMessage(CharSequence s) { d.message=s==null?null:s.toString(); return this; }
        public Builder setPositiveButton(CharSequence s,DialogInterface.OnClickListener l) { d.positiveLabel=s==null?null:s.toString(); return this; }
        public Builder setNegativeButton(CharSequence s,DialogInterface.OnClickListener l) { d.negativeLabel=s==null?null:s.toString(); return this; }
        public Builder setNeutralButton(CharSequence s,DialogInterface.OnClickListener l) { d.neutralLabel=s==null?null:s.toString(); return this; }
        public Builder setItems(CharSequence[] items,DialogInterface.OnClickListener l) { return this; }
        public AlertDialog create() { return d; }
    }
}"""
    shims["android/content/DialogInterface"] = """package android.content;
public interface DialogInterface {
    interface OnClickListener { void onClick(DialogInterface d, int which); }
    interface OnDismissListener { void onDismiss(DialogInterface d); }
}"""
    shims["android/os/Build"] = """package android.os;
public class Build {
    public static final String MODEL = "HostTest";
    public static final String[] SUPPORTED_ABIS = {"arm64-v8a"};
    public static class VERSION { public static final int SDK_INT = 35; }
}"""
    shims["android/view/MotionEvent"] = shims["android/view/MotionEvent"].replace(
        "public float getX(int index) { return x[index]; }",
        "public float getX() { return x[0]; }\n    public float getY() { return y[0]; }\n    public float getX(int index) { return x[index]; }",
    )
    shims["android/view/View"] = shims["android/view/View"].replace(
        "public boolean onTouchEvent(MotionEvent e) { return false; }",
        "public void setFocusable(boolean f) { }\n    protected void onDraw(android.graphics.Canvas c) { }\n    public boolean onTouchEvent(MotionEvent e) { return false; }",
    )
    shims["android/app/Activity"] = shims["android/app/Activity"].replace(
        "public android.view.Window getWindow() { return new android.view.Window(); }",
        "public android.view.Window getWindow() { return new android.view.Window(); }\n"
        "    public void setContentView(android.view.View v) { }",
    )
    shims["android/content/Context"] = shims["android/content/Context"].replace(
        "public File files;",
        "public File files;\n"
        "    public android.content.res.Resources getResources() { return new android.content.res.Resources(); }",
    )
    shims["android/database/LocalCursor"] = (shims["android/database/Cursor"]
        .replace("class Cursor implements AutoCloseable", "class LocalCursor implements Cursor")
        .replace("public Cursor(", "public LocalCursor(")
        .replace('return List.of("id","name","mime").indexOf(k);',
                 'int n=Arrays.asList("document_id","_display_name","mime_type").indexOf(k); '
                 'if (n<0) throw new IllegalArgumentException(k); return n;'))
    shims["android/database/Cursor"] = """package android.database;
public interface Cursor extends AutoCloseable {
    int getColumnIndexOrThrow(String key);
    boolean moveToFirst();
    boolean moveToNext();
    String getString(int column);
    void close();
}"""
    shims["android/content/ContentResolver"] = (shims["android/content/ContentResolver"]
        .replace("import android.database.Cursor;", "import android.database.Cursor;\nimport android.database.LocalCursor;")
        .replace("new Cursor(", "new LocalCursor("))
    shims["android/util/Log"] = """package android.util;
public class Log {
    public static int i(String tag,String msg) { return 0; }
    public static int w(String tag,String msg) { return 0; }
    public static int w(String tag,String msg,Throwable cause) { return 0; }
    public static int e(String tag,String msg) { return 0; }
}"""

    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="p214-launcher-geo-", dir=build))
    bg1 = prepare_bg_png(ROOT / "android/res/drawable-nodpi/bg_ep01.webp", out / "bg_ep01.png")
    bg5 = prepare_bg_png(ROOT / "android/res/drawable-nodpi/bg_ep05.webp", out / "bg_ep05.png")
    sdk = ROOT / "local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar"
    prod = ROOT / "android/java" / PACKAGE
    classes, platform, generated = out / "classes", out / "shims", out / "shim-source"
    stub_sources = helpers["write_shims"](generated, shims)
    bridge_src = (TESTS / "P24UiBridge.java").read_text(encoding="utf8").replace(
        "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }",
        "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }\n"
        "    Bridge(Context c,TreeData tree,File root,int checkpoint,int chapter,String dataId) { throw new AssertionError(\"unexpected startup\"); }",
    )
    bridge = helpers["write"](generated, PACKAGE + "/Bridge", bridge_src)
    javac = ("javac", "-J-Duser.language=en", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8")

    def cmd(*argv):
        res = subprocess.run([str(a) for a in argv], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        txt = res.stdout.decode("utf8", errors="replace")
        print(txt, end="")
        if res.returncode:
            raise SystemExit(f"failed: {argv[0]} ({res.returncode})")

    cmd(*javac, "-cp", sdk, "-d", platform, *stub_sources)
    cmd(*javac, "-cp", sdk, "-d", classes, bridge,
        *(prod / (n + ".java") for n in (
            "MainActivity", "FrameControls", "GameUiState", "ScenePainter",
            "TreeData", "DataProfile", "ChapterRegistry", "SaveArchive", "UiAtlas", "UiAtlasData",
        )))
    cp = os.pathsep.join(map(str, (platform, classes, sdk)))
    cmd(*javac, "-cp", cp, "-d", classes, TESTS / "LauncherGeometryTest.java")
    run_args = ["java", "-Djava.awt.headless=true", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", cp, "org.higurashi.aplus.lab.LauncherGeometryTest", out]
    if bg1:
        run_args.append(bg1)
    if bg5:
        run_args.append(bg5)
    cmd(*run_args)
    print(f"PREVIEW_DIR={out}")


if __name__ == "__main__":
    main()
