"""Check the production first-chapter atlas reader with a local, pipe-like SAF fixture."""
import argparse
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BITMAP = """package android.graphics;
public final class Bitmap {
    public enum Config { ARGB_8888 }
    private final int[] pixels;
    private final int width, height;
    private boolean recycled;

    private Bitmap(int[] pixels, int width, int height) {
        this.pixels = pixels;
        this.width = width;
        this.height = height;
    }

    public static Bitmap createBitmap(int[] colors, int width, int height, Config config) {
        if (colors.length != width * height) throw new AssertionError("pixel count");
        return new Bitmap(colors.clone(), width, height);
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getPixel(int x, int y) {
        if (recycled) throw new AssertionError("recycled bitmap");
        return pixels[y * width + x];
    }
    public void recycle() { recycled = true; }
}"""


def run(data):
    stubs = runpy.run_path(str(ROOT / "tests/storage_host.py"))["STUBS"]
    stubs.pop("org/higurashi/aplus/lab/StorageTest")
    stubs["android/graphics/Bitmap"] = BITMAP
    with tempfile.TemporaryDirectory(prefix="p24-ui-atlas-host-", dir=ROOT / "build") as temp:
        dest = Path(temp)
        sources = []
        for name, body in stubs.items():
            path = dest / (name + ".java")
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_text(body, encoding="utf8")
            sources.append(path)
        source = ROOT / "android/java/org/higurashi/aplus/lab"
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", dest, *sources], check=True)
        subprocess.run([
            "javac", "--release", "8", "-encoding", "UTF-8", "-cp", dest, "-d", dest,
            *(source / file for file in ("TreeData.java", "DataProfile.java", "ChapterRegistry.java", "UiAtlasData.java", "UiAtlas.java")),
            ROOT / "tests/UiAtlasTest.java",
        ], check=True)
        subprocess.run([
            "java", "-Xmx128m", "-cp", dest, "org.higurashi.aplus.lab.UiAtlasTest",
            data.resolve(), dest / "private",
        ], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, required=True)
    run(parser.parse_args().data)
