"""Run the production Stage and painter on the host and keep private PNG previews."""
import argparse
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parent
PACKAGE = "org/higurashi/aplus/lab"


def write_production_tips(path):
    cpp = (ROOT / 'runtime/mg/src/chapter_profile.cpp').read_text(encoding='utf8')
    table = re.search(r'kEp01TipTitles\s*=\s*\{([^}]+)\}', cpp)
    if table is None:
        raise ValueError('missing first-chapter Tips table')
    titles = json.loads('[' + table[1] + ']')
    if len(titles) != 20 or any(not isinstance(t, str) or not re.search(r'[\u3400-\u9fff]', t) for t in titles):
        raise ValueError('expected 20 first-chapter Chinese Tips titles')
    tips = [dict(id=i, index=i, locked=False, title=title) for i, title in enumerate(titles)]
    path.write_text(json.dumps(tips, ensure_ascii=False), encoding='utf8')


def run(data):
    helpers = runpy.run_path(str(TESTS / "return_title_host.py"))
    graphics = runpy.run_path(str(TESTS / "P24UiGraphics.py"))
    provider = runpy.run_path(str(TESTS / "storage_host.py"))["STUBS"]
    shims = {**helpers["STUBS"], **provider}
    shims.pop(PACKAGE + "/StorageTest")
    # Match the interface bytecode generated when compiling TreeData against Android.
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
    shims["android/content/SharedPreferences"] = """package android.content;
public interface SharedPreferences {
    interface Editor {
        Editor putInt(String key,int value);
        void apply();
    }
    int getInt(String key,int defValue);
    Editor edit();
}"""
    shims["android/content/LocalSharedPreferences"] = """package android.content;
import java.util.HashMap;
import java.util.Map;
public class LocalSharedPreferences implements SharedPreferences {
    private static final class LocalEditor implements SharedPreferences.Editor {
        private final LocalSharedPreferences owner;
        private final HashMap<String,Integer> ints=new HashMap<>();
        LocalEditor(LocalSharedPreferences owner) { this.owner=owner; }
        public SharedPreferences.Editor putInt(String key,int value) { ints.put(key,value); return this; }
        public void apply() { owner.ints.putAll(ints); }
    }
    private final Map<String,Integer> ints=new HashMap<>();
    public int getInt(String key,int defValue) { return ints.containsKey(key) ? ints.get(key) : defValue; }
    public SharedPreferences.Editor edit() { return new LocalEditor(this); }
}"""
    shims["android/app/Activity"] = shims["android/app/Activity"].replace(
        "public boolean isFinishing() { return false; }",
        "private final android.content.SharedPreferences previewPrefs=new android.content.LocalSharedPreferences();\n"
        "    public android.content.SharedPreferences getPreferences(int mode) { return previewPrefs; }\n"
        "    public boolean isFinishing() { return false; }",
    )
    shims["android/util/Log"] = """package android.util;
public class Log {
    public static int i(String tag,String msg) { return 0; }
    public static int w(String tag,String msg) { return 0; }
    public static int w(String tag,String msg,Throwable cause) { return 0; }
    public static int e(String tag,String msg) { throw new AssertionError(tag + ": " + msg); }
}"""
    for group, package in (("GRAPHICS", "android/graphics"), ("TEXT", "android/text")):
        shims.update({f"{package}/{name}": body for name, body in graphics[group].items()})
    shims["android/graphics/Canvas"] = (TESTS / "P24UiCanvas.java").read_text(encoding="utf8")

    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix="p24-ui-preview-", dir=build))
    print(f"Private Java2D host preview directory: {out}", flush=True)
    production_tips = out / "production-tip-titles.json"
    write_production_tips(production_tips)
    sdk = ROOT / "local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar"
    prod = ROOT / "android/java" / PACKAGE
    dirs = [out / name for name in ("classes", "shims", "shim-source")]
    classes, platform, generated = dirs

    with (out / "run.log").open("x", encoding="utf8") as log:
        def command(*argv):
            argv = list(map(str, argv))
            print(subprocess.list2cmdline(argv), file=log, flush=True)
            result = subprocess.run(argv, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            output = result.stdout.decode("utf8", errors="replace")
            print(output, end="")
            print(output, end="", file=log, flush=True)
            if result.returncode:
                raise SystemExit(f"{argv[0]} exited {result.returncode}. Full log: {out / 'run.log'}")

        stub_sources = helpers["write_shims"](generated, shims)
        bridge_src = (TESTS / "P24UiBridge.java").read_text(encoding="utf8")
        bridge_src = bridge_src.replace(
            "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }",
            "Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError(\"unexpected startup\"); }\n"
            "    Bridge(Context c,TreeData tree,File root,int checkpoint,int chapter,String dataId) { throw new AssertionError(\"unexpected startup\"); }",
        )
        bridge = helpers["write"](generated, PACKAGE + "/Bridge", bridge_src)
        javac = ("javac", "-J-Duser.language=en", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8")
        command(*javac, "-cp", sdk, "-d", platform, *stub_sources)
        command(*javac, "-cp", sdk, "-d", classes, bridge,
                *(prod / (name + ".java") for name in (
                    "MainActivity", "FrameControls", "GameUiState", "ScenePainter",
                    "TreeData", "DataProfile", "ChapterRegistry", "SaveArchive", "UiAtlas", "UiAtlasData",
                )))
        cp = os.pathsep.join(map(str, (platform, classes, sdk)))
        command(*javac, "-cp", cp, "-d", classes, TESTS / "P24UiPreview.java")
        command("java", "-Djava.awt.headless=true", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-Xmx256m", "-cp", cp, "org.higurashi.aplus.lab.P24UiPreview", data, out, production_tips)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", required=True, type=Path, help="chapter-one HigurashiEp01_Data")
    data = parser.parse_args().data.resolve()
    if not (data / "sharedassets0.assets").is_file() or not (data / "StreamingAssets").is_dir():
        parser.error("--data must contain sharedassets0.assets and StreamingAssets")
    run(data)
