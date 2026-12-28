"""Compile real TreeData against a read-only test double, never packaged in the app."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
STUBS = {
    'android/net/Uri': '''package android.net;
public class Uri {
    public final String id;
    public final boolean children;
    public Uri(String name, boolean many) { id=name; children=many; }
    public String toString() { return "content://test/" + id; }
}''',
    'android/provider/DocumentsContract': '''package android.provider;
import android.net.Uri;
public class DocumentsContract {
    public static boolean isTreeUri(Uri u) { return true; }
    public static String getTreeDocumentId(Uri u) { return u.id; }
    public static Uri buildDocumentUriUsingTree(Uri u,String id) { return new Uri(id,false); }
    public static Uri buildChildDocumentsUriUsingTree(Uri u,String id) { return new Uri(id,true); }
    public static class Document {
        public static final String COLUMN_DOCUMENT_ID="id", COLUMN_DISPLAY_NAME="name", COLUMN_MIME_TYPE="mime", MIME_TYPE_DIR="dir";
    }
}''',
    'android/content/Context': '''package android.content;
import java.io.File;
public class Context {
    public File files;
    public ContentResolver provider = new ContentResolver();
    public Context getApplicationContext() { return this; }
    public ContentResolver getContentResolver() { return provider; }
    public File getFilesDir() { return files; }
    public File getCacheDir() { return new File(files, "cache"); }
}''',
    'android/content/ContentResolver': '''package android.content;
import android.database.Cursor;
import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class ContentResolver {
    public String fault = "";
    public int queries;
    public int atlasOpens;
    public Cursor query(Uri uri, String[] columns, String filter, String[] args, String order) {
        queries++;
        if (fault.equals("revoked")) throw new SecurityException("expired");
        return new Cursor(new File(uri.id),uri.children,fault);
    }
    public InputStream openInputStream(Uri uri) throws IOException {
        if (fault.startsWith("mg-change:")) {
            String suffix="/"+fault.substring(10).replace('\\\\','/').toLowerCase(Locale.ROOT);
            if (uri.id.replace('\\\\','/').toLowerCase(Locale.ROOT).endsWith(suffix)) {
                byte[] original=Files.readAllBytes(Paths.get(uri.id));
                return new ByteArrayInputStream(Arrays.copyOf(original,original.length+1));
            }
        }
        String lower=uri.id.replace('\\\\','/').toLowerCase(Locale.ROOT);
        String strictSuffix=fault.startsWith("file-corrupt:") ? "/"+fault.substring(13).toLowerCase(Locale.ROOT)
            : fault.startsWith("aux-corrupt:") ? fault.substring(12).toLowerCase(Locale.ROOT) : "";
        if ((fault.equals("dll-corrupt") && lower.endsWith("/assembly-csharp.dll")) ||
            (fault.equals("tips-corrupt") && lower.endsWith("/tips.json")) ||
            (!strictSuffix.isEmpty() && lower.endsWith(strictSuffix))) {
            byte[] changed=Files.readAllBytes(Paths.get(uri.id));
            if (changed.length>0) changed[changed.length-1]^=1;
            return new ByteArrayInputStream(changed);
        }
        if (fault.startsWith("lf-only:") && lower.endsWith("/"+fault.substring(8).toLowerCase(Locale.ROOT))) {
            byte[] original=Files.readAllBytes(Paths.get(uri.id));
            // ISO-8859-1 maps bytes one-to-one, preserving everything except CRLF pairs.
            java.nio.charset.Charset bytes=java.nio.charset.StandardCharsets.ISO_8859_1;
            return new ByteArrayInputStream(new String(original,bytes).replace("\\r\\n","\\n").getBytes(bytes));
        }
        if (fault.equals("mg-corrupt") && uri.id.endsWith("onik_004.mg")) return new ByteArrayInputStream(new byte[]{0});
        if (!uri.id.endsWith("sharedassets0.assets")) return new FileInputStream(uri.id);
        atlasOpens++;
        if (fault.equals("atlas-open-revoked")) throw new SecurityException("expired");
        if (fault.equals("atlas-short")) return new ByteArrayInputStream(new byte[]{0});
        return new FilterInputStream(new FileInputStream(uri.id)) {
            private boolean corrupted;
            @Override public boolean markSupported() { return false; }
            @Override public long skip(long count) { throw new AssertionError("not seekable"); }
            @Override public int read(byte[] b, int offset, int length) throws IOException {
                int count = super.read(b, offset, length);
                if (count > 0 && !corrupted && fault.equals("atlas-corrupt")) {
                    b[offset + count - 1] ^= 1;
                    corrupted = true;
                }
                return count;
            }
        };
    }
}''',
    'android/database/Cursor': '''package android.database;
import java.io.*;
import java.util.*;
public class Cursor implements AutoCloseable {
    private int i=-1;
    private final List<File> rows = new ArrayList<>();
    private final Map<Integer,String> names = new HashMap<>();
    private final String fault;
    private static boolean matches(File file, String fault, String action) {
        return fault.startsWith(action) && file.getAbsolutePath().replace('\\\\','/').toLowerCase(Locale.ROOT)
            .endsWith("/"+fault.substring(action.length()).toLowerCase(Locale.ROOT));
    }
    public Cursor(File f, boolean many,String issue) {
        fault=issue;
        if (many) {
            for (File file:f.listFiles()) {
                if (matches(file,fault,"hide-row:")) continue;
                if (matches(file,fault,"add-row:")) {
                    names.put(rows.size(),"__host_extra__.mg");
                    rows.add(file);
                }
                if (matches(file,fault,"case-conflict:")) {
                    names.put(rows.size(),file.getName().toUpperCase(Locale.ROOT));
                    rows.add(file);
                }
                if (matches(file,fault,"rename-row:")) names.put(rows.size(),"__host_wrong_name__.mg");
                if (file.getName().equalsIgnoreCase("onik_004.mg") && f.getName().equals("CompiledChineseScripts")) {
                    if (fault.equals("missing")) continue;
                    if (fault.equals("duplicate")) rows.add(file);
                }
                if (file.getName().equals("sharedassets0.assets")) {
                    if (fault.equals("atlas-missing")) continue;
                    if (fault.equals("atlas-duplicate")) rows.add(file);
                }
                rows.add(file);
            }
        } else rows.add(f);
    }
    public int getColumnIndexOrThrow(String k) { return List.of("id","name","mime").indexOf(k); }
    public boolean moveToFirst() { i=0; return !rows.isEmpty(); }
    public boolean moveToNext() { return ++i<rows.size(); }
    public String getString(int col) {
        File f=rows.get(i);
        if (col==0) return f.getAbsolutePath();
        if (col==2) return f.isDirectory()?"dir":"file";
        String name=names.getOrDefault(i,f.getName());
        return fault.equals("case") && name.endsWith(".mg") ? name.toUpperCase(Locale.ROOT) : name;
    }
    public void close() {}
}''',
    'org/higurashi/aplus/lab/StorageTest': r'''package org.higurashi.aplus.lab;
import android.net.Uri;
import android.content.Context;
import java.nio.file.*;
import java.io.*;
import java.util.*;
public class StorageTest {
    static void check(boolean b,String reason) { if (!b) throw new AssertionError(reason); }
    public static void main(String[] argv) throws Exception {
        Context c=new Context(); c.files=new File(argv[1]);
        Uri uri=new Uri(argv[0],false);
        TreeData tree=new TreeData(c,uri);
        File root=tree.prepare();
        try (var files=Files.walk(root.toPath())) {
            check(files.filter(Files::isRegularFile).count()==82,"wrong MG count");
        }
        check(!new File(root.getParentFile(),"Managed/Assembly-CSharp.dll").exists(),"unnecessary DLL cached");
        check(new File(root.getParentFile(),"tips.json").isFile(),"missing tips");
        check(tree.runtimeDataId().equals(DataProfile.ID),"baseline runtime identity changed");
        check(tree.variantLabel().isEmpty(),"baseline labelled as an alternate package");
        check(root.getParentFile().getName().equals(DataProfile.ID),"baseline cache path changed");
        check(Files.readString(root.toPath().getParent().resolve(".tree-data-id")).equals(DataProfile.ID+"\n"),
              "baseline cache marker changed");
    String path=tree.resolve("VOICE\\PS3/s19/04/990400085.OGG");
    check(path.startsWith("content://test/"),"voice not found");
    int n=c.provider.queries;
    check(path.equals(tree.resolve("voice/ps3/s19/04/990400085.ogg")) && n==c.provider.queries,"path not cached");
    check(tree.resolve("../Managed/Assembly-CSharp.dll").isEmpty(),"path escaped tree");
    check(tree.resolve("CG/background/gr1.png").startsWith("content://test/"),"background not found");
    Path script=root.toPath().resolve("CompiledChineseScripts/onik_004.mg");
    byte[] initial=Files.readAllBytes(script);
    var modified=Files.getLastModifiedTime(script);
    for (String issue:List.of("case","missing","mg-corrupt","duplicate","revoked","","mg-change:CompiledChineseScripts/onik_004.mg","dll-corrupt","tips-corrupt")) {
        c.provider.fault=issue;
        boolean mgVariant=issue.startsWith("mg-change:")||issue.equals("mg-corrupt");
        boolean ok=issue.isEmpty()||issue.equals("case")||mgVariant;
        try {
            TreeData checked=new TreeData(c,uri);
            File updated=checked.prepare();
            check(ok,"accepted invalid input: "+issue);
            if (mgVariant) {
                check(!checked.scriptWarning().isEmpty(),"MG variation warning missing");
                check(!Arrays.equals(initial,Files.readAllBytes(updated.toPath().resolve("CompiledChineseScripts/onik_004.mg"))),"MG variant not copied");
                check(updated.getParentFile().getName().startsWith("334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188.variant-"),"MG cache variant not isolated");
            } else check(checked.scriptWarning().isEmpty(),"unexpected MG variation warning: "+issue);
        } catch (IOException ex) { if(ok) throw ex; }
        check(Arrays.equals(initial,Files.readAllBytes(script)),"lost good cache");
        check(modified.equals(Files.getLastModifiedTime(script)),"overwrote good cache");
    }
    System.out.println("PASS TreeData: MG variants warn and use isolated actual-content caches; missing/corrupt/conflict/revoked inputs and strict DLL/tips hashes still reject without altering the good cache");
    }
}'''
}


def chapter_records(report):
    records = {}
    for item in json.loads(report.read_bytes())['chapters']:
        chapter = item['chapter']
        if type(chapter) is not int or chapter not in range(1, 9) or chapter in records:
            raise ValueError(f'Invalid or repeated chapter in {report}: {chapter!r}')
        records[chapter] = item
    if records.keys() != set(range(1, 9)):
        raise ValueError(f'Expected exactly Ep01–Ep08 in {report}')
    return dict(sorted(records.items()))


def data_root(report, chapter, item, key):
    data = Path(item[key])
    if not data.is_absolute():
        data = report.parent / data
    if not data.is_dir() or data.name.lower() != f'higurashiep{chapter:02d}_data':
        raise ValueError(f'Ep{chapter:02d}: missing or invalid {key}: {data}')
    return data.resolve()


def external_cases(summary):
    cases = {}
    for chapter, item in chapter_records(summary).items():
        conclusion = 'PASS_WITH_VARIANT'
        if item['conclusion'] != conclusion and not (chapter == 7 and item['conclusion'] == 'FAIL'):
            raise ValueError(f'Ep{chapter:02d}: expected report conclusion {conclusion!r}')
        baseline, alias = (item['dataId'][key] for key in ('baseline', 'externalComputed'))
        if any(not re.fullmatch(r'[0-9a-f]{64}', value) for value in (baseline, alias)) or baseline == alias:
            raise ValueError(f'Ep{chapter:02d}: invalid baseline or externalComputed data ID')
        count = item['inventory']['effectiveCountExcludingExtraDummy']
        if type(count) is not int or count < 1:
            raise ValueError(f'Ep{chapter:02d}: invalid effective script count')
        cases[chapter] = (data_root(summary, chapter, item, 'dataRoot'), baseline, alias, count)
    return cases


def baseline_roots(report):
    return {chapter: data_root(report, chapter, item, 'baselineDataRoot')
            for chapter, item in chapter_records(report).items()}


def run_native_probe(probe, dest, cases, prepared):
    tips_counts = (20, 24, 19, 14, 23, 14, 13, 1)

    def run_case(chapter, data_id, streaming, tag):
        return subprocess.run([
            probe, '--chapter', str(chapter), '--mode', 'chapter-tips', '--data', streaming,
            '--save-dir', dest / f'probe-{tag}', '--data-id', data_id, '--track-assets', '0',
        ], capture_output=True, encoding='utf8', errors='replace', timeout=60, cwd=dest)

    for chapter, (_, _, alias, count) in cases.items():
        result = run_case(chapter, alias, prepared[chapter], f'ep{chapter:02d}')
        records = {}
        for line in result.stdout.splitlines():
            kind, _, fields = line.partition('\t')
            if kind in {'meta', 'tipsCheck'}:
                records[kind] = dict(field.split('=', 1) for field in fields.split() if '=' in field)
        meta = records.get('meta', {})
        tips = records.get('tipsCheck', {})
        expected = {'chapter': str(chapter), 'dataId': alias, 'loadedScripts': str(count),
                    'tipsCount': str(tips_counts[chapter - 1])}
        if (result.returncode or any(meta.get(key) != value for key, value in expected.items())
                or tips.get('tipsCount') != expected['tipsCount']):
            raise AssertionError(f'Ep{chapter:02d} failed native cache probe (exit {result.returncode}):\n'
                                 f'{result.stdout}\n{result.stderr}')
        print(f'PASS native Ep{chapter:02d}: {count} cached scripts and {tips["tipsCount"]} tips')

    chapter, data_id, tag = 1, cases[2][2], 'wrong-chapter'
    result = run_case(chapter, data_id, prepared[1], tag)
    if (result.returncode != 2 or f'chapter dataId mismatch for chapter {chapter}' not in result.stderr
            or any(line.startswith('meta\t') for line in result.stdout.splitlines())):
        raise AssertionError(f'Native probe missed {tag} refusal (exit {result.returncode}):\n'
                             f'{result.stdout}\n{result.stderr}')
    print('PASS native cache probe: eight aliases accepted and wrong-chapter alias rejected')


def run(data=None, summary=None, probe=None, baseline_report=None):
    cases = external_cases(summary.resolve()) if summary else {}
    baselines = baseline_roots(baseline_report.resolve()) if baseline_report else {}
    build = ROOT / 'build'
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='storage-', dir=build) as temp:
        dest = Path(temp)
        sources = []
        for name, body in STUBS.items():
            f = dest / (name + '.java')
            f.parent.mkdir(exist_ok=True, parents=True)
            f.write_text(body, encoding='utf8')
            sources.append(f)
        src = ROOT / 'android/java/org/higurashi/aplus/lab'
        if cases:
            sources.append(ROOT / 'tests/StorageExternalTest.java')
        subprocess.run([
            'javac', '-encoding', 'UTF-8', '-d', dest, *sources,
            src / 'TreeData.java', src / 'DataProfile.java', src / 'ChapterRegistry.java',
        ], check=True, cwd=dest)
        cache = dest / 'SAF 夹具'
        cache.mkdir()
        java = ['java', '-Dfile.encoding=UTF-8', '-cp', dest]
        if data is not None:
            subprocess.run([*java, 'org.higurashi.aplus.lab.StorageTest', data.resolve(), cache],
                           check=True, cwd=dest)
        if cases:
            args = [value for chapter, (root, baseline, alias, count) in cases.items()
                    for value in (str(chapter), root, baseline, alias, str(count), baselines.get(chapter, '-'))]
            result = subprocess.run([*java, 'org.higurashi.aplus.lab.StorageExternalTest', cache, *args],
                                    stdout=subprocess.PIPE, encoding='utf8', cwd=dest)
            prepared = {}
            for line in result.stdout.splitlines():
                if line.startswith('prepared\t'):
                    _, chapter, path = line.split('\t', 2)
                    prepared[int(chapter)] = Path(path)
                else:
                    print(line)
            result.check_returncode()
            if probe is not None:
                if prepared.keys() != set(cases):
                    raise AssertionError('Java harness did not report all eight approved prepared caches')
                run_native_probe(probe.resolve(), dest, cases, prepared)


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('data', type=Path, nargs='?', help='baseline Ep01 data directory')
    ap.add_argument('--pc-dir', type=Path, help='baseline Ep01 data directory (alternative to positional)')
    ap.add_argument('--external-summary', '--summary', type=Path,
                    help='opt in to all eight real external trees via the existing verification summary.json')
    ap.add_argument('--baseline-report', type=Path,
                    help='also import all eight baselineDataRoot directories from the existing static-analysis.json')
    ap.add_argument('--probe', type=Path, help='also run chapter-tips on Java-prepared caches using higu_probe')
    args = ap.parse_args()
    if args.data and args.pc_dir:
        ap.error('choose one of the baseline positional path and --pc-dir')
    data = args.data or args.pc_dir
    if data is None and args.external_summary is None:
        ap.error('provide a baseline path, --external-summary, or both')
    if args.baseline_report is not None and args.external_summary is None:
        ap.error('--baseline-report requires --external-summary for coexistence checks')
    if args.probe is not None and (args.external_summary is None or not args.probe.is_file()):
        ap.error('--probe requires --external-summary and an existing higu_probe executable')
    try:
        run(data, args.external_summary, args.probe, args.baseline_report)
    except (OSError, ValueError, KeyError, TypeError) as error:
        ap.error(str(error))
