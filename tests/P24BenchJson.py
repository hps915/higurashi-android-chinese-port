"""P2.4 帧基准的 org.json 桌面替身。只由 tests/frame_bench.py 写进当次新建的隔离目录后编译，不进入 APK。

Android 的 org.json 在桌面 JVM 上只有抛异常的桩，所以需要一个可用实现。这里的取值语义照搬 Android
（JSONObject.NULL 哨兵、optString 把任意值转成文本、整数解析为 Long、小数为 Double），解析器是普通的
递归下降实现：它的耗时不是 Android JSONTokener 的耗时，只能用于两个源码版本之间的相对对照。
解析次数、解析字符数和取值次数是精确、与设备无关的工作量指标。"""

# 键是“包路径/类名”，值是 Java 源码；不要对这些字符串做格式化。
STUBS = {}

STUBS['org/json/JSONException'] = r'''package org.json;

public class JSONException extends Exception {
    public JSONException(String message) { super(message); }
    public JSONException(String message, Throwable cause) { super(message, cause); }
    public JSONException(Throwable cause) { super(cause); }
}
'''

STUBS['org/json/JSONTokener'] = r'''package org.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JSONTokener {
    private final String source;
    private int index;

    public JSONTokener(String source) { this.source = source == null ? "" : source; }

    static Object read(String source) throws JSONException {
        if (source == null) throw new JSONException("No value.");
        JSONTokener tokener = new JSONTokener(source);
        Object result = tokener.nextValue();
        tokener.skipWhitespace();
        if (tokener.index < tokener.source.length()) throw new JSONException("End of input at " + tokener.index);
        return result;
    }

    private void skipWhitespace() {
        int length = source.length();
        while (index < length) {
            char c = source.charAt(index);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') index++;
            else break;
        }
    }

    public char nextClean() throws JSONException {
        skipWhitespace();
        if (index >= source.length()) return 0;
        return source.charAt(index++);
    }

    public Object nextValue() throws JSONException {
        char c = nextClean();
        switch (c) {
            case '{': return readObject();
            case '[': return readArray();
            case '"': case '\'': return readString(c);
            case 0: throw new JSONException("End of input at " + index);
            default: index--; return readLiteral();
        }
    }

    private JSONObject readObject() throws JSONException {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        char c = nextClean();
        if (c == '}') return new JSONObject(map);
        if (c == 0) throw new JSONException("Unterminated object at " + index);
        index--;
        for (;;) {
            char quote = nextClean();
            if (quote != '"' && quote != '\'') throw new JSONException("Expected a key at " + index);
            String key = readString(quote);
            if (nextClean() != ':') throw new JSONException("Expected ':' at " + index);
            map.put(key, nextValue());
            switch (nextClean()) {
                case ',': continue;
                case '}': return new JSONObject(map);
                default: throw new JSONException("Expected ',' or '}' at " + index);
            }
        }
    }

    private JSONArray readArray() throws JSONException {
        List<Object> list = new ArrayList<Object>();
        char c = nextClean();
        if (c == ']') return new JSONArray(list);
        if (c == 0) throw new JSONException("Unterminated array at " + index);
        index--;
        for (;;) {
            list.add(nextValue());
            switch (nextClean()) {
                case ',': continue;
                case ']': return new JSONArray(list);
                default: throw new JSONException("Expected ',' or ']' at " + index);
            }
        }
    }

    private String readString(char quote) throws JSONException {
        int length = source.length(), start = index;
        StringBuilder builder = null;
        while (index < length) {
            char c = source.charAt(index++);
            if (c == quote) return builder == null ? source.substring(start, index - 1) : builder.toString();
            if (c != '\\') continue;
            if (builder == null) builder = new StringBuilder().append(source, start, index - 1);
            if (index >= length) break;
            char escaped = source.charAt(index++);
            switch (escaped) {
                case '"': case '\'': case '\\': case '/': builder.append(escaped); break;
                case 'n': builder.append('\n'); break;
                case 't': builder.append('\t'); break;
                case 'r': builder.append('\r'); break;
                case 'b': builder.append('\b'); break;
                case 'f': builder.append('\f'); break;
                case 'u':
                    if (index + 4 > length) throw new JSONException("Invalid escape at " + index);
                    builder.append((char) Integer.parseInt(source.substring(index, index + 4), 16));
                    index += 4;
                    break;
                default: throw new JSONException("Invalid escape at " + index);
            }
        }
        throw new JSONException("Unterminated string at " + start);
    }

    private Object readLiteral() throws JSONException {
        int length = source.length(), start = index;
        while (index < length) {
            char c = source.charAt(index);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',' || c == ']' || c == '}' || c == ':') break;
            index++;
        }
        if (index == start) throw new JSONException("No value at " + start);
        String literal = source.substring(start, index);
        if ("true".equals(literal)) return Boolean.TRUE;
        if ("false".equals(literal)) return Boolean.FALSE;
        if ("null".equals(literal)) return JSONObject.NULL;
        try {
            return Long.valueOf(literal);
        } catch (NumberFormatException ignored) {
            // 继续按浮点数解析
        }
        try {
            Double value = Double.valueOf(literal);
            if (value.isNaN() || value.isInfinite()) throw new JSONException("JSON forbids NaN and infinities: " + value);
            return value;
        } catch (NumberFormatException e) {
            throw new JSONException("Invalid value at " + start + ": " + literal);
        }
    }
}
'''

STUBS['org/json/JSONObject'] = r'''package org.json;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public class JSONObject {
    /** 工作量计数：由 new JSONObject(String) 解析的次数、字符数，以及所有取值调用的次数。 */
    public static long parses, chars, gets;
    public static final Object NULL = new Object() {
        @Override public String toString() { return "null"; }
    };

    private final Map<String, Object> map;

    public JSONObject() { map = new LinkedHashMap<String, Object>(); }

    JSONObject(Map<String, Object> copyFrom) { map = copyFrom; }

    public JSONObject(String json) throws JSONException {
        this();
        parses++;
        chars += json == null ? 0 : json.length();
        Object value = JSONTokener.read(json);
        if (!(value instanceof JSONObject)) throw new JSONException("Not an object at index 0");
        map.putAll(((JSONObject) value).map);
    }

    public JSONObject(JSONTokener readFrom) throws JSONException {
        this();
        Object value = readFrom.nextValue();
        if (!(value instanceof JSONObject)) throw new JSONException("Not an object");
        map.putAll(((JSONObject) value).map);
    }

    public JSONObject(JSONObject copyFrom, String[] names) throws JSONException {
        this();
        for (String name : names) put(name, copyFrom.opt(name));
    }

    public boolean has(String name) { gets++; return map.containsKey(name); }

    public Object opt(String name) { gets++; return map.get(name); }

    public Object remove(String name) { return map.remove(name); }

    public boolean isNull(String name) {
        gets++;
        Object value = map.get(name);
        return value == null || value == NULL;
    }

    public boolean isEmpty() { return map.isEmpty(); }

    public int length() { return map.size(); }

    public Iterator<String> keys() { return map.keySet().iterator(); }

    public boolean similar(JSONObject other) { return other != null && map.equals(other.map); }

    public Object get(String name) throws JSONException {
        Object value = map.get(name);
        if (value == null) throw new JSONException("No value for " + name);
        return value;
    }

    public boolean optBoolean(String name) { return optBoolean(name, false); }

    public boolean optBoolean(String name, boolean fallback) {
        gets++;
        Object value = map.get(name);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    public boolean getBoolean(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof String) return Boolean.parseBoolean((String) value);
        throw new JSONException("JSONObject[" + quote(name) + "] is not a boolean.");
    }

    public double optDouble(String name) { return optDouble(name, Double.NaN); }

    public double optDouble(String name, double fallback) {
        gets++;
        Object value = map.get(name);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public double getDouble(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONObject[" + quote(name) + "] is not a double.");
    }

    public int optInt(String name) { return optInt(name, 0); }

    public int optInt(String name, int fallback) {
        gets++;
        Object value = map.get(name);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return (int) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public int getInt(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return (int) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONObject[" + quote(name) + "] is not an int.");
    }

    public long optLong(String name) { return optLong(name, 0L); }

    public long optLong(String name, long fallback) {
        gets++;
        Object value = map.get(name);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return (long) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public long getLong(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return (long) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONObject[" + quote(name) + "] is not a long.");
    }

    public String optString(String name) { return optString(name, ""); }

    public String optString(String name, String fallback) {
        gets++;
        Object value = map.get(name);
        return value != null ? value.toString() : fallback;
    }

    public String getString(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof String) return (String) value;
        throw new JSONException("JSONObject[" + quote(name) + "] not a string.");
    }

    public JSONArray optJSONArray(String name) {
        gets++;
        Object value = map.get(name);
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    public JSONObject optJSONObject(String name) {
        gets++;
        Object value = map.get(name);
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    public JSONArray getJSONArray(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof JSONArray) return (JSONArray) value;
        throw new JSONException("JSONObject[" + quote(name) + "] is not a JSONArray.");
    }

    public JSONObject getJSONObject(String name) throws JSONException {
        Object value = get(name);
        if (value instanceof JSONObject) return (JSONObject) value;
        throw new JSONException("JSONObject[" + quote(name) + "] is not a JSONObject.");
    }

    public JSONObject put(String name, boolean value) { map.put(name, value); return this; }

    public JSONObject put(String name, double value) throws JSONException {
        if (Double.isNaN(value) || Double.isInfinite(value)) throw new JSONException("Forbidden numeric value: " + value);
        map.put(name, value); return this;
    }

    public JSONObject put(String name, int value) { map.put(name, (long) value); return this; }

    public JSONObject put(String name, long value) { map.put(name, value); return this; }

    public JSONObject put(String name, Object value) {
        if (value == null) map.remove(name);
        else map.put(name, value);
        return this;
    }

    public JSONObject putOpt(String name, Object value) {
        if (name == null || value == null) return this;
        return put(name, value);
    }

    public JSONObject accumulate(String name, Object value) { return put(name, value); }

    public JSONObject append(String name, Object value) { return put(name, value); }

    public Map<String, Object> toMap() { return new LinkedHashMap<String, Object>(map); }

    public static String numberToString(Number number) {
        double doubleValue = number.doubleValue();
        if (doubleValue == (double) number.longValue() && !Double.isNaN(doubleValue) && !Double.isInfinite(doubleValue)
                && (doubleValue != 0 || 1 / doubleValue > 0) && Math.abs(doubleValue) < 9.007199254740992E15)
            return Long.toString(number.longValue());
        return number.toString();
    }

    public static String quote(String data) {
        if (data == null) return "\"\"";
        StringBuilder out = new StringBuilder(data.length() + 2).append('"');
        for (int i = 0; i < data.length(); i++) {
            char c = data.charAt(i);
            switch (c) {
                case '"': case '/': out.append('\\').append(c); break;
                case '\\': out.append("\\\\"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c <= 0x1F) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }

    public static String valueToString(Object value) {
        if (value == null) return null;
        if (value instanceof String) return quote((String) value);
        if (value instanceof Number) return numberToString((Number) value);
        if (value instanceof Boolean) return value.toString();
        return value.toString();
    }

    @Override public String toString() { return toString(0); }

    public String toString(int indentSpaces) {
        StringBuilder out = new StringBuilder().append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!first) out.append(',');
            first = false;
            if (indentSpaces > 0) out.append('\n');
            out.append(quote(entry.getKey())).append(indentSpaces > 0 ? ": " : ":").append(valueToString(entry.getValue()));
        }
        if (indentSpaces > 0) out.append('\n');
        return out.append('}').toString();
    }
}
'''

STUBS['org/json/JSONArray'] = r'''package org.json;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class JSONArray {
    public static long parses, chars;
    private final List<Object> list;

    public JSONArray() { list = new ArrayList<Object>(); }

    JSONArray(List<Object> copyFrom) { list = copyFrom; }

    public JSONArray(Collection<?> copyFrom) {
        this();
        if (copyFrom != null) for (Object value : copyFrom) put(value);
    }

    public JSONArray(String json) throws JSONException {
        this();
        parses++;
        chars += json == null ? 0 : json.length();
        Object value = JSONTokener.read(json);
        if (!(value instanceof JSONArray)) throw new JSONException("Not an array at index 0");
        list.addAll(((JSONArray) value).list);
    }

    public JSONArray(JSONTokener readFrom) throws JSONException {
        this();
        Object value = readFrom.nextValue();
        if (value instanceof JSONArray) list.addAll(((JSONArray) value).list);
        else if (value != null) put(value);
    }

    public int length() { return list.size(); }

    public boolean isEmpty() { return list.isEmpty(); }

    public Object opt(int index) { return index >= 0 && index < list.size() ? list.get(index) : null; }

    public Object remove(int index) { return index >= 0 && index < list.size() ? list.remove(index) : null; }

    public Object get(int index) throws JSONException {
        Object value = opt(index);
        if (value == null) throw new JSONException("No value at " + index);
        return value;
    }

    public boolean optBoolean(int index) { return optBoolean(index, false); }

    public boolean optBoolean(int index, boolean fallback) {
        Object value = opt(index);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    public boolean getBoolean(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof String) return Boolean.parseBoolean((String) value);
        throw new JSONException("JSONArray[" + index + "] is not a boolean.");
    }

    public double optDouble(int index) { return optDouble(index, Double.NaN); }

    public double optDouble(int index, double fallback) {
        Object value = opt(index);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public double getDouble(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof String) {
            try { return Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONArray[" + index + "] is not a double.");
    }

    public int optInt(int index) { return optInt(index, 0); }

    public int optInt(int index, int fallback) {
        Object value = opt(index);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return (int) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public int getInt(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return (int) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONArray[" + index + "] is not an int.");
    }

    public long optLong(int index) { return optLong(index, 0L); }

    public long optLong(int index, long fallback) {
        Object value = opt(index);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return (long) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    public long getLong(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try { return (long) Double.parseDouble((String) value); } catch (NumberFormatException ignored) { }
        }
        throw new JSONException("JSONArray[" + index + "] is not a long.");
    }

    public String optString(int index) { return optString(index, ""); }

    public String optString(int index, String fallback) {
        Object value = opt(index);
        return value != null ? value.toString() : fallback;
    }

    public String getString(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof String) return (String) value;
        throw new JSONException("JSONArray[" + index + "] not a string.");
    }

    public JSONArray optJSONArray(int index) {
        Object value = opt(index);
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    public JSONObject optJSONObject(int index) {
        Object value = opt(index);
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    public JSONArray getJSONArray(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof JSONArray) return (JSONArray) value;
        throw new JSONException("JSONArray[" + index + "] is not a JSONArray.");
    }

    public JSONObject getJSONObject(int index) throws JSONException {
        Object value = get(index);
        if (value instanceof JSONObject) return (JSONObject) value;
        throw new JSONException("JSONArray[" + index + "] is not a JSONObject.");
    }

    public JSONArray put(boolean value) { list.add(value); return this; }

    public JSONArray put(double value) throws JSONException {
        if (Double.isNaN(value) || Double.isInfinite(value)) throw new JSONException("Forbidden numeric value: " + value);
        list.add(value);
        return this;
    }

    public JSONArray put(int value) { list.add((long) value); return this; }

    public JSONArray put(long value) { list.add(value); return this; }

    public JSONArray put(Object value) { list.add(value == null ? JSONObject.NULL : value); return this; }

    public JSONArray put(int index, boolean value) throws JSONException { return put(index, (Object) value); }

    public JSONArray put(int index, double value) throws JSONException { return put(index, (Object) value); }

    public JSONArray put(int index, int value) throws JSONException { return put(index, (Object) (long) value); }

    public JSONArray put(int index, long value) throws JSONException { return put(index, (Object) value); }

    public JSONArray put(int index, Object value) throws JSONException {
        if (index < 0) throw new JSONException("Index " + index + " out of range [0," + list.size() + ")");
        while (list.size() < index) list.add(JSONObject.NULL);
        if (list.size() == index) list.add(value == null ? JSONObject.NULL : value);
        else list.set(index, value == null ? JSONObject.NULL : value);
        return this;
    }

    public boolean similar(JSONArray other) {
        if (other == null || list.size() != other.list.size()) return false;
        for (int i = 0; i < list.size(); i++) if (!java.util.Objects.equals(list.get(i), other.list.get(i))) return false;
        return true;
    }

    public List<Object> toList() { return new ArrayList<Object>(list); }

    @Override public String toString() {
        StringBuilder out = new StringBuilder().append('[');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append(',');
            out.append(JSONObject.valueToString(list.get(i)));
        }
        return out.append(']').toString();
    }
}
'''

# 桌面 SAF 替身：与生产源码一起按 android.jar 编译（Bridge、UiAtlas 通过它的包内方法取资源）。
STUBS['org/higurashi/aplus/lab/TreeData'] = r'''package org.higurashi.aplus.lab;

import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 桌面替身：用本地只读的 HigurashiEp01_Data 代替 SAF 树。路径规范化与逐段查找照搬生产 TreeData。 */
public class TreeData {
    public static final String SCHEME = "content://bench.local/";
    public static long resolves, listings;
    private final Path data, streaming;
    private final File cacheDirectory;
    private final Map<String, Map<String, String>> directories = new HashMap<String, Map<String, String>>();
    private final Map<String, String> resolved = new HashMap<String, String>();

    public TreeData(Context context, Uri tree) throws IOException { throw new IOException("bench: SAF 不可用"); }

    public TreeData(Path data, File cacheDirectory) throws IOException {
        this.data = data.toAbsolutePath().normalize();
        this.streaming = this.data.resolve("StreamingAssets");
        if (!Files.isDirectory(streaming)) throw new IOException("不是第一章数据目录（缺 StreamingAssets）");
        this.cacheDirectory = cacheDirectory;
    }

    public File prepare() throws IOException { throw new IOException("bench: 不应调用 SAF prepare"); }

    ChapterRegistry.Entry profile() { return ChapterRegistry.forChapter(1); }

    String scriptWarning() { return ""; }

    String variantLabel() { return ""; }

    String runtimeDataId() { return profile().dataId; }

    public File uiAtlasCacheDirectory() {
        if (!cacheDirectory.isDirectory()) cacheDirectory.mkdirs();
        return cacheDirectory;
    }

    public InputStream openUiAtlasSource() throws IOException {
        Path source = data.resolve("sharedassets0.assets");
        if (!Files.isRegularFile(source)) throw new IOException("缺少 sharedassets0.assets");
        return Files.newInputStream(source);
    }

    public String resolve(String relative) {
        resolves++;
        if (relative == null) return "";
        String normalized;
        try { normalized = normalizeRelative(relative); } catch (IllegalArgumentException e) { return ""; }
        synchronized (this) {
            String cached = resolved.get(normalized);
            if (cached != null) return cached;
            String found = find(streaming, normalized);
            String uri = found == null ? "" : SCHEME + encode(normalized);
            resolved.put(normalized, uri);
            return uri;
        }
    }

    /** content URI 回到本地文件；不存在返回 null。 */
    public Path lookup(String uri) {
        if (uri == null || !uri.startsWith(SCHEME)) return null;
        String normalized = decode(uri.substring(SCHEME.length()));
        synchronized (this) {
            String found = find(streaming, normalized);
            return found == null ? null : Paths.get(found);
        }
    }

    private String find(Path root, String normalized) {
        Path current = root;
        for (String part : normalized.split("/")) {
            String real = children(current).get(part);
            if (real == null) return null;
            current = current.resolve(real);
        }
        return Files.isRegularFile(current) ? current.toString() : null;
    }

    private Map<String, String> children(Path directory) {
        Map<String, String> found = directories.get(directory.toString());
        if (found != null) return found;
        listings++;
        found = new HashMap<String, String>();
        if (Files.isDirectory(directory)) {
            try (Stream<Path> entries = Files.list(directory)) {
                for (Path entry : entries.collect(Collectors.<Path>toList()))
                    found.put(entry.getFileName().toString().toLowerCase(Locale.ROOT), entry.getFileName().toString());
            } catch (IOException e) {
                throw new IllegalStateException("bench: 无法列出目录 " + directory.getFileName(), e);
            }
        }
        directories.put(directory.toString(), found);
        return found;
    }

    private static String encode(String normalized) {
        List<String> parts = new ArrayList<String>();
        for (String part : normalized.split("/")) parts.add(encodePart(part));
        return String.join("/", parts);
    }

    private static String encodePart(String part) {
        try { return URLEncoder.encode(part, "UTF-8"); } catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
    }

    private static String decode(String text) {
        List<String> parts = new ArrayList<String>();
        for (String part : text.split("/")) {
            try { parts.add(URLDecoder.decode(part, "UTF-8")); } catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
        }
        return String.join("/", parts);
    }

    private static String normalizeRelative(String path) {
        String value = path.replace('\\', '/');
        if (value.startsWith("/") || value.indexOf(':') >= 0) throw new IllegalArgumentException("absolute path");
        String[] raw = value.split("/+");
        List<String> parts = new ArrayList<String>();
        for (String part : raw) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) throw new IllegalArgumentException("parent path");
            parts.add(part.toLowerCase(Locale.ROOT));
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("empty path");
        return String.join("/", parts);
    }
}
'''
