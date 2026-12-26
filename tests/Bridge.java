package org.higurashi.aplus.lab;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

// Desktop JNI exercises the installed chapter's scripts with simulated audio slots.
public final class Bridge {
    private native long open(byte[] root, byte[] dir, byte[] id, int level, int chapter);
    private long open(byte[] root, byte[] dir, byte[] id, int level) { return open(root, dir, id, level, 1); }
    private native byte[] frame(long ptr, int op, int value);
    private native byte[] renderFrame(long ptr, int op, int value);
    private native void close(long ptr);

    private static final int VOICE_FIRST = 6, SHARED_VOICE_SE = 14, HISTORY_FIRST = 22, SLOT_COUNT = 24;
    private static final int DAY4_VOICE_SLOT = 9;
    private static final int REFRESH = 22, HISTORY_POLL = 23;
    private static final int RIGHT_CLICK_MENU = 24, CLICK_DURING_AUTO = 25, JUMP_CHAPTER = 26;
    private static final String[] READER_FIELDS = {
        "cutVoiceOnClick", "messageSpeed", "autoSpeed", "autoAdvSpeed", "opacity", "voiceVolume",
        "bgmVolume", "seVolume", "skipUnread", "hideButtons", "slowSkip"
    };
    private static final String[] TIP_TITLES = {
        "我们是混合编班？", "我们可以不穿校服？", "前原宅邸", "水坝工地碎尸案（报纸版）",
        "雏见泽水坝计划", "周刊专题报道", "蕾娜这个名字是怎么回事？", "传阅板",
        "北条夫妇坠落事故", "古手神社神主病逝", "主妇遇害案", "无线电记录",
        "凶手至少有四人？", "搜查笔记", "本部长通告", "能诱发自杀的药物？",
        "威胁", "没什么精神呢。", "双重人格？？？", "在七号超市"
    };
    private static final int[] TIP_DAYS = {1, 1, 2, 2, 3, 3, 4, 5, 7, 7, 7, 7, 8, 8, 9, 10, 10, 11, 13, 13};
    private final Map<String,String> media = new HashMap<>();
    private final Set<String> art = new HashSet<>();
    private final boolean[] playing = new boolean[SLOT_COUNT], failed = new boolean[SLOT_COUNT];
    private final float[] peaks = new float[SLOT_COUNT];
    private final int[] samples = new int[SLOT_COUNT], starts = new int[SLOT_COUNT], stops = new int[SLOT_COUNT];
    private final int[] playActions = new int[SLOT_COUNT], pendingQueries = new int[SLOT_COUNT];
    private boolean simulateAudio, paused, historyOpen, omitOpenMouths;
    private int preparing = -1;
    private int voice, bgm, images, resolves, liveWaitQueries;
    private String lastBgm = "";

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    private byte[] resolve(byte[] path) {
        resolves++;
        String key = text(path).replace('\\','/').toLowerCase(Locale.ROOT);
        if (omitOpenMouths && key.startsWith("cg/sprite/") && (key.endsWith("_1.png") || key.endsWith("_2.png")))
            return bytes("");
        String uri = media.getOrDefault(key, "");
        if (!uri.isEmpty() && key.endsWith(".png")) images++;
        if (key.endsWith("/sprite/me3_def_a1_0.png") && !uri.isEmpty()) art.add(key.split("/")[0]);
        return bytes(uri);
    }
    private boolean active(int slot) {
        if (slot >= VOICE_FIRST && slot <= SHARED_VOICE_SE) liveWaitQueries++;
        if (!simulateAudio || failed[slot] || !playing[slot]) return false;
        if (slot >= HISTORY_FIRST) return historyOpen;
        return slot >= VOICE_FIRST && slot <= SHARED_VOICE_SE && !historyOpen && !paused;
    }
    private boolean pending(int slot) {
        require(slot >= 0 && slot < playing.length, "pending slot bounds");
        pendingQueries[slot]++;
        return simulateAudio && playing[slot] && !failed[slot] && (slot < HISTORY_FIRST || historyOpen);
    }
    private float level(int slot) {
        require(slot >= VOICE_FIRST && slot <= SHARED_VOICE_SE && playActions[slot] == 3,
                "PCM requires the current live lip action");
        samples[slot]++;
        return active(slot) && slot != preparing ? peaks[slot] : 0;
    }
    private void sound(int op,int slot,byte[] path,float volume,boolean loop) {
        require(op >= 0 && op <= 4 && slot >= 0 && slot < playing.length, "sound ABI bounds");
        require(op != 3 || (slot >= VOICE_FIRST && slot <= SHARED_VOICE_SE && path.length > 0 && !loop),
                "action 3 requires a live voice");
        require(op != 4 || (slot == SHARED_VOICE_SE && !loop), "action 4 requires the shared slot");
        if (op == 2) {
            require(path.length == 0, "volume action has no path");
            return;
        }
        if (preparing == slot) preparing = -1;
        failed[slot] = false;
        peaks[slot] = 0;
        playing[slot] = op != 1 && path.length > 0;
        playActions[slot] = playing[slot] ? op : -1;
        if (op == 1) stops[slot]++;
        if (!playing[slot]) return;
        starts[slot]++;
        if (slot >= VOICE_FIRST && (slot < SHARED_VOICE_SE || (slot == SHARED_VOICE_SE && op != 0))) voice++;
        if (slot < VOICE_FIRST) { bgm++; lastBgm = text(path).toLowerCase(Locale.ROOT); }
    }

    private static void require(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
    private static boolean has(String frame,String key,int value) {
        return frame.contains("\""+key+"\":"+value+",") || frame.contains("\""+key+"\":"+value+"}");
    }

    // The engine emits compact JSON. Keep string values encoded and never print frames or URIs.
    private static List<String> elements(String json) {
        require(json.length() >= 2 && (json.charAt(0) == '[' || json.charAt(0) == '{'), "JSON container");
        List<String> parts = new ArrayList<>();
        int start = 1, depth = 0, end = json.length() - 1;
        boolean quoted = false;
        for (int i = start; i < end; i++) {
            char ch = json.charAt(i);
            if (quoted) {
                if (ch == '\\') i++;
                else if (ch == '"') quoted = false;
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '[' || ch == '{') {
                depth++;
            } else if (ch == ']' || ch == '}') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(json.substring(start, i));
                start = i + 1;
            }
        }
        if (start < end) parts.add(json.substring(start, end));
        return parts;
    }

    private static final class Frame {
        final Map<String,String> fields = new HashMap<>();
        Frame(String json) {
            for (String item : elements(json)) {
                int split = item.indexOf(':');
                fields.put(item.substring(1, split - 1), item.substring(split + 1));
            }
        }
        String get(String key) { return fields.getOrDefault(key, ""); }
        int integer(String key) { return Integer.parseInt(get(key)); }
        boolean flag(String key) { return "true".equals(get(key)); }
        List<String> array(String key) { return elements(get(key)); }
        List<List<String>> layers() {
            List<List<String>> result = new ArrayList<>();
            for (String value : array("layers")) result.add(elements(value));
            return result;
        }
    }

    private Frame step(long ptr, int op, int value) { return new Frame(text(frame(ptr, op, value))); }

    private void readerOptions(byte[] path, Path base) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI reader options ");
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), 2);
        String[] expected = new String[READER_FIELDS.length];
        try {
            Frame before = step(ptr, REFRESH, 0);
            require(before.flag("idle") && "false".equals(before.get("skipUnread")), "default read-only skip at a stopped page");
            for (int i = 0; i < READER_FIELDS.length; ++i) {
                String field = READER_FIELDS[i];
                boolean toggle = i == 0 || i >= 8;
                int max = toggle ? 1 : 100;
                for (int value : new int[]{0, max, toggle ? 1 : 40 + i}) {
                    Frame changed = step(ptr, 27 + i, value);
                    expected[i] = toggle ? Boolean.toString(value == 1) : Integer.toString(value);
                    require(changed.flag("optionSet") && expected[i].equals(changed.get(field)), "apply " + field + " " + value);
                    sameScene(before, changed, "settings keep the stopped page");
                }
                byte[] persisted = Files.readAllBytes(dir.resolve("global.json"));
                for (int value : new int[]{-1, max + 1, Integer.MAX_VALUE}) {
                    Frame rejected = step(ptr, 27 + i, value);
                    require("false".equals(rejected.get("optionSet")) && expected[i].equals(rejected.get(field)) &&
                            Arrays.equals(persisted, Files.readAllBytes(dir.resolve("global.json"))), "reject " + field + " " + value);
                    sameScene(before, rejected, "invalid setting keeps the stopped page");
                }
            }
        } finally { close(ptr); }
        ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -2);
        try {
            Frame reopened = step(ptr, REFRESH, 0);
            for (int i = 0; i < expected.length; ++i)
                require(expected[i].equals(reopened.get(READER_FIELDS[i])), "persist " + READER_FIELDS[i]);
        } finally { close(ptr); }
        System.out.println("PASS real chapter JNI op27–37, boundaries and reopen");
    }

    private static void sameScene(Frame before, Frame after, String label) {
        sameScene(before, after, 0, label);
    }

    private static void sameScene(Frame before, Frame after, int additionalCalls, String label) {
        for (String name : Arrays.asList("ui", "uiArg", "file", "pc", "wait", "page", "text", "visible", "window"))
            require(before.fields.containsKey(name) && before.get(name).equals(after.get(name)), label + " " + name);
        require(before.integer("callDepth") + additionalCalls == after.integer("callDepth"), label + " callDepth");
    }

    private static long count(String frame,String folder) {
        return countSprites(new Frame(frame), "/"+folder+"/sprite/");
    }

    private Frame advance(long ptr, Frame current) {
        return advance(ptr, current, false);
    }

    private Frame advance(long ptr, Frame current, boolean finishTyping) {
        boolean click = current.flag("input") && !current.flag("forced") &&
                (current.flag("idle") || (finishTyping && current.flag("typing")));
        require(click || current.flag("tick"), "playback stopped before next boundary");
        return click ? step(ptr, 1, 0) : step(ptr, 0, 100);
    }

    private Frame awaitUi(long ptr, Frame current, int expected) {
        for (int i = 0; i < 10000 && current.integer("ui") == 0; i++) current = advance(ptr, current, true);
        require(current.integer("ui") == expected, "expected UI " + expected + ", got " +
                current.integer("ui") + " at PC " + current.integer("pc") +
                " (wait " + current.integer("wait") + ", page " + current.integer("page") + ")");
        return current;
    }

    private void startup(byte[] path, Path base) throws Exception {
        long ptr = open(path, bytes(Files.createTempDirectory(base, "JNI startup ").toString()), bytes(DataProfile.ID), -1);
        try {
            Frame unstarted = step(ptr, REFRESH, 100);
            require(unstarted.integer("page") == 0 && unstarted.integer("pc") == 0 &&
                    unstarted.get("file").equals("\"init\""), "refresh does not execute init");
            Frame strayPoll = step(ptr, HISTORY_POLL, 100);
            sameScene(unstarted, strayPoll, "history poll cannot start the script");
            require(strayPoll.flag("tick") && !strayPoll.flag("historyTick"), "separate script and history tick gates");
            require("false".equals(strayPoll.get("timedMotion")), "initial frame has no blocking timed motion");
            require(unstarted.flag("lipSync") && !unstarted.flag("rightClickMenu"), "fresh lip-sync with mobile-safe right-click default");
            require(unstarted.array("chapters").isEmpty(), "chapters hidden outside Extras");
            require("false".equals(unstarted.get("clickDuringAuto")), "fresh auto click default");
            require(!step(ptr, RIGHT_CLICK_MENU, 7).flag("rightClickMenu"), "reject invalid right-click setting");
            require(!step(ptr, CLICK_DURING_AUTO, -1).flag("clickDuringAuto"), "reject invalid auto click setting");
            require(step(ptr, RIGHT_CLICK_MENU, 1).flag("rightClickMenu"), "op24 explicitly enables game right-click menu");
            require(!step(ptr, RIGHT_CLICK_MENU, 0).flag("rightClickMenu"), "op24 explicitly disables game right-click menu");
            require(step(ptr, CLICK_DURING_AUTO, 1).flag("clickDuringAuto"), "op25 enables click during auto");
            require(!step(ptr, CLICK_DURING_AUTO, 0).flag("clickDuringAuto"), "op25 disables click during auto");
            Frame language = awaitUi(ptr, step(ptr, 0, 0), 7);
            require(!language.flag("tick"), "language waits for input");
            Frame opening = awaitUi(ptr, step(ptr, 2, 1), 6);
            require(opening.array("choices").size() == 2, "opening choices");
            require(opening.get("text").equals("\"\"") && Double.parseDouble(opening.get("window")) > 0,
                    "opening choice uses an empty visible text window");
            Frame nvlChoice = step(ptr, 6, 0);
            Frame advChoice = step(ptr, 6, 1);
            sameScene(opening, nvlChoice, "NVL window setting preserves the opening choice");
            sameScene(opening, advChoice, "ADV window setting preserves the opening choice");
            require(!nvlChoice.flag("adv") && nvlChoice.get("skin").endsWith("/windo_filter.png\"") &&
                    advChoice.flag("adv") && advChoice.get("skin").endsWith("/windo_filter_adv.png\""),
                    "empty visible choice exports the selected NVL or ADV window texture");
            step(ptr, 6, opening.flag("advSetting") ? 1 : 0);
            sameScene(opening, step(ptr, 2, -1), "invalid choice stays open");
            sameScene(opening, step(ptr, 2, 2), "out-of-range choice stays open");
            Frame title = awaitUi(ptr, step(ptr, 2, 0), 1);
            require(title.get("titleArt").startsWith("\"file:") && title.get("menuSkin").startsWith("\"file:"),
                    "readable sources for title art and window skin");
            require(!title.fields.containsKey("skin"), "empty title frame only uses the menu skin");
            require(!title.flag("canOpenExtras") && !title.flag("gameClear"), "fresh-title progress gates");
            require(!step(ptr, 21, 0).flag("openedExtras"), "locked Extras cannot open");

            int before = resolves;
            Frame list = step(ptr, 16, 0);
            sameScene(title, list, "title save list keeps parent");
            checkSaves(list, false);
            require(resolves == before, "title and skin use cached URIs");
            awaitUi(ptr, step(ptr, 2, 0), 2);
            Frame again = awaitUi(ptr, step(ptr, 2, 0), 1);
            require(title.integer("uiRequestId") > 0 && again.integer("uiRequestId") > title.integer("uiRequestId") &&
                    title.integer("uiRequestId") == list.integer("uiRequestId"), "same title location gets a new request only on entry");
            awaitUi(ptr, step(ptr, 2, 0), 2);
            Frame movie = awaitUi(ptr, step(ptr, 2, 1), 8);
            require(movie.integer("pc") == 25 && movie.get("movie").endsWith(".mp4\""), "OpeningStory movie request");
            require(!step(ptr, 18, 0).flag("returned"), "title return cannot bypass a movie request");
            sameScene(movie, step(ptr, 1, 0), "movie stays pending until answered");
            require(step(ptr, 2, 0).integer("ui") != 8, "movie completion resumes script");
        } finally { close(ptr); }

        Path settingDir = Files.createTempDirectory(base, "JNI settings reopen ");
        Path globals = settingDir.resolve("global.json");
        byte[] legacy = bytes("{\"flags\":{\"16\":0,\"17\":1,\"18\":37}}");
        Files.write(globals, legacy);
        ptr = open(path, bytes(settingDir.toString()), bytes(DataProfile.ID), -1);
        try {
            Frame migrated = step(ptr, REFRESH, 0);
            require(!migrated.flag("rightClickMenu") && !migrated.flag("clickDuringAuto") &&
                    migrated.integer("opacity") == 37, "P22 default 1 does not enable the right-click menu");
            require(Arrays.equals(legacy, Files.readAllBytes(globals)), "refresh does not rewrite legacy preferences");
            step(ptr, RIGHT_CLICK_MENU, 1);
            step(ptr, CLICK_DURING_AUTO, 1);
        } finally { close(ptr); }
        ptr = open(path, bytes(settingDir.toString()), bytes(DataProfile.ID), -1);
        try {
            Frame persisted = step(ptr, REFRESH, 0);
            require(persisted.flag("rightClickMenu") && persisted.flag("clickDuringAuto") &&
                    persisted.integer("opacity") == 37, "explicit settings and unrelated opacity survive reopen");
            byte[] beforeInvalid = Files.readAllBytes(globals);
            require(step(ptr, RIGHT_CLICK_MENU, -1).flag("rightClickMenu") &&
                    step(ptr, CLICK_DURING_AUTO, 2).flag("clickDuringAuto"), "invalid requests preserve enabled settings");
            require(Arrays.equals(beforeInvalid, Files.readAllBytes(globals)), "invalid settings do not write preferences");
            step(ptr, RIGHT_CLICK_MENU, 0);
            step(ptr, CLICK_DURING_AUTO, 0);
        } finally { close(ptr); }
        ptr = open(path, bytes(settingDir.toString()), bytes(DataProfile.ID), -1);
        try {
            Frame disabled = step(ptr, REFRESH, 0);
            require(!disabled.flag("rightClickMenu") && !disabled.flag("clickDuringAuto") &&
                    disabled.integer("opacity") == 37, "disabled settings survive reopen");
            require(new Frame(text(Files.readAllBytes(globals))).flag("rightClickMenuConfigured"),
                    "explicit off retains the right-click marker");
        } finally { close(ptr); }

        Path dir = Files.createTempDirectory(base, "JNI pre-title OP ");
        // Seed a previously chosen policy in an isolated profile. First-play options write
        // 1 or 2. The installed OpeningLaunch checks the persisted value 3 before the title.
        Files.write(dir.resolve("global.json"), bytes("{\"flags\":{\"0\":1,\"523\":3}}"));
        ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -1);
        try {
            Frame movie = awaitUi(ptr, step(ptr, 0, 0), 8);
            require(movie.integer("pc") == 20 && movie.get("movie").endsWith(".mp4\""), "OpeningLaunch movie request");
            awaitUi(ptr, step(ptr, 2, 0), 1);
        } finally { close(ptr); }
        System.out.println("title/preview return, selection, both script OP paths");
    }

    private static void checkSaves(Frame list, boolean occupied) {
        List<String> slots = list.array("saves");
        require(slots.size() == 30, "30 manual slots");
        long now = System.currentTimeMillis() / 1000;
        for (int i = 0; i < slots.size(); i++) {
            Frame slot = new Frame(slots.get(i));
            require(slot.fields.size() == 4 && slot.get("slot").equals(String.format(Locale.ROOT, "\"%02d\"", i + 1)),
                    "ordered manual slot " + (i + 1));
            boolean exists = occupied && (i == 0 || i == 29);
            require(slot.get("exists").equals(Boolean.toString(exists)), "slot existence " + (i + 1));
            long seconds = Long.parseLong(slot.get("time"));
            require(exists ? Math.abs(now - seconds) < 300 : seconds == 0, "Unix-second slot timestamp");
            String description = slot.get("description");
            require(description.startsWith("\"") && (exists ? description.length() > 2 : description.equals("\"\"")),
                    "slot description");
        }
    }

    private void skipping(long ptr, Frame start) {
        Frame normal = step(ptr, 9, 1);
        require(normal.flag("skip") && !normal.flag("forced"), "start read skip");
        Frame held = step(ptr, 12, 1);
        require(held.flag("skip") && held.flag("forced"), "Ctrl and read skip coexist");
        Frame released = step(ptr, 12, 0);
        sameScene(start, released, "Ctrl release preserves script position");
        require(released.flag("skip") && !released.flag("forced"), "Ctrl release preserves read skip");
        step(ptr, 12, 1);
        Frame forced = step(ptr, 9, 0);
        require(!forced.flag("skip") && forced.flag("forced"), "read skip release preserves Ctrl");
        Frame after = step(ptr, 0, 16);
        require(after.flag("forced") && after.integer("page") > start.integer("page"), "held Ctrl advances unread page");
        require(text(frame(ptr, 10, 0)).equals("{}"), "suspend returns no frame");
        Frame stopped = step(ptr, 16, 0);
        require(!stopped.flag("skip") && !stopped.flag("forced"), "suspend clears both skip modes");
        sameScene(after, stopped, "suspend does not advance");
    }

    private void extras(long ptr, Path dir) throws Exception {
        Frame before = step(ptr, 16, 0);
        int progress = before.integer("highestChapter");
        require(progress > 0 && !before.flag("gameClear"), "real pre-clear chapter progress");
        byte[] first = Files.readAllBytes(dir.resolve("save_01.json"));
        Frame returning = step(ptr, 18, 0);
        require(returning.flag("returned"), "request script title");
        Frame title = awaitUi(ptr, returning, 1);
        require(title.flag("canOpenExtras") && title.integer("highestChapter") == progress, "title retains unlocked progress");
        require(!title.flag("canSave") && !step(ptr, 3, 1).flag("saved"), "title cannot overwrite a manual slot");
        require(Arrays.equals(first, Files.readAllBytes(dir.resolve("save_01.json"))), "protected slot bytes unchanged");
        checkSaves(step(ptr, 16, 0), true);

        Frame opening = step(ptr, 21, 0);
        require(opening.flag("openedExtras"), "open unlocked Extras through the script");
        Frame extras = awaitUi(ptr, opening, 5);
        List<String> chapters = extras.array("chapters");
        require(chapters.size() == Math.min(16, progress + 1), "Extras chapter list follows highest progress plus next chapter");
        int lastChapter = 0;
        for (String item : chapters) {
            Frame chapter = new Frame(item);
            require(chapter.fields.size() == 1 && chapter.integer("number") == lastChapter + 1,
                    "chapters expose sorted real numeric IDs only");
            lastChapter = chapter.integer("number");
        }
        for (int number : new int[]{0, lastChapter + 1, Integer.MAX_VALUE}) {
            Frame rejected = step(ptr, JUMP_CHAPTER, number);
            require("false".equals(rejected.get("jumped")) && rejected.array("chapters").equals(chapters),
                    "invalid or locked chapter is rejected");
            sameScene(extras, rejected, "rejected chapter preserves Extras");
        }
        require(!extras.flag("canCastReview"), "pre-clear Cast Review stays locked");
        require(extras.flag("canViewExtrasTips") && extras.array("tips").isEmpty(), "Extras action is independent of the visible Tips list");
        sameScene(extras, step(ptr, 2, 2), "locked Cast Review keeps Extras open");
        Frame tips = awaitUi(ptr, step(ptr, 2, 1), 4);
        require(tips.integer("uiArg") == 2 && !tips.array("tips").isEmpty(), "global Tips mode");
        List<String> cards = tips.array("tips");
        require(cards.size() == 20, "global Tips retains all 20 real slots across 8/8/4 cards");
        Frame rawFlags = new Frame(new Frame(text(Files.readAllBytes(dir.resolve("global.json")))).get("flags"));
        int day = rawFlags.integer("3");
        int unlocked = 0, locked = 0;
        for (int page = 0; page < 3; ++page) {
            List<String> cardPage = cards.subList(page * 8, Math.min(page * 8 + 8, cards.size()));
            require(cardPage.size() == (page == 2 ? 4 : 8), "global Tips page card count");
            for (int card = 0; card < cardPage.size(); ++card) {
                int index = page * 8 + card;
                Frame tip = new Frame(cardPage.get(card));
                boolean isLocked = TIP_DAYS[index] > day;
                require(tip.fields.size() == 4 && tip.integer("index") == index && tip.integer("id") == index &&
                        tip.get("title").equals("\"" + (isLocked ? "" : TIP_TITLES[index]) + "\""),
                        "Tips raw index, data ID and title disclosure " + index);
                require(tip.get("locked").equals(Boolean.toString(isLocked)), "real global Tips lock state " + index);
                if (isLocked) {
                    ++locked;
                    sameScene(tips, step(ptr, 2, tip.integer("index")), "locked index cannot run a Tips script");
                } else ++unlocked;
            }
        }
        require(unlocked > 0 && locked > 0, "global Tips fixture covers unlocked and locked cards");
        Frame read = step(ptr, 2, new Frame(cards.get(0)).integer("index"));
        require(read.get("file").equals("\"onik_tips_01\""), "unlocked raw index enters the real Tips script");
        tips = awaitUi(ptr, read, 4);
        require(tips.array("tips").equals(cards), "reading a Tips card restores the same slots");
        sameScene(tips, step(ptr, 2, Integer.MAX_VALUE), "invalid tip keeps list open");
        Frame stale = step(ptr, JUMP_CHAPTER, 1);
        require("false".equals(stale.get("jumped")) && stale.array("chapters").isEmpty(),
                "chapter jump is rejected outside Extras");
        sameScene(tips, stale, "stale chapter request preserves Tips");
        Frame extrasParent = awaitUi(ptr, step(ptr, 2, -1), 5);
        require(extrasParent.array("chapters").equals(chapters), "Tips returns to the same chapter list");
        Frame back = awaitUi(ptr, step(ptr, 2, -1), 1);
        require(back.flag("canOpenExtras") && back.integer("highestChapter") == progress, "Tips and Extras return to script parents");
        System.out.println("PASS global Tips 20 Chinese titles/IDs, 8/8/4, locked selection rejected, read and parent return");
        Frame reopened = awaitUi(ptr, step(ptr, 21, 0), 5);
        int target = new Frame(reopened.array("chapters").get(0)).integer("number");
        int depth = reopened.integer("callDepth");
        Frame jumped = step(ptr, JUMP_CHAPTER, target);
        require(target == 1 && jumped.flag("jumped") && jumped.get("file").equals("\"onik_000\"") &&
                jumped.integer("callDepth") == 1 && jumped.integer("pc") == 3,
                "unlocked chapter jump clears Extras call stack into real flow block: file=" + jumped.get("file") +
                " depth=" + jumped.get("callDepth") + " pc=" + jumped.get("pc"));
        require(jumped.array("chapters").isEmpty(), "chapters hidden after successful jump");
        require(depth > 0, "chapter jump test began inside Extras script");
    }

    private void clearedChapterList(byte[] path, Path base) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI cleared chapters ");
        Files.write(dir.resolve("global.json"), bytes("{\"flags\":{\"0\":1,\"1\":1,\"3\":16}}"));
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -1);
        try {
            awaitUi(ptr, step(ptr, 0, 0), 6);
            Frame title = awaitUi(ptr, step(ptr, 2, 0), 1);
            require(title.flag("gameClear") && title.flag("canOpenExtras"), "cleared title unlocks Extras");
            Frame extras = awaitUi(ptr, step(ptr, 21, 0), 5);
            List<String> chapters = extras.array("chapters");
            require(chapters.size() == 16 && extras.flag("canCastReview"), "actual cleared chapter list and Cast Review");
            for (int i = 0; i < chapters.size(); ++i) {
                Frame entry = new Frame(chapters.get(i));
                require(entry.fields.size() == 1 && entry.integer("number") == i + 1,
                        "real cleared list contains only the numeric targets in order");
            }
            Frame unsupported = step(ptr, JUMP_CHAPTER, 17);
            require("false".equals(unsupported.get("jumped")), "clear status cannot unlock a nonexistent target");
            sameScene(extras, unsupported, "nonexistent chapter preserves Extras");

            Frame tips = awaitUi(ptr, step(ptr, 2, 1), 4);
            List<String> cards = tips.array("tips");
            require(tips.integer("uiArg") == 2 && cards.size() == TIP_TITLES.length,
                    "cleared Extras exposes all 20 Tips");
            for (int i = 0; i < cards.size(); ++i) {
                Frame card = new Frame(cards.get(i));
                require(card.fields.size() == 4 && card.integer("index") == i && card.integer("id") == i &&
                        "false".equals(card.get("locked")) && card.get("title").equals("\"" + TIP_TITLES[i] + "\""),
                        "cleared Tips restores the exact localized title by index and ID " + i);
            }
            awaitUi(ptr, step(ptr, 2, -1), 5);
            Frame jumped = step(ptr, JUMP_CHAPTER, 7);
            require(jumped.flag("jumped") && jumped.array("chapters").isEmpty(), "split chapter 7 closes Extras");
            for (int i = 0; i < 100 && jumped.integer("ui") == 0 && jumped.get("file").equals("\"flow\""); ++i)
                jumped = advance(ptr, jumped, true);
            require(jumped.get("file").equals("\"onik_009_02\"") && jumped.integer("callDepth") == 1,
                    "real chapter 7 enters Day9_2 with a single new story call");
        } finally { close(ptr); }
        System.out.println("PASS cleared Extras: all 20 titles by ID and index, 16 targets and split chapter jump");
    }

    private int historyStarts() { return starts[22] + starts[23]; }

    private boolean historyReplay(long ptr, Frame speaking) {
        Frame history = step(ptr, 8, 0);
        List<String> rows = history.array("history"), voices = history.array("historyVoice");
        require(rows.size() == voices.size(), "history and voice arrays are parallel");
        int index = voices.lastIndexOf("true");
        if (index < 0) return false;
        for (int i = 0; i < rows.size(); i++)
            require(rows.get(i).startsWith("\"") && ("true".equals(voices.get(i)) || "false".equals(voices.get(i))),
                    "ordered history entry shape");
        require(step(ptr, 13, 1).flag("auto"), "auto is active before opening history");
        historyOpen = true;
        Frame held = step(ptr, 8, 0);
        sameScene(speaking, held, "history query freezes the scene");
        require(history.get("history").equals(held.get("history")) && history.get("historyVoice").equals(held.get("historyVoice")),
                "history remains in source order");
        require(!step(ptr, 17, -1).flag("replayed") && !step(ptr, 17, rows.size()).flag("replayed"), "reject history index bounds");
        int previousVoice = voice, previousBgm = bgm, previousSamples = samples[DAY4_VOICE_SLOT], previousStarts = historyStarts();
        int ordinaryStops = Arrays.stream(stops, 0, HISTORY_FIRST).sum();
        Frame replay = step(ptr, 17, index);
        require(replay.flag("replayed") && replay.flag("tick") && replay.flag("historyTick") &&
                historyStarts() > previousStarts, "history starts on system slots");
        int liveWaits = liveWaitQueries;
        sameScene(held, replay, "start replay keeps script");
        sameScene(held, step(ptr, 16, 0), "list during replay keeps script");
        sameScene(held, step(ptr, 0, 100), "legacy tick also polls without advancing during history");
        for (int i = 0; i < 100; i++) {
            Frame pending = step(ptr, HISTORY_POLL, 100);
            require(pending.flag("historyTick"), "history waits for its current batch");
            sameScene(held, pending, "history suppresses auto advancement");
        }
        playing[22] = playing[23] = false;
        require(step(ptr, REFRESH, 0).flag("historyTick"), "pure refresh does not consume a completed batch");
        for (int i = 0; i < 20 && replay.flag("historyTick"); i++) {
            playing[22] = playing[23] = false;
            replay = step(ptr, HISTORY_POLL, 100);
            sameScene(held, replay, "history poll keeps script");
            require(held.get("layers").equals(replay.get("layers")), "history voice does not animate live mouth");
        }
        require(!replay.flag("tick") && !replay.flag("historyTick"), "history tick stops after final batch");
        require(liveWaitQueries == liveWaits, "history does not poll frozen live slots");
        require(step(ptr, 17, index).flag("replayed"), "history can replay again");
        Frame stopped = step(ptr, 20, 0);
        sameScene(held, stopped, "stop history keeps script");
        require(!playing[22] && !playing[23] && playing[DAY4_VOICE_SLOT], "history stops only system players");
        require(voice == previousVoice && bgm == previousBgm && samples[DAY4_VOICE_SLOT] == previousSamples &&
                Arrays.stream(stops, 0, HISTORY_FIRST).sum() == ordinaryStops,
                "history never stops, restarts, or samples the live players");
        historyOpen = false;
        sameScene(stopped, step(ptr, HISTORY_POLL, 100), "stale history poll after close cannot advance auto");
        Frame resumed = step(ptr, REFRESH, 0);
        sameScene(speaking, resumed, "history returns to the speaking page");
        require(resumed.flag("tick") && resumed.get("layers").equals(speaking.get("layers")), "resume resamples the original player");
        step(ptr, 13, 0);
        return true;
    }

    private static int openedMouth(Frame closed, Frame open, char digit) {
        List<List<String>> first = closed.layers(), second = open.layers();
        require(first.size() == second.size(), "LS keeps the same layers");
        int changed = -1;
        for (int i = 0; i < first.size(); i++) {
            String resting = first.get(i).get(7), speaking = second.get(i).get(7);
            if (resting.equals(speaking)) continue;
            require(changed == -1 && resting.startsWith("\"sprite/") && resting.endsWith("0\"") &&
                    speaking.equals(resting.substring(0, resting.length() - 2) + digit + '"'), "only the active character changes mouth");
            changed = i;
        }
        require(changed >= 0, "selected PCM mouth frame");
        List<String> layer = second.get(changed);
        require(layer.get(21).startsWith("\"file:") && !layer.get(21).equals(layer.get(0)), "separate static decode fallback");
        return changed;
    }

    private Frame sampleMouth(long ptr, Frame closed) {
        int before = resolves;
        preparing = DAY4_VOICE_SLOT;
        peaks[DAY4_VOICE_SLOT] = .85f;
        Frame pending = step(ptr, 0, 0);
        require(pending.flag("tick") && pending.get("layers").equals(closed.get("layers")), "preparing waits with closed mouth");
        preparing = -1;
        peaks[DAY4_VOICE_SLOT] = .45f;
        Frame half = step(ptr, 0, 0);
        int layer = openedMouth(closed, half, '1');
        peaks[DAY4_VOICE_SLOT] = .85f;
        Frame full = step(ptr, 0, 0);
        require(openedMouth(closed, full, '2') == layer, "both peaks control the same layer");
        sameScene(closed, full, "peak sampling at the stopped page");
        for (int n = 0; n < 20; n++) require(step(ptr, 0, 16).flag("tick"), "speaking keeps stable page ticking");
        paused = true;
        Frame suspended = step(ptr, 0, 0);
        require(!suspended.flag("tick") && suspended.get("layers").equals(closed.get("layers")), "pause closes mouth and stops ticks");
        paused = false;
        Frame resumed = step(ptr, REFRESH, 0);
        require(resumed.flag("tick") && resumed.get("layers").equals(full.get("layers")), "resume samples on the same page");
        require(before == resolves, "mouth changes and stable frames reuse media paths");
        return full;
    }

    private void autoWait(long ptr, Frame page, int slot) {
        require(page.flag("idle") && playing[slot], "auto starts on a stopped voiced page");
        // The real shared-slot page can still have a message-window fade.
        Frame settled = page;
        for (int i = 0; i < 100 && settled.flag("tick"); i++) settled = step(ptr, 0, 100);
        require(!settled.flag("tick"), "voice wait starts with idle animation");
        for (String field : Arrays.asList("file", "pc", "wait", "page", "text", "callDepth"))
            require(page.get(field).equals(settled.get(field)), "settling the animation preserves " + field);
        page = settled;
        for (int s = VOICE_FIRST; s <= SHARED_VOICE_SE; s++)
            if (s != slot) playing[s] = false;
        require(step(ptr, 13, 1).flag("auto"), "auto engaged");
        int before = pendingQueries[slot];
        preparing = slot;
        for (int i = 0; i < 80; i++)
            sameScene(page, step(ptr, 0, 100), "auto waits past the reading deadline while voice prepares");
        require(pendingQueries[slot] > before, "auto calls pending through JNI");
        preparing = -1;

        paused = true;
        try {
            before = pendingQueries[slot];
            for (int i = 0; i < 20; i++)
                sameScene(page, step(ptr, 0, 100), "auto waits through temporary focus loss");
            require(!active(slot) && pendingQueries[slot] > before, "paused voice is pending without an active player");
        } finally { paused = false; }
        sameScene(page, step(ptr, 0, 100), "resumed voice still holds auto");
        failed[slot] = true;
        Frame advanced = step(ptr, 0, 100);
        require(!page.get("pc").equals(advanced.get("pc")) || !page.get("file").equals(advanced.get("file")) ||
                page.integer("page") != advanced.integer("page"), "permanent voice failure unblocks auto");
        step(ptr, 13, 0);
    }

    private void liveLips(byte[] path, Path base) throws Exception {
        simulateAudio = true;
        long ptr = open(path, bytes(Files.createTempDirectory(base, "JNI live voice ").toString()), bytes(DataProfile.ID), 2);
        Frame target = null;
        String targetClosed = null;
        boolean replayed = false;
        Set<String> speakers = new HashSet<>();
        try {
            step(ptr, 19, 1);
            Frame current = step(ptr, 7, 0);
            for (int n = 0; n < 5000 && speakers.size() < 2; n++) {
                if (current.integer("ui") != 0) break;
                if (current.flag("idle") && playing[DAY4_VOICE_SLOT] &&
                        countSprites(current, "/cg/sprite/") >= 2) {
                    int previousSamples = samples[DAY4_VOICE_SLOT];
                    step(ptr, 0, 0);
                    if (samples[DAY4_VOICE_SLOT] > previousSamples) {
                        paused = true;
                        Frame closed = step(ptr, 0, 0);
                        paused = false;
                        if (closed.flag("tick")) {
                            current = step(ptr, 0, 100);
                            continue;
                        }
                        Frame full = sampleMouth(ptr, closed);
                        int layer = openedMouth(closed, full, '2');
                        String name = full.layers().get(layer).get(7);
                        speakers.add(name.substring("\"sprite/".length(), "\"sprite/".length()+2));
                        if (target == null) {
                            target = closed;
                            targetClosed = closed.layers().get(layer).get(7);
                            require(step(ptr, 3, 2).flag("saved"), "save a page during live voice");
                        }
                        if (!replayed) {
                            checkCompactLip(ptr, closed, full);
                            replayed = historyReplay(ptr, full);
                        }

                        Frame lipOff = step(ptr, 19, 0);
                        require(!lipOff.flag("lipSync") && !lipOff.flag("tick"), "mouth setting only disables lip sampling");
                        sameScene(full, lipOff, "lip setting keeps page");
                        require(step(ptr, 19, 1).flag("lipSync"), "lip setting restored");
                        int previous = samples[DAY4_VOICE_SLOT];
                        Frame otherArt = step(ptr, 7, 1);
                        require(countSprites(otherArt, "/cgalt/sprite/") > 0 && !otherArt.flag("tick") &&
                                previous == samples[DAY4_VOICE_SLOT], "switch art without stale mouth sampling");
                        Frame restored = step(ptr, 7, 0);
                        require(openedMouth(closed, restored, '2') == layer, "art switch resamples the current player");
                        playing[DAY4_VOICE_SLOT] = false;
                        Frame done = step(ptr, 0, 16);
                        require(!done.flag("tick") && done.get("layers").equals(closed.get("layers")), "completion closes mouth and stops ticks");
                        sameScene(closed, done, "completion keeps stopped page");
                        current = done;
                    }
                }
                current = advance(ptr, current);
            }
            require(speakers.size() == 2 && replayed, "two real LS speakers and a replayable history entry");
            int previousVoice = voice, previousSamples = samples[DAY4_VOICE_SLOT];
            Frame loaded = step(ptr, 4, 2);
            require(loaded.flag("loaded") && playing[DAY4_VOICE_SLOT] && voice > previousVoice &&
                    playActions[DAY4_VOICE_SLOT] == 0,
                    "loading replays saved voice through the ordinary slot");
            peaks[DAY4_VOICE_SLOT] = .85f;
            Frame ordinary = step(ptr, 0, 0);
            require(samples[DAY4_VOICE_SLOT] == previousSamples && !ordinary.flag("tick") &&
                    ordinary.get("layers").equals(loaded.get("layers")), "ordinary replay owns no mouth binding");
            require(step(ptr, 13, 1).flag("auto"), "auto starts on the restored page");
            Frame canceled = step(ptr, 1, 0);
            require(!canceled.flag("auto"), "default click during auto cancels auto");
            sameScene(ordinary, canceled, "default auto click preserves the page");
            autoWait(ptr, ordinary, DAY4_VOICE_SLOT);
        } finally { close(ptr); }

        omitOpenMouths = true;
        ptr = open(path, bytes(Files.createTempDirectory(base, "JNI missing mouths ").toString()), bytes(DataProfile.ID), 2);
        try {
            step(ptr, 19, 1);
            Frame current = step(ptr, 7, 0);
            for (int n = 0; n < 5000; n++) {
                if (current.get("file").equals(target.get("file")) && current.get("pc").equals(target.get("pc")) && current.flag("idle"))
                    break;
                current = advance(ptr, current);
            }
            sameScene(target, current, "missing-frame run reaches the same real page");
            require(playing[DAY4_VOICE_SLOT], "same voice request despite missing mouth images");
            int before = samples[DAY4_VOICE_SLOT];
            peaks[DAY4_VOICE_SLOT] = .85f;
            Frame staticFrame = step(ptr, 0, 16);
            String closedName = targetClosed;
            require(staticFrame.layers().stream().anyMatch(layer -> layer.get(7).equals(closedName) &&
                    layer.get(0).startsWith("\"file:")), "missing mouth frames retain a readable static sprite");
            require(samples[DAY4_VOICE_SLOT] == before, "missing animated frames do not keep sampling");
        } finally {
            close(ptr);
            simulateAudio = omitOpenMouths = false;
        }
        System.out.println("two live speakers, PCM thresholds, pause, history replay, missing mouth frames, auto pending");
    }

    private void checkCompactLip(long ptr, Frame closed, Frame openMouth) {
        byte[] first = renderFrame(ptr, REFRESH, 0);
        require(first != null, "compact transport establishes a full frame");
        Frame live = new Frame(text(first));
        require(new Frame(live.get("_config")).array("presets").size() == 4 &&
                new Frame(live.get("_config")).flag("advSetting") == openMouth.flag("advSetting"),
                "first Android frame includes its configuration");
        require(live.flag("tick") && live.flag("lipOnlyTick") && live.get("layers").equals(openMouth.get("layers")) &&
                !live.array("warmImages").isEmpty(), "stable voiced frame exports lip-only state and alternative image URIs");
        int previousSamples = samples[DAY4_VOICE_SLOT];
        require(renderFrame(ptr, 0, 25) == null && samples[DAY4_VOICE_SLOT] > previousSamples,
                "same mouth pose polls live audio without sending duplicate JSON");
        paused = true;
        byte[] update = renderFrame(ptr, REFRESH, 0);
        require(update != null, "focus pause is not suppressed by compact transport");
        Frame stopped = new Frame(text(update));
        require(!stopped.fields.containsKey("_config"), "mouth change omits unchanged configuration");
        require("false".equals(stopped.get("lipOnlyTick")) && !stopped.flag("tick") &&
                stopped.get("layers").equals(closed.get("layers")), "focus pause publishes the closed mouth and stops polling");
        require(renderFrame(ptr, REFRESH, 0) == null, "repeated quiet frame sends no payload");
        paused = false;
        byte[] resumed = renderFrame(ptr, REFRESH, 0);
        require(resumed != null && new Frame(text(resumed)).get("layers").equals(openMouth.get("layers")),
                "focus resumes mouth sampling without a pointer click");
        require(step(ptr, REFRESH, 0).get("layers").equals(openMouth.get("layers")), "legacy refresh always emits a complete frame");
        Frame history = new Frame(text(renderFrame(ptr, 8, 0)));
        require(!history.array("history").isEmpty(), "command exports its operation-specific response");
        Frame passive = new Frame(text(renderFrame(ptr, REFRESH, 0)));
        require(!passive.fields.containsKey("history") && !passive.fields.containsKey("_config"),
                "command data never leaks into the passive frame base");
        Frame changed = new Frame(text(renderFrame(ptr, 31, 63)));
        Frame config = new Frame(changed.get("_config"));
        require(changed.flag("optionSet") && config.integer("opacity") == 63 && config.array("presets").size() == 4,
                "reader option replaces configuration immediately on the Android ABI");
        require(step(ptr, REFRESH, 0).integer("opacity") == 63, "legacy frame retains flat reader settings");
        System.out.println("PASS compact lip-only wake, unchanged sample omission, closed-mouth and legacy full frame");
    }

    private boolean currentVoice(int slot) {
        return slot >= VOICE_FIRST && slot <= SHARED_VOICE_SE && playing[slot] &&
                (slot != SHARED_VOICE_SE || playActions[slot] != 0);
    }

    private void clickVoice(byte[] path, Path base) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI reader voice ");
        Files.write(dir.resolve("global.json"), bytes("{\"flags\":{\"0\":1,\"3\":2}}"));
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -1);
        try {
            awaitUi(ptr, step(ptr, 0, 0), 6);
            awaitUi(ptr, step(ptr, 2, 0), 1);
            awaitUi(ptr, step(ptr, 21, 0), 5);
            require(step(ptr, 27, 0).flag("optionSet"), "turn click cutting off");
            require(step(ptr, 28, 1).flag("optionSet"), "slow typing to observe the fill click");
            Frame current = step(ptr, JUMP_CHAPTER, 1);
            require(current.flag("jumped"), "chapter 1 is available");
            int previousSlot = -1, previousPage = -1, previousStarts = -1, pageVoices = -1;
            boolean narration = false, replaced = false, parallel = false;
            for (int i = 0; i < 12000 && current.integer("ui") == 0; ++i) {
                if (narration && !currentVoice(previousSlot)) narration = false;
                int[] before = starts.clone(), beforeStops = stops.clone();
                int pageBefore = current.integer("page");
                current = advance(ptr, current, true);
                int newSlot = -1, newVoices = 0;
                for (int slot = VOICE_FIRST; slot <= SHARED_VOICE_SE; ++slot) {
                    if (starts[slot] <= before[slot] || !currentVoice(slot)) continue;
                    newSlot = slot;
                    ++newVoices;
                }
                if (newVoices > 1 && current.integer("page") == pageBefore + 1) parallel = true;
                if (!replaced && narration && newSlot >= 0 && newSlot != previousSlot &&
                        starts[previousSlot] == before[previousSlot]) {
                    require(!currentVoice(previousSlot) && stops[previousSlot] > beforeStops[previousSlot],
                            "new voiced line retires the previous voice in another slot: " + previousSlot + " -> " + newSlot +
                                    " starts " + before[previousSlot] + "/" + starts[previousSlot] +
                                    " stops " + beforeStops[previousSlot] + "/" + stops[previousSlot] +
                                    " at " + current.get("file") + ":" + current.integer("pc"));
                    replaced = true;
                }
                if (replaced && parallel) break;
                if (newSlot >= 0) {
                    previousSlot = newSlot;
                    previousStarts = starts[newSlot];
                    previousPage = current.integer("page");
                    pageVoices = voice;
                    narration = false;
                } else if (previousSlot >= 0 && current.flag("idle") &&
                        previousPage != current.integer("page") && voice == pageVoices) {
                    require(currentVoice(previousSlot) && starts[previousSlot] == previousStarts,
                            "unvoiced narration retains the same voice generation with cutting off");
                    narration = true;
                }
            }
            require(replaced, "real chapter reaches voice → narration → different voice slot");
            require(parallel, "one real line starts and retains at least two voice slots");

            require(step(ptr, 27, 1).flag("cutVoiceOnClick"), "turn click cutting on");
            boolean cut = false;
            for (int i = 0; i < 6000 && current.integer("ui") == 0 && !cut; ++i) {
                if (current.flag("typing") && current.flag("input") && current.integer("wait") == 2) {
                    for (int slot = VOICE_FIRST; slot <= SHARED_VOICE_SE; ++slot) {
                        if (!currentVoice(slot)) continue;
                        int before = stops[slot], started = starts[slot];
                        Frame filled = step(ptr, 1, 0);
                        require(filled.flag("idle") && filled.integer("page") == current.integer("page") &&
                                filled.get("pc").equals(current.get("pc")) && currentVoice(slot) &&
                                stops[slot] == before && starts[slot] == started, "first click only fills the text");
                        Frame advanced = step(ptr, 1, 0);
                        require(stops[slot] == before + 1 && (!currentVoice(slot) || starts[slot] > started) &&
                                (advanced.integer("page") != filled.integer("page") || !advanced.get("pc").equals(filled.get("pc"))),
                                "page click retires the old voice generation");
                        cut = true;
                        break;
                    }
                }
                if (!cut) current = advance(ptr, current, true);
            }
            require(cut, "real chapter reaches a voiced typing page with cutting on");
        } finally { close(ptr); }
        System.out.println("PASS real chapter voice carries narration, replaces cross-slot, same-line voices coexist, fill preserves and page cut retires");
    }

    private static void checkLocalTips(Frame frame, int day, int mode) {
        require(frame.integer("uiArg") == mode, "local Tips mode " + mode);
        List<String> cards = frame.array("tips");
        int offset = 0;
        for (int index = 0; index < TIP_DAYS.length; ++index) {
            if (mode == 1 ? TIP_DAYS[index] != day : TIP_DAYS[index] > day) continue;
            require(offset < cards.size(), "expected local Tips index " + index);
            Frame tip = new Frame(cards.get(offset++));
            require(tip.integer("index") == index && tip.integer("id") == index &&
                    "false".equals(tip.get("locked")) && tip.get("title").equals("\"" + TIP_TITLES[index] + "\""),
                    "local Tips keeps ID, index and title without unrelated lock slots");
        }
        require(offset > 0 && offset == cards.size(), "local Tips contains exactly the chapter's cards");
    }

    private void localTips(byte[] path, Path base) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI local Tips ");
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), 2);
        try {
            Frame chapter = awaitUi(ptr, step(ptr, 12, 1), 3);
            require(step(ptr, 3, 28).flag("saved"), "save local Tips fixture's real chapter end");
            // The Chapter 4 SavePoint precedes SetDay in flow, so the slot still has day 3.
            Frame saved = new Frame(text(Files.readAllBytes(dir.resolve("save_28.json"))));
            require(new Frame(saved.get("flags")).integer("30") == 3, "chapter snapshot precedes SetDay");
            int day = 4;
            Frame globals = new Frame(text(Files.readAllBytes(dir.resolve("global.json"))));
            require(new Frame(globals.get("flags")).integer("3") == day, "real Chapter 4 unlocks day 4");
            Frame newTips = awaitUi(ptr, step(ptr, 2, 1), 4);
            checkLocalTips(newTips, day, 1);
            Frame parent = awaitUi(ptr, step(ptr, 2, -1), 3);
            sameScene(chapter, parent, 1, "new Tips returns to its local chapter");
            Frame allTips = awaitUi(ptr, step(ptr, 2, 2), 4);
            checkLocalTips(allTips, day, 0);
            sameScene(parent, awaitUi(ptr, step(ptr, 2, -1), 3), 1, "all Tips returns to its local chapter");
        } finally { close(ptr); }
        System.out.println("PASS real chapter nonempty local/new Tips filters and parent return");
    }

    private void firstChapterVoiceWaits(byte[] path, Path base) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI first chapter voice ");
        // Use the installed scripts at two already-unlocked flow entries.
        Files.write(dir.resolve("global.json"), bytes("{\"flags\":{\"0\":1,\"3\":2}}"));
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -1);
        try {
            awaitUi(ptr, step(ptr, 0, 0), 6);
            awaitUi(ptr, step(ptr, 2, 0), 1);
            awaitUi(ptr, step(ptr, 21, 0), 5);
            int voiceSlot = VOICE_FIRST + 3;
            Frame current = step(ptr, JUMP_CHAPTER, 3);
            require(current.flag("jumped"), "chapter 3 is available at progress 2");
            for (int i = 0; i < 6000 && current.integer("ui") == 0 && current.integer("wait") != 6; i++)
                current = advance(ptr, current, true);
            require(current.integer("wait") == 6 && current.get("file").startsWith("\"zonik_003_") &&
                    playing[voiceSlot], "real chapter 3 explicit wait on logical voice channel 3");

            simulateAudio = true;
            preparing = voiceSlot;
            int queried = pendingQueries[voiceSlot];
            sameScene(current, step(ptr, 0, 100), "explicit wait retains preparing voice");
            preparing = -1;
            paused = true;
            sameScene(current, step(ptr, 0, 100), "explicit wait retains temporarily paused voice");
            require(!active(voiceSlot) && pendingQueries[voiceSlot] == queried + 2,
                    "explicit wait polls pending while audible state is false");
            paused = false;
            playing[voiceSlot] = false;
            Frame advanced = step(ptr, 0, 100);
            require(!advanced.get("pc").equals(current.get("pc")) || !advanced.get("file").equals(current.get("file")),
                    "explicit wait releases on completion");

            simulateAudio = false;
            awaitUi(ptr, step(ptr, 18, 0), 1);
            awaitUi(ptr, step(ptr, 21, 0), 5);
            step(ptr, 19, 0);
            current = awaitSharedOrdinaryVoice(ptr);
            simulateAudio = true;
            autoWait(ptr, current, SHARED_VOICE_SE);
            int stopsBefore = stops[SHARED_VOICE_SE];
            require(step(ptr, 18, 0).flag("returned") && stops[SHARED_VOICE_SE] > stopsBefore &&
                    !playing[SHARED_VOICE_SE] && playActions[SHARED_VOICE_SE] == -1,
                    "return to title retires the shared-slot generation");
            awaitUi(ptr, step(ptr, REFRESH, 0), 1);
            awaitUi(ptr, step(ptr, 21, 0), 5);
            require(step(ptr, 27, 1).flag("cutVoiceOnClick"), "enable click cut before replaying the shared-slot route");
            awaitSharedOrdinaryVoice(ptr);
            require(currentVoice(SHARED_VOICE_SE), "shared voice remains pending at the click boundary");
            preparing = SHARED_VOICE_SE;
            int cutStops = stops[SHARED_VOICE_SE], cutStarts = starts[SHARED_VOICE_SE];
            step(ptr, 1, 0);
            require(stops[SHARED_VOICE_SE] == cutStops + 1 &&
                    (!currentVoice(SHARED_VOICE_SE) || starts[SHARED_VOICE_SE] > cutStarts),
                    "chapter 1 click retires the old preparing ordinary voice on shared slot 14");
        } finally {
            close(ptr);
            simulateAudio = paused = false;
            preparing = -1;
        }
        System.out.println("PASS shared-slot ordinary voice cut, auto and explicit voice waits");
    }

    private Frame awaitSharedOrdinaryVoice(long ptr) {
        int startsBefore = starts[SHARED_VOICE_SE];
        int samplesBefore = samples[SHARED_VOICE_SE];
        Frame current = step(ptr, JUMP_CHAPTER, 1);
        require(current.flag("jumped"), "chapter 1 is available");
        for (int i = 0; i < 6000 && current.integer("ui") == 0; i++) {
            if (starts[SHARED_VOICE_SE] > startsBefore && current.flag("idle")) break;
            current = advance(ptr, current, true);
        }
        require(current.get("file").equals("\"onik_001\"") && current.flag("idle") &&
                starts[SHARED_VOICE_SE] == startsBefore + 1 && playing[SHARED_VOICE_SE] &&
                playActions[SHARED_VOICE_SE] == 4, "real channel 8 maps to ordinary voice on physical slot 14");
        require(samples[SHARED_VOICE_SE] == samplesBefore, "ordinary shared-slot voice has no mouth envelope");
        return current;
    }

    private static long countSprites(Frame frame, String token) {
        return frame.layers().stream().filter(l -> l.get(0).toLowerCase(Locale.ROOT).contains(token)).count();
    }

    private static int movedLayers(Frame first, Frame second) {
        List<List<String>> before = first.layers(), after = second.layers();
        require(before.size() == after.size(), "pan preserves layers");
        int moved = 0;
        for (int i = 0; i < before.size(); i++) {
            require(before.get(i).get(7).equals(after.get(i).get(7)), "pan preserves each layer texture");
            if (!before.get(i).subList(1, 4).equals(after.get(i).subList(1, 4))) moved++;
        }
        return moved;
    }

    private List<String> panBenchmark(byte[] path, Path base, boolean compact) throws Exception {
        Path dir = Files.createTempDirectory(base, "JNI pan benchmark ");
        long ptr = open(path, bytes(dir.toString()), bytes(DataProfile.ID), -1);
        long[] nanos = new long[100];
        List<String> trajectory = new ArrayList<>();
        int totalBytes = 0;
        int beforeResolves, beforeImages, beforeSamples;
        try {
            Frame ready = step(ptr, 0, 0);
            for (int i = 0; i < 5000 && !isPan(ready); ++i) {
                if (ready.integer("ui") != 0) ready = step(ptr, 2, ready.integer("ui") == 2 || ready.integer("ui") == 7 ? 1 : 0);
                else ready = advance(ptr, ready);
            }
            require(isPan(ready), "benchmark reached onik_000 PC 353");
            for (int i = 0; i < 50; ++i) {
                if (compact) renderFrame(ptr, REFRESH, 0);
                else frame(ptr, REFRESH, 0);
            }
            beforeResolves = resolves; beforeImages = images; beforeSamples = Arrays.stream(samples).sum();
            for (int i = 0; i < nanos.length; ++i) {
                long start = System.nanoTime();
                byte[] payload = compact ? renderFrame(ptr, 0, 100) : frame(ptr, 0, 100);
                nanos[i] = System.nanoTime() - start;
                require(payload != null && payload.length > 0, "moving benchmark frame " + i + " carries a payload");
                totalBytes += payload.length;
                Frame current = new Frame(text(payload));
                if (i < 99) require(isPan(current) && current.flag("tick") && !current.flag("lipOnlyTick"),
                        "moving benchmark frame " + i + " remains vsync-class");
                trajectory.add(current.get("layers"));
            }
            Frame finalFrame = step(ptr, REFRESH, 0);
            require(!isPan(finalFrame), "100 samples complete the whole pan");
        } finally { close(ptr); }
        Arrays.sort(nanos);
        System.out.printf(Locale.ROOT,
                "PAN %s n=%d dt=100ms p50=%.3fms p95=%.3fms max=%.3fms bytes=%d resolves=%d images=%d samples=%d%n",
                compact ? "compact" : "full", nanos.length, nanos[49] / 1e6, nanos[94] / 1e6, nanos[99] / 1e6,
                totalBytes, resolves - beforeResolves, images - beforeImages, Arrays.stream(samples).sum() - beforeSamples);
        return trajectory;
    }

    private static boolean isPan(Frame frame) {
        return frame.get("file").equals("\"onik_000\"") && frame.integer("pc") == 353 && frame.flag("timedMotion");
    }

    private void normal(byte[] path, Path base) throws Exception {
        Path saveDir = Files.createTempDirectory(base, "JNI normal ");
        byte[] dir = bytes(saveDir.toString());
        long ptr=open(path,dir,bytes(DataProfile.ID),-1);
        boolean title=false, movieSeen=false, pan=false, moving=false, mask=false;
        int panTicks=0, panPc=-1;
        Frame firstPan = null;
        Frame chapter;
        try {
            String r=text(frame(ptr,0,0));
            for (int i=0;i<5000;i++) {
                if (has(r,"ui",1)) title=true;
                if (has(r,"ui",8)) {
                    require(r.contains(".mp4"),"OP file"); movieSeen=true;
                }
                if (r.contains("\"maskUri\":\"file:")) mask=true;
                if (r.contains("\"file\":\"onik_000\"") && has(r,"wait",4) && has(r,"pc",353)) {
                    require(r.contains("\"tick\":true"),"pan lost tick");
                    pan=true; panPc=353; panTicks++;
                    Frame current = new Frame(r);
                    require(current.flag("timedMotion"), "all in-flight pan frames preserve the host timing gate");
                    if (panTicks == 1) {
                        firstPan = current;
                        Frame clicked = step(ptr, 1, 0);
                        sameScene(current, clicked, "click keeps the pan in flight");
                        require(current.get("layers").equals(clicked.get("layers")), "click keeps pan coordinates");
                        Frame held = step(ptr, 12, 1);
                        sameScene(current, held, "Ctrl keeps the pan in flight");
                        require(held.flag("forced") && held.get("layers").equals(current.get("layers")),
                                "Ctrl engages without jumping pan coordinates");
                    }
                    if (panTicks == 20) {
                        require(current.flag("forced") && movedLayers(firstPan, current) == 4,
                                "four layers move with Ctrl held");
                        Frame released = step(ptr, 12, 0);
                        sameScene(current, released, "Ctrl release keeps the pan in flight");
                        require(!released.flag("forced") && released.get("layers").equals(current.get("layers")),
                                "Ctrl release keeps pan coordinates");
                        require(step(ptr, 12, 1).flag("forced"), "Ctrl re-engages during pan");
                    }
                    if (panTicks == 50) {
                        require(text(frame(ptr, 10, 0)).equals("{}"), "suspending pan returns no frame");
                        Frame resumed = step(ptr, REFRESH, 100);
                        sameScene(current, resumed, "refresh preserves suspended pan");
                        require(!resumed.flag("forced") && resumed.flag("tick") &&
                                resumed.get("layers").equals(current.get("layers")), "resume keeps pan coordinates and tick");
                        require(resumed.flag("timedMotion"), "refresh keeps the timed-motion gate after suspension");
                    }
                    if (panTicks == 51) moving = movedLayers(firstPan, current) == 4;
                } else if (pan) break;
                if (has(r,"ui",0)) {
                    if (r.contains("\"idle\":true")) r=text(frame(ptr,1,0));
                    else {
                        require(r.contains("\"tick\":true"),"sleep before input wait");
                        r=text(frame(ptr,0,100));
                    }
                } else r=text(frame(ptr,2,has(r,"ui",7)||has(r,"ui",2)?1:0));
            }
            System.out.printf("normal title=%b op=%b mask=%b panPc=%d ticks=%d moving=%b%n",title,movieSeen,mask,panPc,panTicks,moving);
            require(title && movieSeen && mask && moving && panTicks==100,"normal intro and four-layer pan");
            require("false".equals(new Frame(r).get("timedMotion")), "host timing gate clears when the pan ends");

            chapter = awaitUi(ptr, step(ptr, 12, 1), 3);
            require(!chapter.flag("forced"), "ChapterScreen clears Ctrl");
            require(chapter.flag("canSave"), "real chapter-end snapshot enables save");
            require(step(ptr, 3, 29).flag("saved"), "save real chapter-end snapshot to isolated slot 29");
            Path slot = saveDir.resolve("save_29.json");
            byte[] saved = Files.readAllBytes(slot);
            require(new Frame(text(saved)).flag("chapterEnd"), "isolated slot has a chapter-end snapshot");
            List<String> saves = step(ptr, 16, 0).array("saves");
            require(saves.size() == 30 && new Frame(saves.get(28)).flag("exists"), "chapter-end slot is listed");
            Frame newTips = awaitUi(ptr, step(ptr, 2, 1), 4);
            require(!newTips.flag("canSave") && "false".equals(step(ptr, 3, 29).get("saved")),
                    "Tips cannot overwrite the chapter-end slot");
            require(Arrays.equals(saved, Files.readAllBytes(slot)), "blocked save preserves the slot");
            // The installed ViewTipsDisplay falls through from ChapterScreen (1664) to
            // ViewTips (1724). Closing Tips takes the recursive CallSection at 1837.
            require(newTips.integer("uiArg") == 1 && newTips.integer("callDepth") == chapter.integer("callDepth"),
                    "chapter result 1 opens new Tips at the same depth");
            Frame parent = awaitUi(ptr, step(ptr, 2, -1), 3);
            sameScene(chapter, parent, 1, "new Tips returns to ChapterScreen");
            Frame allTips = awaitUi(ptr, step(ptr, 2, 2), 4);
            require(allTips.integer("uiArg") == 0 && allTips.array("tips").containsAll(newTips.array("tips")) &&
                    allTips.integer("callDepth") == parent.integer("callDepth"), "chapter result 2 opens all local Tips");
            Frame returned = awaitUi(ptr, step(ptr, 2, -1), 3);
            sameScene(parent, returned, 1, "all local Tips returns to ChapterScreen");
            require(step(ptr, 2, 0).integer("ui") != 3, "chapter result 0 continues");
        } finally { close(ptr); }
        ptr = open(path, dir, bytes(DataProfile.ID), -2);
        try {
            Frame loaded = step(ptr, 4, 29);
            require(loaded.flag("loaded"), "read chapter-end snapshot in a new native session");
            Frame restored = awaitUi(ptr, loaded, 3);
            require(restored.flag("canSave"), "restored ChapterScreen remains saveable");
            for (String field : Arrays.asList("file", "pc", "wait", "callDepth", "uiArg", "window", "text", "highestChapter"))
                require(chapter.get(field).equals(restored.get(field)), "chapter-end snapshot restores " + field);
            require(step(ptr, 2, 0).integer("ui") != 3, "restored ChapterScreen can continue");
        } finally { close(ptr); }
        System.out.println("ChapterScreen Tips/continue, save/reopen isolated slot 29");
    }

    public static void main(String[] args) throws Exception {
        System.load(Paths.get(args[0]).toAbsolutePath().toString());
        Bridge b = new Bridge();
        Path root = Paths.get(args[1]).toAbsolutePath();
        try (Stream<Path> s = Files.walk(root)) {
            s.filter(Files::isRegularFile).forEach(p -> b.media.put(root.relativize(p).toString().replace('\\','/').toLowerCase(Locale.ROOT),p.toUri().toString()));
        }
        byte[] path = bytes(root.toString().replace('\\','/'));
        Path base = Paths.get(args[2]).toAbsolutePath();
        if (args.length == 4 && args[3].equals("--pan-bench")) {
            List<String> full = b.panBenchmark(path, base, false);
            List<String> compact = b.panBenchmark(path, base, true);
            require(full.equals(compact), "100 compact camera frames match the legacy layer trajectory");
            return;
        }
        b.readerOptions(path, base);
        b.clickVoice(path, base);
        b.localTips(path, base);
        if (args.length == 4 && args[3].equals("--reader-ui")) return;
        Path saveDir = Files.createTempDirectory(base, "JNI 续行 ");
        byte[] dir = bytes(saveDir.toString());
        long ptr = b.open(path,dir,bytes(DataProfile.ID),2);
        String first = text(b.frame(ptr,0,0));
        require(first.contains("\"file\":\"onik_004\"") && first.contains("\"idle\":true") && first.contains("\"pc\":12"),"checkpoint");
        require(b.images>0 && b.bgm>0,"initial assets");
        Frame checkpoint = new Frame(first);
        require(checkpoint.flag("canSave") && checkpoint.flag("interface"), "stable page save and interface gates");
        require(text(b.frame(ptr,3,0)).contains("\"saved\":true"),"save");
        require(b.step(ptr,3,30).flag("saved"), "save slot 30 independently");
        require(!b.step(ptr,3,-1).flag("saved") && !b.step(ptr,3,31).flag("saved"), "reject save slot bounds");
        Frame list = b.step(ptr,16,0);
        sameScene(checkpoint, list, "manual list preserves the current page");
        checkSaves(list, true);
        b.skipping(ptr, checkpoint);
        b.close(ptr);

        ptr = b.open(path,dir,bytes(DataProfile.ID),-2);
        String restored = text(b.frame(ptr,4,0));
        require(restored.contains("\"loaded\":true") && restored.contains("\"pc\":12"),"load");
        require(restored.contains("\"file\":\"onik_004\""),"read wrong script");
        Frame restoredFrame = new Frame(restored);
        require(!b.step(ptr,4,-1).flag("loaded") && !b.step(ptr,4,31).flag("loaded"), "reject load slot bounds");
        sameScene(restoredFrame, b.step(ptr,16,0), "invalid load keeps page");
        Frame lastSlot = b.step(ptr,4,30);
        require(lastSlot.flag("loaded"), "load slot 30 independently");
        sameScene(restoredFrame, lastSlot, "slot 30 restores stop and stack");
        String[] sources={"bgm","ogbgm","houplusdemobgm","houplusbgm"};
        for (int i=0;i<sources.length;++i) {
            b.lastBgm="";
            require(b.step(ptr,11,i).integer("audioSet") == i, "selected audio preset index");
            require(b.lastBgm.endsWith("/"+sources[i]+"/msys02.ogg"),"preset "+i);
        }
        require(text(b.frame(ptr,5,5)).contains("\"level\":5"),"level");
        require(text(b.frame(ptr,6,1)).contains("\"adv\":true"),"adv");
        for (int i=0; i<1500 && (b.voice==0 || b.art.size()<3); ++i) {
            String r = text(b.frame(ptr,0,100));
            if (r.contains("me3_def_a1_0") && b.art.size()<3) {
                for (int k=0;k<3;k++) b.frame(ptr,7,k);
            }
            if (r.contains("\"idle\":true")) b.frame(ptr,1,0);
        }
        require(b.voice>0,"voice");
        require(b.art.containsAll(Arrays.asList("cg","cgalt","ogsprites")),"all three artsets");
        require(text(b.frame(ptr,8,0)).contains("\"history\":[\""),"history");
        boolean changed=false;
        for (int i=0;i<4000 && !changed;++i) {
            String r=text(b.frame(ptr,0,100));
            if (r.contains("\"idle\":true")) {
                if (count(r,"ogsprites")>=2) {
                    for (int style=0;style<3;style++) {
                        String frame=text(b.frame(ptr,7,style));
                        require(count(frame,Arrays.asList("cg","cgalt","ogsprites").get(style))>=2,"multiple sprites style "+style);
                        require(frame.contains("\"skin\":\"file:"),"window resource missing");
                    }
                    int before=b.images, queries=b.resolves;
                    for (int n=0;n<20;n++) b.frame(ptr,0,16);
                    require(before==b.images && queries==b.resolves,"stable layers repeat JNI media lookup");
                    changed=true;
                } else b.frame(ptr,1,0);
            }
        }
        require(changed,"two sprites in day4");
        b.extras(ptr, saveDir);
        b.close(ptr);
        b.normal(path,base);
        b.startup(path,base);
        b.liveLips(path,base);
        b.firstChapterVoiceWaits(path, base);
        b.clearedChapterList(path, base);
        System.out.printf("PASS onik_004 pc=12 save/reopen/level/ADV/history/4 BGM presets/3 artsets, resolved image calls=%d bgm=%d voice=%d%n",b.images,b.bgm,b.voice);
    }
}
