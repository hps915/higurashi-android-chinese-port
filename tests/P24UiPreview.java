package org.higurashi.aplus.lab;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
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
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import org.higurashi.aplus.lab.ScenePainter.Decoration;
import org.higurashi.aplus.lab.ScenePainter.Entry;
import org.higurashi.aplus.lab.ScenePainter.Interface;
import org.higurashi.aplus.lab.ScenePainter.StageArea;
import org.higurashi.aplus.lab.ScenePainter.Style;

final class P24UiPreview {
    private static final String LONG_TITLE="用于验证窄屏两行省略与图文分区的特别长中文标题请继续检查页脚和命中范围是否正确";
    private static final String LOCKED_TITLE="锁住的标题不应绘制";
    private static int checks;
    private final MainActivity activity=new MainActivity();
    private final View stage;
    private final UiAtlas atlas;
    private final Bridge engine;
    private final Path out;
    private final float logicalWidth;
    private long serial;

    P24UiPreview(UiAtlas atlas, Bitmap title, Path out, int width, float logicalWidth) throws Exception {
        this.atlas=atlas;
        this.engine=new Bridge(title);
        this.out=Files.createDirectory(out);
        this.logicalWidth=logicalWidth;
        View.width=width;
        View.height=480;
        Class<?> type=Class.forName(MainActivity.class.getName()+"$Stage");
        Constructor<?> stageConstructor=type.getDeclaredConstructor(MainActivity.class);
        stageConstructor.setAccessible(true);
        stage=(View)stageConstructor.newInstance(activity);
        set(activity,"stage",stage);
        set(activity,"worker",new Handler());
        set(activity,"bridge",engine);
        set(activity,"active",true);
        set(activity,"running",true);
        set(activity,"windowFocused",true);
        set(activity,"preparedAtlas",atlas);
    }

    private static Field field(Object owner,String name) throws Exception {
        Field f=owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private static void set(Object owner,String name,Object value) throws Exception { field(owner,name).set(owner,value); }
    private static Object get(Object owner,String name) throws Exception { return field(owner,name).get(owner); }
    private static Object call(Object owner,String name,Class<?>[] types,Object... args) throws Exception {
        Method method=owner.getClass().getDeclaredMethod(name,types);
        method.setAccessible(true);
        return method.invoke(owner,args);
    }
    private static void call(Object owner,String name) throws Exception { call(owner,name,new Class<?>[0]); }
    private static void check(boolean ok,String note) {
        if (!ok) throw new AssertionError(View.width+"×"+View.height+" "+note);
        checks++;
    }

    private void install(int screen,String extra) throws Exception { install(screen,extra,true); }
    private void install(int screen,String extra,boolean dialogue) throws Exception {
        long prior=(Long)get(activity,"engineSerial");
        serial=Math.max(prior,serial)+1;
        engine.base="{\"width\":"+logicalWidth+",\"file\":\"preview_fixture\",\"pc\":41,"
                +"\"window\":1,\"input\":true,\"interface\":true,\"canSkip\":true,\"canSave\":true,"
                +(dialogue ? "\"text\":\"这是一条仅用于排版的测试句。\",\"visible\":16," : "")
                +"\"layout\":{\"w\":1150,\"h\":220,\"y\":-170},\"ui\":"+screen+extra;
        Bridge.Screen frame=new Bridge.Screen(engine.base+"}",engine.title);
        set(activity,"engineFrame",frame);
        set(activity,"engineSerial",serial);
        call(activity,"install",new Class<?>[]{Bridge.Screen.class,long.class},frame,serial);
        call(activity,"refresh");
    }

    private void flush() { Handler.drain(Handler.WORK); Handler.drain(Handler.UI); }
    private Interface surface() throws Exception { return (Interface)get(stage,"surface"); }
    private StageArea area() throws Exception { return (StageArea)get(stage,"area"); }
    private Entry entry(String label) throws Exception {
        for (Entry e : surface().entries) if (label.equals(e.label)) return e;
        throw new AssertionError("missing entry "+label);
    }
    private boolean has(String label) throws Exception {
        for (Entry e : surface().entries) if (label.equals(e.label)) return true;
        return false;
    }
    private List<Entry> entries(Decoration decoration) throws Exception {
        return surface().entries.stream().filter(e -> e.decoration==decoration).collect(Collectors.toList());
    }
    private void tap(String label) throws Exception {
        Entry e=entry(label);
        check(e.action!=null,"live entry "+label);
        tap(e);
    }
    private void tap(Entry e) throws Exception { tap(e.bounds.centerX(),e.bounds.centerY()); }
    private void tap(float lx,float ly) throws Exception {
        StageArea area=area();
        float x=area.left+area.scale*lx, y=area.top+area.scale*ly;
        for (int action : new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}) {
            SystemClock.advance(16);
            stage.onTouchEvent(new MotionEvent(action,x,y,SystemClock.uptimeMillis()));
        }
        flush();
    }
    private Canvas render(String name,Style expected,String... labels) throws Exception {
        Interface u=surface();
        check(u.style==expected,"surface style for "+name);
        StageArea area=area();
        for (Entry e : u.entries) {
            check(e.bounds.left>=0 && e.bounds.right<=area.logicalWidth+.01f &&
                  e.bounds.top>=0 && e.bounds.bottom<=480 &&
                  e.bounds.left<e.bounds.right && e.bounds.top<e.bounds.bottom,"entry bounds in "+name);
            if (e.action!=null) check(u.hit(e.bounds.centerX(),e.bounds.centerY())==e,"entry reachable in "+name);
        }
        Canvas canvas=new Canvas(stage.getWidth(),stage.getHeight());
        call(stage,"onDraw",new Class<?>[]{Canvas.class},canvas);
        for (String label : labels) check(canvas.labels.contains(label),"Chinese or functional label in "+name+": "+label);
        canvas.writePreview(out.resolve(name+".png").toFile());
        return canvas;
    }
    private Canvas.Blit art(Canvas canvas,String group,String name) {
        Bitmap expected=atlas.get(group,name);
        check(expected!=null,"local sprite "+group+"/"+name);
        for (Canvas.Blit blit : canvas.blits) if (blit.bitmap==expected) return blit;
        throw new AssertionError("sprite did not reach production Canvas "+group+"/"+name);
    }

    private void titleReadingMenuAndSlots() throws Exception {
        install(1,",\"canOpenExtras\":true");
        Canvas title=render("title",Style.TITLE);
        check(title.blits.stream().anyMatch(blit -> blit.bitmap==engine.title),"chapter title artwork reached the Canvas");
        art(title,"title","start-normal");
        art(title,"title","07copyright");
        tap("读取存档");
        check(!has("保存"),"title browsing is load-only");
        check(!(Boolean)get(activity,"savingSlots"),"title opens slots in load mode");
        Canvas loads=render("title-load",Style.SLOTS,"返回","01","本机预览测试档","空槽");
        art(loads,"bg","saveloadbg"); art(loads,"save","page1-normal");
        check(entry("01").action!=null && entry("02").action==null,"existing slot loads, empty slot cannot");
        tap("01");
        Canvas readPrompt=render("load-prompt",Style.PROMPT,"读取","取消");
        check(readPrompt.blits.stream().noneMatch(b -> b.bitmap==atlas.get("bg","dialog_save")),
                "load prompt has a continuous vector panel");
        tap("取消");
        tap("返回");
        check(surface().style==Style.TITLE,"title load returns to the title");

        install(0,",\"skipUnread\":true");
        Canvas reading=render("reading",null,"自动","全部","历史","菜单");
        for (String sprite : new String[]{"auto-normal","skip-normal","log-normal","menu-normal"}) art(reading,"main",sprite);
        float x=entry("菜单").bounds.right;
        check(Math.abs(area().logicalWidth-x-3)<.01f && entry("菜单").bounds.top==449,"reading controls at lower-right");
        tap("菜单");
        Canvas menu=render("game-menu",Style.GAME_MENU,"继续");
        art(menu,"bg","sgmenu990000"); art(menu,"menu","save_normal"); art(menu,"menu","menu_normal");
        art(menu,"menu","config_normal"); art(menu,"menu","hide_normal"); art(menu,"menu","quit_normal");
        tap("返回标题");
        Canvas prompt=render("title-prompt",Style.PROMPT,"返回标题","取消");
        check(prompt.blits.stream().noneMatch(b -> b.bitmap==atlas.get("bg","dialog_save") ||
                b.bitmap==atlas.get("prompt","btn_yes_normal") || b.bitmap==atlas.get("prompt","btn_no_normal")),
                "return confirmation uses vector shapes and captions");
        tap("取消");
        check(surface().style==Style.GAME_MENU,"prompt cancel restores game menu");
        tap("存档／读档");
        check((Boolean)get(activity,"savingSlots"),"in-game save/load defaults to 保存 tab when canSave=true");
        check(entry("02").action!=null && entries(Decoration.SLOT).size()==10,"save offers empty slot on ten-slot page");
        Canvas saves=render("game-save",Style.SLOTS,"保存","读取","01","空槽","返回");
        art(saves,"bg","saveloadbg");
        check(saves.blits.stream().noneMatch(b -> b.bitmap==atlas.get("save","close-normal")),
                "save view draws the return button without a baked caption");
        tap("读取");
        check(!(Boolean)get(activity,"savingSlots") && entry("02").action==null,"switching to 读取 disables empty slot");
        tap("保存");
        check((Boolean)get(activity,"savingSlots") && entry("02").action!=null,"switching back to 保存 enables empty slot");
        tap("3");
        check(has("21") && has("30") && !has("01"),"slot page goes to 21–30");
        tap("返回");
        check(surface().style==Style.GAME_MENU,"slot return restores game menu");
        // Verify choices are centered on stage regardless of script guiX=170.
        install(6,",\"guiX\":170,\"choices\":[\"选项甲\",\"选项乙\",\"选项丙\"]",false);
        Canvas choices=render("choice-centered",Style.CHOICE,"选项甲","选项乙","选项丙");
        float c0=entry("选项甲").bounds.centerX(), c1=entry("选项乙").bounds.centerX(), c2=entry("选项丙").bounds.centerX();
        check(Math.abs(c0-area().logicalWidth*.5f)<.5f && Math.abs(c1-area().logicalWidth*.5f)<.5f
                && Math.abs(c2-area().logicalWidth*.5f)<.5f,"choices centered ignoring guiX=170");
        // Verify Ep08 fragment card grid renders 4x2 cards with intact/broken/recoverable states.
        StringBuilder frags=new StringBuilder(",\"uiArg\":0,\"uiRequestId\":99,\"fragments\":[");
        for (int i=0;i<10;i++) {
            if (i>0) frags.append(',');
            int badge=i%4;
            frags.append("{\"id\":").append(i+1).append(",\"title\":\"碎片测试").append(i+1)
                 .append("\",\"script\":\"_kakera").append(i+1).append("\",\"badge\":").append(badge).append('}');
        }
        frags.append(']');
        install(9,frags.toString(),false);
        List<Entry> fragCards=entries(Decoration.FRAGMENT);
        grid(fragCards);
        render("fragments-grid-1",Style.FRAGMENTS,"碎片列表","1 / 2","下一页","返回","已阅","破损","可修复","未阅");
        tap("下一页");
        render("fragments-grid-2",Style.FRAGMENTS,"2 / 2","上一页");
        // Return cleanly to game menu for settings() sequence.
        install(0,",\"skipUnread\":true");
        tap("菜单");
    }

    private void installWithLayout(String extra,String text,int visible,String layoutJson,boolean adv) throws Exception {
        long prior=(Long)get(activity,"engineSerial");
        serial=Math.max(prior,serial)+1;
        String escaped=text.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n");
        engine.base="{\"width\":"+logicalWidth+",\"file\":\"preview_fixture\",\"pc\":41,"
                +"\"window\":1,\"input\":true,\"interface\":true,\"canSkip\":true,\"canSave\":true,"
                +"\"adv\":"+adv+",\"text\":\""+escaped+"\",\"visible\":"+visible+","
                +"\"layout\":"+layoutJson+",\"ui\":0"+extra;
        Bridge.Screen frame=new Bridge.Screen(engine.base+"}",engine.title);
        set(activity,"engineFrame",frame);
        set(activity,"engineSerial",serial);
        call(activity,"install",new Class<?>[]{Bridge.Screen.class,long.class},frame,serial);
        call(activity,"refresh");
    }

    private void fontScaleAndDialogueBounds() throws Exception {
        while (surface().style==Style.GAME_MENU) tap("继续");
        final String advLayout="{\"x\":-170,\"y\":-300,\"w\":1150,\"h\":250,\"marginL\":60,\"marginT\":30,\"marginR\":50,\"marginB\":30,\"fontSize\":30,\"lineSpacing\":8}";
        final String nvlLayout="{\"x\":-170,\"y\":-10,\"w\":1240,\"h\":720,\"marginL\":60,\"marginT\":30,\"marginR\":50,\"marginB\":30,\"fontSize\":34,\"lineSpacing\":8}";
        final String longPage="圭一\n"
                +"只要消掉烦恼，圭一君就一定能重回本来的生活。可以再跟大家很好，快乐地进行社团活动喽！\n"
                +"然后这次要一起合作，打败小魅。没有什么哪边不哪边的啦！！村里奇怪的家伙想要我的命，\n"
                +"然后我又被御社神大人之类的怪东西作祟！！！既有人类也有报应！！！这根本就是在欺负我！！！！";
        ScenePainter painter=(ScenePainter)get(stage,"painter");
        android.text.TextPaint bodyFont=(android.text.TextPaint)get(painter,"font");
        float u=480f/768f;
        float expectedBase=30f*u;

        // 1. Default 100%, reclaimed bottom height, wide ADV box, 4:3 strip clearance, and ▼ clamp.
        installWithLayout(",\"idle\":true",longPage,longPage.length(),advLayout,true);
        Canvas c100=render("adv-font-100",null);
        float maxH=(Float)get(painter,"maxHeight");
        float textX=(Float)get(painter,"textX");
        float textY=(Float)get(painter,"textY");
        android.text.StaticLayout lay100=(android.text.StaticLayout)get(painter,"layout");
        check(maxH>107f,"stale READING_BAR_TOP=449 clamp removed (maxH="+maxH+")");
        check(Math.abs(bodyFont.getTextSize()-expectedBase)<0.01f,"no aggressive auto-shrink at 100%");
        float stripLeft=entry("菜单").bounds.left;
        check(textX+lay100.getWidth()<=stripLeft-13.5f,"dialogue box clears reading strip (right="+(textX+lay100.getWidth())+" strip="+stripLeft+")");
        if (logicalWidth>800f) check(lay100.getWidth()>=730,"ADV 16:9 reclaims unused right width (w="+lay100.getWidth()+")");
        else check(lay100.getWidth()<=525,"ADV 4:3 narrows to clear reading strip (w="+lay100.getWidth()+")");
        Canvas.GlyphRun mark=c100.glyphs.stream().filter(g -> "▼".equals(g.text)).findFirst().orElse(null);
        check(mark!=null,"idle page draws ▼ indicator");
        float indicatorRight=(float)mark.bounds.getMaxX();
        check(indicatorRight<=area().left+stripLeft*area().scale+0.5f,"▼ clears reading strip");

        // 2. NVL 4:3 also clears reading strip.
        installWithLayout("",longPage,longPage.length(),nvlLayout,false);
        render("nvl-bounds",null);
        android.text.StaticLayout layNvl=(android.text.StaticLayout)get(painter,"layout");
        float nvlRight=(Float)get(painter,"textX")+layNvl.getWidth();
        check(nvlRight<=stripLeft-13.5f,"NVL clears reading strip (right="+nvlRight+" strip="+stripLeft+")");

        // 3. Cycle font scale via Config -> 画面与操作 -> 正文字号 and verify SharedPreferences persistence.
        installWithLayout(",\"idle\":true",longPage,longPage.length(),advLayout,true);
        tap("菜单");
        tap("设置");
        tap("画面与操作");
        check("标准 100%　›".equals(entry("正文字号").detail),"default font scale label is 标准 100%");
        tap("正文字号");
        check("较大 115%　›".equals(entry("正文字号").detail) && activity.getPreferences(0).getInt("font_scale",-1)==115,"cycle to 115% and persist");
        tap("正文字号");
        check("大 130%　›".equals(entry("正文字号").detail) && activity.getPreferences(0).getInt("font_scale",-1)==130,"cycle to 130% and persist");
        tap("返回");
        tap("继续");

        // 4. At 130%, font stays strictly 30*1.3*u and overflow auto-scrolls bottom lines into view.
        Canvas c130=render("adv-font-130-overflow",null);
        android.text.StaticLayout lay130=(android.text.StaticLayout)get(painter,"layout");
        check(Math.abs(bodyFont.getTextSize()-expectedBase*1.3f)<0.01f,"130% font size never shrinks on overflow");
        check(lay130.getHeight()>maxH,"long page overflows ADV height at 130% (h="+lay130.getHeight()+" maxH="+maxH+")");
        float expectedScroll=lay130.getLineBottom(lay130.getLineForOffset(longPage.length()))-maxH;
        Canvas.GlyphRun lastGlyph=null;
        for (int i=c130.glyphs.size()-1;i>=0;--i) {
            Canvas.GlyphRun g=c130.glyphs.get(i);
            if (g.text.contains("欺负我")) { lastGlyph=g; break; }
        }
        check(expectedScroll>0 && lastGlyph!=null,"overflow scrolls up to reveal bottom line");
        double lastBottomLogical=(lastGlyph.bounds.getMaxY()-area().top)/area().scale;
        check(lastBottomLogical<=textY+maxH+4f,"bottom line sits inside visible ADV clip ("+lastBottomLogical+" vs "+(textY+maxH)+")");

        // 5. Hiding reading buttons widens ADV right limit and re-wraps immediately.
        installWithLayout(",\"hideButtons\":true,\"idle\":true",longPage,longPage.length(),advLayout,true);
        render("adv-font-130-nobuttons",null);
        android.text.StaticLayout layWide=(android.text.StaticLayout)get(painter,"layout");
        check(layWide.getWidth()>lay130.getWidth(),"hiding reading strip widens ADV text area ("+layWide.getWidth()+" > "+lay130.getWidth()+")");
        if (logicalWidth>800f) check(layWide.getWidth()>=775,"ADV 16:9 hidden strip uses symmetric margin (w="+layWide.getWidth()+")");

        // 6. History scales with fontScale (130% taller than 100%).
        org.json.JSONArray hRows=new org.json.JSONObject("{\"r\":[\""+longPage.replace("\n","\\n")+"\",\"第二条历史记录，用于确认字体放大后历史页不会重叠且能正常滚动。\"]}").optJSONArray("r");
        org.json.JSONArray hVoices=new org.json.JSONObject("{\"v\":[true,false]}").optJSONArray("v");
        Interface h100=new Interface(Style.HISTORY,true,"历史",null,null);
        h100.buildHistory(hRows,hVoices,logicalWidth,100);
        Interface h130=new Interface(Style.HISTORY,true,"历史",null,null);
        h130.buildHistory(hRows,hVoices,logicalWidth,130);
        check(h130.contentHeight>h100.contentHeight,"history contentHeight grows with fontScale ("+h130.contentHeight+" > "+h100.contentHeight+")");

        // 7. Cycle back 130% -> 90% -> 100% cleanly.
        installWithLayout(",\"idle\":true",longPage,longPage.length(),advLayout,true);
        tap("菜单");
        tap("设置");
        tap("画面与操作");
        tap("正文字号");
        check("小 90%　›".equals(entry("正文字号").detail) && activity.getPreferences(0).getInt("font_scale",-1)==90,"cycle to 90% and persist");
        tap("正文字号");
        check("标准 100%　›".equals(entry("正文字号").detail) && activity.getPreferences(0).getInt("font_scale",-1)==100,"cycle back to 100%");
        tap("返回");
        tap("继续");
    }

    private void settings() throws Exception {
        tap("设置");
        Canvas read=render("settings-reading",Style.CONFIG,"文字速度","60 %","快进未读","慢速快进","隐藏阅读按钮");
        art(read,"config","thumbnormal");
        check(read.blits.stream().noneMatch(b -> b.bitmap==atlas.get("bg","configbg")),
                "settings rules never sample a baked caption");
        Entry plus=entries(Decoration.STEP).get(1);
        tap(plus);
        check(engine.op==28 && engine.value==65 && "65 %".equals(entry("文字速度").detail),"message speed applies in place");
        tap("画面与操作");
        render("settings-display",Style.CONFIG,"文字模式","立绘风格","背景风格","对话窗不透明度","两指右键","自动时点击","正文字号","标准 100%　›");
        tap("音量与语音");
        Canvas audio=render("settings-audio",Style.CONFIG,"语音音量","音乐音量","音效音量","翻页截断语音","关闭","−","+");
        Bitmap thumb=art(audio,"config","thumbnormal").bitmap;
        art(audio,"config","slider");
        check(audio.blits.stream().filter(blit -> blit.bitmap==thumb).count()==3,"three real audio slider thumbs");
        tap("翻页截断语音");
        check(engine.op==27 && engine.value==1 && "开启".equals(entry("翻页截断语音").detail)
                && ((org.json.JSONObject)get(activity,"last")).optInt("pc")==41
                && surface().style==Style.CONFIG,"cut voice sends op27 without navigating away");
        tap("返回");
        check(surface().style==Style.GAME_MENU,"settings return restores menu");
        tap("继续");
        check(surface().style==null,"menu return restores reading");
        install(0,",\"hideButtons\":true");
        check(entries(Decoration.STRIP).isEmpty(),"hide reading buttons");
        tap(area().logicalWidth-8,465);
        check(surface().style==Style.GAME_MENU,"lower-right edge restores game menu while buttons hidden");
    }

    private static String tips() {
        StringBuilder json=new StringBuilder(",\"uiArg\":2,\"uiRequestId\":12,\"tips\":[");
        for (int i=0;i<20;i++) {
            if (i>0) json.append(',');
            boolean locked=i==1 || i==18;
            String title=locked ? LOCKED_TITLE : i==0 ? LONG_TITLE : "中文提示"+i;
            json.append(String.format(Locale.ROOT,"{\"id\":%d,\"index\":%d,\"locked\":%s,\"title\":\"%s\"}",
                    (i*7)%20,9+i*3,locked,title));
        }
        return json.append(']').toString();
    }

    private void grid(List<Entry> cards) {
        check(cards.size()==8,"Tips has eight occupied positions in its grid");
        for (int i=0;i<8;i++) {
            Entry e=cards.get(i);
            if (i%4>0) {
                Entry before=cards.get(i-1);
                check(e.bounds.top==before.bounds.top && e.bounds.left>before.bounds.right,"Tips four distinct columns");
            }
            if (i>=4) {
                Entry above=cards.get(i-4);
                check(e.bounds.top>above.bounds.bottom && e.bounds.left==above.bounds.left,"Tips second row aligns with first");
            }
        }
    }

    private void tipArt(Canvas canvas,int page,List<Entry> cards) throws Exception {
        StageArea area=area();
        for (int i=0;i<8 && page*8+i<20;i++) {
            int source=page*8+i;
            boolean locked=source==1 || source==18;
            String name=locked ? "tipslocked" : String.format(Locale.ROOT,"tips%03d_normal",(source*7)%20);
            Canvas.Blit blit=art(canvas,"tips",name);
            Entry card=cards.get(i);
            check(blit.destination.getMinX()>=area.left+area.scale*card.bounds.left &&
                    blit.destination.getMaxX()<=area.left+area.scale*card.bounds.right &&
                    blit.destination.getMinY()>area.top+area.scale*card.bounds.top &&
                    blit.destination.getMaxY()<area.top+area.scale*(card.bounds.bottom-(locked ? 0 : 44)),
                    "real Tips illustration drawn inside its own card");
        }
    }

    private void tipsAndFallback() throws Exception {
        install(4,tips());
        List<Entry> cards=entries(Decoration.TIP);
        grid(cards);
        check(!has("上一页") && (Boolean)get(cards.get(1),"locked") && cards.get(1).label==null &&
                surface().hit(cards.get(1).bounds.centerX(),cards.get(1).bounds.centerY())==null,"lock obscures title and suppresses hits");
        int calls=engine.count;
        tap(cards.get(1));
        check(engine.count==calls && surface().style==Style.TIPS,"locked card tap cannot send a result");
        Canvas first=render("tips-1",Style.TIPS,"全部提示","中文提示2","1 / 3","下一页","返回");
        Canvas.Blit firstCard=art(first,"tips","tips000_normal");
        check(firstCard.bitmap.getWidth()==239 && firstCard.bitmap.getHeight()==150 &&
                firstCard.destination.getMinY()>area().top+area().scale*cards.get(0).bounds.top &&
                firstCard.destination.getMaxY()<area().top+area().scale*(cards.get(0).bounds.bottom-44),
                "real Tips image stays above its Chinese caption");
        tipArt(first,0,cards);
        String lineOne=first.labels.stream().filter(s -> s.startsWith("用于验证")).findFirst().orElse("");
        int longStart=first.labels.indexOf(lineOne);
        check(first.labels.stream().noneMatch(s -> s.contains(LOCKED_TITLE)) && longStart>=0 &&
                first.labels.get(longStart+1).endsWith("…") && first.labels.get(longStart+2).equals("中文提示2")
                && first.clips>=8,"Tips long title clipped to two lines and ellipsized, locked title absent");

        tap("下一页");
        Canvas middle=render("tips-2",Style.TIPS,"2 / 3","上一页","下一页","中文提示8");
        tipArt(middle,1,entries(Decoration.TIP));
        tap("下一页");
        cards=entries(Decoration.TIP);
        grid(cards);
        check(!has("下一页") && (Boolean)get(cards.get(2),"locked") && cards.get(3).action!=null,
                "final page has four entries, three unlocked");
        for (Entry empty : cards.subList(4,8)) {
            check((Integer)get(empty,"amount")==-1 && empty.action==null && empty.label==null,
                    "final page pads with empty positions");
        }
        Canvas last=render("tips-3",Style.TIPS,"3 / 3","上一页","中文提示19");
        tipArt(last,2,cards);
        int before=engine.count;
        tap(cards.get(4));
        check(engine.count==before,"empty Tips card cannot send a result");
        engine.nextScreen=0;
        tap(cards.get(3));
        check(engine.op==2 && engine.value==66 && surface().style==null,"Tip click sends explicit source index, not atlas ID");
        install(4,tips());
        engine.nextScreen=0;
        tap("返回");
        check(engine.op==2 && engine.value==-1 && surface().style==null,"visible Tips return sends the close result");

        set(activity,"preparedAtlas",UiAtlas.EMPTY);
        install(4,tips());
        if (!has("下一页") || has("上一页")) throw new AssertionError("fallback starts on first Tips page");
        Canvas fallback=render("tips-no-atlas",Style.TIPS,"返回","提示","中文提示2");
        check(fallback.blits.isEmpty() && fallback.arcs==1,
                "fallback removes bitmap draws and paints an inline lock");
        int changed=0;
        for (int row=1;row<=4;row++) {
            for (int col=1;col<=4;col++) {
                int x=(int)(firstCard.destination.getX()+firstCard.destination.getWidth()*col/5);
                int y=(int)(firstCard.destination.getY()+firstCard.destination.getHeight()*row/5);
                if (first.pixel(x,y)!=fallback.pixel(x,y)) changed++;
            }
        }
        check(changed>=8,"the actual card image changes rendered pixels compared with fallback");
        engine.nextScreen=0;
        activity.onBackPressed();
        flush();
        check(engine.op==2 && engine.value==-1 && surface().style==null,"Back closes the fallback Tips surface");
    }

    private void productionTips(Path fixture) throws Exception {
        String json=new String(Files.readAllBytes(fixture),java.nio.charset.StandardCharsets.UTF_8);
        // Keep the production titles and art IDs, using an otherwise blank engine scene.
        set(activity,"preparedAtlas",atlas);
        install(4,",\"uiArg\":2,\"uiRequestId\":30,\"tips\":"+json,false);
        org.json.JSONArray expected=new org.json.JSONObject("{\"tips\":"+json+"}").optJSONArray("tips");
        List<Entry> cards=entries(Decoration.TIP);
        grid(cards);
        Canvas canvas=render("tips-production",Style.TIPS,"全部提示","1 / 3","下一页","返回");
        StageArea area=area();
        for (int i=0;i<cards.size();++i) {
            Entry entry=cards.get(i);
            check(expected.optJSONObject(i).optInt("id")==i && entry.label.equals(expected.optJSONObject(i).optString("title"))
                    && entry.action!=null,"production Tips are displayed in numeric ID order");
            Canvas.Blit art=art(canvas,"tips",String.format(Locale.ROOT,"tips%03d_normal",i));
            double l=area.left+area.scale*entry.bounds.left, r=area.left+area.scale*entry.bounds.right;
            double top=area.top+area.scale*entry.bounds.top;
            double caption=area.top+area.scale*(entry.bounds.bottom-44);
            double b=area.top+area.scale*(entry.bounds.bottom-4);
            check(art.destination.getMinX()>=l && art.destination.getMaxX()<=r &&
                    art.destination.getMinY()>top && art.destination.getMaxY()<caption,
                    "production Tip image stays inside its card and above the caption");
            StringBuilder painted=new StringBuilder();
            for (Canvas.GlyphRun run : canvas.glyphs) {
                if (run.bounds.getCenterX()<l || run.bounds.getCenterX()>r ||
                        run.bounds.getCenterY()<top || run.bounds.getCenterY()>b) continue;
                check(run.bounds.getMinX()>=l && run.bounds.getMaxX()<=r &&
                        run.bounds.getMinY()>=caption && run.bounds.getMaxY()<=b,
                        "production Tip "+i+" ink "+run.bounds+" outside caption ["+l+","+caption+","+r+","+b+"]");
                painted.append(run.text);
            }
            check(entry.label.contentEquals(painted),"full production Tip title is painted");
        }
    }

    private void hiddenButtonGestures() throws Exception {
        while (surface().style==Style.GAME_MENU) tap("继续");
        install(0,",\"hideButtons\":true,\"page\":51");
        twoFingerTap(false);
        check(surface().style==Style.GAME_MENU,"two fingers restore the menu with hidden buttons");
        tap("继续");
        int calls=engine.count;
        twoFingerTap(true);
        check(surface().style==null && engine.count==calls,"two fingers cannot invoke a menu across reading pages");
    }

    private void twoFingerTap(boolean newPage) throws Exception {
        StageArea area=area();
        float x=area.left+140*area.scale, y=area.top+310*area.scale;
        stage.onTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN,x,y,SystemClock.uptimeMillis()));
        int[] ids={1,8};
        float[] xs={x,x+25*area.scale}, ys={y,y};
        SystemClock.advance(16);
        stage.onTouchEvent(new MotionEvent(MotionEvent.ACTION_POINTER_DOWN,1,ids,xs,ys,SystemClock.uptimeMillis()));
        if (newPage) install(0,",\"hideButtons\":true,\"page\":52");
        SystemClock.advance(16);
        stage.onTouchEvent(new MotionEvent(MotionEvent.ACTION_POINTER_UP,1,ids,xs,ys,SystemClock.uptimeMillis()));
        SystemClock.advance(16);
        stage.onTouchEvent(new MotionEvent(MotionEvent.ACTION_UP,x,y,SystemClock.uptimeMillis()));
        flush();
    }

    private void lipOnlyCadence() throws Exception {
        long start=SystemClock.uptimeMillis();
        set(activity,"lastTick",start);
        engine.closeMouth=true;
        install(0,",\"tick\":true,\"lipOnlyTick\":true");
        check(Handler.size(Handler.WORK)==0 && Handler.size(Handler.ANIMATION)==1,"lip-only waits for its deadline");
        Handler.next(Handler.ANIMATION);
        long elapsed=SystemClock.uptimeMillis()-start;
        check(elapsed>=25 && elapsed<=33 && Handler.size(Handler.WORK)==1 &&
                Handler.size(Handler.ANIMATION)==0,"lip-only uses a 25–33 ms deadline, without prearming a display pulse");
        flush();
        check(engine.op==0 && engine.value==elapsed && Handler.size(Handler.ANIMATION)==0,
                "closed mouth frame stops the cadence");
    }

    private static void checkViewportMatrix() {
        StageArea area=new StageArea();
        android.graphics.RectF host=new android.graphics.RectF();
        float l16=853.333f;
        // 20:9 phone (2400x1080) with left camera cutout 110px: full height, strictly centered, zero cutout overlap!
        area.layoutStage(2400,1080,l16,110,0,0,0,96,host);
        check(Math.abs(area.height-1080)<1f,"20:9 fills full vertical height");
        check(Math.abs(area.left+area.width*.5f-1200)<1f,"20:9 strictly centered horizontally");
        check(area.left>=110,"20:9 clears left cutout without shrinking");
        check(host.left>=area.left+area.width && host.right<=2400,"20:9 host button sits in right margin");
        // Real user phone aspect (2000x894) with left cutout 90px
        area.layoutStage(2000,894,l16,90,0,0,0,84,host);
        check(Math.abs(area.height-894)<1f,"2000x894 fills full vertical height");
        check(Math.abs(area.left+area.width*.5f-1000)<1f,"2000x894 strictly centered");
        // 21:9 ultrawide (2520x1080) with left cutout 120px
        area.layoutStage(2520,1080,l16,120,0,0,0,96,host);
        check(Math.abs(area.height-1080)<1f && Math.abs(area.left+area.width*.5f-1260)<1f,"21:9 full height centered");
        // 16:9 exact (1920x1080) without cutout
        area.layoutStage(1920,1080,l16,0,0,0,0,96,host);
        check(area.top>=0 && area.left>=0 && Math.abs(area.left+area.width*.5f-960)<1f,"16:9 centered");
        // 4:3 (2048x1536) without cutout
        area.layoutStage(2048,1536,l16,0,0,0,0,96,host);
        check(Math.abs(area.width-2048)<1f && Math.abs(area.top+area.height*.5f-768)<1f,"4:3 fills full width centered");
        // 16:10 (1920x1200) without cutout
        area.layoutStage(1920,1200,l16,0,0,0,0,96,host);
        check(Math.abs(area.width-1920)<1f && Math.abs(area.top+area.height*.5f-600)<1f,"16:10 fills full width centered");
    }

    public static void main(String[] args) throws Exception {
        checkViewportMatrix();
        Path data=Paths.get(args[0]), output=Paths.get(args[1]);
        Activity storage=new Activity();
        storage.files=Files.createDirectory(output.resolve("private-provider")).toFile();
        UiAtlas atlas=UiAtlas.load(new TreeData(storage,new Uri(data.toString(),false)));
        check(atlas!=UiAtlas.EMPTY && storage.provider.atlasOpens==1,"production reader loads chapter atlas once");
        Bitmap title=Bitmap.readLocal(data.resolve("StreamingAssets/CG/haikei.png").toFile());
        for (int i=0;i<3;i++) {
            int[] pixels={853,1067,640};
            float[] logic={853.333f,853.333f,640f};
            String[] ratios={"16x9","20x9","4x3"};
            P24UiPreview preview=new P24UiPreview(atlas,title,output.resolve(ratios[i]),pixels[i],logic[i]);
            preview.titleReadingMenuAndSlots();
            preview.settings();
            preview.fontScaleAndDialogueBounds();
            preview.hiddenButtonGestures();
            preview.tipsAndFallback();
            if (i==0) preview.productionTips(Paths.get(args[2]));
            preview.lipOnlyCadence();
            check(Handler.size(Handler.WORK)==0 && Handler.size(Handler.UI)==0 &&
                    Handler.size(Handler.ANIMATION)==0,"quiet preview leaves queues drained");
            System.out.println("PASS production Stage and Java2D Canvas "+ratios[i]);
        }
        check(storage.provider.atlasOpens==1,"UI rendering and navigation never reopen atlas");
        System.out.println("PASS "+checks+" assertions; host PNGs only; no Android screenshot.");
    }
}
