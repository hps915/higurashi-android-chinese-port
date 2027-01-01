package org.higurashi.aplus.lab;

import android.graphics.*;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

// Draw directly to the accelerated Canvas. Only transitions/masks require a temporary layer.
final class ScenePainter {
    private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG|Paint.ANTI_ALIAS_FLAG);
    private final Paint fx = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint font = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF viewport = new RectF(), dst = new RectF();
    private final Paint uiInk = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint uiImage = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint uiFont = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF uiRect = new RectF(), patchRect = new RectF();
    private final Rect patchSource = new Rect();
    private final Path ornament = new Path();
    private final Paint crackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private LinearGradient headingGradient, settingGradient, pillGradient, pillActiveGradient;
    private float headingRight, settingLeft, settingRight, pillHeight;
    private LinearGradient promptGradient, previewGradient;
    private float previewLeft, previewRight;
    private int previewColorLeft, previewColorRight;
    private final LabelKey labelProbe = new LabelKey();
    private final TitleKey titleProbe = new TitleKey();
    private final NineSliceKey nineSliceProbe = new NineSliceKey();
    private final LinkedHashMap<LabelKey, TextRun> labels = new LinkedHashMap<LabelKey, TextRun>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<LabelKey, TextRun> eldest) {
            return size() > LABEL_CACHE_CAP;
        }
    };
    private final LinkedHashMap<TitleKey, TitleRun> tipTitles = new LinkedHashMap<TitleKey, TitleRun>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<TitleKey, TitleRun> eldest) {
            return size() > TIP_TITLE_CACHE_CAP;
        }
    };
    private final HashMap<Integer, TextPaint> tipPaints = new HashMap<>();
    private final LinkedHashMap<NineSliceKey, Bitmap> nineSliceCache = new LinkedHashMap<>(32, 0.75f, true);
    private int nineSliceBytes, nineSliceScaleKey;
    private float nineSliceScale = 1f;
    private final HashMap<String, HashMap<String, Bitmap>> sprites = new HashMap<>();
    private UiAtlas atlas;
    private static final int LABEL_CACHE_CAP=384, TIP_TITLE_CACHE_CAP=64;
    private static final int NINE_SLICE_MAX_ENTRIES=24, NINE_SLICE_MAX_BYTES=2*1024*1024, NINE_SLICE_MAX_ENTRY_BYTES=512*1024;
    private static final String KEY_BTN_NORMAL="btntemplate_normal", KEY_BTN_HOVER="btntemplate_hover", KEY_BTN_OFF="btntemplate_off";
    private static final String[] READING_NORMAL={"auto-normal","skip-normal","log-normal","menu-normal"};
    private static final String[] READING_HOVER={"auto-hover","skip-hover","log-hover","menu-hover"};
    private static final String[] READING_ICONS={"▶","»","▤","≡"};
    private static final String[] SAVE_PAGE_KEYS={"page0","page1","page2","page3","page4","page5","page6","page7","page8"};
    private static final String[] SAVE_PAGE_NORMAL={"page0-normal","page1-normal","page2-normal","page3-normal","page4-normal","page5-normal","page6-normal","page7-normal","page8-normal"};
    private static final String[] SAVE_PAGE_DOWN={"page0-down","page1-down","page2-down","page3-down","page4-down","page5-down","page6-down","page7-down","page8-down"};
    private static final int UI_IVORY=0xfff8efdc, UI_GOLD=0xffead69d, UI_DISABLED=0xffb2a8a2;
    private static final float HISTORY_TOP=65, HISTORY_BOTTOM=435;
    private static final float STRIP_TEXT_GAP=14, INDICATOR_STRIP_GAP=12;

    // Scene, UI and hit-testing share this fit (coordinates are not density-dependent).
    static final class StageArea {
        float left, top, width, height, logicalWidth=853.333f, scale;
        void fit(int w,int h,float logical) {
            logicalWidth=Float.isFinite(logical) && logical>=240 && logical<=1600 ? logical : 853.333f;
            scale=w>0 && h>0 ? Math.min(w/logicalWidth,h/480f) : 0;
            width=logicalWidth*scale; height=480*scale;
            left=(w-width)*.5f; top=(h-height)*.5f;
        }
        void layoutStage(int w,int h,float logical,int cutL,int cutT,int cutR,int cutB,int badgeSize,RectF hostHit) {
            fit(w,h,logical);
            if (hostHit!=null) hostHit.setEmpty();
            if (w<=0 || h<=0) return;
            cutL=Math.max(0,cutL); cutT=Math.max(0,cutT); cutR=Math.max(0,cutR); cutB=Math.max(0,cutB);
            // Keep maximum fullscreen size whenever the centered stage clears cutouts (e.g. 20:9 phones).
            float rightGap=w-(left+width), bottomGap=h-(top+height);
            if (left<cutL || rightGap<cutR) {
                if (width<=w-cutL-cutR) {
                    left=Math.max(cutL,Math.min(w-cutR-width,left));
                } else {
                    float availW=Math.max(0,w-cutL-cutR), availH=Math.max(0,h-cutT-cutB);
                    fit(Math.round(availW),Math.round(availH),logical);
                    left+=cutL; top+=cutT;
                }
            }
            rightGap=w-(left+width); bottomGap=h-(top+height);
            if (top<cutT || bottomGap<cutB) {
                if (height<=h-cutT-cutB) {
                    top=Math.max(cutT,Math.min(h-cutB-height,top));
                } else {
                    float availW=Math.max(0,w-cutL-cutR), availH=Math.max(0,h-cutT-cutB);
                    fit(Math.round(availW),Math.round(availH),logical);
                    left+=cutL; top+=cutT;
                }
            }
            if (hostHit==null || badgeSize<=0) return;
            int safeW=Math.max(0,w-cutL-cutR), safeH=Math.max(0,h-cutT-cutB);
            float freeR=w-cutR-(left+width), freeT=top-cutT;
            int pad=Math.max(2,Math.round(badgeSize*0.18f));
            int minBadge=Math.max(18,Math.round(badgeSize*0.55f));
            if (freeR>=minBadge+2) {
                float size=Math.min(badgeSize,freeR-2);
                float bx=w-cutR-size-Math.min(pad,(freeR-size)*.5f);
                float by=cutT+pad;
                hostHit.set(bx,by,bx+size,by+size);
            } else if (freeT>=minBadge+2) {
                float size=Math.min(badgeSize,freeT-2);
                float bx=w-cutR-size-pad;
                float by=cutT+(freeT-size)*.5f;
                hostHit.set(bx,by,bx+size,by+size);
            } else if (safeW>0 && safeH>0) {
                // Exact 16:9 with zero margin: reserve a slim top rail so ≡ never covers game content.
                float rail=Math.min(badgeSize,safeH*.16f);
                fit(safeW,Math.max(0,safeH-(int)Math.ceil(rail)),logical);
                left+=cutL; top+=cutT+rail;
                float size=Math.min(badgeSize,rail);
                hostHit.set(w-cutR-badgeSize,cutT,w-cutR,cutT+size);
            }
        }
        boolean contains(float x,float y) { return scale>0 && x>=left && x<left+width && y>=top && y<top+height; }
        float x(float px) { return (px-left)/scale; }
        float y(float px) { return (px-top)/scale; }
        void clip(Canvas c) {
            c.translate(left,top); c.scale(scale,scale); c.clipRect(0,0,logicalWidth,480);
        }
    }
    enum Style { TITLE, PREVIEW, CHAPTER, GAME_MENU, CONFIG, SLOTS, HISTORY, CHOICE, TIPS, FRAGMENTS, EXTRAS, PROMPT }
    enum Decoration { LABEL, LINK, STRIP, CHOICE, TAB, SLOT, TIP, FRAGMENT, SLIDER, STEP }
    private static final String[] TIP_KEYS={
            "tips000","tips001","tips002","tips003","tips004","tips005","tips006","tips007","tips008","tips009",
            "tips010","tips011","tips012","tips013","tips014","tips015","tips016","tips017","tips018","tips019"
    };
    static final class Entry {
        final RectF bounds;
        final String label, detail, foot;
        final Decoration decoration;
        final Runnable action;
        final boolean selected;
        final Bitmap thumbnail;
        private final String normal, active, alternateNormal, alternateActive;
        private final int amount;
        private final boolean locked;
        Entry(float l,float t,float r,float b,String label,String detail,String foot,
              Decoration decoration,boolean selected,Runnable action) {
            this(l,t,r,b,label,detail,foot,decoration,selected,action,null,null,null,null,0,false,null);
        }
        Entry(float l,float t,float r,float b,String label,String detail,String foot,
              Decoration decoration,boolean selected,Runnable action,Bitmap thumbnail) {
            this(l,t,r,b,label,detail,foot,decoration,selected,action,null,null,null,null,0,false,thumbnail);
        }
        private Entry(float l,float t,float r,float b,String label,String detail,String foot,
                      Decoration decoration,boolean selected,Runnable action,String normal,String active,
                      String alternateNormal,String alternateActive,int amount,boolean locked,Bitmap thumbnail) {
            bounds=new RectF(l,t,r,b); this.label=label; this.detail=detail; this.foot=foot;
            this.decoration=decoration; this.selected=selected; this.action=action;
            this.normal=normal; this.active=active; this.alternateNormal=alternateNormal;
            this.alternateActive=alternateActive; this.amount=amount; this.locked=locked;
            this.thumbnail=thumbnail;
        }
    }
    static final class HistoryLine {
        final int index; final float top,bottom; final StaticLayout text;
        final boolean voice;
        HistoryLine(int index,float top,float bottom,StaticLayout text,boolean voice) {
            this.index=index; this.top=top; this.bottom=bottom; this.text=text; this.voice=voice;
        }
    }
    static final class Interface {
        final Style style;
        final boolean hideDialogue;
        final String title, subtitle, status;
        final ArrayList<Entry> entries=new ArrayList<>();
        final ArrayList<HistoryLine> history=new ArrayList<>();
        float contentHeight, scroll;
        int replaying=-1;
        Interface(Style style,boolean hidden,String title,String subtitle,String status) {
            this.style=style; hideDialogue=hidden; this.title=title; this.subtitle=subtitle; this.status=status;
        }
        void entry(float l,float t,float r,float b,String label,String detail,String foot,
                   Decoration d,boolean selected,Runnable action) {
            entries.add(new Entry(l,t,r,b,label,detail,foot,d,selected,action));
        }
        void tip(float l,float t,float r,float b,int id,String title,boolean locked,int art,Runnable action) {
            boolean valid=id>=0;
            String key=valid ? String.format(java.util.Locale.ROOT,id<TIP_KEYS.length ? "tips%03d" : "tips_%03d",id) : null;
            String altKey=valid ? String.format(java.util.Locale.ROOT,"tips_%03d",id) : null;
            boolean alternate=valid && art==1;
            entries.add(new Entry(l,t,r,b,valid && !locked ? title : null,null,null,Decoration.TIP,false,
                    valid && !locked ? action : null,valid ? (locked ? "tipslocked" : key+"_normal") : null,
                    valid && !locked ? key+"_hover" : null,alternate && !locked ? altKey+"na_normal" : null,
                    alternate && !locked ? altKey+"na_hover" : null,id,valid && locked,null));
        }
        void fragment(float l,float t,float r,float b,int id,String title,int badge,int art,Runnable action) {
            boolean valid=id>=1;
            String base=valid ? "k_"+id : null;
            boolean alternate=valid && art==1;
            entries.add(new Entry(l,t,r,b,valid ? title : null,null,null,Decoration.FRAGMENT,false,
                    valid ? action : null,valid ? base+"_normal" : null,valid ? base+"_hover" : null,
                    alternate ? base+"na_normal" : null,alternate ? base+"na_hover" : null,badge,false,null));
        }
        void slot(float l,float t,float r,float b,String num,String summary,String when,Bitmap thumb,Runnable action) {
            entries.add(new Entry(l,t,r,b,num,summary,when,Decoration.SLOT,false,action,thumb));
        }
        void slider(float l,float t,float r,float b,String label,int percent,Runnable minus,Runnable plus) {
            int value=Math.max(0,Math.min(100,percent));
            entries.add(new Entry(l,t,r,b,label,value+" %",null,Decoration.SLIDER,false,null,
                    null,null,null,null,value,false,null));
            float button=stepWidth(r-l), start=sliderSteps(l,r);
            entry(start,t,start+button,b,"−",null,null,Decoration.STEP,false,value>0 ? minus : null);
            entry(r-button,t,r,b,"+",null,null,Decoration.STEP,false,value<100 ? plus : null);
        }
        Entry hit(float x,float y) {
            for (int i=entries.size()-1;i>=0;--i) {
                Entry e=entries.get(i);
                if (e.bounds.contains(x,y)) {
                    if (e.action==null && (e.decoration==Decoration.TIP || e.decoration==Decoration.FRAGMENT
                            || e.decoration==Decoration.SLIDER || e.decoration==Decoration.STEP)) return null;
                    return e;
                }
            }
            return null;
        }
        void buildHistory(JSONArray lines,JSONArray voices,float width) {
            buildHistory(lines,voices,width,100);
        }
        void buildHistory(JSONArray lines,JSONArray voices,float width,int fontScale) {
            if (lines==null) return;
            TextPaint p=new TextPaint(Paint.ANTI_ALIAS_FLAG);
            float scale=Math.max(50,Math.min(200,fontScale))/100f;
            p.setTypeface(Typeface.SERIF); p.setTextSize(22f*scale); p.setColor(UI_IVORY);
            int tw=Math.max(1,Math.round(width-148));
            for (int i=0;i<lines.length();++i) {
                String line=lines.optString(i);
                boolean voice=voices!=null && voices.optBoolean(i);
                if (line.isEmpty() && !voice) continue;
                StaticLayout text=StaticLayout.Builder.obtain(line,0,line.length(),p,tw)
                        .setIncludePad(false).setLineSpacing(4,1).build();
                float bottom=contentHeight+Math.max(30,text.getHeight())+17;
                history.add(new HistoryLine(i,contentHeight,bottom,text,voice));
                contentHeight=bottom;
            }
        }
        float maxScroll() { return Math.max(0,contentHeight-(HISTORY_BOTTOM-HISTORY_TOP)); }
        void scroll(float v) { scroll=Math.max(0,Math.min(maxScroll(),v)); }
        int historyVoice(float x,float y,float width) {
            if (x<42 || x>width-52 || y<HISTORY_TOP || y>=HISTORY_BOTTOM) return -1;
            float offset=y-HISTORY_TOP+scroll;
            for (HistoryLine l : history) if (offset>=l.top && offset<l.bottom) return l.voice ? l.index : -1;
            return -1;
        }
        boolean historyPane(float x,float y,float width) {
            return style==Style.HISTORY && x>=36 && x<width-28 && y>=HISTORY_TOP && y<HISTORY_BOTTOM;
        }
        boolean blockingSurface() { return style!=null; }
    }
    private final HashMap<String,ColorFilter> filters = new HashMap<>();
    private final PorterDuffXfermode maskMode = new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
    private final float[] maskMatrix = new float[20];
    private final ColorMatrix filmMatrix = new ColorMatrix();
    private final float[] invertMatrix = {
            1,0,0,0,0, 0,1,0,0,0, 0,0,1,0,0, 0,0,0,1,0
    };
    private ColorFilter maskFilter, filmFilter;
    private float lastGain, lastBias, lastFilmProgress;
    private int lastFilmMode;
    private Bridge.Screen current, previous;
    private StaticLayout layout;
    private String page;
    private float textX,textY,maxHeight,textStripLeft=Float.POSITIVE_INFINITY;
    private int textWidth,textHeight,textFontScale=100,fontScale=100;
    private boolean adv;
    private JSONObject box;

    void setFontScale(int value) {
        int clamped=Math.max(50,Math.min(200,value));
        if (fontScale==clamped) return;
        fontScale=clamped;
        layout=null;
    }

    ScenePainter() {
        font.setColor(0xfffffbef);
        font.setTypeface(Typeface.SERIF);
        uiFont.setTypeface(Typeface.SERIF);
        uiFont.setShadowLayer(1.6f,0,1,Color.BLACK);
        filters.put("night", tint(222,222,256));
        filters.put("sunset", tint(250,210,180));
        filters.put("flashback", new ColorMatrixColorFilter(new float[]{
            117/256f,127/256f,39/256f,0,0,58/256f,171/256f,20/256f,0,0,
            69/256f,107/256f,40/256f,0,0,0,0,0,1,0}));
        ColorMatrix gray=new ColorMatrix(); gray.setSaturation(0);
        filters.put("grayscale",new ColorMatrixColorFilter(gray));
    }
    private static ColorFilter tint(int r,int g,int b) {
        ColorMatrix m=new ColorMatrix(); m.setScale(r/256f,g/256f,b/256f,1);
        return new ColorMatrixColorFilter(m);
    }
    void setAtlas(UiAtlas value) {
        if (atlas==value) return;
        atlas=value;
        sprites.clear();
        clearNineSliceCache();
    }
    private void clearNineSliceCache() {
        nineSliceCache.clear();
        nineSliceProbe.bitmap=null;
        nineSliceBytes=0;
    }

    void present(Bridge.Screen s) {
        if (!s.json.has("transitionProgress") || s.json.optBoolean("loaded")) previous=null;
        else if (current!=null && current.json.optInt("transitionSerial")!=s.json.optInt("transitionSerial")) previous=current;
        current=s;
    }
    private static int alpha(float v) { return Math.max(0,Math.min(255,Math.round(255*v))); }
    private static float num(JSONArray a,int i) { return (float)a.optDouble(i,0); }
    // Map grayscale to alpha via the Canvas color matrix. No per-pixel Java loop.
    private void mask(Canvas c,Bitmap b,RectF bounds,float t,float fuzz,boolean reveal) {
        float gain=1/Math.max(.01f,fuzz);
        float bias=255*t*(1+gain);
        if (!reveal) { gain=-gain; bias=255-bias; }
        if (maskFilter==null || gain!=lastGain || bias!=lastBias) {
            maskMatrix[15]=-gain;
            maskMatrix[19]=bias;
            maskFilter=new ColorMatrixColorFilter(maskMatrix);
            lastGain=gain; lastBias=bias;
        }
        fx.reset(); fx.setFilterBitmap(true); fx.setXfermode(maskMode);
        fx.setColorFilter(maskFilter);
        c.drawBitmap(b,null,bounds,fx); fx.reset();
    }
    boolean hasAnswerTitleSprites() {
        return sprite("title","start_normal")!=null && sprite("title","start_down")!=null;
    }
    void drawSceneSnapshot(Canvas c,int width,int height) {
        c.drawColor(Color.BLACK);
        if (current==null || width<=0 || height<=0) return;
        JSONObject j=current.json;
        float logical=(float)j.optDouble("width",853.333);
        StageArea snap=new StageArea();
        snap.fit(width,height,logical);
        int outer=c.save(); snap.clip(c);
        int world=c.save(); c.translate(snap.logicalWidth*.5f,240);
        viewport.set(-snap.logicalWidth/2,-240,snap.logicalWidth/2,240);
        scene(c,current,false);
        c.restoreToCount(world);
        dialogue(c,j,Math.round(snap.logicalWidth),480,false,Float.POSITIVE_INFINITY);
        c.restoreToCount(outer);
    }
    private static float readingStripLeft(Interface ui) {
        if (ui==null) return Float.POSITIVE_INFINITY;
        float left=Float.POSITIVE_INFINITY;
        for (int i=0;i<ui.entries.size();++i) {
            Entry e=ui.entries.get(i);
            if (e.decoration==Decoration.STRIP) left=Math.min(left,e.bounds.left);
        }
        return left;
    }
    void draw(Canvas c,StageArea area,Interface ui,Entry pressed) {
        c.drawColor(Color.BLACK);
        if (current==null || area.scale<=0) return;
        float clamped=Math.max(1f,Math.min(2f,area.scale));
        int scaleKey=Math.max(1,Math.round(clamped*100f));
        if (scaleKey!=nineSliceScaleKey) {
            clearNineSliceCache();
            nineSliceScaleKey=scaleKey;
            nineSliceScale=clamped;
        }
        JSONObject j=current.json;
        float w=area.logicalWidth;
        boolean hide=ui!=null && ui.hideDialogue;
        int outer=c.save(); area.clip(c);
        int world=c.save(); c.translate(w*.5f,240);
        viewport.set(-w/2,-240,w/2,240);
        float t=(float)j.optDouble("transitionProgress",1);
        if (t<1) {
            if (previous!=null) scene(c,previous,hide);
            int pass=c.saveLayerAlpha(viewport,current.mask==null ? alpha(t) : 255);
            c.drawColor(Color.BLACK); scene(c,current,hide);
            if (current.mask!=null) mask(c,current.mask,viewport,t,.45f,true);
            c.restoreToCount(pass);
        } else scene(c,current,hide);
        c.restoreToCount(world);
        if (!hide) dialogue(c,j,Math.round(w),480,ui!=null && ui.style==Style.CHOICE,readingStripLeft(ui));
        if (ui!=null) gameInterface(c,ui,w,pressed);
        if ((ui==null || !ui.blockingSurface()) && !hide && (j.optBoolean("forced") || j.optBoolean("skip") || j.optBoolean("auto"))) {
            String indicator=j.optBoolean("forced") ? "CTRL" : j.optBoolean("skip")
                    ? (j.optBoolean("skipUnread") ? "全部快进" : "已读快进") : "自动播放";
            uiText(c,indicator,12,23,16,UI_GOLD,w*.2f);
        }
        c.restoreToCount(outer);
    }
    private boolean titleLayer(Bridge.Screen screen,boolean logo) {
        if (logo && screen.json.optString("titleArt").toLowerCase(java.util.Locale.ROOT).contains("_menu"))
            return true;
        JSONArray layers=screen.json.optJSONArray("layers");
        if (layers==null) return false;
        for (int i=0;i<screen.bitmaps.length;++i) {
            JSONArray layer=layers.optJSONArray(i);
            if (layer==null || screen.bitmaps[i]==null || num(layer,4)<=0) continue;
            String name=layer.optString(7).toLowerCase(java.util.Locale.ROOT);
            if (logo ? name.equals("logo") || name.equals("logo_j")
                    || name.equals("titlelogo") || name.equals("titlelogo_j")
                    || name.equals("title02") || name.equals("title02_j")
                    || name.equals("title_j") || name.equals("title")
                    || name.startsWith("sgtitle") || name.endsWith("_menu")
                    : name.equals("haikei") || name.equals("haikei-")) return true;
        }
        return false;
    }
    private void titleFallback(Canvas c,Bitmap art) {
        float s=Math.min(viewport.width()/art.getWidth(),viewport.height()/art.getHeight());
        float halfW=art.getWidth()*s*.5f, halfH=art.getHeight()*s*.5f;
        dst.set(-halfW,-halfH,halfW,halfH);
        uiImage.setAlpha(255); c.drawBitmap(art,null,dst,uiImage);
    }
    private void scene(Canvas c,Bridge.Screen screen,boolean suppressFace) {
        JSONArray film=screen.json.optJSONArray("film");
        int base=c.save();
        if (film!=null && (film.optInt(0)==2 || film.optInt(0)==3)) {
            int mode=film.optInt(0);
            float p=num(film,4);
            if (filmFilter==null || mode!=lastFilmMode || p!=lastFilmProgress) {
                if (mode==2) filmMatrix.setSaturation(1-p);
                else {
                    invertMatrix[0]=invertMatrix[6]=invertMatrix[12]=1-2*p;
                    invertMatrix[4]=invertMatrix[9]=invertMatrix[14]=255*p;
                    filmMatrix.set(invertMatrix);
                }
                filmFilter=new ColorMatrixColorFilter(filmMatrix);
                lastFilmMode=mode; lastFilmProgress=p;
            }
            fx.reset(); fx.setColorFilter(filmFilter); c.saveLayer(viewport,fx); fx.reset();
        }
        JSONArray layers=screen.json.optJSONArray("layers");
        boolean fallback=screen.json.optInt("ui")==1 && screen.titleArt!=null && !titleLayer(screen,false);
        if (fallback) titleFallback(c,screen.titleArt);
        int face=screen.json.optInt("faceLayer",-1);
        for (int i=0;layers!=null && i<screen.bitmaps.length;i++) {
            if (suppressFace && i==face) continue;
            JSONArray l=layers.optJSONArray(i);
            if (l==null) continue;
            if (fallback && i==0 && ("black".equals(l.optString(7)) || "white".equals(l.optString(7)))) continue;
            float a=num(l,4)*num(l,16)/256f, fade=num(l,10), progress=num(l,12);
            boolean reveal=l.optBoolean(13);
            Bitmap mask=screen.masks[i];
            if (mask==null) a*=reveal ? progress : 1-progress;
            if (a<=0) continue;
            c.save(); c.translate(num(l,1),num(l,2)); c.rotate(-num(l,6)); c.scale(num(l,3),num(l,3));
            image.setColorFilter(filters.get(l.optString(15)));
            if (fade<1) layer(c,l,screen.previous[i],
                    i<screen.prevW.length ? screen.prevW[i] : 0,
                    i<screen.prevH.length ? screen.prevH[i] : 0,
                    l.optString(20),a*(i==0 ? 1 : 1-fade),null);
            layer(c,l,screen.bitmaps[i],
                    i<screen.bitmapW.length ? screen.bitmapW[i] : 0,
                    i<screen.bitmapH.length ? screen.bitmapH[i] : 0,
                    l.optString(7),a*fade,mask);
            c.restore();
        }
        if (film!=null && film.optInt(0)<=1) c.drawColor(Color.argb(alpha(num(film,4)),film.optInt(1),film.optInt(2),film.optInt(3)));
        c.restoreToCount(base); image.setColorFilter(null);
    }
    private void layer(Canvas c,JSONArray l,Bitmap b,int origW,int origH,String name,float a,Bitmap m) {
        if (a<=0) return;
        if (b==null) {
            if ("white".equals(name) || "black".equals(name)) c.drawColor((alpha(a)<<24) | ("white".equals(name)?0xffffff:0));
            return;
        }
        int refW=origW>0 ? origW : b.getWidth(), refH=origH>0 ? origH : b.getHeight();
        float factor=Math.min(1f,480f/refH);
        float h=refH*factor, w=l.optBoolean(19) ? viewport.width() : refW*factor;
        float x=l.optBoolean(5) ? -w/2 : -num(l,17)*factor, y=l.optBoolean(5) ? -h/2 : -num(l,18)*factor;
        dst.set(x,y,x+w,y+h);
        if (m!=null) c.saveLayer(dst,null);
        image.setAlpha(alpha(a)); c.drawBitmap(b,null,dst,image);
        if (m!=null) { mask(c,m,dst,num(l,12),num(l,14),l.optBoolean(13)); c.restore(); }
    }
    static boolean sameBox(JSONObject a,JSONObject b) {
        if (a==null || b==null) return false;
        for (String key : BOX_KEYS) if (a.optInt(key)!=b.optInt(key)) return false;
        return true;
    }
    private static final String[] BOX_KEYS={"x","y","w","h","marginL","marginT","marginR","marginB","fontSize","lineSpacing"};
    private void typeset(String text,JSONObject l,int w,int h,boolean bottom,float stripLeft) {
        textWidth=w; textHeight=h; page=text; adv=bottom; box=l;
        textFontScale=fontScale; textStripLeft=stripLeft;
        float u=h/768f;
        boolean fallback=adv && l.optInt("h")>390; // v1 saves carried formats, not window geometry
        float bw=Math.min(w,Math.max(1,l.optInt("w",1150))*u), bh=Math.min(h,(fallback?220:Math.max(1,l.optInt("h",720)))*u);
        float left=Math.max(0,Math.min(w-bw,(w-bw)*.5f+(fallback?0:l.optInt("x"))*u));
        float top=(h-bh)*.5f-(fallback?-300:l.optInt("y"))*u;
        float marginL=l.optInt("marginL",60)*u, marginR=l.optInt("marginR",50)*u;
        textX=left+marginL;
        textY=Math.max(0,top+l.optInt("marginT",30)*u);
        // Reclaim unused right margin inside the full-width ADV panel, and always clear the right-side reading strip.
        float rawRight=adv ? w-Math.max(marginR,marginL) : left+bw-marginR;
        float rightLimit=Float.isFinite(stripLeft) ? Math.min(rawRight,stripLeft-STRIP_TEXT_GAP) : rawRight;
        int tw=Math.max(1,Math.round(rightLimit-textX));
        maxHeight=Math.max(1,Math.min(h-6*u,top+bh-l.optInt("marginB",30)*u)-textY);
        float baseSize=Math.min(46,Math.max(23,l.optInt("fontSize",32)));
        font.setShadowLayer(Math.max(1,u*2),0,u,Color.BLACK);
        font.setTextSize(baseSize*(fontScale/100f)*u);
        layout=StaticLayout.Builder.obtain(text,0,text.length(),font,tw).setIncludePad(false)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(Math.max(0,l.optInt("lineSpacing",8)*u*.65f),1)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
    }
    private void dialogue(Canvas c,JSONObject j,int w,int h,boolean keepEmptyWindow,float stripLeft) {
        String full=j.optString("text"); float a=(float)j.optDouble("window",1);
        if (a<=0 || (full.isEmpty() && !keepEmptyWindow && current.skin==null)) return;
        boolean bottom=j.optBoolean("adv");
        float opacity=j.optInt("opacity",50)/100f;
        dst.set(0,0,w,h);
        if (current.skin!=null) {
            image.setAlpha(alpha(a*opacity)); c.drawBitmap(current.skin,null,dst,image);
        } else {
            ink.reset(); ink.setColor(Color.argb(alpha(a*opacity),0,0,0));
            c.drawRect(0,bottom ? h*.727f : 0,w,h,ink);
        }
        if (full.isEmpty()) return;
        JSONObject l=j.optJSONObject("layout");
        if (l==null) return;
        if (layout==null || !full.equals(page) || w!=textWidth || h!=textHeight || adv!=bottom
                || fontScale!=textFontScale || Float.compare(stripLeft,textStripLeft)!=0 || !sameBox(l,box))
            typeset(full,l,w,h,bottom,stripLeft);
        int count=j.optInt("visible");
        if (count==0 && j.optBoolean("typing")) return;
        int end=j.optBoolean("typing") ? FrameControls.prefix(full,count) : full.length();
        int row=layout.getLineForOffset(end);
        float scroll=Math.max(0,layout.getLineBottom(row)-maxHeight);
        int textPass=c.save();
        c.clipRect(0f,0f,(float)w,(float)h);
        c.save(); c.clipRect(0,textY-3,w,textY+maxHeight+2); c.translate(textX,textY-scroll);
        font.setAlpha(alpha(a));
        if (end==full.length()) layout.draw(c);
        else {
            // Layout is stable over the entire page. Reveal complete rows and the current prefix.
            int y=layout.getLineTop(row);
            if (y>0) { c.save(); c.clipRect(-4,-4,layout.getWidth()+4,y); layout.draw(c); c.restore(); }
            if (end>layout.getLineStart(row)) {
                c.clipRect(-4,y,layout.getPrimaryHorizontal(end),layout.getLineBottom(row)); layout.draw(c);
            }
        }
        c.restore();
        if (j.optBoolean("idle") && !j.optBoolean("auto") && !j.optBoolean("skip")) {
            int line=layout.getLineForOffset(full.length());
            float maxX=Float.isFinite(stripLeft) ? stripLeft-INDICATOR_STRIP_GAP : w-16;
            float x=Math.min(maxX,textX+layout.getLineRight(line)+5);
            float y=Math.min(h-6,textY-scroll+layout.getLineBaseline(line));
            ink.reset(); ink.setAntiAlias(true); ink.setColor(0xffdbcdb1); ink.setAlpha(alpha(a)); ink.setTextSize(10);
            c.drawText("▼",x,y,ink);
        }
        c.restoreToCount(textPass);
    }

    private void gameInterface(Canvas c,Interface ui,float w,Entry pressed) {
        if (ui.style!=null) switch (ui.style) {
            case TITLE:
                if (!titleLayer(current,true)) {
                    String chapterTitle=current.json.optString("chapterTitle");
                    uiCentered(c,"寒蝉鸣泣之时",w*.5f,124,34,UI_IVORY,w-60);
                    uiCentered(c,chapterTitle.isEmpty() ? "鬼隐篇" : chapterTitle,w*.5f,163,21,UI_GOLD,w-60);
                }
                Bitmap credit=sprite("title","07copyright");
                if (credit!=null) fitImage(c,credit,w*.5f-112,458,w*.5f+112,478,255);
                else uiCentered(c,"© 龙骑士07 / 07th Expansion",w*.5f,474,13,UI_IVORY,w-48);
                break;
            case PREVIEW:
            case CHOICE:
                break;
            case GAME_MENU:
                menuBackdrop(c,w);
                heading(c,ui.title,w);
                drawGestures(c,w,ui.subtitle);
                break;
            case PROMPT:
                c.drawColor(0x86000000);
                prompt(c,w,ui);
                break;
            case CONFIG:
                c.drawColor(0xff151213);
                heading(c,ui.title,w);
                break;
            case SLOTS:
                c.drawColor(0xff21191a);
                heading(c,ui.title,w);
                break;
            case TIPS:
            case FRAGMENTS:
                menuBackdrop(c,w);
                heading(c,ui.title,w);
                break;
            case HISTORY:
                menuBackdrop(c,w);
                heading(c,ui.title,w);
                drawHistory(c,ui,w);
                break;
            default:
                menuBackdrop(c,w);
                heading(c,ui.title,w);
                if (ui.subtitle!=null) uiText(c,ui.subtitle,38,72,15,UI_IVORY,w-100);
                break;
        }
        for (int i=0;i<ui.entries.size();++i) {
            Entry e=ui.entries.get(i);
            drawEntry(c,ui.style,e,e==pressed && e.action!=null);
        }
        if (ui.status!=null) uiText(c,ui.status,42,458,15,UI_GOLD,w-185);
    }

    private Bitmap sprite(String group,String name) {
        if (atlas==null || name==null) return null;
        HashMap<String, Bitmap> groupSprites=sprites.get(group);
        if (groupSprites==null) {
            groupSprites=new HashMap<>();
            sprites.put(group,groupSprites);
        } else {
            Bitmap cached=groupSprites.get(name);
            if (cached!=null || groupSprites.containsKey(name)) return cached;
        }
        Bitmap loaded=atlas.get(group,name);
        groupSprites.put(name,loaded);
        return loaded;
    }
    private Bitmap variant(String group,String active,String normal) {
        Bitmap b=sprite(group,active);
        return b!=null || active==normal ? b : sprite(group,normal);
    }
    private void blit(Canvas c,Bitmap b,RectF bounds,int opacity,ColorFilter filter) {
        if (b==null) return;
        uiImage.setAlpha(opacity); uiImage.setColorFilter(filter);
        c.drawBitmap(b,null,bounds,uiImage);
        uiImage.setColorFilter(null);
    }
    private void fitImage(Canvas c,Bitmap b,float l,float t,float r,float bottom,int opacity) {
        if (b==null || r<=l || bottom<=t) return;
        float factor=Math.min((r-l)/b.getWidth(),(bottom-t)/b.getHeight());
        float halfW=b.getWidth()*factor*.5f, halfH=b.getHeight()*factor*.5f;
        float x=(l+r)*.5f, y=(t+bottom)*.5f;
        uiRect.set(x-halfW,y-halfH,x+halfW,y+halfH);
        blit(c,b,uiRect,opacity,null);
    }
    private void patch(Canvas c,Bitmap bitmap,int x,int y,int right,int bottom,
                       float l,float t,float r,float b,int opacity,ColorFilter filter) {
        if (bitmap==null || r<=l || b<=t) return;
        patchSource.set(x,y,right,bottom);
        patchRect.set(l,t,r,b);
        uiImage.setAlpha(opacity); uiImage.setColorFilter(filter);
        c.drawBitmap(bitmap,patchSource,patchRect,uiImage);
        uiImage.setColorFilter(null);
    }
    private void menuBackdrop(Canvas c,float w) {
        c.drawColor(0xff190e11);
        // The bottom band spans the same gradient as the full texture and has no key legend.
        patch(c,sprite("bg","sgmenu990000"),0,284,512,384,0,0,w,480,255,null);
    }
    private void heading(Canvas c,String title,float w) {
        float r=Math.min(w-170,355);
        if (headingGradient==null || headingRight!=r) {
            headingRight=r;
            headingGradient=new LinearGradient(26,0,Math.max(27,r),0,0xe68b181b,0x008b181b,Shader.TileMode.CLAMP);
        }
        uiInk.setColor(Color.WHITE); uiInk.setShader(headingGradient);
        c.drawRect(26,19,r,58,uiInk);
        uiInk.setShader(null);
        fill(c,26,19,28,58,0xffba635b);
        uiText(c,title,39,47,25,UI_IVORY,r-47);
        fill(c,26,59,w-26,60,0xff99635b);
    }
    private void drawGestures(Canvas c,float w,String twoFingerAction) {
        float x=w*.09f, right=w*.51f;
        uiText(c,"触屏操作",x,122,26,UI_IVORY,right-x);
        gesture(c,x,right,145,"单指轻点","补齐文字或翻页");
        gesture(c,x,right,208,"双指轻点",twoFingerAction);
        gesture(c,x,right,271,"上下滑动","打开历史记录");
        gesture(c,x,right,334,"三指按住","强制快进，松手停止");
        fill(c,x,397,right,398,0xff81534a);
    }
    private void gesture(Canvas c,float x,float right,float y,String title,String detail) {
        fill(c,x,y,right,y+1,0xff81534a);
        fill(c,x,y,x+23,y+2,0xffbd6b5b);
        uiText(c,title,x,y+24,18,UI_IVORY,right-x);
        uiText(c,detail,x,y+45,15,0xffe2c7bc,right-x);
    }
    private void prompt(Canvas c,float w,Interface ui) {
        float half=Math.min(w*.43f,272), l=w*.5f-half, r=w*.5f+half, t=146, b=333;
        patchRect.set(l-2,t+3,r+2,b+5);
        uiInk.setColor(0x99000000); c.drawRoundRect(patchRect,23,23,uiInk);
        patchRect.set(l,t,r,b);
        if (promptGradient==null)
            promptGradient=new LinearGradient(0,t,0,b,0xfa281418,0xf0090709,Shader.TileMode.CLAMP);
        uiInk.setColor(Color.WHITE); uiInk.setShader(promptGradient);
        c.drawRoundRect(patchRect,22,22,uiInk);
        uiInk.setShader(null); uiInk.setStyle(Paint.Style.STROKE); uiInk.setStrokeWidth(1.8f);
        uiInk.setColor(0xffdfc9bd); c.drawRoundRect(patchRect,22,22,uiInk);
        uiInk.setStyle(Paint.Style.FILL);
        fill(c,l+32,t+14,r-32,t+15,0x88874643);
        fill(c,l+32,b-15,r-32,b-14,0x88874643);
        uiCentered(c,ui.title,w*.5f,198,25,UI_GOLD,r-l-48);
        uiCentered(c,ui.subtitle,w*.5f,231,17,UI_IVORY,r-l-48);
    }
    private void fill(Canvas c,float l,float t,float r,float b,int color) {
        if (r<=l || b<=t) return;
        uiInk.setColor(color);
        c.drawRect(l,t,r,b,uiInk);
    }
    private void fillBorder(Canvas c,float l,float t,float r,float b,int body,int rule) {
        if (r<=l || b<=t) return;
        uiInk.setColor(body);
        c.drawRect(l,t,r,b,uiInk);
        uiInk.setStyle(Paint.Style.STROKE);
        uiInk.setStrokeWidth(1);
        uiInk.setColor(rule);
        c.drawRect(l,t,r,b,uiInk);
        uiInk.setStyle(Paint.Style.FILL);
    }
    private void bevel(Canvas c,float l,float t,float r,float b,int body,int rule,float corner) {
        corner=Math.min(corner,Math.min(r-l,b-t)*.5f);
        ornament.reset();
        ornament.moveTo(l+corner,t); ornament.lineTo(r-corner,t);
        ornament.lineTo(r,t+corner); ornament.lineTo(r,b-corner);
        ornament.lineTo(r-corner,b); ornament.lineTo(l+corner,b);
        ornament.lineTo(l,b-corner); ornament.lineTo(l,t+corner); ornament.close();
        uiInk.setColor(body); c.drawPath(ornament,uiInk);
        uiInk.setStyle(Paint.Style.STROKE); uiInk.setStrokeWidth(1);
        uiInk.setColor(rule); c.drawPath(ornament,uiInk);
        uiInk.setStyle(Paint.Style.FILL);
    }

    private void drawEntry(Canvas c,Style style,Entry e,boolean pressed) {
        RectF r=e.bounds;
        boolean active=pressed || e.selected;
        int fg=active ? UI_GOLD : e.action!=null || e.decoration==Decoration.LABEL ? UI_IVORY : UI_DISABLED;
        switch (e.decoration) {
            case TIP:
                drawTip(c,e,pressed);
                return;
            case FRAGMENT:
                drawFragment(c,e,pressed);
                return;
            case SLIDER:
                drawSlider(c,e);
                return;
            case STEP:
                button(c,r,active,e.action==null);
                uiCentered(c,e.label,r.centerX(),r.centerY()+6,20,fg,r.width()-10);
                return;
            case STRIP:
                drawReading(c,e,active);
                return;
            case SLOT:
                drawSlot(c,e,pressed);
                return;
            case LABEL:
                uiCentered(c,e.label,r.centerX(),r.centerY()+6,17,fg,r.width()-8);
                return;
            default:
                break;
        }
        if (style==Style.TITLE) {
            drawTitleButton(c,e,active,fg);
        } else if (style==Style.PREVIEW) {
            drawPreviewButton(c,e,active,fg);
        } else if (style==Style.CHAPTER) {
            drawPill(c,r,e.label,active,fg);
        } else if (style==Style.GAME_MENU) {
            drawMenuButton(c,e,active,fg);
        } else if (style==Style.PROMPT) {
            drawPromptButton(c,e,active,fg);
        } else if ((style==Style.TIPS || style==Style.FRAGMENTS) && ("上一页".equals(e.label) || "下一页".equals(e.label))) {
            drawTipArrow(c,e,active);
        } else if ("返回".equals(e.label) || e.decoration==Decoration.TAB && style==Style.SLOTS) {
            drawNavigation(c,style,e,active,fg);
        } else if (e.detail!=null) {
            drawOption(c,e,fg,active);
        } else {
            button(c,r,active,e.action==null);
            uiCentered(c,e.label,r.centerX(),r.centerY()+6,e.decoration==Decoration.CHOICE ? 19 : 18,fg,r.width()-16);
        }
    }
    private void nineSlice(Canvas c,Bitmap bitmap,float l,float t,float r,float b,float edgeX,float edgeY) {
        int sw=bitmap.getWidth(), sh=bitmap.getHeight();
        uiImage.setAlpha(255);
        uiImage.setColorFilter(null);
        for (int y=0;y<3;++y) {
            int sy=y==0 ? 0 : y==1 ? 5 : sh-5, sb=y==0 ? 5 : y==1 ? sh-5 : sh;
            float dy=y==0 ? t : y==1 ? t+edgeY : b-edgeY;
            float db=y==0 ? t+edgeY : y==1 ? b-edgeY : b;
            if (db<=dy) continue;
            for (int x=0;x<3;++x) {
                int sx=x==0 ? 0 : x==1 ? 5 : sw-5, sr=x==0 ? 5 : x==1 ? sw-5 : sw;
                float dx=x==0 ? l : x==1 ? l+edgeX : r-edgeX;
                float dr=x==0 ? l+edgeX : x==1 ? r-edgeX : r;
                if (dr<=dx) continue;
                patchSource.set(sx,sy,sr,sb);
                patchRect.set(dx,dy,dr,db);
                c.drawBitmap(bitmap,patchSource,patchRect,uiImage);
            }
        }
    }
    private void drawButtonCached(Canvas c,Bitmap b,RectF r) {
        float lw=r.width(), lh=r.height();
        if (lw<=0 || lh<=0) return;
        float edge=Math.min(5,Math.min(lw,lh)*.45f);
        int bw=Math.max(1,Math.round(lw*nineSliceScale));
        int bh=Math.max(1,Math.round(lh*nineSliceScale));
        long bytesLong=(long)bw*bh*4L;
        if (bytesLong>NINE_SLICE_MAX_ENTRY_BYTES) {
            nineSlice(c,b,r.left,r.top,r.right,r.bottom,edge,edge);
            return;
        }
        int entryBytes=(int)bytesLong;
        nineSliceProbe.set(b,bw,bh,entryBytes);
        Bitmap cached=nineSliceCache.get(nineSliceProbe);
        if (cached==null) {
            cached=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
            Canvas off=new Canvas(cached);
            nineSlice(off,b,0,0,bw,bh,edge*bw/lw,edge*bh/lh);
            while (!nineSliceCache.isEmpty() && (nineSliceCache.size()>=NINE_SLICE_MAX_ENTRIES
                    || nineSliceBytes+entryBytes>NINE_SLICE_MAX_BYTES)) {
                Iterator<Map.Entry<NineSliceKey,Bitmap>> it=nineSliceCache.entrySet().iterator();
                Map.Entry<NineSliceKey,Bitmap> eldest=it.next();
                nineSliceBytes-=eldest.getKey().bytes;
                it.remove();
            }
            nineSliceCache.put(new NineSliceKey(b,bw,bh,entryBytes),cached);
            nineSliceBytes+=entryBytes;
        }
        uiImage.setAlpha(255);
        uiImage.setColorFilter(null);
        c.drawBitmap(cached,null,r,uiImage);
    }
    private void button(Canvas c,RectF r,boolean active,boolean disabled) {
        Bitmap b=sprite("config",disabled ? KEY_BTN_OFF : active ? KEY_BTN_HOVER : KEY_BTN_NORMAL);
        if (b!=null && b.getWidth()>10 && b.getHeight()>10) drawButtonCached(c,b,r);
        else bevel(c,r.left,r.top,r.right,r.bottom,active ? 0xff642c22 : 0xff251119,
                disabled ? 0xff62514e : 0xffac6551,5);
    }
    private void drawPill(Canvas c,RectF r,String label,boolean active,int fg) {
        float height=r.height();
        if (pillGradient==null || pillHeight!=height) {
            pillHeight=height;
            pillGradient=new LinearGradient(0,0,0,height,0xfc2c171a,0xfa100a0c,Shader.TileMode.CLAMP);
            pillActiveGradient=new LinearGradient(0,0,0,height,0xffa73930,0xff47161a,Shader.TileMode.CLAMP);
        }
        float radius=height*.5f;
        int pass=c.save();
        c.translate(0,r.top);
        patchRect.set(r.left,0,r.right,height);
        uiInk.setColor(Color.WHITE); uiInk.setShader(active ? pillActiveGradient : pillGradient);
        c.drawRoundRect(patchRect,radius,radius,uiInk);
        uiInk.setShader(null); uiInk.setStyle(Paint.Style.STROKE); uiInk.setStrokeWidth(1.6f);
        uiInk.setColor(active ? 0xfff5d4a0 : 0xffe8ddd6);
        c.drawRoundRect(patchRect,radius,radius,uiInk);
        uiInk.setStyle(Paint.Style.FILL);
        c.restoreToCount(pass);
        uiCentered(c,label,r.centerX(),r.centerY()+6,19,fg,r.width()-18);
    }
    private void drawTitleButton(Canvas c,Entry e,boolean active,int fg) {
        String qNormal, qHover, aNormal, aDown;
        switch (e.label) {
            case "开始":
                qNormal="start-normal"; qHover="start-hover"; aNormal="start_normal"; aDown="start_down"; break;
            case "读取存档":
                qNormal="continue-normal"; qHover="continue-hover"; aNormal="continue_normal"; aDown="continue_down"; break;
            case "设置":
                qNormal="config-normal"; qHover="config-hover"; aNormal="config_normal"; aDown="config_down"; break;
            case "附加内容":
                qNormal="extra-normal"; qHover="extra-hover"; aNormal="omake_normal"; aDown="omake_down"; break;
            case "退出":
            default:
                qNormal="exit-normal"; qHover="exit-hover"; aNormal="quit_normal"; aDown="quit_down"; break;
        }
        RectF r=e.bounds;
        // Question Arcs (Ep01-04): authentic bordered Chinese pill sprites directly.
        Bitmap qArt=variant("title",active ? qHover : qNormal,qNormal);
        if (qArt!=null) {
            fitImage(c,qArt,r.left+5,r.top+2,r.right-5,r.bottom-2,255);
            return;
        }
        // Answer Arcs (Ep05-08): authentic right-aligned white Chinese text + red sweep gradient bar.
        Bitmap aNorm=sprite("title",aNormal);
        Bitmap aAct=sprite("title",aDown);
        if (aNorm!=null || aAct!=null) {
            if (active && aAct!=null) {
                float h=Math.min(r.height()*.82f,24);
                float w=h*aAct.getWidth()/Math.max(1f,aAct.getHeight());
                float right=r.right;
                uiRect.set(right-Math.min(w,r.right-20),r.centerY()-h*.5f,right,r.centerY()+h*.5f);
                blit(c,aAct,uiRect,255,null);
                return;
            }
            if (aNorm!=null) {
                float h=Math.min(r.height()*.64f,21);
                float w=h*aNorm.getWidth()/Math.max(1f,aNorm.getHeight());
                float right=r.right-12;
                uiRect.set(right-Math.min(w,Math.max(0f,right-20)),r.centerY()-h*.5f,right,r.centerY()+h*.5f);
                blit(c,aNorm,uiRect,255,null);
                return;
            }
        }
        if (current!=null && current.json.optInt("chapter")>=5) {
            if (active) previewHighlight(c,r,0x00992620,0xe6ad241d);
            String label="开始".equals(e.label) ? "开始游戏" : "读取存档".equals(e.label) ? "继续游戏" :
                    "设置".equals(e.label) ? "系统设置" : e.label;
            uiRight(c,label,r.right-12,r.centerY()+8,23,fg,r.width()-24);
        } else drawPill(c,r,e.label,active,fg);
    }
    private void previewHighlight(Canvas c,RectF r,int left,int right) {
        if (previewGradient==null || previewLeft!=r.left || previewRight!=r.right
                || previewColorLeft!=left || previewColorRight!=right) {
            previewLeft=r.left; previewRight=r.right;
            previewColorLeft=left; previewColorRight=right;
            previewGradient=new LinearGradient(r.left,0,r.right,0,left,right,Shader.TileMode.CLAMP);
        }
        uiInk.setColor(Color.WHITE);
        uiInk.setShader(previewGradient);
        c.drawRect(r.left,r.top+4,r.right,r.bottom-4,uiInk);
        uiInk.setShader(null);
    }
    private void drawPreviewButton(Canvas c,Entry e,boolean active,int fg) {
        RectF r=e.bounds;
        boolean start="开始".equals(e.label);
        String key=start ? (active ? "start_hover" : "start_normal") : (active ? "exit_hover" : "exit_normal");
        Bitmap art=variant("preview",key,start ? "start_normal" : "exit_normal");
        if (art!=null) {
            float factor=Math.min(r.width()/art.getWidth(),r.height()/art.getHeight());
            float w=art.getWidth()*factor, h=art.getHeight()*factor;
            float left=start ? r.right-w : r.left;
            uiRect.set(left,r.centerY()-h*.5f,left+w,r.centerY()+h*.5f);
            blit(c,art,uiRect,255,null);
            return;
        }
        int left=active || !start ? 0xda9f251f : 0xe02d4c89;
        previewHighlight(c,r,left,left&0x00ffffff);
        uiCentered(c,e.label,r.centerX(),r.centerY()+6,19,fg,r.width()-24);
    }
    private void drawMenuButton(Canvas c,Entry e,boolean active,int fg) {
        String normalKey, hoverKey;
        switch (e.label) {
            case "存档／读档": normalKey="save_normal"; hoverKey="save_hover"; break;
            case "设置": normalKey="config_normal"; hoverKey="config_hover"; break;
            case "隐藏对话窗": normalKey="hide_normal"; hoverKey="hide_hover"; break;
            case "返回标题": normalKey="menu_normal"; hoverKey="menu_hover"; break;
            case "退出游戏": normalKey="quit_normal"; hoverKey="quit_hover"; break;
            default: drawPill(c,e.bounds,e.label,active,fg); return;
        }
        RectF r=e.bounds;
        Bitmap art=variant("menu",active ? hoverKey : normalKey,normalKey);
        if (art!=null) {
            fitImage(c,art,r.left,r.top,r.right,r.bottom,255);
            return;
        }
        drawPill(c,r,e.label,active,fg);
    }
    private void drawPromptButton(Canvas c,Entry e,boolean active,int fg) {
        RectF r=e.bounds;
        uiRect.set(r.left+5,r.centerY()-16,r.right-5,r.centerY()+16);
        drawPill(c,uiRect,e.label,active,fg);
    }
    private void drawReading(Canvas c,Entry e,boolean active) {
        RectF r=e.bounds;
        int idx; String label=e.label;
        switch (label) {
            case "自动": idx=0; break;
            case "全部快进":
            case "快进": idx=1; break;
            case "历史": idx=2; break;
            default: idx=3; break;
        }
        String normal=READING_NORMAL[idx];
        Bitmap art=variant("main",active ? READING_HOVER[idx] : normal,normal);
        int fg=e.action==null ? UI_DISABLED : active ? UI_GOLD : UI_IVORY;
        fillBorder(c,r.left,r.top,r.right,r.bottom,active ? 0xff5c1e18 : 0xff100d0e,
                active ? 0xffeaa58a : 0xffa39a94);
        float x=r.left+6, y=r.centerY();
        if (art!=null) {
            // The icon sits above the sprite's old caption.
            patch(c,art,9,4,33,25,x,y-9,x+20,y+9,e.action==null ? 150 : 255,null);
        } else uiCentered(c,READING_ICONS[idx],x+10,y+5,16,fg,20);
        boolean all="全部快进".equals(label);
        uiCentered(c,all ? "全部" : label,r.left+45,y+(all ? -1 : 6),15,fg,r.width()-33);
        if (all) uiCentered(c,"快进",r.left+45,y+11,11,fg,r.width()-33);
    }
    private void drawNavigation(Canvas c,Style style,Entry e,boolean active,int fg) {
        RectF r=e.bounds;
        boolean page=e.label.length()==1 && e.label.charAt(0)>='1' && e.label.charAt(0)<='9';
        if (page && style==Style.SLOTS) {
            int p=e.label.charAt(0)-'1';
            Bitmap art=variant("save",active ? SAVE_PAGE_DOWN[p] : SAVE_PAGE_NORMAL[p],SAVE_PAGE_KEYS[p]);
            if (art!=null) {
                fitImage(c,art,r.left,r.top,r.right,r.bottom,255);
                return;
            }
        }
        drawPill(c,r,e.label,active,fg);
        if (active && e.decoration==Decoration.TAB)
            fill(c,r.left+12,r.bottom-5,r.right-12,r.bottom-3,UI_GOLD);
    }
    private void drawOption(Canvas c,Entry e,int fg,boolean active) {
        RectF r=e.bounds;
        float l=r.left+2, edge=sliderSteps(r.left,r.right);
        settingRule(c,r,edge);
        uiRect.set(edge,r.top+5,r.right-4,r.bottom-5);
        button(c,uiRect,active,e.action==null);
        uiText(c,e.label,l+10,r.centerY()+6,18,UI_IVORY,edge-l-15);
        uiCentered(c,e.detail,uiRect.centerX(),r.centerY()+6,16,fg,uiRect.width()-15);
    }
    private static float sliderSteps(float l,float r) { return l+(r-l)*.40f; }
    private static float stepWidth(float w) { return Math.min(46,w*.14f); }
    private void settingRule(Canvas c,RectF r,float edge) {
        fill(c,r.left,r.bottom,r.right,r.bottom+1,0xff62423d);
        float right=edge-7;
        if (settingGradient==null || settingLeft!=r.left || settingRight!=right) {
            settingLeft=r.left; settingRight=right;
            settingGradient=new LinearGradient(r.left,0,Math.max(r.left+1,right),0,
                    0xcc71151a,0x0071151a,Shader.TileMode.CLAMP);
        }
        uiInk.setColor(Color.WHITE); uiInk.setShader(settingGradient);
        c.drawRect(r.left,r.top+3,right,r.bottom-3,uiInk);
        uiInk.setShader(null);
        fill(c,r.left,r.top+3,r.left+1.5f,r.bottom-3,0x999a564e);
    }
    private void drawSlider(Canvas c,Entry e) {
        RectF r=e.bounds;
        float start=sliderSteps(r.left,r.right);
        settingRule(c,r,start);
        uiText(c,e.label,r.left+11,r.centerY()+6,18,UI_IVORY,start-r.left-77);
        uiRight(c,e.detail,start-14,r.centerY()+5,15,UI_GOLD,52);
        float margin=stepWidth(r.width())+12, l=start+margin, rr=r.right-margin, y=r.centerY();
        float x=l+(rr-l)*e.amount/100f;
        Bitmap rail=sprite("config","slider");
        if (rail!=null) {
            uiRect.set(l-3,y-5,rr+3,y+5);
            blit(c,rail,uiRect,255,null);
        } else fill(c,l-3,y-4,rr+3,y+4,0xff493538);
        fill(c,l,y-1,rr,y+1,0xff736260);
        fill(c,l,y-1,x,y+1,0xffd48169);
        Bitmap thumb=sprite("config","thumbnormal");
        if (thumb!=null) fitImage(c,thumb,x-7,y-10,x+7,y+10,255);
        else bevel(c,x-4,y-9,x+4,y+9,0xffad5140,0xfff3cf9b,2);
    }
    private void drawSlot(Canvas c,Entry e,boolean pressed) {
        RectF r=e.bounds;
        boolean dated=e.foot!=null && !e.foot.isEmpty();
        Bitmap template=current!=null && current.json.optInt("chapter")==8 ? null : sprite("bg","saveloadbg");
        float thumbW=Math.min((r.height()-4)*16f/9f,r.width()*.34f);
        float info=r.left+thumbW+2, x=info+10;
        int body=pressed ? 0xff632920 : 0xff171112;
        bevel(c,r.left,r.top,r.right,r.bottom,body,pressed ? UI_GOLD : 0xff948481,2);
        if (e.thumbnail!=null) {
            float tx=r.left+2, ty=r.top+2, tr=r.left+thumbW, tb=r.bottom-2;
            int bw=e.thumbnail.getWidth(), bh=e.thumbnail.getHeight();
            float targetAspect=(tr-tx)/Math.max(1f,tb-ty), srcAspect=bw/(float)Math.max(1,bh);
            if (srcAspect>targetAspect) {
                int cropW=Math.max(1,Math.round(bh*targetAspect));
                int sx=(bw-cropW)/2;
                patchSource.set(sx,0,sx+cropW,bh);
            } else {
                int cropH=Math.max(1,Math.round(bw/targetAspect));
                int sy=(bh-cropH)/2;
                patchSource.set(0,sy,bw,sy+cropH);
            }
            patchRect.set(tx,ty,tr,tb);
            uiImage.setAlpha(255); uiImage.setColorFilter(null);
            c.drawBitmap(e.thumbnail,patchSource,patchRect,uiImage);
            fillBorder(c,tx,ty,tr,tb,0x00000000,0x88d4c3b4);
        } else if (template!=null && !dated) {
            // Empty slot uses the original bordered saveload template preview area.
            patch(c,template,20,37,104,90,r.left+1,r.top+1,r.left+thumbW,r.bottom-1,190,null);
        } else {
            fillBorder(c,r.left+2,r.top+2,r.left+thumbW,r.bottom-2,0xff241619,0x667d625e);
            if (dated) uiCentered(c,"无预览",(r.left+2+r.left+thumbW)*.5f,r.centerY()+4,11,0xff8e7b77,thumbW-6);
        }
        if (template!=null) {
            patch(c,template,104,37,254,39,info,r.top,r.right,r.top+2,210,null);
            patch(c,template,104,89,254,90,info,r.bottom-1,r.right,r.bottom,210,null);
        }
        float y=dated ? r.top+16 : r.centerY();
        fill(c,x,y-10,x+33,y+10,pressed ? 0xff9b422f : 0xff521e1b);
        uiCentered(c,e.label,x+16.5f,y+5,14,UI_IVORY,31);
        uiText(c,e.detail,x+41,y+6,16,e.action==null ? UI_DISABLED : UI_IVORY,r.right-x-48);
        if (dated) {
            fill(c,x,r.top+31,r.right-10,r.top+32,0xff61423e);
            uiText(c,e.foot,x,r.bottom-9,14,0xffe1bcb1,r.right-x-8);
        }
    }
    private Bitmap tipSprite(Entry e,boolean pressed) {
        Bitmap art=null;
        if (e.alternateNormal!=null) {
            art=variant("tips",pressed ? e.alternateActive : e.alternateNormal,e.alternateNormal);
            if (art==null && e.amount>=0 && e.amount<TIP_KEYS.length) {
                String ep1Alt=TIP_KEYS[e.amount]+"na";
                art=variant("tips",pressed ? ep1Alt+"_hover" : ep1Alt+"_normal",ep1Alt+"_normal");
            }
        }
        if (art==null) art=variant("tips",pressed ? e.active : e.normal,e.normal);
        if (art==null && e.normal!=null && !e.locked) {
            String alt=e.normal.startsWith("tips_")
                    ? String.format(java.util.Locale.ROOT,"tips%03d_normal",e.amount)
                    : String.format(java.util.Locale.ROOT,"tips_%03d_normal",e.amount);
            art=sprite("tips",alt);
        }
        return art;
    }
    private void drawTip(Canvas c,Entry e,boolean pressed) {
        RectF r=e.bounds;
        if (e.amount<0 || e.normal==null) {
            bevel(c,r.left+2,r.top+2,r.right-2,r.bottom-2,0x18100c0e,0x286c5149,5);
            return;
        }
        int rule=pressed ? 0xfff5bd72 : e.locked ? 0xff765956 : 0xffbb7860;
        bevel(c,r.left,r.top,r.right,r.bottom,e.locked ? 0xc31d1317 : 0xf3211113,rule,5);
        Bitmap art=tipSprite(e,pressed);
        float caption=e.locked ? r.bottom-5 : r.bottom-44;
        if (art!=null) {
            fitImage(c,art,r.left+5,r.top+5,r.right-5,caption-2,255);
        } else if (e.locked) {
            float x=r.centerX(), y=(r.top+caption)*.5f;
            uiInk.setStyle(Paint.Style.STROKE); uiInk.setStrokeWidth(2); uiInk.setColor(UI_DISABLED);
            c.drawArc(x-7,y-14,x+7,y+3,180,180,false,uiInk);
            uiInk.setStyle(Paint.Style.FILL); c.drawRect(x-11,y-5,x+11,y+10,uiInk);
        } else {
            // The text remains readable when its individual illustration cannot be loaded.
            bevel(c,r.left+5,r.top+5,r.right-5,caption-2,0xff371e24,0xff6f4542,4);
            uiCentered(c,"提示",r.centerX(),(r.top+caption)*.5f+5,15,UI_DISABLED,r.width()-14);
        }
        if (!e.locked) {
            fill(c,r.left+5,caption,r.right-5,caption+1,rule);
            drawTipTitle(c,e.label,r,caption+2);
        }
    }
    private void drawFragment(Canvas c,Entry e,boolean pressed) {
        RectF r=e.bounds;
        if (e.normal==null) {
            bevel(c,r.left+2,r.top+2,r.right-2,r.bottom-2,0x48100c0e,0x554c5a6c,5);
            return;
        }
        int badge=e.amount; // 0=unviewed, 1=viewed, 2=broken, 3=broken_fixable
        int rule=pressed ? 0xfff5bd72 : badge==1 ? 0xff45d9ff : badge==2 ? 0xffd94e52 : badge==3 ? 0xff3fd4e6 : 0xff7b8ca8;
        bevel(c,r.left,r.top,r.right,r.bottom,0xf0131824,rule,5);
        float caption=r.bottom-44;
        float il=r.left+5, it=r.top+5, ir=r.right-5, ib=caption-2;
        Bitmap art=null;
        if (e.alternateNormal!=null) art=variant("tips",pressed ? e.alternateActive : e.alternateNormal,e.alternateNormal);
        if (art==null) art=variant("tips",pressed ? e.active : e.normal,e.normal);
        if (art!=null) {
            fitImage(c,art,il,it,ir,ib,badge==2 ? 195 : 255);
        } else {
            bevel(c,il,it,ir,ib,0xff1c2436,0xff495975,4);
            uiCentered(c,"碎片",(il+ir)*.5f,(it+ib)*.5f+5,14,0xff9fb0cc,r.width()-14);
        }
        // Overlay original shattered-glass / completion frame from Ep08 TipsPrefab.
        String overlayKey=badge==1 ? "fragment_complete" : badge==2 ? "fragment_fail" : badge==3 ? "fragment_recoverable" : null;
        if (overlayKey!=null) {
            Bitmap overlay=sprite("tips",overlayKey);
            if (overlay!=null) {
                uiRect.set(il,it,ir,ib);
                blit(c,overlay,uiRect,badge==1 ? 220 : 215,null);
            } else if (badge==2 || badge==3) {
                drawGlassCracks(c,il,it,ir,ib,badge==3);
            }
        }
        String chip=badge==1 ? "已阅" : badge==2 ? "破损" : badge==3 ? "可修复" : "未阅";
        int chipBg=badge==1 ? 0xd00d556e : badge==2 ? 0xd8881e24 : badge==3 ? 0xd8185f70 : 0xb81a202e;
        int chipFg=badge==1 ? 0xffc6f6ff : badge==2 ? 0xffffd7da : badge==3 ? 0xffd7f9ff : 0xffcfd6e2;
        float cw=badge==3 ? 44 : 34, cl=ir-cw-3, ct=it+3;
        fillBorder(c,cl,ct,ir-3,ct+17,chipBg,rule);
        uiCentered(c,chip,(cl+ir-3)*.5f,ct+12.5f,10.5f,chipFg,cw-4);
        if (pressed) fillBorder(c,il,it,ir,ib,0x28ffd580,0xfff5bd72);
        fill(c,r.left+5,caption,r.right-5,caption+1,rule);
        drawTipTitle(c,e.label,r,caption+2);
    }
    private void drawGlassCracks(Canvas c,float l,float t,float r,float b,boolean fixable) {
        int pass=c.save(); c.clipRect(l,t,r,b);
        fill(c,l,t,r,b,fixable ? 0x2628a8c8 : 0x38200d14);
        float cx=l+(r-l)*.34f, cy=t+(b-t)*.60f;
        crackPaint.setStyle(Paint.Style.STROKE);
        crackPaint.setStrokeWidth(2.4f); crackPaint.setColor(0x990b1220);
        c.drawLine(cx,cy,l,t+(b-t)*.15f,crackPaint); c.drawLine(cx,cy,l+(r-l)*.18f,t,crackPaint);
        c.drawLine(cx,cy,l+(r-l)*.72f,t,crackPaint); c.drawLine(cx,cy,r,t+(b-t)*.28f,crackPaint);
        c.drawLine(cx,cy,r,t+(b-t)*.78f,crackPaint); c.drawLine(cx,cy,l+(r-l)*.56f,b,crackPaint);
        c.drawLine(cx,cy,l,t+(b-t)*.88f,crackPaint);
        crackPaint.setStrokeWidth(1.2f); crackPaint.setColor(fixable ? 0xe09beeff : 0xe0e8f4ff);
        c.drawLine(cx,cy,l,t+(b-t)*.15f,crackPaint); c.drawLine(cx,cy,l+(r-l)*.18f,t,crackPaint);
        c.drawLine(cx,cy,l+(r-l)*.72f,t,crackPaint); c.drawLine(cx,cy,r,t+(b-t)*.28f,crackPaint);
        c.drawLine(cx,cy,r,t+(b-t)*.78f,crackPaint); c.drawLine(cx,cy,l+(r-l)*.56f,b,crackPaint);
        c.drawLine(cx,cy,l,t+(b-t)*.88f,crackPaint);
        c.restoreToCount(pass);
    }
    private void drawTipArrow(Canvas c,Entry e,boolean pressed) {
        boolean previous="上一页".equals(e.label);
        RectF r=e.bounds;
        String arrow=previous ? (pressed ? "arrowleft_hover" : "arrowleft_normal")
                : (pressed ? "arrowright_hover" : "arrowright_normal");
        Bitmap art=sprite("tips",arrow);
        if (art==null) art=sprite("config",previous ? "arrow_left_idle" : "arrow_right_idle");
        button(c,r,pressed,false);
        if (art!=null) fitImage(c,art,r.left+4,r.top+6,r.left+28,r.bottom-6,255);
        uiCentered(c,e.label,r.centerX()+(art==null ? 0 : 12),r.centerY()+5,15,UI_IVORY,r.width()-30);
    }
    private TextPaint tipPaint(float size) {
        int key=Float.floatToIntBits(size);
        TextPaint p=tipPaints.get(key);
        if (p==null) {
            p=new TextPaint(Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(Typeface.SERIF);
            p.setColor(UI_IVORY);
            p.setTextSize(size);
            tipPaints.put(key,p);
        }
        return p;
    }
    private void drawTipTitle(Canvas c,String title,RectF r,float top) {
        if (title==null || title.isEmpty()) return;
        int w=Math.max(1,Math.round(r.width()-13));
        titleProbe.set(title,w);
        TitleRun run=tipTitles.get(titleProbe);
        if (run==null) {
            float baseSize=w<106 ? 13 : 16;
            StaticLayout text=tipCaption(title,tipPaint(baseSize),w);
            float height=r.bottom-4-top;
            if (text.getHeight()>height) {
                // Some CJK fonts need more than 19 logical pixels per line.
                text=tipCaption(title,tipPaint(baseSize*(height-2)/text.getHeight()),w);
            }
            run=new TitleRun(text);
            tipTitles.put(new TitleKey(title,w),run);
        }
        int pass=c.save();
        c.clipRect(r.left+3,top,r.right-3,r.bottom-4);
        c.translate(r.centerX()-w*.5f,top+Math.max(0,(r.bottom-4-top-run.layout.getHeight())*.5f));
        run.layout.draw(c);
        c.restoreToCount(pass);
    }
    private static StaticLayout tipCaption(String title,TextPaint p,int width) {
        return StaticLayout.Builder.obtain(title,0,title.length(),p,width)
                .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
    }

    private static final class TitleKey {
        String title;
        int width;
        TitleKey() { }
        TitleKey(String title,int width) { this.title=title; this.width=width; }
        void set(String title,int width) { this.title=title; this.width=width; }
        @Override public boolean equals(Object o) {
            if (this==o) return true;
            if (!(o instanceof TitleKey)) return false;
            TitleKey k=(TitleKey)o;
            return width==k.width && title.equals(k.title);
        }
        @Override public int hashCode() { return 31*title.hashCode()+width; }
    }
    private static final class TitleRun {
        final StaticLayout layout;
        TitleRun(StaticLayout layout) { this.layout=layout; }
    }
    private static final class NineSliceKey {
        Bitmap bitmap;
        int width, height, bytes;
        NineSliceKey() { }
        NineSliceKey(Bitmap bitmap,int width,int height,int bytes) { set(bitmap,width,height,bytes); }
        void set(Bitmap bitmap,int width,int height,int bytes) {
            this.bitmap=bitmap; this.width=width; this.height=height; this.bytes=bytes;
        }
        @Override public boolean equals(Object o) {
            if (this==o) return true;
            if (!(o instanceof NineSliceKey)) return false;
            NineSliceKey k=(NineSliceKey)o;
            return bitmap==k.bitmap && width==k.width && height==k.height;
        }
        @Override public int hashCode() {
            int h=System.identityHashCode(bitmap);
            h=31*h+width;
            return 31*h+height;
        }
    }
    private static final class LabelKey {
        String text;
        int sizeBits, widthBits;
        LabelKey() { }
        LabelKey(String text,int sizeBits,int widthBits) {
            this.text=text; this.sizeBits=sizeBits; this.widthBits=widthBits;
        }
        void set(String text,int sizeBits,int widthBits) {
            this.text=text; this.sizeBits=sizeBits; this.widthBits=widthBits;
        }
        @Override public boolean equals(Object o) {
            if (this==o) return true;
            if (!(o instanceof LabelKey)) return false;
            LabelKey k=(LabelKey)o;
            return sizeBits==k.sizeBits && widthBits==k.widthBits && text.equals(k.text);
        }
        @Override public int hashCode() {
            int h=text.hashCode();
            h=31*h+sizeBits;
            return 31*h+widthBits;
        }
    }
    private void drawHistory(Canvas c,Interface ui,float w) {
        if (ui.history.isEmpty()) { uiText(c,"暂无历史记录",54,112,20,UI_IVORY,w-120); return; }
        fill(c,42,HISTORY_TOP,w-42,HISTORY_BOTTOM,0xd01a0e11);
        int pass=c.save(); c.clipRect(42,HISTORY_TOP,w-42,HISTORY_BOTTOM);
        int first=0,last=ui.history.size();
        while (first<last) {
            int middle=(first+last)>>>1;
            if (ui.history.get(middle).bottom<=ui.scroll) first=middle+1;
            else last=middle;
        }
        for (int i=first;i<ui.history.size();++i) {
            HistoryLine line=ui.history.get(i);
            float y=HISTORY_TOP+line.top-ui.scroll, bottom=HISTORY_TOP+line.bottom-ui.scroll;
            if (y>=HISTORY_BOTTOM) break;
            if (line.voice) {
                uiRect.set(w-91,y+4,w-55,y+31);
                button(c,uiRect,line.index==ui.replaying,false);
                uiCentered(c,line.index==ui.replaying ? "■" : "▶",w-73,y+23,16,UI_GOLD,30);
            }
            c.save(); c.translate(54,y+4); line.text.draw(c); c.restore();
            fill(c,53,bottom-4,w-53,bottom-3,0x766c4841);
        }
        c.restoreToCount(pass);
        float max=ui.maxScroll();
        if (max>0) {
            float h=HISTORY_BOTTOM-HISTORY_TOP, thumb=Math.max(14,h*h/ui.contentHeight);
            float y=HISTORY_TOP+(h-thumb)*(ui.scroll/max);
            fill(c,w-41,HISTORY_TOP,w-34,HISTORY_BOTTOM,0xff211318);
            fill(c,w-40,y,w-35,y+thumb,0xffaa6b59);
        }
    }
    private static final class TextRun {
        final String text;
        final float advance;
        TextRun(String text,float advance) { this.text=text; this.advance=advance; }
    }
    private TextRun fitted(String s,float size,int color,float width) {
        uiFont.setColor(color); uiFont.setTextSize(size);
        int sizeBits=Float.floatToIntBits(size), widthBits=Float.floatToIntBits(width);
        labelProbe.set(s,sizeBits,widthBits);
        TextRun run=labels.get(labelProbe);
        if (run!=null) return run;
        String text=s.replace('\n',' ').replace('\r',' ');
        float advance=uiFont.measureText(text);
        if (advance>width) {
            int n=uiFont.breakText(text,true,Math.max(0,width-uiFont.measureText("…")),null);
            if (n>0 && n<text.length() && Character.isHighSurrogate(text.charAt(n-1))) --n;
            text=text.substring(0,n)+"…";
            advance=uiFont.measureText(text);
        }
        run=new TextRun(text,advance);
        labels.put(new LabelKey(s,sizeBits,widthBits),run);
        return run;
    }
    private void uiText(Canvas c,String text,float x,float base,float size,int color,float width) {
        if (text==null || text.isEmpty() || width<1) return;
        TextRun run=fitted(text,size,color,width);
        c.drawText(run.text,x,base,uiFont);
    }
    private void uiCentered(Canvas c,String text,float x,float base,float size,int color,float width) {
        if (text==null || text.isEmpty() || width<1) return;
        TextRun run=fitted(text,size,color,width);
        c.drawText(run.text,x-run.advance*.5f,base,uiFont);
    }
    private void uiRight(Canvas c,String text,float x,float base,float size,int color,float width) {
        if (text==null || text.isEmpty() || width<1) return;
        TextRun run=fitted(text,size,color,width);
        c.drawText(run.text,x-run.advance,base,uiFont);
    }
}
