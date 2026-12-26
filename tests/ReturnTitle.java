package org.higurashi.aplus.lab;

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
import java.util.Arrays;
import org.json.JSONObject;

final class ReturnTitle {
    // flow.Title has timed scene, logo and fade commands before TitleScreen.
    private static final int MAX_TITLE_TICKS = 500; // Eight seconds at the shim's 16 ms cadence.
    private static int checks;
    private final MainActivity activity = new MainActivity();
    private final Bridge bridge;
    private final View stage;

    private ReturnTitle(Bridge bridge, Bridge.Screen screen) throws Exception {
        this.bridge = bridge;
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
        check(ui().current().kind == GameUiState.Kind.NORMAL && frame().optBoolean("input"),
                "native reading frame usable by Stage");
    }

    private Field field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
    private Object get(String name) throws Exception { return field(activity, name).get(activity); }
    private void set(String name, Object value) throws Exception { field(activity, name).set(activity, value); }
    private GameUiState ui() throws Exception { return (GameUiState) get("ui"); }
    private JSONObject frame() throws Exception { return (JSONObject) get("last"); }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(activity, args);
    }
    private Object call(String name) throws Exception { return call(name, new Class<?>[0]); }
    private void install(Bridge.Screen screen, long serial) throws Exception {
        call("install", new Class<?>[]{Bridge.Screen.class, long.class}, screen, serial);
    }
    private ScenePainter.Interface surface() throws Exception {
        return (ScenePainter.Interface) field(stage, "surface").get(stage);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    private void tap(String label) throws Exception {
        ScenePainter.StageArea area = (ScenePainter.StageArea) field(stage, "area").get(stage);
        for (ScenePainter.Entry entry : surface().entries) {
            if (label.equals(entry.label) && entry.action != null) {
                float x = area.left + area.scale * entry.bounds.centerX();
                float y = area.top + area.scale * entry.bounds.centerY();
                touch(MotionEvent.ACTION_DOWN, x, y);
                touch(MotionEvent.ACTION_UP, x, y);
                return;
            }
        }
        throw new AssertionError("missing live Stage entry: " + label);
    }
    private void touch(int action, float x, float y) {
        SystemClock.advance(16);
        stage.onTouchEvent(new MotionEvent(action, x, y, SystemClock.uptimeMillis()));
    }
    private static void worker() { Handler.drain(Handler.WORK); }
    private static void main() { Handler.drain(Handler.UI); }

    private void run(Bridge.Screen reading, Path save, boolean p24) throws Exception {
        byte[] before = Files.readAllBytes(save);
        tap("菜单");
        GameUiState.Frame menu = ui().current();
        check(menu.kind == GameUiState.Kind.GAME_MENU, "Stage opened the game menu");
        tap("设置");
        check(ui().current().kind == GameUiState.Kind.CONFIG, "settings entered from the game menu");
        activity.onBackPressed();
        check(ui().current() == menu, "physical Back from config restores the same menu");
        tap("存档／读档");
        worker(); main();
        check(ui().current().kind == GameUiState.Kind.SAVE_LOAD, "save/load entered from the game menu");
        activity.onBackPressed();
        check(ui().current() == menu && Arrays.equals(before, Files.readAllBytes(save)),
                "physical Back from save/load restores menu and keeps slot bytes");

        tap("返回标题");
        check(surface().style == ScenePainter.Style.PROMPT, "Stage opened confirmation");
        activity.onBackPressed();
        check(ui().current() == menu && get("prompt") == null && bridge.titleCalls == 0,
                "physical Back cancels confirmation without op18");
        tap("返回标题");
        tap("取消");
        check(ui().current() == menu && get("prompt") == null && bridge.titleCalls == 0,
                "Stage Cancel keeps the exact menu without op18");

        bridge.rejectTitle = true; // Inject only the operation failure; keep the real pre-return JNI frame.
        tap("返回标题");
        tap("返回标题");
        check((Boolean)get("busy"), "confirmation dispatch is busy before worker completion");
        activity.onBackPressed();
        tap("设置");
        check(ui().current() == menu && get("prompt") == null, "busy suppresses Back and menu taps");
        worker(); main();
        check(ui().current() == menu && bridge.titleCalls == 1 && !(Boolean)get("busy"),
                "returned=false leaves the parent menu usable");
        check(bridge.ticks == 0 && Arrays.equals(before, Files.readAllBytes(save)),
                "failed title return leaves ticks stopped and slot bytes intact");

        bridge.rejectTitle = false;
        long preReturnSerial = (Long)get("paintedSerial");
        tap("返回标题");
        tap("返回标题");
        activity.onWindowFocusChanged(false);
        worker(); main();
        JSONObject receipt = bridge.titleReceipt;
        check(receipt.optBoolean("returned") && receipt.optInt("ui", -1) == 0 && receipt.optBoolean("tick"),
                "real JNI op18 returns accepted ui=0 tick=true");
        Object request = get("script");
        Method matches = request.getClass().getDeclaredMethod("matches", JSONObject.class);
        matches.setAccessible(true);
        check((Boolean) matches.invoke(request, receipt), "NORMAL.matches accepts the ui=0 receipt");
        System.out.printf("JNI op18 returned=%s ui=%d tick=%s Normal.matches=true kind=%s depth=%d atEngine=%s focus=false%n",
                receipt.optBoolean("returned"), receipt.optInt("ui"), receipt.optBoolean("tick"),
                ui().current().kind, ui().depth(), call("atEngine"));
        if (ui().current().kind == GameUiState.Kind.GAME_MENU) {
            activity.onWindowFocusChanged(true);
            worker(); main();
            check((Integer)call("tickOperation") == -1 && Handler.size(Handler.ANIMATION) == 0,
                    "stuck GameMenu suppresses ticks even after focus returns");
            tap("设置");
            check(ui().current().kind == GameUiState.Kind.CONFIG, "stuck GameMenu still opens settings");
            activity.onBackPressed();
            tap("存档／读档");
            worker(); main();
            check(ui().current().kind == GameUiState.Kind.SAVE_LOAD, "stuck GameMenu still opens save/load");
            activity.onBackPressed();
            System.out.println("P2.3 reproduction: refocus queues zero ticks; settings and save/load still clickable");
        }
        check(ui().depth() == 1 && ui().current().kind == GameUiState.Kind.NORMAL
                && (Boolean)call("atEngine"), "accepted ui=0 must replace GameMenu with the engine root");
        check(surface().entries.isEmpty() && surface().hideDialogue,
                "accepted transition exposes neither the game menu nor reading controls");
        GameUiState.Frame root = ui().current();
        install(reading, preReturnSerial);
        check(ui().current() == root && frame() == receipt, "late pre-return frame cannot replace the accepted root");
        check(!(Boolean)get("busy") && get("prompt") == null && bridge.ticks == 0
                && Handler.size(Handler.ANIMATION) == 0,
                "accepted while unfocused clears busy and prompt, and schedules no ticks while unfocused");

        activity.onWindowFocusChanged(true);
        worker(); main();
        check(Handler.size(Handler.ANIMATION) == 1, "refocus queues one engine tick");
        // Lose focus after that tick is posted to the worker and regain it with the obsolete job in flight.
        Handler.next(Handler.ANIMATION);
        activity.onWindowFocusChanged(false);
        activity.onWindowFocusChanged(true);
        worker(); main();
        check(bridge.ticks == 0 && Handler.size(Handler.ANIMATION) == 1,
                "obsolete worker tick drops and releases the scheduler on refocus");
        touch(MotionEvent.ACTION_UP, 680, 260);
        check(bridge.titleCalls == 2 && ui().current() == root, "orphan UP cannot activate the former menu");
        touch(MotionEvent.ACTION_DOWN, 680, 260);
        touch(MotionEvent.ACTION_UP, 680, 260);
        worker(); main();
        check(bridge.leftCalls == 0 && ui().current() == root,
                "interim ui=0 does not dispatch a new tap to the reading scene");
        for (int i = 0; i < MAX_TITLE_TICKS && ui().current().kind != GameUiState.Kind.TITLE_SCREEN; ++i) {
            check(Handler.size(Handler.ANIMATION) == 1, "engine clock stays queued until native title request");
            Handler.next(Handler.ANIMATION);
            if (i==0 && p24) {
                check(frame().has("lipOnlyTick") && !frame().optBoolean("lipOnlyTick"),
                        "native timed title transition is dynamic, never lip-only");
                check(Handler.size(Handler.WORK)==1 && Handler.size(Handler.ANIMATION)==1,
                        "dynamic Stage arms the next display pulse before worker/UI handoff");
            }
            worker(); main();
        }
        check(ui().current().kind == GameUiState.Kind.TITLE_SCREEN && ui().depth() == 1
                && frame().optInt("ui") == 1 && bridge.ticks > 0 && surface().style == ScenePainter.Style.TITLE,
                "production Stage must reach title by scheduled ticks, got " + ui().current().kind
                        + " at " + frame().optString("file") + ":" + frame().optInt("pc")
                        + " after " + bridge.ticks + " native ticks");
        activity.onBackPressed();
        check(ui().current().kind == GameUiState.Kind.TITLE_SCREEN && Arrays.equals(before, Files.readAllBytes(save)),
                "physical Back at title leaves the title and slot bytes intact");
        tap("读取存档");
        worker(); main();
        check(ui().current().kind == GameUiState.Kind.SAVE_LOAD, "the real title can open its load surface");
        activity.onBackPressed();
        check(ui().current().kind == GameUiState.Kind.TITLE_SCREEN && Arrays.equals(before, Files.readAllBytes(save)),
                "physical Back restores title after browsing the slot list, preserving the save");
        System.out.printf("PASS Stage return title, %d checks, %d native ticks, no hide-dialogue input%n", checks, bridge.ticks);
    }

    public static void main(String[] args) throws Exception {
        System.load(Paths.get(args[0]).toAbsolutePath().toString());
        Path saves = Files.createTempDirectory(Paths.get(args[2]), "isolated-saves-");
        boolean p24="p24".equals(args[3]);
        try (Bridge bridge = new Bridge(Paths.get(args[1]), saves, p24)) {
            Bridge.Screen reading = bridge.step(22, 0);
            check(bridge.step(3, 1).json.optBoolean("saved"), "create isolated native manual save");
            new ReturnTitle(bridge, reading).run(reading, saves.resolve("save_01.json"), p24);
        }
    }
}
