package org.higurashi.aplus.lab;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

final class LauncherGeometryTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
        checks++;
    }

    private static Field field(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Object get(Object obj, String name) throws Exception {
        return field(obj.getClass(), name).get(obj);
    }

    private static void set(Object obj, String name, Object val) throws Exception {
        field(obj.getClass(), name).set(obj, val);
    }

    private static float getFloat(Object obj, String name) throws Exception {
        return ((Number) get(obj, name)).floatValue();
    }

    private static void touch(View v, int action, float x, float y) {
        SystemClock.advance(16);
        v.onTouchEvent(new MotionEvent(action, x, y, SystemClock.uptimeMillis()));
    }

    private static void tap(View v, float x, float y) {
        touch(v, MotionEvent.ACTION_DOWN, x, y);
        touch(v, MotionEvent.ACTION_UP, x, y);
    }

    private static float toPx(float l, int w) { return l * w / 1280f; }

    private static boolean rectsOverlap(RectF a, RectF b) {
        return a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top;
    }

    private static void renderPreview(View surface, Canvas canvas, int w, int h, String bgPath, File outFile) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        File bgFile = bgPath == null ? null : new File(bgPath);
        if (bgFile != null && bgFile.isFile()) {
            BufferedImage bg = ImageIO.read(bgFile);
            if (bg != null) {
                double scale = Math.max(w / (double) bg.getWidth(), h / (double) bg.getHeight());
                int dw = (int) Math.round(bg.getWidth() * scale);
                int dh = (int) Math.round(bg.getHeight() * scale);
                g.drawImage(bg, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
            }
        } else {
            g.setColor(new Color(0x18, 0x1c, 0x24));
            g.fillRect(0, 0, w, h);
        }
        canvas.attach(g, w, h);
        Method onDraw = surface.getClass().getDeclaredMethod("onDraw", Canvas.class);
        onDraw.setAccessible(true);
        onDraw.invoke(surface, canvas);
        g.dispose();
        if (outFile != null) ImageIO.write(img, "PNG", outFile);
    }

    public static void main(String[] args) throws Exception {
        Path outDir = Paths.get(args[0]);
        String bgEp01 = args.length > 1 ? args[1] : null;
        String bgEp05 = args.length > 2 ? args[2] : null;

        MainActivity act = new MainActivity();
        // Prepare chapterSlots[0] as READY with non-null root, chapterSlots[4] as UNBOUND, chapterSlots[2] as ERROR.
        Object[] slots = (Object[]) get(act, "chapterSlots");
        Class<?> statusCls = Class.forName(MainActivity.class.getName() + "$ChapterStatus");
        Object READY = Enum.valueOf((Class<Enum>) statusCls, "READY");
        Object ERROR = Enum.valueOf((Class<Enum>) statusCls, "ERROR");
        Object VERIFYING = Enum.valueOf((Class<Enum>) statusCls, "VERIFYING");
        set(slots[0], "status", READY);
        set(slots[0], "root", new File("."));
        set(slots[0], "warning", "脚本版本不完全匹配，可能无法正常运行");
        set(slots[2], "status", ERROR);
        set(slots[2], "message", "授权失效或文件不符 · 缺少 init.mg");
        set(slots[5], "status", VERIFYING);
        set(act, "selectedChapter", 1);

        Class<?> surfCls = Class.forName(MainActivity.class.getName() + "$LauncherSurface");
        Constructor<?> ctor = surfCls.getDeclaredConstructor(MainActivity.class, android.content.Context.class);
        ctor.setAccessible(true);
        View surface = (View) ctor.newInstance(act, act);
        set(act, "launcherSurface", surface);

        Method computeLayout = surfCls.getDeclaredMethod("computeLayout", float.class, float.class);
        computeLayout.setAccessible(true);
        Method hitTest = surfCls.getDeclaredMethod("hitTest", float.class, float.class);
        hitTest.setAccessible(true);
        Method setCutouts = surfCls.getDeclaredMethod("setCutouts", int.class, int.class, int.class, int.class);
        setCutouts.setAccessible(true);
        Method dispatchHit = surfCls.getDeclaredMethod("dispatchHit", int.class);
        dispatchHit.setAccessible(true);

        int[][] sizes = {
            {1280, 720, 0, 0, 0, 0},     // 16:9
            {2400, 1080, 0, 0, 0, 0},    // 20:9
            {2520, 1080, 0, 0, 0, 0},    // 21:9
            {1280, 960, 0, 0, 0, 0},     // 4:3
            {2400, 1080, 88, 0, 0, 48},  // 20:9 with left camera cutout & bottom gesture inset
            {2520, 1080, 0, 96, 0, 48},  // 21:9 with right camera cutout & bottom gesture inset
        };

        int HIT_NONE = 0, HIT_PICKER = 1, HIT_IMPORT = 2, HIT_EXPORT = 3, HIT_DIAG = 4,
            HIT_START = 5, HIT_PICK = 6, HIT_DRAWER_OUTSIDE = 7, HIT_DRAWER_CH_BASE = 10;

        for (int[] cfg : sizes) {
            int w = cfg[0], h = cfg[1], cl = cfg[2], ct = cfg[3], cr = cfg[4], cb = cfg[5];
            String tag = w + "x" + h + (cl > 0 || cr > 0 ? "-cut" : "");
            View.width = w;
            View.height = h;
            setCutouts.invoke(surface, cl, ct, cr, cb);
            set(surface, "drawer", 0f);
            set(surface, "drawerOpen", false);
            set(act, "selectedChapter", 1);
            set(act, "launcherTransientNote", null);
            computeLayout.invoke(surface, (float) w, (float) h);

            float lw = 1280f;
            float lh = lw * h / w;
            float arcBarRight = getFloat(surface, "arcBarRight");
            float arcTextX = getFloat(surface, "arcTextX");
            float arcBaseline = getFloat(surface, "arcBaseline");
            float titleBaseline = getFloat(surface, "titleBaseline");
            float statusBaseline = getFloat(surface, "statusBaseline");
            float hintBaseline = getFloat(surface, "hintBaseline");
            float padL = getFloat(surface, "padL");
            float padR = getFloat(surface, "padR");

            // 1. Zero overlap between crimson vertical bar and "寒蝉鸣泣之时 · 出题篇".
            check(arcTextX >= arcBarRight + 8f, tag + " arc bar overlaps text: " + arcBarRight + " vs " + arcTextX);
            // 2. Vertical ordering and generous breathing room.
            check(arcBaseline > 90f, tag + " arc collides with top bar: " + arcBaseline);
            check(titleBaseline - arcBaseline >= 48f, tag + " title too close to arc");
            check(statusBaseline - titleBaseline >= 28f, tag + " status too close to title");
            RectF startRect = (RectF) get(surface, "startRect");
            RectF pickRect = (RectF) get(surface, "pickRect");
            RectF startHit = (RectF) get(surface, "startHit");
            RectF pickHit = (RectF) get(surface, "pickHit");
            check(startRect.top - statusBaseline >= 12f, tag + " status too close to buttons");
            check(hintBaseline - 14f >= startHit.bottom, tag + " startHit crowds bottom hint");
            check(hintBaseline - 14f >= pickHit.bottom, tag + " pickHit crowds bottom hint");
            check(startHit.contains(startRect.left + 0.5f, startRect.top + 0.5f)
                    && startHit.contains(startRect.right - 0.5f, startRect.bottom - 0.5f),
                    tag + " startHit does not cover drawn startRect");
            check(pickHit.contains(pickRect.left + 0.5f, pickRect.top + 0.5f)
                    && pickHit.contains(pickRect.right - 0.5f, pickRect.bottom - 0.5f),
                    tag + " pickHit does not cover drawn pickRect");
            check(!rectsOverlap(startHit, pickHit), tag + " startHit overlaps pickHit");
            check(startRect.left >= cl * lw / w, tag + " startRect enters left cutout");
            check(pickRect.right <= lw - cr * lw / w, tag + " pickRect enters right cutout");

            // 3. Top bar picker & tool rects: non-overlapping, safe from cutouts, exact hit-testing.
            RectF pickerRect = (RectF) get(surface, "pickerRect");
            RectF[] toolRects = (RectF[]) get(surface, "toolRects");
            check(pickerRect.left >= 0f && pickerRect.right <= lw, tag + " picker out of bounds");
            check(!rectsOverlap(pickerRect, toolRects[0]), tag + " picker overlaps import tool");
            for (int i = 0; i < toolRects.length; ++i) {
                RectF tr = toolRects[i];
                check(tr.width() >= 48f && tr.height() >= 48f, tag + " tool " + i + " too small: " + tr.width() + "x" + tr.height());
                check(tr.right <= lw - cr * lw / w + 1f, tag + " tool " + i + " enters right cutout");
                if (i + 1 < toolRects.length) {
                    check(!rectsOverlap(tr, toolRects[i + 1]), tag + " tools overlap: " + i);
                    check(Math.abs(tr.right - toolRects[i + 1].left) < 0.01f, tag + " gap between tools " + i);
                }
                int expected = HIT_IMPORT + i;
                for (float fx : new float[]{tr.left + 1f, tr.centerX(), tr.right - 1f}) {
                    for (float fy : new float[]{tr.top + 1f, tr.centerY(), tr.bottom - 1f}) {
                        int got = (Integer) hitTest.invoke(surface, toPx(fx, w), toPx(fy, w));
                        check(got == expected, tag + " tool " + i + " hit mismatch at (" + fx + "," + fy + "): " + got);
                    }
                }
            }
            // Top-left & bottom-left button exact hit-tests (including top edge & below-button dead band & left margin!).
            check((Integer) hitTest.invoke(surface, toPx(pickerRect.centerX(), w), toPx(pickerRect.centerY(), w)) == HIT_PICKER,
                    tag + " picker hit failed");
            check((Integer) hitTest.invoke(surface, toPx(startRect.centerX(), w), toPx(startRect.top + 1f, w)) == HIT_START,
                    tag + " start top-edge hit failed");
            check((Integer) hitTest.invoke(surface, toPx(pickRect.centerX(), w), toPx(pickRect.top + 1f, w)) == HIT_PICK,
                    tag + " pick top-edge hit failed");
            check((Integer) hitTest.invoke(surface, toPx(10f, w), toPx(startRect.centerY(), w)) == HIT_NONE,
                    tag + " left margin mistakenly triggered button");
            check((Integer) hitTest.invoke(surface, toPx(startRect.centerX(), w), toPx(hintBaseline - 2f, w)) == HIT_NONE,
                    tag + " bottom hint band triggered start button");
            check((Integer) hitTest.invoke(surface, toPx(pickRect.centerX(), w), toPx(hintBaseline - 2f, w)) == HIT_NONE,
                    tag + " bottom hint band triggered pick button");
            check(padL >= cl * lw / w && padR >= cr * lw / w, tag + " safe inset violated");

            // 4. Drawer geometry & click-through guard.
            RectF[] rows = (RectF[]) get(surface, "drawerRowRects");
            float pw = getFloat(surface, "panelWidthPx");
            for (int r = 0; r < 8; ++r) {
                check(rows[r].bottom <= lh + 0.5f, tag + " drawer row " + r + " overflows bottom: " + rows[r].bottom + " > " + lh);
                if (r > 0) check(rows[r].top >= rows[r - 1].bottom - 0.01f, tag + " drawer rows overlap " + r);
            }
            set(surface, "drawer", 0.3f);
            set(surface, "drawerOpen", true);
            check((Integer) hitTest.invoke(surface, toPx(startRect.centerX(), w), toPx(startRect.centerY(), w)) == HIT_NONE,
                    tag + " click-through during drawer open animation!");
            set(surface, "drawer", 1f);
            check((Integer) hitTest.invoke(surface, pw + 20f, h * 0.5f) == HIT_DRAWER_OUTSIDE,
                    tag + " tap outside drawer failed");
            for (int r = 0; r < 8; ++r) {
                int got = (Integer) hitTest.invoke(surface, toPx(rows[r].centerX(), w), toPx(rows[r].centerY(), w));
                check(got == HIT_DRAWER_CH_BASE + r, tag + " drawer row " + r + " hit mismatch: " + got);
            }
            // Cancel & drag-across-buttons safety.
            set(surface, "drawer", 0f);
            set(surface, "drawerOpen", false);
            AlertDialog.last = null;
            touch(surface, MotionEvent.ACTION_DOWN, toPx(toolRects[2].centerX(), w), toPx(toolRects[2].centerY(), w));
            touch(surface, MotionEvent.ACTION_CANCEL, toPx(toolRects[2].centerX(), w), toPx(toolRects[2].centerY(), w));
            touch(surface, MotionEvent.ACTION_UP, toPx(toolRects[2].centerX(), w), toPx(toolRects[2].centerY(), w));
            check(AlertDialog.last == null, tag + " ACTION_CANCEL still triggered diag!");
            touch(surface, MotionEvent.ACTION_DOWN, toPx(toolRects[1].centerX(), w), toPx(toolRects[1].centerY(), w));
            touch(surface, MotionEvent.ACTION_UP, toPx(toolRects[2].centerX(), w), toPx(toolRects[2].centerY(), w));
            check(AlertDialog.last == null, tag + " slide across tools mistakenly triggered diag!");
        }

        // 5. Verify launcherDiagnostics() does NOT contain "第四日样片" even with Ep01 READY!
        View.width = 2400;
        View.height = 1080;
        setCutouts.invoke(surface, 0, 0, 0, 0);
        set(surface, "drawer", 0f);
        set(surface, "drawerOpen", false);
        set(act, "selectedChapter", 1);
        AlertDialog.last = null;
        dispatchHit.invoke(surface, HIT_DIAG);
        check(AlertDialog.last != null, "diagnostic dialog did not open");
        check(AlertDialog.last.neutralLabel == null, "neutral button must be removed: " + AlertDialog.last.neutralLabel);
        check(!AlertDialog.last.message.contains("第四日样片"), "message still mentions 第四日样片");
        check(AlertDialog.last.message.contains("0.2.13-p213 (build 13)"), "version label not bumped: " + AlertDialog.last.message);

        check(AlertDialog.last.message.contains("脚本版本不完全匹配，可能无法正常运行"), "diagnostics omitted script warning");

        // 6. Verify launcherTransientNote, script warning and ERROR details are actually drawn in drawHome().
        Canvas rec = new Canvas();
        set(act, "launcherTransientNote", "没有持久读取权限，请重新选择本机文件夹。");
        renderPreview(surface, rec, 2400, 1080, bgEp01, null);
        check(rec.drawnTexts.stream().anyMatch(s -> s.contains("没有持久读取权限")),
                "launcherTransientNote was NOT rendered in drawHome: " + rec.drawnTexts);

        set(act, "launcherTransientNote", null);
        rec.drawnTexts.clear();
        renderPreview(surface, rec, 2400, 1080, bgEp01, null);
        check(rec.drawnTexts.stream().anyMatch(s -> s.contains("脚本版本不完全匹配，可能无法正常运行")),
                "script warning was NOT rendered in drawHome: " + rec.drawnTexts);
        set(act, "selectedChapter", 3);
        rec.drawnTexts.clear();
        renderPreview(surface, rec, 2400, 1080, bgEp01, null);
        check(rec.drawnTexts.stream().anyMatch(s -> s.contains("缺少 init.mg") || s.contains("授权失效")),
                "ERROR slot detail was NOT rendered in drawHome: " + rec.drawnTexts);

        // 7. Verify drawer right scrim IS drawn when drawer == 1f.
        set(act, "selectedChapter", 1);
        set(surface, "drawer", 1f);
        set(surface, "drawerOpen", true);
        rec.drawnRects.clear();
        renderPreview(surface, rec, 2400, 1080, bgEp01, outDir.resolve("launcher-p213-drawer-20x9.png").toFile());
        float pw = getFloat(surface, "panelWidthPx");
        boolean foundScrim = false;
        for (float[] r : rec.drawnRects) {
            if (r[0] >= pw - 1f && r[2] >= 2399f && r[1] <= 1f && r[3] >= 1079f) foundScrim = true;
        }
        check(foundScrim, "drawer right-side dim scrim was NOT drawn!");

        // 8. Render visual previews for Ep01 16:9, Ep01 20:9, and Ep05 20:9.
        set(surface, "drawer", 0f);
        set(surface, "drawerOpen", false);
        set(act, "selectedChapter", 1);
        View.width = 1280; View.height = 720;
        renderPreview(surface, rec, 1280, 720, bgEp01, outDir.resolve("launcher-p213-ep01-16x9.png").toFile());
        View.width = 2400; View.height = 1080;
        renderPreview(surface, rec, 2400, 1080, bgEp01, outDir.resolve("launcher-p213-ep01-20x9.png").toFile());
        set(act, "selectedChapter", 5);
        renderPreview(surface, rec, 2400, 1080, bgEp05, outDir.resolve("launcher-p213-ep05-20x9.png").toFile());

        System.out.println("LAUNCHER_GEOMETRY_OK checks=" + checks);
    }
}
