"""Verify generic UiAtlas extraction across all 8 chapters (fmt=15/17) and render Ep06/Ep08 previews."""
import argparse
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TESTS = ROOT / "tests"
PACKAGE = "org/higurashi/aplus/lab"

JAVA_TEST = r"""package org.higurashi.aplus.lab;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Handler;
import android.view.View;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

public final class UiAtlasAllHostTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("FAIL: " + msg);
    }
    private static Field field(Object o, String n) throws Exception {
        Field f = o.getClass().getDeclaredField(n); f.setAccessible(true); return f;
    }
    private static void set(Object o, String n, Object v) throws Exception { field(o, n).set(o, v); }
    private static Object get(Object o, String n) throws Exception { return field(o, n).get(o); }
    private static Object call(Object o, String n, Class<?>[] ts, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(n, ts); m.setAccessible(true); return m.invoke(o, args);
    }

    public static void main(String[] args) throws Exception {
        Path base = Paths.get(args[0]);
        Path out = Paths.get(args[1]);
        Files.createDirectories(out);
        UiAtlas ep06Atlas = null, ep08Atlas = null;
        String ep06Dir = null, ep08Dir = null;

        for (int ch = 1; ch <= 8; ch++) {
            ChapterRegistry.Entry entry = ChapterRegistry.forChapter(ch);
            Path dataDir = null;
            for (File d : base.toFile().listFiles()) {
                if (d.isDirectory() && d.getName().startsWith("寒蝉鸣泣之时：" + ch)) {
                    File cand = new File(d, entry.dataDir);
                    if (cand.isDirectory()) { dataDir = cand.toPath(); break; }
                }
            }
            check(dataDir != null, "found data dir for Ep0" + ch);
            Activity ctx = new Activity();
            ctx.files = Files.createTempDirectory(out, "priv-ep0" + ch + "-").toFile();
            TreeData tree = new TreeData(ctx, new Uri(dataDir.toString(), false));
            UiAtlas atlas = UiAtlas.load(tree);
            check(atlas != UiAtlas.EMPTY, "Ep0" + ch + " atlas loaded");
            check(ctx.provider.atlasOpens == 1, "Ep0" + ch + " cold opens == 1");

            // Check common UI sprites across Question (1-4) and Answer (5-8) arcs.
            if (ch <= 4) {
                check(atlas.get("title", "start-normal") != null && atlas.get("title", "start-hover") != null,
                        "Ep0" + ch + " Q-arc title sprites");
            } else {
                check(atlas.get("title", "start_normal") != null && atlas.get("title", "start_down") != null
                        && atlas.get("title", "omake_normal") != null && atlas.get("title", "quit_normal") != null,
                        "Ep0" + ch + " A-arc title sprites");
            }
            check(atlas.get("menu", "save_normal") != null && atlas.get("menu", "config_normal") != null
                    && atlas.get("menu", "hide_normal") != null && atlas.get("menu", "menu_normal") != null
                    && atlas.get("menu", "quit_normal") != null, "Ep0" + ch + " menu sprites");
            check(atlas.get("preview", "start_normal") != null && atlas.get("preview", "start_hover") != null
                    && atlas.get("preview", "exit_normal") != null && atlas.get("preview", "exit_hover") != null,
                    "Ep0" + ch + " preview sprites");
            check(atlas.get("main", "auto-normal") != null && atlas.get("main", "menu-normal") != null,
                    "Ep0" + ch + " main sprites");
            check(atlas.get("config", "btntemplate_normal") != null && atlas.get("config", "slider") != null
                    && atlas.get("config", "thumbnormal") != null, "Ep0" + ch + " config sprites");
            check(atlas.get("save", "save-normal") != null && atlas.get("save", "load-normal") != null
                    && atlas.get("save", "page1-normal") != null, "Ep0" + ch + " save sprites");
            check(atlas.get("prompt", "btn_yes_normal") != null && atlas.get("prompt", "btn_no_normal") != null,
                    "Ep0" + ch + " prompt sprites");
            check(atlas.get("bg", "configbg") != null && atlas.get("bg", "saveloadbg") != null
                    && atlas.get("bg", "sgmenu990000") != null && atlas.get("bg", "dialog_save") != null,
                    "Ep0" + ch + " bg textures");
            if (ch == 1) {
                check(atlas.get("tips", "tips000_normal") != null && atlas.get("tips", "tips019_normal") != null,
                        "Ep01 tips");
            } else if (ch <= 4) {
                check(atlas.get("tips", "tips_021_normal") != null, "Ep0" + ch + " tips_021");
            } else {
                check(atlas.get("tips", "tips_001_normal") != null, "Ep0" + ch + " tips_001");
            }
            if (ch == 8) {
                for (int id = 1; id <= 52; id++) {
                    check(atlas.get("tips", "k_" + id + "_normal") != null, "Ep08 fragment thumb k_" + id);
                }
                check(atlas.get("tips", "fragment_complete") != null
                        && atlas.get("tips", "fragment_fail") != null
                        && atlas.get("tips", "fragment_recoverable") != null,
                        "Ep08 fragment overlay sprites");
                ep08Atlas = atlas; ep08Dir = dataDir.toString();
            }
            if (ch == 6) { ep06Atlas = atlas; ep06Dir = dataDir.toString(); }
            check(entry.nativeChineseUi() == (ch!=8), "Ep0" + ch + " pinned atlas language");
            if (ch==2 || ch==3 || ch==5 || ch==7) {
                String titleKey=ch<5 ? "start-normal" : "start_normal";
                String[][] keys={{"title",titleKey},{"preview","start_normal"},{"menu","save_normal"},
                        {"bg","configbg"},{"bg","saveloadbg"}};
                Canvas sheet=new Canvas(500,570);
                sheet.drawColor(0xff251d20);
                android.graphics.Paint paint=new android.graphics.Paint(2);
                for (int k=0;k<keys.length;k++) {
                    Bitmap sample=atlas.get(keys[k][0],keys[k][1]);
                    float width=Math.min(474,95f*sample.getWidth()/sample.getHeight());
                    float height=width*sample.getHeight()/sample.getWidth();
                    float top=6+k*112;
                    sheet.drawBitmap(sample,null,new android.graphics.RectF(12,top,12+width,top+height),paint);
                }
                sheet.writePreview(out.resolve("ep0"+ch+"-chinese-atlas.png").toFile());
            }
            // Verify warm cache reuse succeeds.
            UiAtlas warm = UiAtlas.load(new TreeData(ctx, new Uri(dataDir.toString(), false)));
            check(warm != UiAtlas.EMPTY && ctx.provider.atlasOpens == 2, "Ep0" + ch + " warm cache reuse");
            System.out.println("PASS Ep0" + ch + " (" + entry.displayTitle + ") atlas cold+warm verified");
        }

        // Render visual preview PNGs for Ep06 Title, Ep06 Preview, Ep08 Fragments (4x2 with real shattered glass), Save w/ thumbnail!
        Bitmap ep06Bg = Bitmap.readLocal(Paths.get(ep06Dir, "StreamingAssets/CG/g1_01_menu.png").toFile());
        renderPreview(ep06Atlas, ep06Bg, out.resolve("ep06-title.png"), 1067, 480, 853.333f,
                1, ",\"canOpenExtras\":true,\"chapterTitle\":\"罪灭篇\",\"titleArt\":\"content://g1_01_menu.png\"", false, null);
        renderPreview(ep06Atlas, ep06Bg, out.resolve("ep06-preview.png"), 1067, 480, 853.333f,
                2, ",\"chapterTitle\":\"罪灭篇\"", false, null);

        Bitmap ep08Bg = Bitmap.readLocal(Paths.get(ep08Dir, "StreamingAssets/CG/background/jt1.png").toFile());
        StringBuilder fragJson = new StringBuilder(",\"uiArg\":0,\"uiRequestId\":55,\"fragments\":[");
        String[] titles = {"C103给药实验","H170","红色胶囊药","研究顺利","祭品第一号","祭品第二号","祭品第三号","祭品第四号"};
        int[] badges = {1, 2, 3, 0, 2, 1, 3, 0};
        for (int i = 0; i < 8; i++) {
            if (i > 0) fragJson.append(',');
            fragJson.append(String.format(Locale.ROOT,
                    "{\"id\":%d,\"title\":\"%s\",\"script\":\"_kakera%02d\",\"badge\":%d}",
                    i + 1, titles[i], i + 1, badges[i]));
        }
        fragJson.append(']');
        renderPreview(ep08Atlas, ep08Bg, out.resolve("ep08-fragments-4x2.png"), 1067, 480, 853.333f,
                9, fragJson.toString(), false, null);

        // Save/Load default 保存 tab with a real captured scene thumbnail in slot 01!
        Bitmap thumb = Bitmap.createBitmap(256, 144, Bitmap.Config.ARGB_8888);
        Canvas tc = new Canvas(thumb);
        tc.drawBitmap(ep06Bg, null, new android.graphics.RectF(0, 0, 256, 144), new android.graphics.Paint(2));
        renderPreview(ep06Atlas, ep06Bg, out.resolve("saveload-default-save-thumb.png"), 1067, 480, 853.333f,
                0, ",\"canSave\":true", true, thumb);

        UiAtlas chineseEp08=UiAtlas.chineseEp08(ep08Atlas,ep06Atlas);
        UiAtlas onlyEp08=UiAtlas.chineseEp08(ep08Atlas,null);
        for (String[] key : new String[][]{{"title","start_normal"},{"title","07copyright"},
                {"preview","start_normal"},{"menu","save_normal"}}) {
            check(ep06Atlas.get(key[0],key[1])!=null &&
                  chineseEp08.get(key[0],key[1])==ep06Atlas.get(key[0],key[1]) &&
                  onlyEp08.get(key[0],key[1])==null, "Ep08 localized group " + key[0]+"/"+key[1]);
        }
        check(chineseEp08.get("tips","k_1_normal")==ep08Atlas.get("tips","k_1_normal") &&
                onlyEp08.get("tips","fragment_fail")==ep08Atlas.get("tips","fragment_fail"),
                "Ep08 owns its fragment art in both paths");
        Bitmap ep08Preview=Bitmap.createBitmap(853,480,Bitmap.Config.ARGB_8888);
        Canvas previewArt=new Canvas(ep08Preview);
        for (String name : new String[]{"background","stripes","logo","title","description"}) {
            Bitmap source=Bitmap.readLocal(Paths.get(ep08Dir,"StreamingAssets/CG/scenario/"+name+".png").toFile());
            previewArt.drawBitmap(source,null,new android.graphics.RectF(0,0,853,480),new android.graphics.Paint(2));
        }
        for (boolean borrowed : new boolean[]{false,true}) {
            UiAtlas display=borrowed ? chineseEp08 : onlyEp08;
            String path=borrowed ? "ep08-borrowed-" : "ep08-standalone-";
            String json=",\"chapter\":8,\"canOpenExtras\":true,\"chapterTitle\":\"祭囃篇\"";
            renderPreview(display,ep08Bg,out.resolve(path+"title.png"),1067,480,853.333f,1,json,false,null);
            renderPreview(display,ep08Preview,out.resolve(path+"preview.png"),1067,480,853.333f,2,json,false,null);
            renderPreview(display,ep08Bg,out.resolve(path+"game-menu.png"),1067,480,853.333f,0,json,false,null);
        }
        String ep08=",\"chapter\":8";
        renderPreview(onlyEp08,ep08Bg,out.resolve("ep08-chapter-end.png"),1067,480,853.333f,3,ep08,false,null);
        renderPreview(onlyEp08,ep08Bg,out.resolve("ep08-config.png"),1067,480,853.333f,0,ep08,false,null);
        renderPreview(onlyEp08,ep08Bg,out.resolve("ep08-save.png"),1067,480,853.333f,0,ep08,true,thumb);
        renderPreview(onlyEp08,ep08Bg,out.resolve("ep08-prompt.png"),1067,480,853.333f,0,ep08,false,null);

        // Choice centered with guiX=170 on 20:9
        renderPreview(ep06Atlas, ep06Bg, out.resolve("choice-centered-20x9.png"), 1067, 480, 853.333f,
                6, ",\"guiX\":170,\"choices\":[\"不要不要，我只想要好结局\",\"我就是想看到坏选项\",\"可以哦，但请标记下正确选项\"]", false, null);

        System.out.println("PASS ALL 8 CHAPTERS UiAtlas + Ep06/Ep08/SaveThumb previews saved to " + out);
    }

    private static void renderPreview(UiAtlas atlas, Bitmap title, Path png, int width, int height, float logical,
                                      int uiCode, String extra, boolean openSaveSlots, Bitmap slot1Thumb) throws Exception {
        View.width = width; View.height = height;
        MainActivity activity = new MainActivity();
        Bridge engine = new Bridge(title);
        Class<?> stageType = Class.forName(MainActivity.class.getName() + "$Stage");
        Constructor<?> ctor = stageType.getDeclaredConstructor(MainActivity.class);
        ctor.setAccessible(true);
        View stage = (View) ctor.newInstance(activity);
        set(activity, "stage", stage);
        set(activity, "worker", new Handler());
        set(activity, "bridge", engine);
        set(activity, "active", true);
        set(activity, "running", true);
        set(activity, "windowFocused", true);
        set(activity, "preparedAtlas", atlas);
        engine.base = "{\"width\":" + logical + ",\"file\":\"preview\",\"pc\":1,\"window\":1,\"input\":true,\"interface\":true,\"canSkip\":true,\"canSave\":true,\"text\":\"测试正文\",\"visible\":4,\"layout\":{\"w\":1150,\"h\":220,\"y\":-170},\"ui\":" + uiCode + extra;
        if (uiCode==2 || uiCode==0)
            engine.base += ",\"layers\":[[\"local\",0,0,1,1,true,0,\"bg\",0,\"\",1,\"\",1,true,0,\"\",256,0,0,true]]";
        Bridge.Screen screen = new Bridge.Screen(engine.base + "}", title);
        set(activity, "engineFrame", screen);
        set(activity, "engineSerial", 1L);
        call(activity, "install", new Class<?>[]{Bridge.Screen.class, long.class}, screen, 1L);
        call(activity, "refresh", new Class<?>[0]);
        if (openSaveSlots) {
            call(activity, "openSlots", new Class<?>[]{boolean.class}, false);
            Handler.drain(Handler.WORK); Handler.drain(Handler.UI);
            @SuppressWarnings("unchecked")
            java.util.HashMap<Integer, Bitmap> thumbs = (java.util.HashMap<Integer, Bitmap>) get(activity, "slotThumbCache");
            if (slot1Thumb != null) thumbs.put(1, slot1Thumb);
            call(stage, "invalidateSurface", new Class<?>[0]);
            call(activity, "refresh", new Class<?>[0]);
            boolean saving = (Boolean) get(activity, "savingSlots");
            check(saving, "openSlots(false) with canSave=true MUST default to savingSlots=true");
        }
        String file=png.getFileName().toString();
        if (file.endsWith("game-menu.png"))
            call(activity,"openGameMenu",new Class<?>[0]);
        else if (file.equals("ep08-config.png"))
            call(activity,"config",new Class<?>[0]);
        else if (file.equals("ep08-prompt.png"))
            call(activity,"exitGame",new Class<?>[0]);
        if (file.startsWith("ep08-") && uiCode==2) {
            Object surface=get(stage,"surface");
            Object[] entries=((ScenePainter.Interface)surface).entries.toArray();
            for (Object item : entries) {
                ScenePainter.Entry e=(ScenePainter.Entry)item;
                check(e.bounds.right<logical*.5f,"Ep08 preview controls clear the right-side logo");
            }
        }
        // For Ep06 title no-double-overlay assertion:
        Canvas canvas = new Canvas(width, height);
        call(stage, "onDraw", new Class<?>[]{Canvas.class}, canvas);
        if (png.getFileName().toString().equals("ep06-title.png")) {
            check(!canvas.labels.contains("寒蝉鸣泣之时") && !canvas.labels.contains("罪灭篇"),
                    "Ep06 title must NOT stamp plain white text over baked logo!");
        }
        canvas.writePreview(png.toFile());
    }
}
"""


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", type=Path, default=Path(os.environ.get("HIGU_PC_ROOT", ".")))
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)

    helpers = runpy.run_path(str(TESTS / "return_title_host.py"))
    graphics = runpy.run_path(str(TESTS / "P24UiGraphics.py"))
    provider = runpy.run_path(str(TESTS / "storage_host.py"))["STUBS"]
    shims = {**helpers["STUBS"], **provider}
    shims.pop(PACKAGE + "/StorageTest")
    shims["android/database/LocalCursor"] = (shims["android/database/Cursor"]
        .replace("class Cursor implements AutoCloseable", "class LocalCursor implements Cursor")
        .replace("public Cursor(", "public LocalCursor(")
        .replace('return List.of("id","name","mime").indexOf(k);',
                 'int n=Arrays.asList("document_id","_display_name","mime_type").indexOf(k); '
                 'if (n<0) throw new IllegalArgumentException(k); return n;')
        .replace('?"dir":"file"', '?"vnd.android.document/directory":"application/octet-stream"'))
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
    shims["android/content/Context"] = shims["android/content/Context"].replace(
        "public File files;",
        "public File files;\n"
        "public android.content.res.Resources getResources() { return new android.content.res.Resources(); }",
    )
    shims["android/util/Log"] = """package android.util;
public class Log {
    public static int i(String tag,String msg) { return 0; }
    public static int w(String tag,String msg) { return 0; }
    public static int w(String tag,String msg,Throwable cause) { return 0; }
    public static int e(String tag,String msg) { throw new AssertionError(tag + ": " + msg); }
}"""
    for group, pkg in (("GRAPHICS", "android/graphics"), ("TEXT", "android/text")):
        shims.update({f"{pkg}/{name}": body for name, body in graphics[group].items()})
    shims["android/graphics/Canvas"] = (TESTS / "P24UiCanvas.java").read_text(encoding="utf8")

    with tempfile.TemporaryDirectory(prefix="p27-atlas-all-", dir=ROOT / "build") as tmp:
        t = Path(tmp)
        generated, platform, classes = t / "gen", t / "shims", t / "classes"
        stub_sources = helpers["write_shims"](generated, shims)
        bridge_src = (TESTS / "P24UiBridge.java").read_text(encoding="utf8")
        bridge_src = bridge_src.replace(
            "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }",
            "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }\n"
            "    Bridge(Context c,TreeData tree,File root,int checkpoint,int chapter,String dataId) { throw new AssertionError(\"unexpected startup\"); }",
        )
        bridge = helpers["write"](generated, PACKAGE + "/Bridge", bridge_src)
        test_src = helpers["write"](generated, PACKAGE + "/UiAtlasAllHostTest", JAVA_TEST)
        sdk = ROOT / "local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar"
        prod = ROOT / "android/java" / PACKAGE
        javac = ("javac", "-J-Duser.language=en", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8")
        subprocess.run([*javac, "-cp", str(sdk), "-d", str(platform), *stub_sources], check=True)
        subprocess.run([*javac, "-cp", str(sdk), "-d", str(classes), bridge,
                        *(prod / (name + ".java") for name in (
                            "MainActivity", "FrameControls", "GameUiState", "ScenePainter",
                            "TreeData", "DataProfile", "ChapterRegistry", "SaveArchive", "UiAtlas", "UiAtlasData",
                        ))], check=True)
        cp = os.pathsep.join(map(str, (platform, classes, sdk)))
        subprocess.run([*javac, "-cp", cp, "-d", str(classes), test_src], check=True)
        subprocess.run(["java", "-Djava.awt.headless=true", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-Xmx512m", "-cp", cp, "org.higurashi.aplus.lab.UiAtlasAllHostTest",
                        str(args.base), str(out)], check=True)


if __name__ == "__main__":
    main()
