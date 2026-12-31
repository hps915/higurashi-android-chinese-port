package org.higurashi.aplus.lab;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.higurashi.aplus.lab.GameUiState.Kind;
import org.higurashi.aplus.lab.ScenePainter.Decoration;
import org.higurashi.aplus.lab.ScenePainter.Entry;
import org.higurashi.aplus.lab.ScenePainter.Interface;
import org.higurashi.aplus.lab.ScenePainter.Style;

import static org.higurashi.aplus.lab.GameUiState.ROWS_PER_PAGE;

public final class MainActivity extends Activity {
    private static final int TICK=0, LEFT=1, UI_RESULT=2, SAVE=3, LOAD=4, LEVEL=5, ADV=6, ART=7,
            HISTORY=8, READ_SKIP=9, AUDIO_SET=11, FORCE_SKIP=12, AUTO=13, BACKGROUND=14, RESTORE_SOUND=15,
            SAVE_LIST=16, HISTORY_VOICE=17, TITLE=18, LIP_SYNC=19, HISTORY_STOP=20, EXTRAS=21,
            RIGHT_CLICK_MENU=24, CLICK_DURING_AUTO=25, CHAPTER_JUMP=26,
            CUT_VOICE=27, MESSAGE_SPEED=28, AUTO_SPEED=29, AUTO_ADV_SPEED=30, OPACITY=31,
            VOICE_VOLUME=32, BGM_VOLUME=33, SE_VOLUME=34, SKIP_UNREAD=35, HIDE_BUTTONS=36, SLOW_SKIP=37;
    private static final int IVORY=0xfff4ead8, GOLD=0xffe2b787, DARK=0xff171519;
    private static final int ACCENT_CRIMSON=0xffe24a55, ACCENT_CRIMSON_DARK=0xffb82e3a, ACCENT_AMBER=0xffc9935b;
    private static final int STATUS_READY=0xff4ade80, STATUS_VERIFYING=0xfffbbf24, STATUS_ERROR=0xfff87171, STATUS_UNBOUND=0xff94a3b8;
    private static final String APP_VERSION_LABEL="0.2.14-p214 (build 14)";
    private static final String PREF_SELECTED_CHAPTER="selected_chapter", PREF_LEGACY_TREE="tree", PREF_LEGACY_MIGRATED="tree_migrated", PREF_FONT_SCALE="font_scale";
    private static final int[] FONT_SCALES={90, 100, 115, 130};
    private static final String[] FONT_SCALE_LABELS={"小 90%","标准 100%","较大 115%","大 130%"};
    private static final int SELECT_TREE=42, EXPORT_SAVES=43, IMPORT_SAVES=44, HOST_ACCESSIBILITY_ACTION=0x01020001;
    private static final long VIDEO_TIMEOUT=10000;
    private static final long BG_CROSSFADE_MS=260;

    private enum ChapterStatus { UNBOUND, VERIFYING, READY, ERROR }
    private static final class ChapterSlot {
        volatile String uri;
        ChapterStatus status=ChapterStatus.UNBOUND;
        String message="";
        String warning="";
        TreeData data;
        File root;
        UiAtlas atlas;
        int verifyToken;
    }
    private static ChapterSlot[] initChapterSlots() {
        ChapterSlot[] arr=new ChapterSlot[8];
        for (int i=0;i<arr.length;++i) arr[i]=new ChapterSlot();
        return arr;
    }
    private static String treePrefKey(int chapter) { return "tree_ep0"+chapter; }
    private static int clampChapter(int chapter) { return chapter>=1 && chapter<=8 ? chapter : 1; }
    private static boolean isAnswerArc(int chapter) { return chapter>=5; }
    private static String arcLabel(int chapter) { return isAnswerArc(chapter) ? "解题篇" : "出题篇"; }
    private static int[][] CHAPTER_GRADIENTS={
            {0xff3b1e29, 0xff191a2e, 0xff0b0f18}, // Ep01 鬼隐篇
            {0xff3a251c, 0xff1b1829, 0xff0b0f18}, // Ep02 绵流篇
            {0xff182e36, 0xff161a2b, 0xff0b0f18}, // Ep03 祟杀篇
            {0xff22203b, 0xff14192a, 0xff0a0e17}, // Ep04 暇溃篇
            {0xff381e2c, 0xff1d182b, 0xff0c0f18}, // Ep05 目明篇
            {0xff3f261e, 0xff1f1928, 0xff0c0f18}, // Ep06 罪灭篇
            {0xff3e1c24, 0xff18182a, 0xff0b0f18}, // Ep07 皆杀篇
            {0xff1f2b42, 0xff171b2d, 0xff0b1019}, // Ep08 祭囃篇
    };

    private final HandlerThread thread=new HandlerThread("HiguRuntime");
    private Handler worker;
    private volatile Bridge bridge;
    private volatile int generation;
    private volatile boolean active, windowFocused, forceAllowed;
    private volatile long wantedHold, tickEpoch;
    // UI-thread-only single-shot re-engage guard (prevents retry spin).
    private boolean holdInFlight;
    private long engagedAttemptEpoch, engagedAttemptSerial=-1;
    private volatile long refusedHoldEpoch;
    private volatile String refusedHoldState;
    // The native frame, serial and hold are owned by the game looper.
    private Bridge.Screen engineFrame;
    private long engineSerial, engineHold;

    private TreeData input;
    private File root;
    private UiAtlas preparedAtlas;
    private final ChapterSlot[] chapterSlots=initChapterSlots();
    private int selectedChapter=1, fontScale=100;
    private boolean archiveBusy, persistedScanStarted;
    private String launcherTransientNote;
    private FrameLayout launcherRoot, safeOverlay;
    private LauncherSurface launcherSurface;
    private View pickerScrim;
    private ScrollView pickerCard;
    private LinearLayout pickerGrid;
    private ImageView bgPrev, bgCurr;
    private PetalOverlay petalOverlay;
    private ValueAnimator bgAnimator;
    private int displayedBgChapter=-1;
    private boolean displayedBgFallback;
    private TextView pickerBtnText, heroArcBadge, heroTitle, heroSub, heroStatusText;
    private TextView startButton, pickButton, importButton, exportButton, diagButton;
    private View pickerStatusDot, heroStatusDot;
    private AlertDialog launcherDialog;
    private boolean running, busy, ticking, tickPosted, destroyed;
    private long paintedSerial, lastTick, lastNotice;
    private Stage stage;
    private FrameLayout stageFrame;
    private JSONObject last;
    private GameUiState ui;
    private ScriptRequest script;
    private Confirmation prompt;
    private boolean awaitingTitle;
    private AlertDialog hostDialog;
    private boolean savingSlots, titleLoadOnly, slotQueryFailed, slotsNeedRefresh, sessionDay4;
    private int sessionChapter=1;
    private String sessionDataId=DataProfile.ID;
    private final HashMap<Integer, Bitmap> slotThumbCache=new HashMap<>();
    private final java.util.HashSet<Integer> slotThumbMissing=new java.util.HashSet<>();
    private int slotPage, configPage, chapterPage, fragmentPage, replaying=-1;
    private final GameUiState.TipPages tipPages=new GameUiState.TipPages();
    private String slotMessage;
    private JSONArray historyRows, historyVoices;
    private float historyScroll=Float.POSITIVE_INFINITY;
    private final SlotInfo[] slots=new SlotInfo[30];
    private final Runnable tick=this::tick;

    private MovieRequest movie;
    private MovieRun movieRun;
    private long frameIntervals, slowFrames, worstFrameNanos, lastWorkerNanos, maxWorkerNanos, lastPerfLog;
    private long expectedInputDrops, lastWorkerQueueNanos, lastUiHandoffNanos;
    private int movieCompletions;

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private TextView label(String text,int sp,int color) {
        TextView t=new TextView(this);
        t.setText(text); t.setTextSize(sp); t.setTextColor(color); t.setGravity(Gravity.CENTER);
        return t;
    }
    private GradientDrawable roundedBox(int fill,int radiusDp,int strokeColor,int strokeDp) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(dp(radiusDp));
        if (strokeDp>0 && strokeColor!=0) d.setStroke(dp(strokeDp),strokeColor);
        return d;
    }
    private GradientDrawable pillDot(int color) {
        GradientDrawable d=new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }
    private void applyEdgeToEdge() {
        if (Build.VERSION.SDK_INT>=28) {
            WindowManager.LayoutParams lp=getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT>=30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        if (Build.VERSION.SDK_INT>=21) {
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }
    private void fullscreen() { applyEdgeToEdge(); }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        fullscreen(); thread.start(); worker=new Handler(thread.getLooper());
        SharedPreferences prefs=getPreferences(0);
        selectedChapter=clampChapter(prefs.getInt(PREF_SELECTED_CHAPTER,1));
        fontScale=normalizeFontScale(prefs.getInt(PREF_FONT_SCALE,100));
        for (int ch=1;ch<=8;++ch) {
            String saved=prefs.getString(treePrefKey(ch),null);
            if (saved!=null && !saved.isEmpty()) chapterSlots[ch-1].uri=saved;
        }
        home(null);
        scanPersistedChapters();
    }
    private void releaseLauncher() {
        if (bgAnimator!=null) { bgAnimator.cancel(); bgAnimator=null; }
        if (petalOverlay!=null) { petalOverlay.setRunning(false); petalOverlay=null; }
        if (launcherSurface!=null) { launcherSurface.cancelAnimations(); }
        if (launcherDialog!=null) { launcherDialog.setOnDismissListener(null); launcherDialog.dismiss(); launcherDialog=null; }
        launcherRoot=null; safeOverlay=null; launcherSurface=null; pickerScrim=null; pickerCard=null; pickerGrid=null;
        bgPrev=null; bgCurr=null;
        pickerBtnText=null; heroArcBadge=null; heroTitle=null; heroSub=null; heroStatusText=null;
        startButton=null; pickButton=null; importButton=null; exportButton=null; diagButton=null;
        pickerStatusDot=null; heroStatusDot=null;
        displayedBgChapter=-1; displayedBgFallback=false;
    }
    private void showLauncherDialog(AlertDialog dialog) {
        if (destroyed || isFinishing()) return;
        if (launcherDialog!=null) { launcherDialog.setOnDismissListener(null); launcherDialog.dismiss(); launcherDialog=null; }
        launcherDialog=dialog;
        dialog.setOnDismissListener(ignored -> {
            if (launcherDialog==dialog) launcherDialog=null;
            if (!running) fullscreen();
        });
        dialog.show();
    }
    private void clearSession() {
        forceAllowed=false; stopTicks();
        if (stage!=null) stage.cancelTouches();
        wantedHold=0; holdInFlight=false; engagedAttemptEpoch=0; engagedAttemptSerial=-1;
        refusedHoldEpoch=0; refusedHoldState=null;
        locateMovieEnd(false);
        if (hostDialog!=null) { hostDialog.setOnDismissListener(null); hostDialog.dismiss(); hostDialog=null; }
        if (bgAnimator!=null) { bgAnimator.cancel(); bgAnimator=null; }
        if (petalOverlay!=null) petalOverlay.setRunning(false);
        ++generation; running=busy=ticking=false; paintedSerial=0;
        ui=null; script=null; prompt=null; last=null; stage=null; stageFrame=null;
        awaitingTitle=false;
        restoreSoundOnFocus=false; slotsNeedRefresh=false;
        clearSlotThumbs();
        historyRows=historyVoices=null; tipPages.reset(); fragmentPage=0;
        worker.post(() -> {
            Bridge old=bridge;
            bridge=null; engineFrame=null; engineHold=0;
            if (old!=null) old.dispose();
        });
    }
    private static final class PetalOverlay extends View {
        private static final int COUNT=16;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval=new RectF();
        private final float[] x=new float[COUNT], y=new float[COUNT];
        private final float[] vx=new float[COUNT], vy=new float[COUNT];
        private final float[] size=new float[COUNT], angle=new float[COUNT];
        private final float[] spin=new float[COUNT], phase=new float[COUNT];
        private final int[] color=new int[COUNT];
        private boolean initialized, attached, shouldRun, posted;
        private long lastMs;
        private final Runnable frame=() -> {
            posted=false;
            if (!shouldRun || !attached) return;
            long now=SystemClock.uptimeMillis();
            float dt=lastMs==0 ? 0.016f : Math.min(0.05f,Math.max(0f,(now-lastMs)/1000f));
            lastMs=now;
            advance(dt);
            invalidate();
            schedule();
        };
        PetalOverlay(android.content.Context context) {
            super(context);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void setRunning(boolean run) {
            shouldRun=run;
            if (!run) {
                if (posted) { removeCallbacks(frame); posted=false; }
                lastMs=0;
            } else {
                lastMs=0;
                schedule();
            }
        }
        private void schedule() {
            if (!shouldRun || !attached || posted || getWidth()<=0 || getHeight()<=0) return;
            posted=true;
            postOnAnimation(frame);
        }
        private void seed(int w,int h) {
            initialized=true;
            long s=0x48494755L;
            for (int i=0;i<COUNT;++i) {
                s=s*6364136223846793005L+1442695040888963407L;
                float r1=((s>>>33)&0xffff)/65535f;
                s=s*6364136223846793005L+1442695040888963407L;
                float r2=((s>>>33)&0xffff)/65535f;
                s=s*6364136223846793005L+1442695040888963407L;
                float r3=((s>>>33)&0xffff)/65535f;
                x[i]=r1*w; y[i]=r2*h;
                vx[i]=-(8f+r3*14f); vy[i]=14f+r1*16f;
                size[i]=3.5f+r2*5.5f;
                angle[i]=r3*360f;
                spin[i]=(r1>0.5f ? 1f : -1f)*(18f+r2*32f);
                phase[i]=r3*6.283f;
                int alpha=Math.round(34+r2*48);
                color[i]=(alpha<<24) | ((i%3==0) ? 0xfff0de : 0xf7dce0);
            }
        }
        private void advance(float dt) {
            int w=getWidth(), h=getHeight();
            if (w<=0 || h<=0) return;
            float density=getResources().getDisplayMetrics().density;
            for (int i=0;i<COUNT;++i) {
                phase[i]+=dt*(0.7f+(i%3)*0.2f);
                x[i]+=(vx[i]+(float)Math.sin(phase[i])*10f)*density*dt;
                y[i]+=vy[i]*density*dt;
                angle[i]+=spin[i]*dt;
                if (y[i]>h+24f*density || x[i]<-24f*density) {
                    y[i]=-12f*density-(i*7f)%40f;
                    x[i]=(0.22f+((i*37)%100)/100f*0.92f)*w;
                }
            }
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            if (w>0 && h>0 && !initialized) seed(w,h);
            schedule();
        }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            attached=true;
            schedule();
        }
        @Override protected void onDetachedFromWindow() {
            attached=false;
            if (posted) { removeCallbacks(frame); posted=false; }
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(Canvas canvas) {
            if (!initialized) return;
            float density=getResources().getDisplayMetrics().density;
            for (int i=0;i<COUNT;++i) {
                float r=size[i]*density;
                paint.setColor(color[i]);
                oval.set(-r,-r*0.52f,r,r*0.52f);
                canvas.save();
                canvas.translate(x[i],y[i]);
                canvas.rotate(angle[i]);
                canvas.drawOval(oval,paint);
                canvas.restore();
            }
        }
    }
    private TextView frostedPillButton(String text,float textSizeSp,Runnable click) {
        TextView b=new TextView(this);
        b.setText(text); b.setTextSize(textSizeSp); b.setTextColor(0xfff2ece6); b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setPadding(dp(13),dp(8),dp(13),dp(8));
        b.setMinHeight(dp(40));
        b.setBackground(roundedBox(0xb3141c2b,10,0x48ffffff,1));
        b.setOnClickListener(v -> click.run());
        return b;
    }
    private void home(String note) {
        clearSession();
        releaseLauncher();
        launcherTransientNote=(note==null || note.isEmpty() || "数据已就绪".equals(note)) ? null : note;
        launcherRoot=new FrameLayout(this);
        launcherRoot.setBackgroundColor(0xff090909);
        bgPrev=new ImageView(this); bgPrev.setScaleType(ImageView.ScaleType.CENTER_CROP); bgPrev.setAlpha(0f);
        bgCurr=new ImageView(this); bgCurr.setScaleType(ImageView.ScaleType.CENTER_CROP);
        launcherRoot.addView(bgPrev,new FrameLayout.LayoutParams(-1,-1));
        launcherRoot.addView(bgCurr,new FrameLayout.LayoutParams(-1,-1));
        launcherSurface=new LauncherSurface(this);
        launcherRoot.addView(launcherSurface,new FrameLayout.LayoutParams(-1,-1));
        launcherRoot.setOnApplyWindowInsetsListener((v,insets) -> {
            int l=0,t=0,r=0,b=0;
            if (Build.VERSION.SDK_INT>=30) {
                Insets safe=insets.getInsets(WindowInsets.Type.displayCutout());
                l=safe.left; t=safe.top; r=safe.right; b=safe.bottom;
            } else if (Build.VERSION.SDK_INT>=28) {
                DisplayCutout cutout=insets.getDisplayCutout();
                if (cutout!=null) { l=cutout.getSafeInsetLeft(); t=cutout.getSafeInsetTop(); r=cutout.getSafeInsetRight(); b=cutout.getSafeInsetBottom(); }
            }
            if (launcherSurface!=null) launcherSurface.setCutouts(l,t,r,b);
            return insets;
        });
        applyChapterBackground(selectedChapter,false);
        setContentView(launcherRoot);
        fullscreen();
        launcherRoot.requestApplyInsets();
        if (active && petalOverlay!=null) petalOverlay.setRunning(true);
    }

    private final class LauncherSurface extends View {
        private static final int HIT_NONE=0, HIT_PICKER=1, HIT_IMPORT=2, HIT_EXPORT=3, HIT_DIAG=4,
                HIT_START=5, HIT_PICK=6, HIT_DRAWER_OUTSIDE=7, HIT_DRAWER_CH_BASE=10;
        private static final float LOGICAL_W=1280f;
        private final String[] TOOL_LABELS={"导入存档","导出存档","诊断"};
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface serif=Typeface.create(Typeface.SERIF,Typeface.NORMAL);
        private final Typeface mono=Typeface.create(Typeface.MONOSPACE,Typeface.NORMAL);
        private final RectF tmpRect=new RectF();
        private final RectF pickerRect=new RectF(), pickerUnderline=new RectF();
        private final RectF[] toolRects={new RectF(),new RectF(),new RectF()};
        private final float[] toolSepX=new float[2];
        private final RectF startRect=new RectF(), startHit=new RectF();
        private final RectF pickRect=new RectF(), pickHit=new RectF();
        private final RectF[] drawerRowRects=initRects(8);
        private final float[] drawerGroupBaselines=new float[2];
        private float padL=34f, padR=34f, padT=0f, padB=0f, heroLeft=44f, topCenterY=42f;
        private float arcBarLeft, arcBarRight, arcBarTop, arcBarBottom, arcTextX, arcBaseline;
        private float titleBaseline, statusBaseline, hintBaseline, maxStatusWidth;
        private float panelWidthPx, drawerTitleBaseline, drawerSubBaseline, drawerDividerY, drawerRowH;
        private String cachedPickerLabel="";
        private float drawer=0f;
        private boolean drawerOpen;
        private int downTarget=HIT_NONE;
        private int cutoutL, cutoutT, cutoutR, cutoutB;
        private int gradW=-1, gradH=-1;
        private android.graphics.LinearGradient leftGrad, topGrad, bottomGrad;
        private ValueAnimator drawerAnimator;
        LauncherSurface(android.content.Context context) { super(context); setFocusable(true); }
        private RectF[] initRects(int n) { RectF[] arr=new RectF[n]; for (int i=0;i<n;++i) arr[i]=new RectF(); return arr; }
        void setCutouts(int l,int t,int r,int b) {
            if (cutoutL==l && cutoutT==t && cutoutR==r && cutoutB==b) return;
            cutoutL=Math.max(0,l); cutoutT=Math.max(0,t); cutoutR=Math.max(0,r); cutoutB=Math.max(0,b);
            invalidate();
        }
        void cancelAnimations() {
            if (drawerAnimator!=null) {
                ValueAnimator anim=drawerAnimator;
                drawerAnimator=null;
                anim.cancel();
            }
        }
        private float u(float value) { return value*Math.max(1f,getWidth())/LOGICAL_W; }
        private float toLogical(float px) { return px*LOGICAL_W/Math.max(1f,getWidth()); }
        private void ensureGradients(float w,float h) {
            int iw=Math.round(w), ih=Math.round(h);
            if (iw==gradW && ih==gradH && leftGrad!=null && topGrad!=null && bottomGrad!=null) return;
            gradW=iw; gradH=ih;
            leftGrad=new android.graphics.LinearGradient(0,0,w*0.63f,0,0xb8000000,0x12000000,android.graphics.Shader.TileMode.CLAMP);
            topGrad=new android.graphics.LinearGradient(0,0,0,h*0.23f,0xa6000000,0x00000000,android.graphics.Shader.TileMode.CLAMP);
            bottomGrad=new android.graphics.LinearGradient(0,h*0.66f,0,h,0x00000000,0xdc000000,android.graphics.Shader.TileMode.CLAMP);
        }
        private void setupText(float size,int color,Typeface face,Paint.Align align,float shadowRadius,float shadowDy,int shadowColor) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            paint.setTextSize(u(size));
            paint.setTypeface(face);
            paint.setTextAlign(align);
            if (shadowRadius>0f) paint.setShadowLayer(u(shadowRadius),0,u(shadowDy),shadowColor);
            else paint.clearShadowLayer();
        }
        private void clearPaintEffects() {
            paint.setShader(null);
            paint.clearShadowLayer();
            paint.setTextAlign(Paint.Align.LEFT);
        }
        private float measureLogical(String s,float size,Typeface face) {
            paint.setTextSize(u(size));
            paint.setTypeface(face);
            return toLogical(paint.measureText(s));
        }
        private float baselineCentered(float centerY,float size,Typeface face) {
            paint.setTextSize(u(size));
            paint.setTypeface(face);
            return centerY-toLogical((paint.ascent()+paint.descent())*0.5f);
        }
        private String ellipsizeLogical(String value,float maxWidth,float size,Typeface face) {
            if (value==null || value.isEmpty() || maxWidth<=0f) return "";
            paint.setTextSize(u(size));
            paint.setTypeface(face);
            float limitPx=u(maxWidth);
            if (paint.measureText(value)<=limitPx) return value;
            float ellipsisPx=paint.measureText("…");
            int fit=paint.breakText(value,true,Math.max(0f,limitPx-ellipsisPx),null);
            if (fit<=0) return "…";
            return value.substring(0,fit)+"…";
        }
        private void fillRectL(Canvas c,float l,float t,float r,float b,int color) {
            clearPaintEffects();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawRect(u(l),u(t),u(r),u(b),paint);
        }
        private void toPx(RectF src,RectF dst) { dst.set(u(src.left),u(src.top),u(src.right),u(src.bottom)); }
        private String title() { return ChapterRegistry.forChapter(selectedChapter).displayTitle; }
        private ChapterSlot slot() { return chapterSlots[selectedChapter-1]; }
        private void computeLayout(float w,float h) {
            float lw=LOGICAL_W, lh=lw*h/Math.max(1f,w);
            float cl=toLogical(cutoutL), cr=toLogical(cutoutR), ct=toLogical(cutoutT), cb=toLogical(cutoutB);
            padL=cl>0f ? cl+16f : 34f;
            padR=cr>0f ? cr+16f : 34f;
            padT=ct>0f ? ct+10f : 0f;
            padB=cb>0f ? cb+8f : 0f;
            heroLeft=padL+10f;
            topCenterY=padT+42f;
            float rightEdge=lw-padR;
            // Top-right tools measured right-to-left so draw and hit share exact adjacent boxes.
            float toolPadX=16f, toolHalfH=28f, toolCursor=rightEdge;
            for (int i=TOOL_LABELS.length-1;i>=0;--i) {
                float tw=measureLogical(TOOL_LABELS[i],15f,mono);
                float cellW=tw+toolPadX*2f;
                toolRects[i].set(toolCursor-cellW,Math.max(0f,topCenterY-toolHalfH),toolCursor,topCenterY+toolHalfH);
                if (i<TOOL_LABELS.length-1) toolSepX[i]=toolCursor;
                toolCursor-=cellW;
            }
            // Top-left chapter selector.
            ChapterRegistry.Entry e=ChapterRegistry.forChapter(selectedChapter);
            cachedPickerLabel="≡  "+String.format(Locale.ROOT,"%02d",selectedChapter)+" · "+e.displayTitle+"  ▾";
            float pickerW=measureLogical(cachedPickerLabel,20f,mono);
            float underlineR=Math.max(padL+266f,padL+pickerW+8f);
            float maxPickerR=Math.max(padL+120f,toolRects[0].left-16f);
            underlineR=Math.min(underlineR,maxPickerR);
            pickerUnderline.set(padL,topCenterY+16f,underlineR,topCenterY+17f);
            pickerRect.set(Math.max(0f,padL-10f),Math.max(0f,topCenterY-toolHalfH),Math.min(maxPickerR,underlineR+12f),topCenterY+toolHalfH);
            // Bottom-left hero block anchored upward from safe bottom.
            hintBaseline=lh-padB-14f;
            float btnH=44f, btnBottom=hintBaseline-34f, btnTop=btnBottom-btnH;
            startRect.set(heroLeft,btnTop,heroLeft+186f,btnBottom);
            pickRect.set(startRect.right+16f,btnTop,startRect.right+204f,btnBottom);
            startHit.set(startRect.left-4f,btnTop-6f,startRect.right+4f,btnBottom+6f);
            pickHit.set(pickRect.left-4f,btnTop-6f,pickRect.right+4f,btnBottom+6f);
            statusBaseline=btnTop-16f;
            maxStatusWidth=Math.max(240f,Math.min(lw*0.56f,lw-padR-heroLeft-12f));
            titleBaseline=statusBaseline-34f;
            arcBaseline=titleBaseline-56f;
            paint.setTextSize(u(15f));
            paint.setTypeface(mono);
            float arcCenterY=arcBaseline+toLogical((paint.ascent()+paint.descent())*0.5f);
            arcBarLeft=heroLeft;
            arcBarRight=heroLeft+4f;
            arcBarTop=arcCenterY-10f;
            arcBarBottom=arcCenterY+10f;
            arcTextX=arcBarRight+10f;
            // Drawer geometry (single source of truth for drawDrawer & hitTest at open state).
            float extraL=Math.max(0f,padL-34f);
            float desiredW=Math.min(w*0.42f,u(480f+extraL));
            float minW=Math.min(w*0.72f,u(350f+extraL));
            panelWidthPx=Math.max(desiredW,minW);
            float panelL=toLogical(panelWidthPx);
            drawerTitleBaseline=padT+48f;
            drawerSubBaseline=padT+75f;
            drawerDividerY=padT+88f;
            float availRowsH=lh-padB-(padT+104f)-58f;
            drawerRowH=Math.max(34f,Math.min(44f,availRowsH/8f));
            float groupGap=lh<560f ? 12f : 18f, labelStep=20f;
            float rowY=padT+104f;
            for (int g=0;g<2;++g) {
                drawerGroupBaselines[g]=rowY;
                rowY+=labelStep;
                for (int k=0;k<4;++k) {
                    int idx=g*4+k;
                    drawerRowRects[idx].set(0f,rowY,panelL,rowY+drawerRowH);
                    rowY+=drawerRowH;
                }
                rowY+=groupGap;
            }
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w=getWidth(), h=getHeight();
            if (w<=0f || h<=0f) return;
            float lw=LOGICAL_W, lh=lw*h/w;
            computeLayout(w,h);
            ensureGradients(w,h);
            clearPaintEffects();
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(leftGrad); c.drawRect(0,0,w,h,paint);
            paint.setShader(topGrad); c.drawRect(0,0,w,h*0.23f,paint);
            paint.setShader(bottomGrad); c.drawRect(0,h*0.66f,w,h,paint);
            paint.setShader(null);
            if (drawer<0.99f) drawHome(c,lw,lh);
            if (drawer>0f) drawDrawer(c,w,h,lw);
        }
        private void drawHome(Canvas c,float lw,float lh) {
            ChapterRegistry.Entry e=ChapterRegistry.forChapter(selectedChapter);
            ChapterSlot sl=slot();
            // Top-left chapter selector.
            float pickerBase=baselineCentered(topCenterY,20f,mono);
            String pickerDraw=ellipsizeLogical(cachedPickerLabel,pickerUnderline.right-padL,20f,mono);
            setupText(20f,0xfff4efe8,mono,Paint.Align.LEFT,1.6f,0.8f,0x99000000);
            c.drawText(pickerDraw,u(padL),u(pickerBase),paint);
            fillRectL(c,pickerUnderline.left,pickerUnderline.top,pickerUnderline.right,pickerUnderline.bottom,0x88b83236);
            // Top-right tools + symmetric separators.
            float toolBase=baselineCentered(topCenterY,15f,mono);
            for (int i=0;i<TOOL_LABELS.length;++i) {
                setupText(15f,0xf0ebe4de,mono,Paint.Align.CENTER,2.0f,1.0f,0xb0000000);
                c.drawText(TOOL_LABELS[i],u(toolRects[i].centerX()),u(toolBase),paint);
                if (i<toolSepX.length) {
                    setupText(14f,0x88b8b0a6,mono,Paint.Align.CENTER,1.6f,0.8f,0x99000000);
                    c.drawText("|",u(toolSepX[i]),u(toolBase-0.5f),paint);
                }
            }
            // Hero eyebrow + crimson bar (text starts 10u right of bar).
            fillRectL(c,arcBarLeft,arcBarTop,arcBarRight,arcBarBottom,0xff8e3438);
            setupText(15f,0xffc8b5a9,mono,Paint.Align.LEFT,1.2f,0.7f,0x80000000);
            c.drawText("寒蝉鸣泣之时 · "+arcLabel(selectedChapter),u(arcTextX),u(arcBaseline),paint);
            // Main chapter title.
            setupText(57f,0xfff5eee4,serif,Paint.Align.LEFT,2.0f,1.2f,0x88000000);
            c.drawText(title(),u(heroLeft),u(titleBaseline),paint);
            // Status line (prioritizes transient notes and error details so nothing is swallowed).
            String statusText;
            int statusColor;
            if (launcherTransientNote!=null) {
                statusText=launcherTransientNote;
                boolean warn=statusText.contains("失败") || statusText.contains("中断") || statusText.contains("没有") || statusText.contains("无效");
                statusColor=warn ? 0xfff89898 : 0xfff3c98b;
            } else if (sl.status==ChapterStatus.ERROR) {
                statusText=String.format(Locale.ROOT,"EP%02d · %s",selectedChapter,heroStatusLabel(sl,e));
                statusColor=0xfff89898;
            } else if (sl.status==ChapterStatus.READY && !sl.warning.isEmpty()) {
                String variant=sl.data==null ? "" : sl.data.variantLabel();
                String warning=variant.isEmpty() ? sl.warning : "部分台词可能无声 · 已识别 "+variant;
                statusText=String.format(Locale.ROOT,"EP%02d · %s",selectedChapter,warning);
                statusColor=0xfff3c98b;
            } else if (sl.status==ChapterStatus.READY && sl.data!=null && !sl.data.variantLabel().isEmpty()) {
                statusText=String.format(Locale.ROOT,"EP%02d · 已识别 %s",selectedChapter,sl.data.variantLabel());
                statusColor=0xffdcd7cf;
            } else {
                statusText=String.format(Locale.ROOT,"EP%02d · %s · %s",selectedChapter,e.dataDir,shortStatusText(sl.status));
                statusColor=sl.status==ChapterStatus.READY ? 0xffdcd7cf : sl.status==ChapterStatus.VERIFYING ? 0xfff3c98b : 0xaad0cac2;
            }
            statusText=ellipsizeLogical(statusText,maxStatusWidth,15f,mono);
            setupText(15f,statusColor,mono,Paint.Align.LEFT,1.4f,0.8f,0x99000000);
            c.drawText(statusText,u(heroLeft+2f),u(statusBaseline),paint);
            // Primary and secondary buttons (text strictly centered inside shared rects).
            boolean ready=!busy && !archiveBusy && sl.status==ChapterStatus.READY && sl.root!=null;
            clearPaintEffects();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ready ? 0xffeee8dd : 0x66202020);
            toPx(startRect,tmpRect);
            c.drawRoundRect(tmpRect,u(3f),u(3f),paint);
            setupText(18f,ready ? 0xff141313 : 0xff9a958f,mono,Paint.Align.CENTER,0f,0f,0);
            c.drawText(busy ? "正在启动…" : "开始游戏",u(startRect.centerX()),u(baselineCentered(startRect.centerY(),18f,mono)),paint);
            clearPaintEffects();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f,u(1f)));
            paint.setColor(0x88f0ebe5);
            toPx(pickRect,tmpRect);
            c.drawRoundRect(tmpRect,u(3f),u(3f),paint);
            setupText(16f,0xd8eee8df,mono,Paint.Align.CENTER,1.0f,0.6f,0x66000000);
            c.drawText("选择数据目录",u(pickRect.centerX()),u(baselineCentered(pickRect.centerY(),16f,mono)),paint);
            // Bottom gesture hint.
            setupText(11f,0xffb8b2a8,mono,Paint.Align.LEFT,1.0f,0.5f,0x80000000);
            c.drawText("单点选择 · 右侧工具 · 上下滑历史 · 三指强制快进",u(heroLeft),u(hintBaseline),paint);
        }
        private void drawDrawer(Canvas c,float w,float h,float lw) {
            float pw=panelWidthPx, left=-pw+pw*drawer;
            clearPaintEffects();
            paint.setStyle(Paint.Style.FILL);
            int scrimAlpha=Math.round(0x80*Math.max(0f,Math.min(1f,drawer)));
            float scrimLeft=Math.max(0f,left+pw);
            if (scrimLeft<w && scrimAlpha>0) {
                paint.setColor(scrimAlpha<<24);
                c.drawRect(scrimLeft,0,w,h,paint);
            }
            paint.setColor(0xf8060606);
            c.drawRect(left,0,left+pw,h,paint);
            float panelL=toLogical(pw);
            float x=toLogical(left)+padL;
            float highlightR=Math.min(x+Math.max(240f,panelL-padL-28f),toLogical(left+pw)-14f);
            setupText(23f,0xfff1ebe1,serif,Paint.Align.LEFT,0f,0f,0);
            c.drawText("选择章节",x*w/lw,u(drawerTitleBaseline),paint);
            setupText(12f,0x99aca59b,mono,Paint.Align.LEFT,0f,0f,0);
            c.drawText("点击章节后抽屉自动收起",x*w/lw,u(drawerSubBaseline),paint);
            fillRectL(c,x,drawerDividerY,Math.min(x+220f,highlightR),drawerDividerY+1f,0x667e3638);
            String[] labels={"出题篇","解题篇"};
            for (int g=0;g<2;++g) {
                setupText(12f,0xffb55c5c,mono,Paint.Align.LEFT,0f,0f,0);
                c.drawText(labels[g],u(x),u(drawerGroupBaselines[g]),paint);
                for (int k=0;k<4;++k) {
                    int idx=g*4+k, ch=idx+1;
                    ChapterSlot sl=chapterSlots[idx];
                    ChapterRegistry.Entry e=ChapterRegistry.forChapter(ch);
                    RectF row=drawerRowRects[idx];
                    boolean selected=ch==selectedChapter;
                    if (selected) {
                        fillRectL(c,x,row.top+2f,x+2.5f,row.bottom-2f,0xff9e3036);
                        fillRectL(c,x+10f,row.top+1f,highlightR,row.bottom-1f,0x16f7f4ee);
                    }
                    int col;
                    if (sl.status==ChapterStatus.UNBOUND) col=0x779f9a93;
                    else if (sl.status==ChapterStatus.ERROR) col=0xfff49a9a;
                    else if (sl.status==ChapterStatus.VERIFYING) col=0xfff3c98b;
                    else col=0xffeee7dc;
                    float rowCenter=row.centerY();
                    setupText(14f,col,mono,Paint.Align.LEFT,0f,0f,0);
                    c.drawText(String.format(Locale.ROOT,"%02d",ch),u(x+14f),u(baselineCentered(rowCenter,14f,mono)),paint);
                    setupText(19f,col,serif,Paint.Align.LEFT,0f,0f,0);
                    c.drawText(e.displayTitle,u(x+62f),u(baselineCentered(rowCenter,19f,serif)),paint);
                    if (sl.status==ChapterStatus.UNBOUND) {
                        setupText(15f,0x888f8a83,mono,Paint.Align.RIGHT,0f,0f,0);
                        c.drawText("⌑",u(highlightR-10f),u(baselineCentered(rowCenter,15f,mono)),paint);
                    } else if (sl.status==ChapterStatus.ERROR) {
                        setupText(12f,0xfff49a9a,mono,Paint.Align.RIGHT,0f,0f,0);
                        c.drawText("异常",u(highlightR-10f),u(baselineCentered(rowCenter,12f,mono)),paint);
                    } else if (sl.status==ChapterStatus.VERIFYING) {
                        setupText(12f,0xfff3c98b,mono,Paint.Align.RIGHT,0f,0f,0);
                        c.drawText("校验中",u(highlightR-10f),u(baselineCentered(rowCenter,12f,mono)),paint);
                    } else if (!sl.warning.isEmpty()) {
                        setupText(12f,0xfff3c98b,mono,Paint.Align.RIGHT,0f,0f,0);
                        c.drawText("风险",u(highlightR-10f),u(baselineCentered(rowCenter,12f,mono)),paint);
                    }
                }
            }
        }
        private void startDrawer(boolean open) {
            drawerOpen=open;
            if (drawerAnimator!=null) {
                ValueAnimator prev=drawerAnimator;
                drawerAnimator=null;
                prev.cancel();
            }
            float from=drawer, to=open ? 1f : 0f;
            if (Math.abs(to-from)<0.001f) { drawer=to; invalidate(); return; }
            final ValueAnimator anim=ValueAnimator.ofFloat(from,to);
            anim.setDuration(220);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                if (drawerAnimator!=anim) return;
                drawer=(Float)a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;
                @Override public void onAnimationCancel(Animator a) { cancelled=true; }
                @Override public void onAnimationEnd(Animator a) {
                    if (cancelled || drawerAnimator!=anim) return;
                    drawerAnimator=null;
                    drawer=to;
                    drawerOpen=open;
                    invalidate();
                }
            });
            drawerAnimator=anim;
            anim.start();
        }
        private int hitTest(float px,float py) {
            float w=getWidth(), h=getHeight();
            if (w<=0f || h<=0f) return HIT_NONE;
            computeLayout(w,h);
            float xx=toLogical(px), yy=toLogical(py);
            if (drawer>0.02f || drawerOpen) {
                if (drawer<0.5f) return HIT_NONE;
                if (px>panelWidthPx) return HIT_DRAWER_OUTSIDE;
                for (int i=0;i<drawerRowRects.length;++i) {
                    if (drawerRowRects[i].contains(xx,yy)) return HIT_DRAWER_CH_BASE+i;
                }
                return HIT_NONE;
            }
            if (pickerRect.contains(xx,yy)) return HIT_PICKER;
            for (int i=0;i<toolRects.length;++i) {
                if (toolRects[i].contains(xx,yy)) return HIT_IMPORT+i;
            }
            if (startHit.contains(xx,yy)) return HIT_START;
            if (pickHit.contains(xx,yy)) return HIT_PICK;
            return HIT_NONE;
        }
        private void dispatchHit(int target) {
            if (target==HIT_DRAWER_OUTSIDE) { startDrawer(false); return; }
            if (target>=HIT_DRAWER_CH_BASE && target<HIT_DRAWER_CH_BASE+8) { selectChapter(target-HIT_DRAWER_CH_BASE+1); return; }
            switch (target) {
                case HIT_PICKER: startDrawer(true); break;
                case HIT_IMPORT: pickImportSaves(); break;
                case HIT_EXPORT: pickExportSaves(); break;
                case HIT_DIAG: launcherDiagnostics(); break;
                case HIT_START: startSelectedChapter(); break;
                case HIT_PICK: pick(); break;
                default: break;
            }
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            int action=event.getActionMasked();
            if (action==MotionEvent.ACTION_DOWN) {
                downTarget=hitTest(event.getX(),event.getY());
                return true;
            }
            if (action==MotionEvent.ACTION_CANCEL) {
                downTarget=HIT_NONE;
                return true;
            }
            if (action==MotionEvent.ACTION_UP) {
                int target=downTarget;
                downTarget=HIT_NONE;
                if (target!=HIT_NONE && target==hitTest(event.getX(),event.getY())) {
                    dispatchHit(target);
                }
                return true;
            }
            return true;
        }
    }
    private int chapterBgResId(int chapter) {
        return getResources().getIdentifier("bg_ep0"+chapter,"drawable",getPackageName());
    }
    private Drawable loadChapterBgDrawable(int chapter,boolean[] isFallback) {
        int resId=chapterBgResId(chapter);
        if (resId!=0) {
            try {
                Drawable d=getResources().getDrawable(resId,getTheme());
                if (d!=null) { isFallback[0]=false; return d; }
            } catch (RuntimeException ignored) { }
        }
        isFallback[0]=true;
        int idx=clampChapter(chapter)-1;
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR,CHAPTER_GRADIENTS[idx]);
    }
    private void applyChapterBackground(int chapter,boolean animate) {
        if (bgCurr==null || bgPrev==null) return;
        boolean[] fallback={false};
        if (displayedBgChapter==chapter && !animate) return;
        Drawable next=loadChapterBgDrawable(chapter,fallback);
        if (bgAnimator!=null) { bgAnimator.cancel(); bgAnimator=null; }
        Drawable previous=bgCurr.getDrawable();
        if (animate && previous!=null && displayedBgChapter!=chapter && !(displayedBgFallback && fallback[0])) {
            bgPrev.setImageDrawable(previous);
            bgPrev.setAlpha(1f);
            bgCurr.setImageDrawable(next);
            bgCurr.setAlpha(0f);
            ValueAnimator anim=ValueAnimator.ofFloat(0f,1f);
            anim.setDuration(BG_CROSSFADE_MS);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                float t=(Float)a.getAnimatedValue();
                if (bgCurr!=null) bgCurr.setAlpha(t);
                if (bgPrev!=null) bgPrev.setAlpha(1f-t);
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private void finishFade() {
                    if (bgCurr!=null) bgCurr.setAlpha(1f);
                    if (bgPrev!=null) { bgPrev.setAlpha(0f); bgPrev.setImageDrawable(null); }
                    if (bgAnimator==anim) bgAnimator=null;
                }
                @Override public void onAnimationEnd(Animator animation) { finishFade(); }
                @Override public void onAnimationCancel(Animator animation) { finishFade(); }
            });
            bgAnimator=anim;
            anim.start();
        } else {
            bgPrev.setAlpha(0f);
            bgPrev.setImageDrawable(null);
            bgCurr.setImageDrawable(next);
            bgCurr.setAlpha(1f);
        }
        displayedBgChapter=chapter;
        displayedBgFallback=fallback[0];
    }
    private int statusColor(ChapterStatus st) {
        switch (st) {
            case READY: return STATUS_READY;
            case VERIFYING: return STATUS_VERIFYING;
            case ERROR: return STATUS_ERROR;
            default: return STATUS_UNBOUND;
        }
    }
    private String shortStatusText(ChapterStatus st) {
        switch (st) {
            case READY: return "已就绪";
            case VERIFYING: return "校验中…";
            case ERROR: return "校验失败";
            default: return "待授权";
        }
    }
    private String heroStatusLabel(ChapterSlot slot,ChapterRegistry.Entry entry) {
        if (launcherTransientNote!=null) return launcherTransientNote;
        switch (slot.status) {
            case READY: return "数据已就绪 · "+entry.dataDir;
            case VERIFYING: return "正在校验 "+entry.dataDir+"…";
            case ERROR: return slot.message.isEmpty() ? "校验失败 · 请重新选择 "+entry.dataDir : slot.message;
            default: return "待授权 · 请选择 "+entry.dataDir;
        }
    }
    private void updateLauncherUi() { if (launcherSurface!=null) launcherSurface.invalidate(); }
    private void rebuildPickerGrid() { if (launcherSurface!=null) launcherSurface.invalidate(); }
    private void togglePicker() { if (launcherSurface!=null) setPickerVisible(!launcherSurface.drawerOpen); }
    private void setPickerVisible(boolean visible) { if (launcherSurface!=null) launcherSurface.startDrawer(visible); }
    private void selectChapter(int chapter) { int next=clampChapter(chapter); selectedChapter=next; launcherTransientNote=null; getPreferences(0).edit().putInt(PREF_SELECTED_CHAPTER,next).apply(); setPickerVisible(false); applyChapterBackground(next,true); updateLauncherUi(); }
    private void startSelectedChapter() {
        if (busy || archiveBusy || destroyed) return;
        ChapterSlot slot=chapterSlots[selectedChapter-1];
        if (slot.status!=ChapterStatus.READY || slot.root==null) return;
        launcherTransientNote=null;
        input=slot.data;
        root=slot.root;
        preparedAtlas=slot.atlas;
        if (selectedChapter==8) {
            UiAtlas donor=null;
            for (int chapter : ChapterRegistry.EP08_UI_DONORS) {
                ChapterSlot candidate=chapterSlots[chapter-1];
                if (ChapterRegistry.forChapter(chapter).nativeChineseUi() &&
                        candidate.status==ChapterStatus.READY && candidate.atlas!=null &&
                        candidate.atlas.get("title","start_normal")!=null) {
                    donor=candidate.atlas;
                    break;
                }
            }
            preparedAtlas=UiAtlas.chineseEp08(preparedAtlas,donor);
        }
        start(-1,false);
    }
    private void pick() {
        if (archiveBusy || busy) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),SELECT_TREE);
    }
    private void pickImportSaves() {
        if (archiveBusy || busy || running) return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent,IMPORT_SAVES);
    }
    private void pickExportSaves() {
        if (archiveBusy || busy || running) return;
        if (!SaveArchive.hasAnySaves(getFilesDir())) {
            showLauncherDialog(new AlertDialog.Builder(this)
                    .setTitle("暂无可导出的存档")
                    .setMessage("当前应用内还没有已保存的游戏进度。请先进入游戏保存后再导出备份。")
                    .setPositiveButton("确定",null).create());
            return;
        }
        String stamp=new SimpleDateFormat("yyyyMMdd",Locale.ROOT).format(new Date());
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE,"寒蝉鸣泣之时-存档备份-"+stamp+".zip");
        startActivityForResult(intent,EXPORT_SAVES);
    }
    private static String formatBytes(long bytes) {
        if (bytes<1024) return bytes+" B";
        if (bytes<1024*1024) return String.format(Locale.ROOT,"%.1f KB",bytes/1024.0);
        return String.format(Locale.ROOT,"%.2f MB",bytes/(1024.0*1024.0));
    }
    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if (result!=RESULT_OK || data==null || data.getData()==null) return;
        Uri uri=data.getData();
        if (code==SELECT_TREE) {
            try {
                getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                bindPickedTree(selectedChapter,uri);
            } catch (SecurityException ex) {
                launcherTransientNote="没有持久读取权限，请重新选择本机文件夹。";
                updateLauncherUi();
            }
        } else if (code==EXPORT_SAVES) {
            runExportSaves(uri);
        } else if (code==IMPORT_SAVES) {
            runImportSaves(uri);
        }
    }
    private OutputStream openExportStream(Uri uri) throws java.io.FileNotFoundException {
        try {
            OutputStream out=getContentResolver().openOutputStream(uri,"wt");
            if (out!=null) return out;
        } catch (IllegalArgumentException ignored) { }
        return getContentResolver().openOutputStream(uri,"w");
    }
    private void runExportSaves(Uri uri) {
        if (running || bridge!=null || archiveBusy) return;
        archiveBusy=true; launcherTransientNote="正在导出存档备份…"; updateLauncherUi();
        worker.post(() -> {
            SaveArchive.Result res;
            try (OutputStream out=openExportStream(uri)) {
                if (out==null) res=SaveArchive.Result.error("无法打开目标文件进行写入。");
                else res=SaveArchive.exportAll(getFilesDir(),out);
            } catch (Exception e) {
                res=SaveArchive.Result.error("导出存档失败："+e.getClass().getSimpleName());
            }
            final SaveArchive.Result finalRes=res;
            runOnUiThread(() -> {
                if (destroyed) return;
                archiveBusy=false;
                launcherTransientNote=null;
                updateLauncherUi();
                String body=finalRes.ok
                        ? finalRes.message+"\n数据体积："+formatBytes(finalRes.bytes)
                        : finalRes.message;
                showLauncherDialog(new AlertDialog.Builder(this)
                        .setTitle(finalRes.ok ? "导出完成" : "导出失败")
                        .setMessage(body)
                        .setPositiveButton("确定",null).create());
            });
        });
    }
    private void runImportSaves(Uri uri) {
        if (running || bridge!=null || archiveBusy) return;
        archiveBusy=true; launcherTransientNote="正在校验并导入存档…"; updateLauncherUi();
        worker.post(() -> {
            SaveArchive.Result res;
            try (InputStream in=getContentResolver().openInputStream(uri)) {
                if (in==null) res=SaveArchive.Result.error("无法读取所选备份文件。");
                else res=SaveArchive.importArchive(getFilesDir(),in);
            } catch (Exception e) {
                res=SaveArchive.Result.error("导入存档失败："+e.getClass().getSimpleName());
            }
            final SaveArchive.Result finalRes=res;
            runOnUiThread(() -> {
                if (destroyed) return;
                archiveBusy=false;
                launcherTransientNote=null;
                updateLauncherUi();
                String body=finalRes.ok
                        ? finalRes.message+"\n还原体积："+formatBytes(finalRes.bytes)+"\n会完整替换备份中所含章节的存档目录（含全局档与缩略图），其余章节不受影响。"
                        : finalRes.message;
                showLauncherDialog(new AlertDialog.Builder(this)
                        .setTitle(finalRes.ok ? "导入完成" : "导入失败")
                        .setMessage(body)
                        .setPositiveButton("确定",null).create());
            });
        });
    }
    private void scanPersistedChapters() {
        if (persistedScanStarted) return;
        persistedScanStarted=true;
        final SharedPreferences prefs=getPreferences(0);
        final boolean hasSelectedPref=prefs.contains(PREF_SELECTED_CHAPTER);
        final String legacy=prefs.getBoolean(PREF_LEGACY_MIGRATED,false) ? null : prefs.getString(PREF_LEGACY_TREE,null);
        final String[] snapshotUris=new String[8];
        final int[] snapshotTokens=new int[8];
        // Mark all persisted slots as VERIFYING right away so the UI stays informative.
        for (int ch=1;ch<=8;++ch) {
            ChapterSlot slot=chapterSlots[ch-1];
            snapshotUris[ch-1]=slot.uri;
            if (slot.uri!=null && slot.status!=ChapterStatus.READY) {
                slot.status=ChapterStatus.VERIFYING;
                slot.message="";
                slot.warning="";
                snapshotTokens[ch-1]=++slot.verifyToken;
            }
        }
        updateLauncherUi();

        final int first=selectedChapter;
        worker.post(() -> {
            if (legacy!=null && !legacy.isEmpty()) {
                migrateLegacyTree(prefs,legacy,hasSelectedPref);
            }
            if (snapshotTokens[first-1]!=0) verifyStoredChapter(first,snapshotUris[first-1],snapshotTokens[first-1]);
            for (int ch=1;ch<=8;++ch) {
                if (ch!=first && snapshotTokens[ch-1]!=0) {
                    verifyStoredChapter(ch,snapshotUris[ch-1],snapshotTokens[ch-1]);
                }
            }
        });
    }
    private void migrateLegacyTree(SharedPreferences prefs,String legacy,boolean hasSelectedPref) {
        try {
            TreeData candidate=new TreeData(getApplicationContext(),Uri.parse(legacy));
            int detected=clampChapter(candidate.profile().chapter);
            String key=treePrefKey(detected);
            String existing=prefs.getString(key,null);
            SharedPreferences.Editor ed=prefs.edit();
            ed.putBoolean(PREF_LEGACY_MIGRATED,true).remove(PREF_LEGACY_TREE);
            if (existing==null || existing.isEmpty()) {
                File prepared=candidate.prepare();
                UiAtlas atlas=UiAtlas.load(candidate);
                ed.putString(key,legacy);
                if (!hasSelectedPref) ed.putInt(PREF_SELECTED_CHAPTER,detected);
                ed.apply();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    ChapterSlot slot=chapterSlots[detected-1];
                    if (slot.uri!=null && !slot.uri.equals(legacy)) return;
                    slot.verifyToken++;
                    slot.uri=legacy;
                    slot.data=candidate;
                    slot.root=prepared;
                    slot.atlas=atlas;
                    slot.status=ChapterStatus.READY;
                    slot.message="";
                    slot.warning=candidate.scriptWarning();
                    if (!hasSelectedPref && !running) {
                        selectedChapter=detected;
                        applyChapterBackground(detected,true);
                    }
                    updateLauncherUi();
                });
                return;
            }
            ed.apply();
        } catch (Exception e) {
            prefs.edit().putBoolean(PREF_LEGACY_MIGRATED,true).remove(PREF_LEGACY_TREE).apply();
            runOnUiThread(() -> {
                if (destroyed || running) return;
                if (chapterSlots[0].uri==null) {
                    chapterSlots[0].status=ChapterStatus.ERROR;
                    chapterSlots[0].message="旧授权目录已失效，请重新选择 HigurashiEp01_Data";
                    updateLauncherUi();
                }
            });
        }
    }
    private void verifyStoredChapter(int chapter,String savedUri,int token) {
        if (destroyed || savedUri==null || savedUri.isEmpty()) return;
        ChapterSlot slot=chapterSlots[chapter-1];
        final long begin=SystemClock.elapsedRealtime();
        try {
            TreeData candidate=new TreeData(getApplicationContext(),Uri.parse(savedUri));
            int detected=candidate.profile().chapter;
            if (detected!=chapter) {
                throw new IllegalStateException("目录实际为第 "+detected+" 章");
            }
            File prepared=candidate.prepare();
            UiAtlas atlas=UiAtlas.load(candidate);
            runOnUiThread(() -> {
                if (destroyed || token!=slot.verifyToken) return;
                slot.data=candidate;
                slot.root=prepared;
                slot.atlas=atlas;
                slot.status=ChapterStatus.READY;
                slot.message="";
                slot.warning=candidate.scriptWarning();
                Log.i("HiguPerf","prepareEp0"+chapter+"Ms="+(SystemClock.elapsedRealtime()-begin));
                if (!running) updateLauncherUi();
            });
        } catch (Exception e) {
            String detail=e.getMessage()!=null && !e.getMessage().isEmpty()
                    ? e.getMessage() : e.getClass().getSimpleName();
            runOnUiThread(() -> {
                if (destroyed || token!=slot.verifyToken) return;
                slot.status=ChapterStatus.ERROR;
                slot.message="授权失效或文件不符 · "+detail;
                if (!running) updateLauncherUi();
            });
        }
    }
    private void bindPickedTree(int expectedChapter,Uri uri) {
        final ChapterSlot expectedSlot=chapterSlots[expectedChapter-1];
        final int token=++expectedSlot.verifyToken;
        final boolean hadReady=expectedSlot.status==ChapterStatus.READY && expectedSlot.root!=null;
        launcherTransientNote=null;
        if (!hadReady) {
            expectedSlot.status=ChapterStatus.VERIFYING;
            expectedSlot.message="";
            expectedSlot.warning="";
        } else {
            launcherTransientNote="正在校验所选目录…";
        }
        updateLauncherUi();
        final long begin=SystemClock.elapsedRealtime();
        worker.post(() -> {
            try {
                TreeData candidate=new TreeData(getApplicationContext(),uri);
                int detected=candidate.profile().chapter;
                File prepared=candidate.prepare();
                UiAtlas atlas=UiAtlas.load(candidate);
                Log.i("HiguPerf","bindEp0"+detected+"Ms="+(SystemClock.elapsedRealtime()-begin));
                runOnUiThread(() -> {
                    if (destroyed || token!=expectedSlot.verifyToken) return;
                    launcherTransientNote=null;
                    if (detected==expectedChapter) {
                        commitChapterBinding(expectedChapter,uri.toString(),candidate,prepared,atlas);
                    } else {
                        if (!hadReady) {
                            expectedSlot.status=ChapterStatus.UNBOUND;
                            expectedSlot.message="";
                            expectedSlot.warning="";
                        }
                        ChapterRegistry.Entry selEntry=ChapterRegistry.forChapter(expectedChapter);
                        ChapterRegistry.Entry detEntry=ChapterRegistry.forChapter(detected);
                        updateLauncherUi();
                        showLauncherDialog(new AlertDialog.Builder(this)
                                .setTitle("目录章节不匹配")
                                .setMessage("当前选择的是第 "+expectedChapter+" 章「"+selEntry.displayTitle
                                        +"」，但所选目录是第 "+detected+" 章「"+detEntry.displayTitle
                                        +"」（"+detEntry.dataDir+"）。\n\n是否改将此目录绑定到第 "+detected+" 章并切换过去？（不会自动进入游戏）")
                                .setPositiveButton("绑定到第 "+detected+" 章",(d,w) -> {
                                    commitChapterBinding(detected,uri.toString(),candidate,prepared,atlas);
                                    selectChapter(detected);
                                })
                                .setNegativeButton("取消",(d,w) -> {
                                    if (!hadReady) {
                                        expectedSlot.status=ChapterStatus.ERROR;
                                        expectedSlot.message="章节不匹配：检测到 "+detEntry.dataDir;
                                        expectedSlot.warning="";
                                        updateLauncherUi();
                                    }
                                }).create());
                    }
                });
            } catch (Exception e) {
                String detail=e.getMessage()!=null && !e.getMessage().isEmpty()
                        ? e.getMessage() : e.getClass().getSimpleName();
                runOnUiThread(() -> {
                    if (destroyed || token!=expectedSlot.verifyToken) return;
                    launcherTransientNote=null;
                    if (!hadReady) {
                        expectedSlot.status=ChapterStatus.ERROR;
                        expectedSlot.message="校验失败："+detail;
                        expectedSlot.warning="";
                    }
                    updateLauncherUi();
                    showLauncherDialog(new AlertDialog.Builder(this)
                            .setTitle("未能验证章节目录")
                            .setMessage("请确认选择了完整的 HigurashiEp0X_Data 文件夹，且已安装匹配版本补丁。\n\n原因："+detail)
                            .setPositiveButton("确定",null).create());
                });
            }
        });
    }
    private void commitChapterBinding(int chapter,String uriStr,TreeData data,File prepared,UiAtlas atlas) {
        ChapterSlot slot=chapterSlots[chapter-1];
        slot.verifyToken++;
        slot.uri=uriStr;
        slot.data=data;
        slot.root=prepared;
        slot.atlas=atlas;
        slot.status=ChapterStatus.READY;
        slot.message="";
        slot.warning=data.scriptWarning();
        getPreferences(0).edit().putString(treePrefKey(chapter),uriStr).apply();
        if (!running) updateLauncherUi();
    }
    private void start(int checkpoint,boolean load) {
        if (busy || root==null || destroyed) return;
        if (running) home("数据已就绪");
        final File files=root; final TreeData tree=input;
        final ChapterRegistry.Entry entry=tree==null ? null : tree.profile();
        int id=++generation; busy=true;
        launcherTransientNote=checkpoint<0 ? "正在进入"+(entry==null ? "游戏" : entry.displayTitle)+"…"
                : load ? "正在读取隔离样片…" : "正在定位第四日诊断点…";
        updateLauncherUi();
        worker.post(() -> {
            if (id!=generation) return;
            try {
                // -1 is always the real init/flow and the existing normal namespace.
                int chapter=entry==null ? 1 : entry.chapter;
                String dataId=tree==null ? DataProfile.ID : tree.runtimeDataId();
                Bridge b=new Bridge(getApplicationContext(),tree,files,load && checkpoint>=0 ? -2 : checkpoint,chapter,dataId);
                if (destroyed || id!=generation) { b.dispose(); return; }
                bridge=b; engineHold=0;
                b.setAudioFrameListener(() -> refreshAudioFrame(b,id));
                b.foreground(active); b.pause(!active);
                Bridge.Screen screen=b.step(load ? LOAD : TICK,0);
                if (load && !screen.json.optBoolean("loaded")) throw new IllegalStateException("day4 slot 01 unavailable");
                engineFrame=screen; long serial=++engineSerial;
                final boolean isDay4=checkpoint>=0;
                runOnUiThread(() -> {
                    if (destroyed || id!=generation) return;
                    sessionChapter=chapter; sessionDataId=dataId; sessionDay4=isDay4;
                    running=true; busy=false; launcherTransientNote=null;
                    releaseLauncher(); buildStage(); resetPerf(); resetClock();
                    install(screen,serial); refresh();
                });
            } catch (Exception | LinkageError e) { error(id,e); }
        });
    }
    private void error(int id,Throwable ex) {
        runOnUiThread(() -> {
            if (destroyed || id!=generation) return;
            Log.e("HiguPerf","sessionFailure="+ex.getClass().getSimpleName()+" "+frameLocation());
            home("运行中断 · "+ex.getClass().getSimpleName());
        });
    }
    private void buildStage() {
        stageFrame=new FrameLayout(this);
        stageFrame.setBackgroundColor(Color.BLACK); stageFrame.setMotionEventSplittingEnabled(false);
        stage=new Stage(); stageFrame.addView(stage,new FrameLayout.LayoutParams(-1,-1));
        stageFrame.setOnApplyWindowInsetsListener((v,insets) -> {
            int l=0,t=0,r=0,b=0;
            if (Build.VERSION.SDK_INT>=30) {
                Insets safe=insets.getInsets(WindowInsets.Type.displayCutout());
                l=safe.left; t=safe.top; r=safe.right; b=safe.bottom;
            } else if (Build.VERSION.SDK_INT>=28) {
                DisplayCutout cutout=insets.getDisplayCutout();
                if (cutout!=null) { l=cutout.getSafeInsetLeft(); t=cutout.getSafeInsetTop(); r=cutout.getSafeInsetRight(); b=cutout.getSafeInsetBottom(); }
            }
            if (stage!=null) stage.setCutouts(l,t,r,b);
            return insets;
        });
        setContentView(stageFrame); fullscreen(); stageFrame.requestApplyInsets();
    }

    private boolean interactive() { return active && windowFocused && !destroyed; }
    private Kind kind() { return ui==null ? Kind.NORMAL : ui.current().kind; }
    private boolean atEngine() { return ui!=null && ui.depth()==1 && prompt==null; }
    private boolean canInteract() {
        return running && interactive() && last!=null && !busy && !awaitingTitle && kind()!=Kind.HOST_MENU;
    }
    private int tickOperation() {
        if (!running || !interactive() || last==null || busy) return -1;
        if (kind()==Kind.HISTORY && prompt==null && last.optBoolean("historyTick") && !last.optBoolean("historyPaused"))
            return Bridge.HISTORY_POLL;
        return atEngine() && kind()==Kind.NORMAL && last.optBoolean("tick") ? TICK : -1;
    }
    private void resetClock() { lastTick=SystemClock.uptimeMillis(); }
    private void stopTicks() {
        ++tickEpoch;
        if (stage!=null) stage.removeCallbacks(tick);
        tickPosted=false;
    }
    private boolean pulseTick(int op) {
        return op==TICK && !last.optBoolean("lipOnlyTick");
    }
    private void wakeTick() {
        int op=tickOperation();
        if (!FrameControls.queueTick(op>=0,pulseTick(op),ticking,tickPosted)) return;
        long delay=FrameControls.tickDelay(op==Bridge.HISTORY_POLL,last.optBoolean("lipOnlyTick"),
                SystemClock.uptimeMillis()-lastTick);
        tickPosted=true;
        if (pulseTick(op)) stage.postOnAnimation(tick); else stage.postDelayed(tick,delay);
    }
    private void tick() {
        tickPosted=false;
        final int op=tickOperation();
        if (op<0) return;
        if (ticking) { wakeTick(); return; }
        long now=SystemClock.uptimeMillis();
        if (FrameControls.tickDelay(op==Bridge.HISTORY_POLL,last.optBoolean("lipOnlyTick"),now-lastTick)>0) {
            wakeTick();
            return;
        }
        final long epoch=tickEpoch;
        int id=generation; Bridge b=bridge;
        if (b==null) return;
        int dt=(int)Math.min(100,Math.max(0,now-lastTick));
        long queued=SystemClock.elapsedRealtimeNanos();
        lastTick=now; ticking=true;
        // Register the next display pulse now, before the worker and UI handoff.
        if (pulseTick(op)) wakeTick();
        worker.post(() -> {
            if (bridge!=b || id!=generation) return;
            if (!active || !windowFocused || epoch!=tickEpoch) {
                runOnUiThread(() -> { if (id==generation) { ticking=false; refresh(); } });
                return;
            }
            long begin=SystemClock.elapsedRealtimeNanos();
            try {
                long target=wantedHold;
                if (engineHold!=0 && (target!=engineHold || !forceAllowed)) {
                    releaseEngineHold(b);
                } else if (target!=0 && forceAllowed && active && windowFocused
                        && engineFrame!=null && canForce(engineFrame.json)
                        && (engineHold!=target || !engineFrame.json.optBoolean("forced"))) {
                    String state=holdStateKey(engineFrame.json);
                    if (refusedHoldEpoch!=target || !state.equals(refusedHoldState)) {
                        Bridge.Screen engaged=b.step(FORCE_SKIP,1);
                        engineFrame=engaged;
                        if (engaged.json.optBoolean("forced") && wantedHold==target && forceAllowed && active && windowFocused) {
                            engineHold=target;
                            refusedHoldEpoch=0; refusedHoldState=null;
                        } else if (engaged.json.optBoolean("forced")) {
                            releaseEngineHold(b);
                        } else {
                            engineHold=0;
                            refusedHoldEpoch=target;
                            refusedHoldState=holdStateKey(engaged.json);
                        }
                    }
                }
                Bridge.Screen result=b.step(op,dt);
                if (!result.json.optBoolean("forced")) engineHold=0;
                engineFrame=result; long serial=++engineSerial;
                long completed=SystemClock.elapsedRealtimeNanos();
                runOnUiThread(() -> {
                    if (id!=generation) return;
                    ticking=false;
                    lastWorkerQueueNanos=begin-queued;
                    lastUiHandoffNanos=SystemClock.elapsedRealtimeNanos()-completed;
                    recordWorker(completed-begin);
                    install(result,serial);
                    refresh();
                });
            } catch (Exception e) { error(id,e); }
        });
    }
    // Called on the game looper after the current player's focus or pause state changes.
    private void refreshAudioFrame(Bridge b,int id) {
        if (b==null || bridge!=b || id!=generation || !active) return;
        try {
            Bridge.Screen screen=b.step(Bridge.REFRESH,0);
            engineFrame=screen; long serial=++engineSerial;
            runOnUiThread(() -> {
                if (id!=generation || !active || !running) return;
                install(screen,serial); refresh();
            });
        } catch (Exception e) { error(id,e); }
    }
    private interface FrameGuard { boolean matches(JSONObject frame); }
    private enum HistoryAudio { KEEP, OPEN, CLOSE }
    private boolean command(int op,int value,FrameGuard guard,HistoryAudio history,Consumer<JSONObject> done) {
        Bridge b=bridge;
        if (!canInteract() || b==null) return false;
        final int id=generation;
        stopTicks(); busy=true; stage.controls.setBusy(true); stage.suspendGesture(); updateInputGate();
        worker.post(() -> {
            if (id!=generation || bridge!=b) return;
            long begin=SystemClock.elapsedRealtimeNanos();
            try {
                if (engineHold!=0) releaseEngineHold(b);
                Bridge.Screen result=null;
                boolean inputValid=(op!=LEFT && op!=HISTORY_VOICE) || (active && windowFocused);
                if (inputValid && (guard==null || (engineFrame!=null && guard.matches(engineFrame.json)))) {
                    if (history==HistoryAudio.OPEN) b.setHistoryOpen(true);
                    try { result=b.step(op,value); }
                    finally { if (history==HistoryAudio.CLOSE) b.setHistoryOpen(false); }
                    if (history==HistoryAudio.CLOSE) result=b.step(Bridge.REFRESH,0);
                    engineFrame=result;
                }
                final Bridge.Screen screen=result;
                long serial=++engineSerial, elapsed=SystemClock.elapsedRealtimeNanos()-begin;
                runOnUiThread(() -> {
                    if (id!=generation) return;
                    busy=false; stage.controls.setBusy(false); resetClock(); recordWorker(elapsed);
                    if (screen==null) expectedInputDrops++;
                    else if (op!=TITLE) install(screen,serial);
                    else if (screen.json.optBoolean("returned")) install(screen,serial,true);
                    if (done!=null && id==generation) done.accept(screen==null ? null : screen.json);
                    if (kind()!=Kind.NORMAL && kind()!=Kind.HISTORY) stage.invalidateSurface();
                    refresh();
                });
            } catch (Exception e) { error(id,e); }
        });
        return true;
    }
    private boolean command(int op,int value) { return command(op,value,null,HistoryAudio.KEEP,null); }
    private Bridge.Screen releaseEngineHold(Bridge b) throws Exception {
        Bridge.Screen s=b.step(FORCE_SKIP,0);
        engineFrame=s; engineHold=0; return s;
    }
    private boolean hasHoldToRelease() {
        return wantedHold!=0 || holdInFlight || (last!=null && last.optBoolean("forced"));
    }
    private static String holdStateKey(JSONObject j) {
        return j.optString("file")+":"+j.optInt("pc")+":"+j.optInt("page")+":"+j.optInt("ui")
                +":"+j.optInt("wait")+":"+(j.optBoolean("input") ? 1 : 0)+(j.optBoolean("canSkip") ? 1 : 0);
    }
    private void postEngageHold(long epoch) {
        Bridge b=bridge;
        if (b==null || !forceAllowed || !canInteract() || last==null || !canForce(last) || holdInFlight) return;
        final int id=generation;
        holdInFlight=true;
        engagedAttemptEpoch=epoch;
        engagedAttemptSerial=paintedSerial;
        stopTicks();
        worker.post(() -> {
            if (bridge!=b || id!=generation || wantedHold!=epoch || !forceAllowed || !active || !windowFocused
                    || engineFrame==null || !canForce(engineFrame.json)) {
                runOnUiThread(() -> { if (id==generation) { holdInFlight=false; refresh(); } });
                return;
            }
            try {
                Bridge.Screen screen=b.step(FORCE_SKIP,1);
                boolean ok=screen.json.optBoolean("forced");
                engineFrame=screen; engineHold=ok ? epoch : 0;
                if (ok) {
                    refusedHoldEpoch=0; refusedHoldState=null;
                    if (wantedHold!=epoch || !forceAllowed || !active || !windowFocused) {
                        screen=releaseEngineHold(b);
                    }
                } else {
                    refusedHoldEpoch=epoch;
                    refusedHoldState=holdStateKey(screen.json);
                }
                final Bridge.Screen delivered=screen;
                long serial=++engineSerial;
                runOnUiThread(() -> {
                    if (id!=generation) return;
                    holdInFlight=false;
                    engagedAttemptEpoch=epoch;
                    engagedAttemptSerial=serial;
                    install(delivered,serial); refresh();
                });
            } catch (Exception e) { error(id,e); }
        });
        wakeTick();
    }
    private void releaseHoldIfDisallowed() {
        Bridge b=bridge;
        if (b==null || forceAllowed || !hasHoldToRelease()) return;
        final int id=generation;
        worker.postAtFrontOfQueue(() -> {
            if (bridge!=b || id!=generation || forceAllowed) return;
            try {
                if (engineHold!=0 || (engineFrame!=null && engineFrame.json.optBoolean("forced"))) {
                    Bridge.Screen screen=releaseEngineHold(b); long serial=++engineSerial;
                    runOnUiThread(() -> {
                        if (id!=generation || !running) return;
                        install(screen,serial); refresh();
                    });
                }
            } catch (Exception e) { error(id,e); }
        });
    }
    private void force(boolean down,long epoch) {
        Bridge b=bridge;
        final int id=generation;
        if (down) {
            if (b==null || !canInteract()) return;
            wantedHold=epoch;
            engagedAttemptSerial=-1;
            if (forceAllowed && last!=null && canForce(last) && !last.optBoolean("forced")) {
                postEngageHold(epoch);
            }
        } else {
            // UP/CANCEL is independent of send, animation ticks and modal/lifecycle gates.
            if (wantedHold==epoch || epoch==0) {
                wantedHold=0;
                refusedHoldEpoch=0; refusedHoldState=null;
            }
            if (b==null) return;
            worker.postAtFrontOfQueue(() -> {
                if (bridge!=b) return;
                try {
                    if (engineHold!=0 && engineHold!=epoch && epoch!=0 && wantedHold==engineHold) return;
                    Bridge.Screen screen=releaseEngineHold(b); long serial=++engineSerial;
                    runOnUiThread(() -> {
                        if (id!=generation || !running) return;
                        install(screen,serial); refresh();
                    });
                } catch (Exception e) { error(id,e); }
            });
        }
    }
    private static boolean canForce(JSONObject j) { return j.optInt("ui")==0 && j.optBoolean("input") && j.optBoolean("canSkip"); }
    private void updateInputGate() {
        if (stage==null) return;
        boolean prevForceAllowed=forceAllowed;
        boolean accepts=running && interactive() && !busy && !awaitingTitle && kind()!=Kind.HOST_MENU
                && (kind()!=Kind.MOVIE || movieRun!=null);
        forceAllowed=accepts && atEngine() && kind()==Kind.NORMAL && last!=null && canForce(last);
        stage.controls.setAccepting(accepts);
        if (!forceAllowed && hasHoldToRelease() && (prevForceAllowed || (last!=null && last.optBoolean("forced")))) {
            releaseHoldIfDisallowed();
        } else if (forceAllowed && wantedHold!=0 && canInteract() && last!=null && canForce(last)
                && !last.optBoolean("forced") && !holdInFlight
                && (engagedAttemptEpoch!=wantedHold || engagedAttemptSerial!=paintedSerial)
                && (refusedHoldEpoch!=wantedHold || !holdStateKey(last).equals(refusedHoldState))) {
            postEngageHold(wantedHold);
        }
    }

    private enum Action {
        START(1,0), EXIT(1,-1), START_PREVIEW(2,1), BACK_PREVIEW(2,0), CONTINUE_CHAPTER(3,0),
        CHAPTER_TIPS(3,1), CHAPTER_ALL_TIPS(3,2), CLOSE_TIPS(4,-1), EXTRAS_TIPS(5,1),
        CAST_REVIEW(5,2), CLOSE_EXTRAS(5,-1), LANGUAGE(7,1), MOVIE_DONE(8,0);
        final int screen,result;
        Action(int screen,int result) { this.screen=screen; this.result=result; }
    }
    private static final class ScriptRequest {
        final Kind kind;
        final int code, arg, pc;
        final long id;
        final String file;
        final JSONArray choices, choiceIds, tips, fragments;
        ScriptRequest(JSONObject j) {
            code=j.optInt("ui"); arg=j.optInt("uiArg"); pc=j.optInt("pc"); file=j.optString("file");
            id=requestId(j); choices=j.optJSONArray("choices"); choiceIds=j.optJSONArray("choiceIds");
            tips=j.optJSONArray("tips"); fragments=j.optJSONArray("fragments");
            switch (code) {
                case 1: kind=Kind.TITLE_SCREEN; break;
                case 2: kind=Kind.CHAPTER_PREVIEW; break;
                case 3: kind=Kind.CHAPTER_SCREEN; break;
                case 4: kind=Kind.TIPS; break;
                case 5: case 9: kind=Kind.EXTRAS; break;
                case 6: case 7: kind=Kind.CHOICE; break;
                case 8: kind=Kind.MOVIE; break;
                default: kind=Kind.NORMAL;
            }
        }
        static long requestId(JSONObject j) { return j.optLong("uiRequestId",j.optLong("requestId",0)); }
        boolean matches(JSONObject j) {
            if (code!=j.optInt("ui")) return false;
            return code==0 || (id>0 ? id==requestId(j) : pc==j.optInt("pc") && file.equals(j.optString("file")));
        }
    }
    private void install(Bridge.Screen screen,long serial) { install(screen,serial,false); }
    private void install(Bridge.Screen screen,long serial,boolean returnedToTitle) {
        if (!running || serial<=paintedSerial) return;
        paintedSerial=serial;
        JSONObject frame=screen.json;
        // The accepted Title command can start with a timed ui=0 frame.
        awaitingTitle=(awaitingTitle || returnedToTitle) && frame.optInt("ui")==0;
        boolean load=frame.optBoolean("loaded");
        boolean changed=returnedToTitle || script==null || !script.matches(frame) || load;
        if (changed) {
            stopTicks();
            boolean wasForce=forceAllowed; forceAllowed=false;
            if (wasForce) releaseHoldIfDisallowed();
            stage.suspendGesture();
            prompt=null;
            if (movie!=null) locateMovieEnd(false);
            int prevCode=script==null ? -1 : script.code;
            script=new ScriptRequest(frame);
            if (load || returnedToTitle) { tipPages.reset(); fragmentPage=0; }
            if (script.kind==Kind.TIPS) tipPages.enter(script.arg,script.tips==null ? 0 : script.tips.length());
            else if (script.kind!=Kind.NORMAL && script.kind!=Kind.CHOICE) tipPages.reset();
            if (script.code==9) {
                int count=script.fragments==null ? 0 : script.fragments.length();
                int seed=prevCode==9 ? fragmentPage : frame.optInt("fragmentPage",0);
                fragmentPage=GameUiState.restoreListPage(seed,count);
            }
            GameUiState.Frame rootFrame=stateFrame(script.kind,frame);
            if (ui==null) ui=new GameUiState(rootFrame); else ui.replaceRoot(rootFrame);
            if (script.kind==Kind.MOVIE) movie=new MovieRequest(script,frame.optString("movie"),generation);
        }
        float oldWidth=last==null ? -1 : (float)last.optDouble("width",853.333);
        last=frame; stage.present(screen,changed);
        if (!frame.optBoolean("historyTick")) replaying=-1;
        if ((float)frame.optDouble("width",853.333)!=oldWidth) stage.resizeArea();
        if (frame.optBoolean("ended")) { finish(); return; }
        if (interactive() && !frame.optString("warning").isEmpty() && SystemClock.uptimeMillis()-lastNotice>3000) {
            notice(frame.optString("warning")); lastNotice=SystemClock.uptimeMillis();
        }
    }
    private GameUiState.Frame stateFrame(Kind k,JSONObject j) {
        return new GameUiState.Frame(k,null,j.optString("file"),j.optInt("page"),j.optInt("callDepth",-1),
                j.optString("audioTrack"),j.optInt("audioPosition",-1),j.optBoolean("forced"));
    }
    private void push(Kind k) {
        stopTicks();
        boolean wasForce=forceAllowed; forceAllowed=false;
        if (wasForce) releaseHoldIfDisallowed();
        stage.suspendGesture();
        if (atEngine()) ui.replaceRoot(stateFrame(kind(),last));
        GameUiState.Frame f=stateFrame(k,last);
        ui.push(k,f.scriptId,f.page,f.callDepth,f.audioTrack,f.audioPosition,f.forceSkip); resetClock();
    }
    private void pop() {
        if (ui==null || ui.depth()<=1) return;
        stopTicks(); stage.suspendGesture(); ui.pop(); resetClock(); refresh();
    }
    private void refresh() {
        if (!running || last==null || destroyed || isFinishing()) return;
        if (kind()==Kind.MOVIE) serviceMovie();
        if (slotsNeedRefresh && kind()==Kind.SAVE_LOAD && canInteract()) {
            querySlots();
            return;
        }
        updateInputGate();
        if (interactive() && stage.atlas!=preparedAtlas) {
            stage.painter.setAtlas(preparedAtlas);
            stage.atlas=preparedAtlas;
            stage.surfaceDirty=true;
            stage.drawPending=true;
        }
        stage.compose();
        if (stage.drawPending) {
            stage.drawPending=false;
            stage.invalidate();
        }
        wakeTick();
    }
    private void answer(Action action) {
        if (script!=null && script.code==action.screen) answer(script,action.result);
    }
    private boolean answer(ScriptRequest owner,int value) {
        return owner!=null && owner==script && atEngine()
                && command(UI_RESULT,value,owner::matches,HistoryAudio.KEEP,null);
    }
    private void notice(String s) { Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }

    private static final class Confirmation {
        final String title,subtitle,yes;
        final GameUiState.Frame parent;
        final Runnable confirm;
        Confirmation(String t,String s,String y,GameUiState.Frame parent,Runnable c) {
            title=t; subtitle=s; yes=y; this.parent=parent; confirm=c;
        }
    }
    private void confirm(String title,String text,String yes,Runnable run) {
        if (!canInteract()) return;
        stopTicks();
        boolean wasForce=forceAllowed; forceAllowed=false;
        if (wasForce) releaseHoldIfDisallowed();
        stage.suspendGesture();
        prompt=new Confirmation(title,text,yes,ui.current(),run); refresh();
    }
    private void dismissConfirmation(boolean yes) {
        Confirmation old=prompt;
        if (old==null || !canInteract()) return;
        prompt=null; stage.suspendGesture();
        if (yes && old.parent==ui.current()) old.confirm.run();
        refresh();
    }
    private void openGameMenu() {
        if (!canInteract() || (kind()!=Kind.NORMAL && !(kind()==Kind.CHOICE && script.code==6))
                || !last.optBoolean("input")) return;
        push(Kind.GAME_MENU); refresh();
    }
    private void hideDialogue() {
        if (kind()==Kind.GAME_MENU) ui.pop();
        if (kind()!=Kind.NORMAL && kind()!=Kind.CHOICE) return;
        push(Kind.HIDDEN_WINDOW); refresh();
    }
    private void config() { if (canInteract()) { configPage=0; push(Kind.CONFIG); refresh(); } }
    private void openExtras() {
        ScriptRequest request=script;
        if (request!=null && request.code==1 && last.optBoolean("canOpenExtras"))
            command(EXTRAS,0,j -> request.matches(j) && j.optBoolean("canOpenExtras"),HistoryAudio.KEEP,null);
    }
    private void titleFromGame() {
        ScriptRequest owner=script;
        confirm("返回标题", "未保存的进度将丢失。", "返回标题",() ->
                command(TITLE,0,owner::matches,HistoryAudio.KEEP,null));
    }
    private void exitGame() {
        confirm("退出游戏","确定结束本次游戏？","退出",() -> {
            if (kind()==Kind.TITLE_SCREEN) answer(Action.EXIT); else finish();
        });
    }
    private boolean canReadHistory() { return canInteract() && last.optBoolean("input") && last.optDouble("window",0)>0; }
    private void openHistory() {
        if (!canReadHistory() || (kind()!=Kind.NORMAL && kind()!=Kind.GAME_MENU)) return;
        ScriptRequest owner=script;
        push(Kind.HISTORY);
        historyRows=historyVoices=null; historyScroll=Float.POSITIVE_INFINITY; replaying=-1;
        if (!command(HISTORY,0,owner::matches,HistoryAudio.OPEN,j -> {
            if (kind()!=Kind.HISTORY) return;
            if (j==null) { pop(); return; }
            historyRows=j.optJSONArray("history"); historyVoices=j.optJSONArray("historyVoice");
        })) pop();
        refresh();
    }
    private void playHistory(int index) {
        if (kind()!=Kind.HISTORY || historyVoices==null || !historyVoices.optBoolean(index)) return;
        command(HISTORY_VOICE,index,null,HistoryAudio.KEEP,j -> {
            if (j!=null && j.optBoolean("replayed") && j.optBoolean("historyTick")) replaying=index;
        });
    }
    private void closeHistory() {
        if (kind()!=Kind.HISTORY) return;
        command(HISTORY_STOP,0,null,HistoryAudio.CLOSE,j -> {
            historyRows=historyVoices=null; replaying=-1;
            if (kind()==Kind.HISTORY) pop();
        });
    }

    private File activeSaveDir() {
        File files=getFilesDir();
        if (files==null || sessionDataId==null || sessionDataId.isEmpty()) return null;
        return new File(files,"saves/ep0"+sessionChapter+"/"+sessionDataId+(sessionDay4 ? "/day4" : "/normal"));
    }
    private void clearSlotThumbs() {
        slotThumbCache.clear();
        slotThumbMissing.clear();
    }
    private Bitmap slotThumbnail(int number) {
        if (slotThumbCache.containsKey(number)) return slotThumbCache.get(number);
        if (slotThumbMissing.contains(number)) return null;
        File dir=activeSaveDir();
        if (dir==null) return null;
        String base=String.format(Locale.ROOT,"save_%02d",number);
        for (String ext : new String[]{".jpg",".webp",".png"}) {
            File f=new File(dir,base+ext);
            if (!f.isFile()) continue;
            try {
                Bitmap b=BitmapFactory.decodeFile(f.getPath());
                if (b!=null) {
                    slotThumbCache.put(number,b);
                    return b;
                }
            } catch (RuntimeException ignored) { }
        }
        slotThumbMissing.add(number);
        return null;
    }
    private void captureSlotThumbnail(int number) {
        if (stage==null) return;
        File dir=activeSaveDir();
        if (dir==null) return;
        final int thumbW=256, thumbH=144;
        final Bitmap snap;
        try {
            snap=Bitmap.createBitmap(thumbW,thumbH,Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(snap);
            stage.painter.drawSceneSnapshot(c,thumbW,thumbH);
        } catch (RuntimeException | OutOfMemoryError ignored) {
            return;
        }
        slotThumbCache.put(number,snap);
        slotThumbMissing.remove(number);
        final String base=String.format(Locale.ROOT,"save_%02d",number);
        final File target=new File(dir,base+".jpg");
        final File tmp=new File(dir,base+".jpg.tmp");
        worker.post(() -> {
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                try (FileOutputStream out=new FileOutputStream(tmp)) {
                    if (!snap.compress(Bitmap.CompressFormat.JPEG,78,out)) { tmp.delete(); return; }
                }
                if (!tmp.renameTo(target)) {
                    target.delete();
                    if (!tmp.renameTo(target)) tmp.delete();
                }
                new File(dir,base+".png").delete();
                new File(dir,base+".webp").delete();
            } catch (Exception ignored) {
                tmp.delete();
            }
        });
    }
    private static final class SlotInfo {
        final int number; final boolean exists; final String description; final long seconds;
        SlotInfo(int n,JSONObject j) { number=n; exists=j.optBoolean("exists"); description=j.optString("description"); seconds=j.optLong("time"); }
    }
    private void openSlots(boolean fromTitle) {
        if (!canInteract()) return;
        titleLoadOnly=fromTitle;
        // Default to "保存" when opened from save-capable gameplay; only default to "读取" when saving is disallowed.
        savingSlots=!fromTitle && last!=null && last.optBoolean("canSave");
        slotPage=0; slotMessage=null; slotQueryFailed=false;
        slotsNeedRefresh=true;
        clearSlotThumbs();
        java.util.Arrays.fill(slots,null);
        push(Kind.SAVE_LOAD); querySlots();
    }
    private void querySlots() {
        if (!command(SAVE_LIST,0,null,HistoryAudio.KEEP,j -> {
            JSONArray list=j==null ? null : j.optJSONArray("saves");
            slotQueryFailed=list==null;
            if (list==null) return;
            java.util.Arrays.fill(slots,null);
            for (int i=0;i<list.length();++i) {
                JSONObject item=list.optJSONObject(i);
                if (item==null || !item.has("exists")) continue;
                try {
                    int n=Integer.parseInt(item.optString("slot"));
                    if (n>=1 && n<=slots.length) slots[n-1]=new SlotInfo(n,item);
                } catch (NumberFormatException ignored) { }
            }
        })) return;
        slotsNeedRefresh=false;
        refresh();
    }
    private void slot(SlotInfo info,boolean save) {
        if (kind()!=Kind.SAVE_LOAD || !canInteract() || info==null) return;
        final int n=info.number;
        String name=String.format(Locale.ROOT,"%02d",n);
        if (save) {
            if (!last.optBoolean("canSave")) return;
            ScriptRequest owner=script;
            confirm("保存进度",(info.exists ? "覆盖手动档 " : "写入手动档 ")+name+"？","保存",() -> {
                command(SAVE,n,j -> owner.matches(j) && j.optBoolean("canSave"),HistoryAudio.KEEP,j -> {
                    boolean saved=j!=null && j.optBoolean("saved");
                    slotMessage=saved ? "已保存至 "+name : "此处不允许保存；未覆盖原档。";
                    if (saved) {
                        captureSlotThumbnail(n);
                        slotsNeedRefresh=true;
                    }
                });
            });
        } else if (info.exists) {
            confirm("读取进度","读取手动档 "+name+"？未保存的进度将丢失。","读取",() ->
                command(LOAD,n,null,HistoryAudio.KEEP,j -> {
                    if (j==null || !j.optBoolean("loaded")) slotMessage="无法读取此档；当前进度未更换。";
                }));
        }
    }

    private Interface makeInterface(float w) {
        if (awaitingTitle) return new Interface(null,true,null,null,null);
        if (prompt!=null) {
            Confirmation c=prompt;
            Interface u=new Interface(Style.PROMPT,true,c.title,c.subtitle,null);
            float center=w*.5f, span=Math.min(131,w*.45f);
            link(u,center+7,252,center+span,301,c.yes,() -> dismissConfirmation(true));
            link(u,center-span,252,center-7,301,"取消",() -> dismissConfirmation(false));
            return u;
        }
        switch (kind()) {
            case NORMAL: return reading(w);
            case HIDDEN_WINDOW: return new Interface(null,true,null,null,null);
            case HOST_MENU: return new Interface(null,true,null,null,null);
            case TITLE_SCREEN: return titleUi(w);
            case CHAPTER_PREVIEW: return previewUi(w);
            case CHAPTER_SCREEN: return chapterUi(w);
            case CHOICE: return choiceUi(w);
            case GAME_MENU: return menuUi(w);
            case HISTORY: return historyUi(w);
            case CONFIG: return configurationUi(w);
            case SAVE_LOAD: return slotsUi(w);
            case TIPS: return tipsUi(w);
            case EXTRAS: return extrasUi(w);
            case CHAPTER_JUMP: return chapterJumpUi(w);
            case MOVIE: return new Interface(null,true,null,null,null);
            default: return new Interface(null,true,null,null,null);
        }
    }
    private static void link(Interface u,float x,float y,float right,float bottom,String label,Runnable r) {
        u.entry(x,y,right,bottom,label,null,null,Decoration.LINK,false,r);
    }
    private static void option(Interface u,float x,float y,float right,float bottom,String label,String value,Runnable r) {
        u.entry(x,y,right,bottom,label,value,null,Decoration.LINK,false,r);
    }
    private static void tab(Interface u,float x,float y,float right,float bottom,String label,boolean selected,Runnable action) {
        u.entry(x,y,right,bottom,label,null,null,Decoration.TAB,selected,action);
    }
    private Interface titleUi(float w) {
        Interface u=new Interface(Style.TITLE,true,null,null,null);
        boolean extras=last.optBoolean("canOpenExtras");
        if (last.optInt("chapter")>=5 || (stage!=null && stage.painter.hasAnswerTitleSprites())) {
            // Answer Arcs (Ep05-08): authentic lower-right menu matching PC 解题篇, clear of logo & art.
            float right=w-18, left=Math.max(w*.55f,right-Math.min(260,w*.32f));
            float startY=extras ? 256 : 278, step=39;
            link(u,left,startY,right,startY+32,"开始",() -> answer(Action.START));
            link(u,left,startY+step,right,startY+step+32,"读取存档",() -> openSlots(true));
            link(u,left,startY+step*2,right,startY+step*2+32,"设置",this::config);
            if (extras) link(u,left,startY+step*3,right,startY+step*3+32,"附加内容",this::openExtras);
            link(u,left,startY+step*(extras ? 4 : 3),right,startY+step*(extras ? 4 : 3)+32,"退出",this::exitGame);
            return u;
        }
        titleButton(u,w,261,"开始",() -> answer(Action.START));
        titleButton(u,w,303,"读取存档",() -> openSlots(true));
        titleButton(u,w,346,"设置",this::config);
        if (extras) titleButton(u,w,388,"附加内容",this::openExtras);
        titleButton(u,w,extras ? 430 : 380,"退出",this::exitGame);
        return u;
    }
    private static void titleButton(Interface u,float w,float centerY,String label,Runnable action) {
        float half=Math.min(110f,w*.44f);
        link(u,w*.5f-half,centerY-19f,w*.5f+half,centerY+19f,label,action);
    }
    private Interface previewUi(float w) {
        Interface u=new Interface(Style.PREVIEW,true,null,null,null);
        if (last.optInt("chapter")==8) {
            float button=Math.min(170f,w*.21f);
            link(u,14,424,14+button,464,"返回标题",() -> answer(Action.BACK_PREVIEW));
            link(u,24+button,424,24+2*button,464,"开始",() -> answer(Action.START_PREVIEW));
            return u;
        }
        float span=Math.min(310f,w*.36f);
        link(u,w-span-14,424,w-14,462,"开始",() -> answer(Action.START_PREVIEW));
        link(u,14,424,14+span,462,"返回标题",() -> answer(Action.BACK_PREVIEW));
        return u;
    }
    private Interface chapterUi(float w) {
        ScriptRequest request=script;
        float x=w*.5f;
        if (request!=null && request.arg==1) {
            Interface u=new Interface(Style.CHAPTER,true,"章节与碎片",null,null);
            link(u,x-150,84,x+150,132,"碎片列表",() -> answer(request,1));
            link(u,x-150,146,x+150,194,"查看提示",() -> answer(request,3));
            link(u,x-150,208,x+150,256,"新提示",() -> answer(request,4));
            link(u,x-150,270,x+150,318,"存档／读档",() -> openSlots(false));
            link(u,x-150,332,x+150,380,"继续",() -> answer(request,0));
            return u;
        }
        Interface u=new Interface(Style.CHAPTER,true,"章节结束",null,null);
        link(u,x-150,106,x+150,155,"新提示",() -> answer(Action.CHAPTER_TIPS));
        link(u,x-150,170,x+150,219,"全部本章提示",() -> answer(Action.CHAPTER_ALL_TIPS));
        link(u,x-150,234,x+150,283,"存档／读档",() -> openSlots(false));
        link(u,x-150,298,x+150,347,"继续",() -> answer(Action.CONTINUE_CHAPTER));
        return u;
    }
    private Interface choiceUi(float w) {
        Interface u=new Interface(Style.CHOICE,script.code==7,null,null,null);
        ScriptRequest request=script;
        if (request.code==7) {
            u.entry(w*.18f,176,w*.82f,222,"请选择显示语言",null,null,Decoration.LABEL,false,null);
            u.entry(w*.30f,233,w*.70f,286,"简体中文 · YCX",null,null,Decoration.CHOICE,false,() -> answer(Action.LANGUAGE));
            return u;
        }
        int n=request.choices==null ? 0 : request.choices.length();
        if (n==0) {
            u.entry(w*.16f,202,w*.84f,254,"脚本没有提供可用选项",null,null,Decoration.LABEL,false,null);
            return u;
        }
        boolean two=n>8;
        float half=two ? Math.min(173,w*.225f) : Math.min(306,w*.42f);
        int rows=two ? (n+1)/2 : n;
        float pitch=Math.min(75*480/768f,372f/rows);
        float sourceTop=240-(27*n+(two ? -50 : 50))*480/768f;
        float first=Math.max(23,Math.min(sourceTop,405-(rows-1)*pitch)), halfH=Math.min(23,pitch*.46f);
        float columnShift=two ? Math.min(300*480/768f,w*.25f) : 0;
        // Center choice bars on the stage regardless of script dialogue guiX offset.
        float center=w*.5f;
        for (int i=0;i<n;++i) {
            int number=request.choiceIds==null ? i : request.choiceIds.optInt(i,i);
            float x=center;
            if (two && !(i==n-1 && (n&1)==1)) x+=i%2==0 ? -columnShift : columnShift;
            float y=first+(two ? i/2 : i)*pitch;
            u.entry(x-half,y-halfH,x+half,y+halfH,request.choices.optString(i),null,null,Decoration.CHOICE,
                    false,() -> answer(request,number));
        }
        return u;
    }
    private static int readingControlsKey(JSONObject frame) {
        if (frame==null || !frame.optBoolean("interface") || frame.optBoolean("hideButtons")
                || frame.optDouble("window",0)<=0 || frame.optString("text").isEmpty()) return 0;
        return 1 | (frame.optBoolean("input") ? 2 : 0) | (frame.optBoolean("auto") ? 4 : 0)
                | (frame.optBoolean("skip") ? 8 : 0) | (frame.optBoolean("canSkip") ? 16 : 0)
                | (frame.optBoolean("skipUnread") ? 32 : 0);
    }
    private Interface reading(float w) {
        Interface u=new Interface(null,false,null,null,null);
        int state=readingControlsKey(last);
        if (state==0) return u;
        boolean input=(state&2)!=0, automatic=(state&4)!=0, skip=(state&8)!=0;
        float r=w-3, x=r-67;
        u.entry(x,362,r,389,"自动",null,null,Decoration.STRIP,automatic,input ? () -> command(AUTO,automatic ? 0 : 1) : null);
        u.entry(x,391,r,418,(state&32)!=0 ? "全部快进" : "快进",null,null,Decoration.STRIP,skip,
                input && (state&16)!=0 ? () -> command(READ_SKIP,skip ? 0 : 1) : null);
        u.entry(x,420,r,447,"历史",null,null,Decoration.STRIP,false,input ? this::openHistory : null);
        u.entry(x,449,r,476,"菜单",null,null,Decoration.STRIP,false,input ? this::openGameMenu : null);
        return u;
    }
    private Interface menuUi(float w) {
        String twoFingerAction=last.optBoolean("hideButtons") || last.optBoolean("rightClickMenu")
                ? "打开游戏菜单" : "隐藏或恢复对话窗";
        Interface u=new Interface(Style.GAME_MENU,true,"游戏菜单",twoFingerAction,null);
        float half=Math.min(126,w*.20f);
        float center=w*.74f, x=center-half, r=center+half, y=132;
        link(u,x,y,r,y+43,"存档／读档",() -> openSlots(false));
        link(u,x,y+50,r,y+93,"设置",this::config);
        link(u,x,y+100,r,y+143,"隐藏对话窗",this::hideDialogue);
        link(u,x,y+150,r,y+193,"返回标题",this::titleFromGame);
        link(u,x,y+200,r,y+243,"退出游戏",this::exitGame);
        link(u,x,y+250,r,y+293,"继续",this::pop);
        return u;
    }
    private static int normalizeFontScale(int value) {
        for (int s : FONT_SCALES) if (s==value) return s;
        return 100;
    }
    private static int fontScaleIndex(int value) {
        for (int i=0;i<FONT_SCALES.length;++i) if (FONT_SCALES[i]==value) return i;
        return 1;
    }
    private void cycleFontScale() {
        int next=FONT_SCALES[(fontScaleIndex(fontScale)+1)%FONT_SCALES.length];
        fontScale=next;
        getPreferences(0).edit().putInt(PREF_FONT_SCALE,next).apply();
        if (stage!=null) {
            stage.painter.setFontScale(next);
            stage.invalidateSurface();
        }
        refresh();
    }
    private Interface configurationUi(float w) {
        Interface u=new Interface(Style.CONFIG,true,"设置",null,null);
        float x=Math.min(62,w*.08f), r=w-x;
        String[] pages={"阅读", "画面与操作", "音量与语音"};
        float tabWidth=(r-x-8)/pages.length;
        for (int i=0;i<pages.length;++i) {
            final int page=i;
            float left=x+i*(tabWidth+4);
            tab(u,left,67,left+tabWidth,107,pages[i],page==configPage,() -> {
                configPage=page;
                stage.invalidateSurface();
                refresh();
            });
        }
        float y=118;
        if (configPage==0) {
            slider(u,x,y,r,"文字速度","messageSpeed",60,MESSAGE_SPEED); y+=47;
            slider(u,x,y,r,"自动文字速度","autoSpeed",50,AUTO_SPEED); y+=47;
            slider(u,x,y,r,"自动翻页速度","autoAdvSpeed",50,AUTO_ADV_SPEED); y+=47;
            toggle(u,x,y,r,"快进未读","skipUnread",SKIP_UNREAD); y+=45;
            toggle(u,x,y,r,"慢速快进","slowSkip",SLOW_SKIP); y+=45;
            toggle(u,x,y,r,"隐藏阅读按钮","hideButtons",HIDE_BUTTONS); y+=45;
            if (last.optBoolean("hideButtons"))
                u.entry(x,y,r,y+36,"点右下边缘或双指轻点打开游戏菜单",null,null,Decoration.LABEL,false,null);
        } else if (configPage==1) {
            boolean adv=last.optBoolean("advSetting"), bg=last.optInt("background")==1;
            int art=Math.max(0,Math.min(2,last.optInt("art")));
            String[] styles={"主机版","重制版","原版"};
            option(u,x,y,r,y+40,"文字模式",adv ? "ADV" : "NVL",() -> command(ADV,adv ? 0 : 1)); y+=45;
            option(u,x,y,r,y+40,"立绘风格",styles[art]+"　›",() -> command(ART,(art+1)%3)); y+=45;
            option(u,x,y,r,y+40,"背景风格",bg ? "原版" : "默认",() -> command(BACKGROUND,bg ? 0 : 1)); y+=45;
            slider(u,x,y,r,"对话窗不透明度","opacity",50,OPACITY); y+=47;
            boolean right=last.optBoolean("rightClickMenu"), autoClick=last.optBoolean("clickDuringAuto");
            option(u,x,y,r,y+40,"两指右键",right ? "游戏菜单" : "隐藏对话窗",
                    () -> command(RIGHT_CLICK_MENU,right ? 0 : 1)); y+=45;
            option(u,x,y,r,y+40,"自动时点击",autoClick ? "推进并保持自动" : "退出自动",
                    () -> command(CLICK_DURING_AUTO,autoClick ? 0 : 1)); y+=45;
            int fsIdx=fontScaleIndex(fontScale);
            option(u,x,y,r,y+40,"正文字号",FONT_SCALE_LABELS[fsIdx]+"　›",this::cycleFontScale);
        } else {
            slider(u,x,y,r,"语音音量","voiceVolume",75,VOICE_VOLUME); y+=47;
            slider(u,x,y,r,"音乐音量","bgmVolume",50,BGM_VOLUME); y+=47;
            slider(u,x,y,r,"音效音量","seVolume",50,SE_VOLUME); y+=47;
            toggle(u,x,y,r,"翻页截断语音","cutVoiceOnClick",CUT_VOICE); y+=45;
            toggle(u,x,y,r,"立绘口型","lipSync",LIP_SYNC); y+=45;
            int level=Math.max(0,Math.min(5,last.optInt("level")));
            option(u,x,y,r,y+39,"语音匹配等级",level+" / 5　›",() -> command(LEVEL,(level+1)%6)); y+=42;
            JSONArray presets=last.optJSONArray("presets");
            if (presets!=null && presets.length()>0) {
                float cell=(r-x)/presets.length();
                for (int i=0;i<presets.length();++i) {
                    final int index=i;
                    tab(u,x+cell*i,y,x+cell*(i+1)-3,y+42,presets.optString(i),
                            last.optInt("audioSet",-1)==i,() -> command(AUDIO_SET,index));
                }
            }
        }
        link(u,w-149,18,w-37,60,"返回",this::pop);
        return u;
    }
    private void slider(Interface u,float x,float y,float r,String label,String key,int fallback,int op) {
        int value=Math.max(0,Math.min(100,last.optInt(key,fallback)));
        u.slider(x,y,r,y+43,label,value,value==0 ? null : () -> command(op,Math.max(0,value-5)),
                value==100 ? null : () -> command(op,Math.min(100,value+5)));
    }
    private void toggle(Interface u,float x,float y,float r,String label,String key,int op) {
        boolean selected=last.optBoolean(key);
        u.entry(x,y,r,y+40,label,selected ? "开启" : "关闭",null,Decoration.LINK,selected,
                () -> command(op,selected ? 0 : 1));
    }
    private Interface slotsUi(float w) {
        String message=slotQueryFailed ? "无法查询存档列表" : slotMessage;
        if (message==null && savingSlots && !last.optBoolean("canSave")) message="此处禁止保存";
        Interface u=new Interface(Style.SLOTS,true,"存档／读档",null,message);
        link(u,w-167,18,w-37,59,"返回",this::pop);
        if (!titleLoadOnly) {
            tab(u,44,59,112,93,"读取",!savingSlots,() -> { savingSlots=false; slotMessage=null; stage.invalidateSurface(); refresh(); });
            tab(u,117,59,185,93,"保存",savingSlots,() -> { savingSlots=true; slotMessage=null; stage.invalidateSurface(); refresh(); });
        }
        for (int p=0;p<3;++p) {
            final int page=p;
            float x=w-181+p*48;
            tab(u,x,59,x+43,93,Integer.toString(p+1),p==slotPage,() -> { slotPage=page; stage.invalidateSurface(); refresh(); });
        }
        float margin=Math.min(44,w*.075f), gap=14;
        float width=(w-2*margin-gap)*.5f;
        for (int i=0;i<10;++i) {
            int number=slotPage*10+i+1;
            SlotInfo s=slots[number-1];
            float x=margin+(i%2)*(width+gap), y=105+(i/2)*66;
            String summary=s==null ? (busy ? "查询中…" : "状态未知") : s.exists ? s.description : "空槽";
            String when=s!=null && s.exists && s.seconds>0 && s.seconds<=253402300799L
                    ? DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(s.seconds*1000L)) : "";
            boolean save=savingSlots;
            boolean available=s!=null && (save ? last.optBoolean("canSave") : s.exists);
            Bitmap thumb=s!=null && s.exists ? slotThumbnail(number) : null;
            u.slot(x,y,x+width,y+58,String.format(Locale.ROOT,"%02d",number),summary,when,thumb,
                    available ? () -> slot(s,save) : null);
        }
        return u;
    }
    private Interface historyUi(float w) {
        Interface u=new Interface(Style.HISTORY,true,"历史",null,null);
        u.buildHistory(historyRows,historyVoices,w,fontScale); u.scroll(historyScroll); u.replaying=replaying;
        link(u,w-149,18,w-37,59,"返回",this::closeHistory);
        return u;
    }
    private Interface tipsUi(float w) {
        ScriptRequest request=script;
        JSONArray tips=request.tips;
        int n=tips==null ? 0 : tips.length(), page=tipPages.page();
        String name=request.arg==1 ? "本章新提示" : request.arg==2 ? "全部提示" : "本章提示";
        Interface u=new Interface(Style.TIPS,true,name,null,n==0 ? "暂无提示" : null);
        link(u,w-149,18,w-37,59,"返回",this::closeTips);
        int start=page*ROWS_PER_PAGE, art=last.optInt("art");
        float width=GameUiState.tipWidth(w);
        for (int slot=0;slot<ROWS_PER_PAGE;++slot) {
            JSONObject tip=start+slot<n ? tips.optJSONObject(start+slot) : null;
            int index=tip==null ? -1 : tip.optInt("index",-1);
            int id=tip==null ? -1 : tip.optInt("id",index);
            boolean locked=tip==null || tip.optBoolean("locked");
            String title=tip==null ? "" : tip.optString("title");
            float x=GameUiState.tipLeft(w,slot), y=GameUiState.tipTop(slot);
            u.tip(x,y,x+width,y+GameUiState.TIP_HEIGHT,id,title,locked,art,
                    index<0 || locked ? null : () -> readTip(request,index));
        }
        int pages=GameUiState.listPageCount(n);
        if (page>0) tab(u,33,421,128,459,"上一页",false,() -> turnTips(page-1,n));
        if (page+1<pages) tab(u,w-128,421,w-33,459,"下一页",false,() -> turnTips(page+1,n));
        if (pages>1) u.entry(w*.40f,421,w*.60f,459,(page+1)+" / "+pages,null,null,Decoration.LABEL,false,null);
        return u;
    }
    private void turnTips(int page,int count) {
        tipPages.turn(page,count);
        stage.invalidateSurface();
        refresh();
    }
    private void readTip(ScriptRequest owner,int index) {
        if (owner!=script || !atEngine()) return;
        if (command(UI_RESULT,index,owner::matches,HistoryAudio.KEEP,frame -> {
            if (frame==null || owner.matches(frame)) tipPages.readingFailed();
        })) tipPages.reading(owner.arg);
    }
    private void closeTips() {
        ScriptRequest owner=script;
        if (owner==null || owner.code!=Action.CLOSE_TIPS.screen || !atEngine()) return;
        command(UI_RESULT,Action.CLOSE_TIPS.result,owner::matches,HistoryAudio.KEEP,frame -> {
            if (frame!=null && !owner.matches(frame)) tipPages.reset();
        });
    }
    private Interface extrasUi(float w) {
        if (script!=null && script.code==9) return fragmentsUi(w);
        Interface u=new Interface(Style.EXTRAS,true,"附加内容",null,null);
        float y=132;
        if (last.optBoolean("canCastReview")) {
            link(u,w*.25f,y,w*.75f,y+52,"角色回顾",() -> answer(Action.CAST_REVIEW));
            y+=64;
        }
        if (last.optBoolean("canViewExtrasTips")) {
            link(u,w*.25f,y,w*.75f,y+52,"查看提示",() -> answer(Action.EXTRAS_TIPS));
            y+=64;
        }
        if (!chapterNumbers(last).isEmpty()) {
            link(u,w*.25f,y,w*.75f,y+52,"章节跳转",this::openChapterJump);
            y+=64;
        }
        link(u,w*.25f,y,w*.75f,y+52,"返回标题",() -> answer(Action.CLOSE_EXTRAS));
        return u;
    }
    private static String fragmentBadgeLabel(int badge) {
        switch (badge) {
            case 1: return "已阅";
            case 2: return "破损";
            case 3: return "可修复";
            default: return "未阅";
        }
    }
    private Interface fragmentsUi(float w) {
        ScriptRequest request=script;
        JSONArray list=request.fragments;
        int count=list==null ? 0 : list.length();
        int pages=GameUiState.listPageCount(count);
        int page=GameUiState.restoreListPage(fragmentPage,count);
        fragmentPage=page;
        Interface u=new Interface(Style.FRAGMENTS,true,"碎片列表",null,count==0 ? "暂无可用碎片" : null);
        link(u,w-149,18,w-37,59,"返回",this::closeFragments);
        int start=page*ROWS_PER_PAGE, art=last.optInt("art");
        float width=GameUiState.tipWidth(w);
        for (int slot=0;slot<ROWS_PER_PAGE;++slot) {
            JSONObject item=start+slot<count ? list.optJSONObject(start+slot) : null;
            int id=item==null ? -1 : item.optInt("id",-1);
            String title=item==null ? "" : item.optString("title");
            if (item!=null && title.isEmpty()) title=item.optString("script");
            String label=id>=0 ? String.format(Locale.ROOT,"%02d · %s",id,title) : title;
            int badge=item==null ? 0 : item.optInt("badge",0);
            float x=GameUiState.tipLeft(w,slot), y=GameUiState.tipTop(slot);
            u.fragment(x,y,x+width,y+GameUiState.TIP_HEIGHT,id,label,badge,art,
                    id>=0 ? () -> selectFragment(request,id) : null);
        }
        if (page>0) tab(u,33,421,128,459,"上一页",false,() -> { fragmentPage=page-1; stage.invalidateSurface(); refresh(); });
        if (page+1<pages) tab(u,w-128,421,w-33,459,"下一页",false,() -> { fragmentPage=page+1; stage.invalidateSurface(); refresh(); });
        if (pages>1) u.entry(w*.40f,421,w*.60f,459,(page+1)+" / "+pages,null,null,Decoration.LABEL,false,null);
        return u;
    }
    private void selectFragment(ScriptRequest owner,int id) {
        if (owner!=script || owner.code!=9 || !atEngine()) return;
        command(UI_RESULT,id,owner::matches,HistoryAudio.KEEP,null);
    }
    private void closeFragments() {
        ScriptRequest owner=script;
        if (owner==null || owner.code!=9 || !atEngine()) return;
        command(UI_RESULT,-1,owner::matches,HistoryAudio.KEEP,null);
    }
    private static ArrayList<Integer> chapterNumbers(JSONObject frame) {
        ArrayList<Integer> numbers=new ArrayList<>();
        JSONArray chapters=frame.optJSONArray("chapters");
        if (chapters==null) return numbers;
        for (int i=0;i<chapters.length();++i) {
            JSONObject chapter=chapters.optJSONObject(i);
            Object value=chapter==null ? null : chapter.opt("number");
            if (!(value instanceof Number)) continue;
            int number=((Number)value).intValue();
            if (number>0 && ((Number)value).doubleValue()==number && !numbers.contains(number)) numbers.add(number);
        }
        return numbers;
    }
    private static String chapterLabel(int number) { return String.format(Locale.ROOT,"章节 %02d",number); }
    private static String chapterTitle(JSONObject frame,int number) {
        JSONArray chapters=frame==null ? null : frame.optJSONArray("chapters");
        if (chapters!=null) {
            for (int i=0;i<chapters.length();++i) {
                JSONObject chapter=chapters.optJSONObject(i);
                if (chapter!=null && chapter.optInt("number",-1)==number) {
                    String title=chapter.optString("title");
                    if (!title.isEmpty()) return title;
                }
            }
        }
        return chapterLabel(number);
    }
    private void openChapterJump() {
        if (kind()!=Kind.EXTRAS || (script!=null && script.code==9) || chapterNumbers(last).isEmpty()) return;
        chapterPage=0;
        push(Kind.CHAPTER_JUMP); refresh();
    }
    private Interface chapterJumpUi(float w) {
        ArrayList<Integer> numbers=chapterNumbers(last);
        int count=numbers.size(), pages=GameUiState.listPageCount(count);
        int page=GameUiState.restoreListPage(chapterPage,count);
        Interface u=new Interface(Style.EXTRAS,true,"章节跳转",null,count==0 ? "暂无可跳转章节" : null);
        link(u,w-149,18,w-37,59,"返回",this::pop);
        int start=page*ROWS_PER_PAGE;
        for (int i=start;i<Math.min(count,start+ROWS_PER_PAGE);++i) {
            int number=numbers.get(i);
            float y=72+(i-start)*43;
            link(u,52,y,w-53,y+40,chapterTitle(last,number),() -> chooseChapter(number));
        }
        if (page>0) tab(u,49,421,163,455,"上一页",false,() -> { chapterPage=page-1; stage.invalidateSurface(); refresh(); });
        if (page+1<pages) tab(u,w-162,421,w-48,455,"下一页",false,() -> { chapterPage=page+1; stage.invalidateSurface(); refresh(); });
        if (pages>1) u.entry(w*.4f,421,w*.6f,455,(page+1)+" / "+pages,null,null,Decoration.LABEL,false,null);
        return u;
    }
    private void chooseChapter(int number) {
        ScriptRequest owner=script;
        if (kind()!=Kind.CHAPTER_JUMP || owner.code!=5 || !chapterNumbers(last).contains(number)) return;
        confirm("章节跳转","跳转到"+chapterTitle(last,number)+"？未保存的进度将丢失。","跳转",() ->
                command(CHAPTER_JUMP,number,j -> owner.matches(j) && chapterNumbers(j).contains(number),HistoryAudio.KEEP,j -> {
                    if (j==null || !j.optBoolean("jumped")) notice("章节跳转未能完成");
                }));
    }

    private void rightClick() {
        if (!canInteract()) return;
        if (prompt!=null) { dismissConfirmation(false); return; }
        switch (kind()) {
            case NORMAL:
                if (!last.optBoolean("input") || last.optDouble("window",0)<=0) break;
                if (last.optBoolean("hideButtons")) { openGameMenu(); break; }
                if (last.optBoolean("auto") && last.optBoolean("clickDuringAuto")) {
                    command(AUTO,0);
                    break;
                }
                if (last.optBoolean("rightClickMenu")) openGameMenu(); else hideDialogue();
                if (last.optBoolean("skip")) command(READ_SKIP,0);
                break;
            case HIDDEN_WINDOW: case CONFIG: case SAVE_LOAD: case GAME_MENU: case CHAPTER_JUMP: pop(); break;
            case CHOICE:
                if (script.code==6 && last.optBoolean("input") && last.optDouble("window",0)>0) {
                    if (last.optBoolean("rightClickMenu") || last.optBoolean("hideButtons")) openGameMenu(); else hideDialogue();
                }
                break;
            case HISTORY: closeHistory(); break;
            case TIPS: closeTips(); break;
            case EXTRAS: if (script!=null && script.code==9) closeFragments(); break;
            // In the installed PC states Title, Preview, ChapterScreen and Extra
            // right-click is ignored; their explicit buttons perform typed script results.
            default: break;
        }
    }
    @Override public void onBackPressed() {
        if (!running) {
            if (launcherSurface!=null && (launcherSurface.drawerOpen || launcherSurface.drawer>0f)) {
                setPickerVisible(false);
                return;
            }
            super.onBackPressed();
            return;
        }
        if (kind()==Kind.MOVIE) { if (movie!=null) completeMovie(movie,movieRun,"back"); return; }
        rightClick();
    }

    private void launcherDiagnostics() {
        ChapterSlot sel=chapterSlots[selectedChapter-1];
        ChapterRegistry.Entry selEntry=ChapterRegistry.forChapter(selectedChapter);
        StringBuilder sb=new StringBuilder();
        sb.append("寒蝉鸣泣之时 · ").append(APP_VERSION_LABEL).append('\n');
        sb.append(Build.MODEL).append(" · ").append(Build.SUPPORTED_ABIS.length>0 ? Build.SUPPORTED_ABIS[0] : "unknown").append(" · Android ").append(Build.VERSION.SDK_INT).append("\n\n");
        sb.append("当前选择：第 ").append(selectedChapter).append(" 章 ").append(selEntry.displayTitle)
                .append("（").append(shortStatusText(sel.status)).append("）\n");
        sb.append("本地存档：").append(SaveArchive.hasAnySaves(getFilesDir()) ? "检测到可导出存档" : "暂无存档").append("\n\n");
        sb.append("章节绑定状态：\n");
        for (int ch=1;ch<=8;++ch) {
            ChapterRegistry.Entry e=ChapterRegistry.forChapter(ch);
            ChapterSlot s=chapterSlots[ch-1];
            sb.append(String.format(Locale.ROOT,"Ep0%d %s：%s",ch,e.displayTitle,shortStatusText(s.status)));
            if (s.status==ChapterStatus.READY) {
                sb.append(" · ").append(e.dataDir);
                if (s.data!=null && !s.data.variantLabel().isEmpty()) sb.append(" · 已识别 ").append(s.data.variantLabel());
                if (!s.warning.isEmpty()) sb.append("（").append(s.warning).append('）');
            } else if (s.status==ChapterStatus.ERROR && !s.message.isEmpty()) {
                sb.append("（").append(s.message).append('）');
            }
            sb.append('\n');
        }
        AlertDialog.Builder builder=new AlertDialog.Builder(this)
                .setTitle("应用与章节诊断")
                .setMessage(sb.toString().trim())
                .setPositiveButton("返回",null);
        showLauncherDialog(builder.create());
    }
    private void hostMenu() {
        if (!canInteract() || kind()==Kind.MOVIE) return;
        final int id=generation;
        push(Kind.HOST_MENU);
        final Runnable[] after={null};
        String[] items={"运行诊断","恢复声音","选择数据目录","返回数据页"};
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("安卓宿主 · 系统入口")
                .setItems(items,(d,i) -> {
                    switch (i) {
                        case 0: after[0]=this::sessionDiagnostics; break;
                        case 1: after[0]=this::recoverSound; break;
                        case 2: after[0]=() -> confirmHostNavigation(true); break;
                        case 3: after[0]=() -> confirmHostNavigation(false); break;
                    }
                }).setNegativeButton("返回",null).create();
        showHostDialog(dialog,id,() -> { if (after[0]!=null) after[0].run(); });
    }
    private void showHostDialog(AlertDialog dialog,int id,Runnable after) {
        refresh(); hostDialog=dialog;
        dialog.setOnDismissListener(ignored -> {
            if (hostDialog!=dialog || id!=generation) return;
            hostDialog=null; if (kind()==Kind.HOST_MENU) pop();
            if (after!=null) after.run();
        });
        dialog.show();
    }
    private void sessionDiagnostics() {
        if (!running || kind()==Kind.HOST_MENU) return;
        int id=generation; String detail=diagnostics(); push(Kind.HOST_MENU);
        showHostDialog(new AlertDialog.Builder(this).setTitle("宿主运行诊断").setMessage(detail)
                .setPositiveButton("返回",null).create(),id,null);
    }
    private void recoverSound() {
        // Closing a native host dialog may restore window focus on the next traversal.
        if (!command(RESTORE_SOUND,0) && running) restoreSoundOnFocus=true;
    }
    private boolean restoreSoundOnFocus;
    private void confirmHostNavigation(boolean authorization) {
        if (!running || kind()==Kind.HOST_MENU) return;
        int id=generation; push(Kind.HOST_MENU);
        showHostDialog(new AlertDialog.Builder(this).setTitle(authorization ? "选择其他数据目录" : "返回数据页")
                .setMessage("未保存的进度将丢失。")
                .setPositiveButton("继续",(d,i) -> {
                    home("数据已就绪"); if (authorization) pick();
                }).setNegativeButton("取消",null).create(),id,null);
    }

    private static final class MovieRequest {
        final ScriptRequest script; final String path; final int generation;
        int position;
        boolean complete, submitted;
        MovieRequest(ScriptRequest request,String path,int generation) { script=request; this.path=path; this.generation=generation; }
    }
    private final class MovieRun {
        final MovieRequest request; final VideoView view; final FrameLayout layer;
        MediaPlayer player;
        boolean ready,seekPending,audible,started,focusKnown;
        final Runnable timeout=() -> { if (valid(this) && !ready) completeMovie(request(),this,"prepare-timeout"); };
        final Runnable sample=this::samplePosition;
        MovieRun(MovieRequest request) {
            this.request=request;
            view=new VideoView(MainActivity.this); view.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
            layer=new FrameLayout(MainActivity.this) {
                @Override public boolean onInterceptTouchEvent(MotionEvent e) { return true; }
                @Override public boolean onTouchEvent(MotionEvent e) { return stage!=null && stage.onTouchEvent(e); }
            };
            layer.setBackgroundColor(Color.BLACK); layer.addView(view); layout();
        }
        MovieRequest request() { return request; }
        void layout() {
            ScenePainter.StageArea a=stage.area;
            FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(Math.round(a.width),Math.round(a.height),Gravity.LEFT|Gravity.TOP);
            p.leftMargin=Math.round(a.left); p.topMargin=Math.round(a.top); view.setLayoutParams(p);
        }
        void samplePosition() {
            if (!valid(this) || !interactive() || !started) return;
            capturePosition(); view.postDelayed(sample,400);
        }
        void capturePosition() {
            if (!ready || seekPending) return;
            try { int position=view.getCurrentPosition(); if (position>0) request.position=position; }
            catch (RuntimeException ignored) { }
        }
    }
    private boolean valid(MovieRun run) {
        return run!=null && run==movieRun && run.request==movie && run.request.generation==generation && !run.request.complete;
    }
    private void serviceMovie() {
        MovieRequest req=movie;
        if (req==null || !interactive()) return;
        if (req.complete) {
            if (!req.submitted && canInteract()) req.submitted=answer(req.script,Action.MOVIE_DONE.result);
        } else if (movieRun==null && !busy) {
            if (req.path.isEmpty()) { completeMovie(req,null,"missing"); return; }
            stage.suspendGesture();
            MovieRun run=movieRun=new MovieRun(req);
            stageFrame.addView(run.layer,new FrameLayout.LayoutParams(-1,-1));
            run.view.setOnCompletionListener(p -> {
                if (valid(run) && p==run.player) completeMovie(req,run,"ended");
            });
            run.view.setOnErrorListener((p,what,extra) -> {
                if (valid(run) && (run.player==null || p==run.player)) completeMovie(req,run,"decode");
                return true;
            });
            run.view.setOnPreparedListener(p -> {
                if (!valid(run)) return;
                run.player=p; run.ready=true; run.started=false; run.view.removeCallbacks(run.timeout);
                try {
                    int resume=req.position;
                    if (resume>0 && resume<p.getDuration()) {
                        run.seekPending=true;
                        p.setOnSeekCompleteListener(seek -> {
                            if (!valid(run) || seek!=run.player) return;
                            run.seekPending=false; applyMovieAudio(run);
                        });
                        run.view.seekTo(resume);
                        run.view.postDelayed(() -> {
                            if (!valid(run) || !run.seekPending || p!=run.player) return;
                            run.seekPending=false; Log.w("HiguPerf","movieSeekTimeout "+frameLocation()); applyMovieAudio(run);
                        },1800);
                    } else { run.seekPending=false; applyMovieAudio(run); }
                } catch (RuntimeException e) { completeMovie(req,run,"start"); }
            });
            Bridge b=bridge;
            worker.post(() -> {
                if (bridge!=b || b==null || req.generation!=generation) return;
                b.movie(audible -> runOnUiThread(() -> {
                    if (!valid(run)) return;
                    run.audible=audible; run.focusKnown=true; applyMovieAudio(run);
                }));
            });
            run.view.postDelayed(run.timeout,VIDEO_TIMEOUT);
            try { run.view.setVideoURI(Uri.parse(req.path)); }
            catch (RuntimeException e) { completeMovie(req,run,"open"); }
        } else if (movieRun!=null) applyMovieAudio(movieRun);
    }
    private void applyMovieAudio(MovieRun run) {
        if (!valid(run) || !interactive() || !run.ready || run.seekPending || !run.focusKnown) return;
        try {
            float v=run.audible ? 1 : 0;
            run.player.setVolume(v,v);
            if (!run.started) {
                run.view.start(); run.started=true; run.view.removeCallbacks(run.sample); run.view.postDelayed(run.sample,400);
            }
        } catch (RuntimeException e) { completeMovie(run.request,run,"start"); }
    }
    private void detachMovieRun(boolean preserve) {
        MovieRun run=movieRun; if (run==null) return;
        movieRun=null;
        if (preserve) run.capturePosition();
        run.view.removeCallbacks(run.sample); run.view.removeCallbacks(run.timeout);
        run.view.setOnPreparedListener(null); run.view.setOnCompletionListener(null); run.view.setOnErrorListener(null);
        try { run.view.stopPlayback(); } catch (RuntimeException ignored) { }
        if (stageFrame!=null) stageFrame.removeView(run.layer);
    }
    private void locateMovieEnd(boolean keep) {
        detachMovieRun(keep);
        if (!keep) movie=null;
    }
    private void completeMovie(MovieRequest request,MovieRun source,String reason) {
        if (request==null || request!=movie || request.generation!=generation || request.complete || (source!=null && !valid(source))) return;
        request.complete=true; movieCompletions++;
        stage.suspendGesture(); forceAllowed=false;
        detachMovieRun(false);
        Bridge b=bridge;
        worker.post(() -> { if (b!=null && bridge==b && request.generation==generation) b.movie(null); });
        Log.i("HiguPerf","movieComplete="+reason+" count="+movieCompletions+" "+frameLocation());
        if (interactive() && !("ended".equals(reason) || "tap".equals(reason) || "back".equals(reason))) notice("片头不可用，继续阅读");
        refresh();
    }
    @Override protected void onPause() {
        active=false; forceAllowed=false;
        if (petalOverlay!=null) petalOverlay.setRunning(false);
        if (bgAnimator!=null) { bgAnimator.cancel(); bgAnimator=null; }
        if (launcherSurface!=null) launcherSurface.cancelAnimations();
        Bridge b=bridge; if (b!=null) b.foreground(false);
        stopTicks(); if (stage!=null) stage.cancelTouches();
        if (stage!=null) stage.lastDraw=0;
        locateMovieEnd(true); resetClock();
        final int id=generation;
        worker.postAtFrontOfQueue(() -> {
            if (id!=generation || b==null || bridge!=b) return;
            try { b.suspendGame(); engineHold=0; }
            catch (RuntimeException e) { error(id,e); }
        });
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume(); fullscreen(); active=true; resetClock();
        if (!running && petalOverlay!=null) petalOverlay.setRunning(true);
        final int id=generation;
        worker.post(() -> {
            Bridge b=bridge;
            if (id!=generation || b==null || !active) return;
            b.foreground(true); b.pause(false);
            refreshAudioFrame(b,id);
        });
        refresh();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus); windowFocused=hasFocus;
        if (!hasFocus) {
            forceAllowed=false; stopTicks(); if (stage!=null) stage.cancelTouches();
            if (movieRun!=null && movieRun.ready && movieRun.started) {
                movieRun.capturePosition();
                try { movieRun.view.pause(); } catch (RuntimeException ignored) { }
                movieRun.started=false;
            }
            if (stage!=null) stage.lastDraw=0;
            updateInputGate(); return;
        }
        fullscreen(); resetClock();
        if (restoreSoundOnFocus && command(RESTORE_SOUND,0)) restoreSoundOnFocus=false;
        else if (running && active) {
            final int id=generation; final Bridge b=bridge;
            worker.post(() -> refreshAudioFrame(b,id));
        }
        refresh();
    }
    @Override protected void onDestroy() {
        destroyed=true; active=false; clearSession(); releaseLauncher();
        for (ChapterSlot slot : chapterSlots) slot.atlas=null;
        preparedAtlas=null;
        worker.post(thread::quitSafely); super.onDestroy();
    }

    private void resetPerf() {
        frameIntervals=slowFrames=worstFrameNanos=lastWorkerNanos=maxWorkerNanos=lastPerfLog=expectedInputDrops=0;
        movieCompletions=0; lastWorkerQueueNanos=lastUiHandoffNanos=0;
    }
    private void recordWorker(long nanos) { lastWorkerNanos=nanos; maxWorkerNanos=Math.max(maxWorkerNanos,nanos); }
    private String frameLocation() {
        return last==null ? "no-frame" : "script="+last.optString("file").replaceAll("[^A-Za-z0-9_&/.-]","?")
                +" pc="+last.optInt("pc")+" page="+last.optInt("page")+" wait="+last.optInt("wait")+" ui="+last.optInt("ui");
    }
    private String diagnostics() {
        ScenePainter.StageArea a=stage.area;
        return String.format(Locale.ROOT,"%s · %s · Android %d\n%s\nstage=(%.0f, %.0f) %.0f×%.0f · %.0f Hz\n"
                        +"draw intervals=%d · slow=%d · max=%.1f ms\nworker latest/max=%.1f/%.1f ms · queue/UI=%.1f/%.1f ms · input guards=%d · movie completions=%d",
                Build.MODEL,Build.SUPPORTED_ABIS[0],Build.VERSION.SDK_INT,frameLocation(),a.left,
                a.top,a.width,a.height,stage.refreshRate(),frameIntervals,slowFrames,worstFrameNanos/1e6,
                lastWorkerNanos/1e6,maxWorkerNanos/1e6,lastWorkerQueueNanos/1e6,lastUiHandoffNanos/1e6,
                expectedInputDrops,movieCompletions)+(bridge==null ? "" : "\n"+bridge.imageDiagnostics());
    }

    private static final String[] QUIET_FRAME_FIELDS={
            "text","visible","adv","window","opacity","typing","idle","auto","skip","forced","faceLayer"
    };
    private static boolean sameQuietFrame(Bridge.Screen prior,Bridge.Screen next) {
        if (prior==null) return false;
        if (prior==next) return true;
        JSONObject a=prior.json, b=next.json;
        // Animated frames stay on the normal path. An idle refresh or unchanged mouth
        // frame doesn't need a redraw, unless asynchronous image loading changed a bitmap.
        if (continuous(a) || continuous(b) || a.has("transitionProgress") || b.has("transitionProgress")) return false;
        for (String field : QUIET_FRAME_FIELDS)
            if (!java.util.Objects.equals(a.opt(field),b.opt(field))) return false;
        return sameArray(a.optJSONArray("layers"),b.optJSONArray("layers"))
                && sameArray(a.optJSONArray("film"),b.optJSONArray("film"))
                && a.optString("layout").equals(b.optString("layout"))
                && prior.skin==next.skin && prior.mask==next.mask
                && java.util.Arrays.equals(prior.bitmaps,next.bitmaps)
                && java.util.Arrays.equals(prior.previous,next.previous)
                && java.util.Arrays.equals(prior.masks,next.masks);
    }
    private static boolean continuous(JSONObject frame) {
        return frame.optBoolean("tick") && !frame.optBoolean("lipOnlyTick");
    }
    private static boolean sameArray(JSONArray a,JSONArray b) {
        if (a==b) return true;
        if (a==null || b==null || a.length()!=b.length()) return false;
        for (int i=0;i<a.length();++i) {
            Object x=a.opt(i), y=b.opt(i);
            if (x instanceof JSONArray && y instanceof JSONArray) {
                if (!sameArray((JSONArray)x,(JSONArray)y)) return false;
            } else if (!java.util.Objects.equals(x,y)) return false;
        }
        return true;
    }

    private static final class Edge implements FrameGuard {
        final int page,wait,pc; final boolean typing,input,timedMotion; final ScriptRequest request;
        final String file;
        Edge(JSONObject j,ScriptRequest request) {
            page=j.optInt("page"); wait=j.optInt("wait"); pc=j.optInt("pc"); typing=j.optBoolean("typing"); input=j.optBoolean("input");
            timedMotion=j.optBoolean("timedMotion");
            file=j.optString("file"); this.request=request;
        }
        boolean samePage(JSONObject j) {
            return request.matches(j) && page==j.optInt("page") && file.equals(j.optString("file"));
        }
        public boolean matches(JSONObject j) {
            return samePage(j) && wait==j.optInt("wait") && typing==j.optBoolean("typing")
                    && input==j.optBoolean("input") && pc==j.optInt("pc");
        }
    }
    private final class Stage extends View implements FrameControls.Sink {
        final ScenePainter painter=new ScenePainter();
        final ScenePainter.StageArea area=new ScenePainter.StageArea();
        final FrameControls controls=new FrameControls(this);
        final RectF hostHit=new RectF();
        final Paint badge=new Paint(Paint.ANTI_ALIAS_FLAG);
        Interface surface;
        Entry pressed;
        Edge edge;
        long lastDraw,downUi;
        boolean gesture,pointersLive,multiple,hostDown,hiddenMenuDown,historyDown,historyDrag;
        boolean drawPending=true, surfaceDirty=true;
        UiAtlas atlas;
        Bridge.Screen presented;
        float beginX,beginY,touchX,touchY,scrollAtDown;
        int downId, cutoutL, cutoutT, cutoutR, cutoutB;

        Stage() {
            super(MainActivity.this); setBackgroundColor(Color.BLACK);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            setContentDescription("游戏舞台");
            if (preparedAtlas!=null) { painter.setAtlas(preparedAtlas); atlas=preparedAtlas; }
            painter.setFontScale(fontScale);
        }
        float refreshRate() { return getDisplay()==null ? 60f : Math.max(30f,getDisplay().getRefreshRate()); }
        void setCutouts(int l,int t,int r,int b) {
            if (cutoutL==l && cutoutT==t && cutoutR==r && cutoutB==b) return;
            cutoutL=l; cutoutT=t; cutoutR=r; cutoutB=b;
            resizeArea();
            invalidate();
        }
        void resizeArea() {
            float logical=last==null ? 853.333f : (float)last.optDouble("width",853.333);
            int w=getWidth(), h=getHeight(), size=dp(34);
            area.layoutStage(w,h,logical,cutoutL,cutoutT,cutoutR,cutoutB,size,hostHit);
            if (movieRun!=null) movieRun.layout();
            compose();
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) { suspendGesture(); resizeArea(); }
        void invalidateSurface() { surfaceDirty=true; }
        void present(Bridge.Screen screen,boolean changed) {
            if (screen.deferred) return;
            if (changed || kind()!=Kind.NORMAL || !sameQuietFrame(presented,screen)) drawPending=true;
            painter.present(screen);
            presented=screen;
        }
        void compose() {
            if (last==null || ui==null || area.scale<=0) { surface=null; return; }
            int readingKey=kind()==Kind.NORMAL && prompt==null ? readingControlsKey(last) : -1;
            boolean sameOwner=surface!=null && ui.revision()==composedRevision && prompt==composedPrompt
                    && composedWidth==area.logicalWidth && readingKey==composedReading && composedFontScale==fontScale;
            if (!surfaceDirty && sameOwner && kind()==Kind.HISTORY && historyRows==composedHistory) {
                if (surface.replaying!=replaying) drawPending=true;
                surface.scroll(historyScroll); surface.replaying=replaying;
                return;
            }
            if (!surfaceDirty && sameOwner && kind()!=Kind.HISTORY) return;
            if (gesture && surface!=null && ui.revision()==downUi && prompt==composedPrompt) return;
            surface=makeInterface(area.logicalWidth);
            composedRevision=ui.revision();
            composedPrompt=prompt;
            composedWidth=area.logicalWidth;
            composedReading=readingKey;
            composedHistory=historyRows;
            composedFontScale=fontScale;
            surfaceDirty=false;
            drawPending=true;
        }
        private JSONArray composedHistory;
        private Confirmation composedPrompt;
        private long composedRevision;
        private float composedWidth;
        private int composedReading, composedFontScale=100;
        @Override protected void onDraw(Canvas canvas) {
            painter.draw(canvas,area,surface,pressed);
            if (kind()!=Kind.MOVIE && kind()!=Kind.HOST_MENU && !hostHit.isEmpty()) {
                float r=Math.min(hostHit.width(),hostHit.height())*.26f;
                badge.setStyle(Paint.Style.FILL);
                badge.setColor(0x991c1820); canvas.drawRoundRect(hostHit,r,r,badge);
                badge.setStyle(Paint.Style.STROKE); badge.setStrokeWidth(Math.max(1f,dp(1)));
                badge.setColor(0x55f4ead8); canvas.drawRoundRect(hostHit,r,r,badge);
                badge.setStyle(Paint.Style.FILL);
                badge.setColor(IVORY); badge.setTypeface(Typeface.DEFAULT); badge.setTextSize(dp(18));
                badge.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("≡",hostHit.centerX(),hostHit.centerY()-(badge.ascent()+badge.descent())/2,badge);
            }
            if (!interactive() || !atEngine() || kind()!=Kind.NORMAL || last==null || !last.optBoolean("tick") || last.optBoolean("lipOnlyTick")) { lastDraw=0; return; }
            long now=SystemClock.elapsedRealtimeNanos();
            if (lastDraw!=0) {
                long delta=now-lastDraw; frameIntervals++; worstFrameNanos=Math.max(worstFrameNanos,delta);
                if (delta>1.5e9/refreshRate()) slowFrames++;
                if (now-lastPerfLog>5000000000L && (frameIntervals%120==0 || delta>32000000L)) {
                    lastPerfLog=now;
                    Log.i("HiguPerf",String.format(Locale.ROOT,"drawIntervalMs=%.2f workerMs=%.2f queueMs=%.2f handoffMs=%.2f slow=%d frames=%d %s stage=%dx%d",
                            delta/1e6,lastWorkerNanos/1e6,lastWorkerQueueNanos/1e6,lastUiHandoffNanos/1e6,
                            slowFrames,frameIntervals,frameLocation(),Math.round(area.width),Math.round(area.height)));
                }
            }
            lastDraw=now;
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (kind()!=Kind.MOVIE) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(HOST_ACCESSIBILITY_ACTION,"安卓宿主菜单"));
        }
        @Override public boolean performAccessibilityAction(int action,Bundle arguments) {
            if (action==HOST_ACCESSIBILITY_ACTION && canInteract() && kind()!=Kind.MOVIE) { hostMenu(); return true; }
            return super.performAccessibilityAction(action,arguments);
        }
        float unit(float px) { return px/getResources().getDisplayMetrics().density; }
        private Entry target(float x,float y) { return surface==null || !area.contains(x,y) ? null : surface.hit(area.x(x),area.y(y)); }
        private boolean sameSurface() {
            return canInteract() && ui.revision()==downUi && edge!=null && (!atEngine() || edge.samePage(last));
        }
        void suspendGesture() {
            if (pressed!=null) { drawPending=true; invalidate(); }
            controls.suspendSurface(); gesture=false; hiddenMenuDown=false; historyDown=false; historyDrag=false;
            pressed=null; edge=null;
        }
        void cancelTouches() {
            if (pressed!=null) { drawPending=true; invalidate(); }
            controls.cancel(); gesture=false; pointersLive=false; multiple=false;
            hostDown=false; hiddenMenuDown=false; historyDown=false; historyDrag=false;
            pressed=null; edge=null;
        }
        @Override public void timer(boolean ignored) { }
        @Override public void menu() { hostMenu(); }
        @Override public void rightClick() {
            if (!hostDown && sameSurface()) MainActivity.this.rightClick();
        }
        @Override public void history() {
            if (!hostDown && !hiddenMenuDown && pressed==null && sameSurface() && kind()==Kind.NORMAL) openHistory();
        }
        @Override public void hold(boolean down) { force(down,0); }
        @Override public void hold(boolean down,long epoch) {
            if (!down || (!hostDown && canInteract())) force(down,epoch);
        }
        @Override public void tap(int page,boolean typing) {
            if (historyDrag) return;
            if (!sameSurface() || edge.page!=page || edge.typing!=typing) { expectedInputDrops++; return; }
            if (kind()==Kind.MOVIE) { if (area.contains(touchX,touchY)) completeMovie(movie,movieRun,"tap"); return; }
            if (hostDown) { if (hostHit.contains(touchX,touchY)) menu(); return; }
            if (!area.contains(beginX,beginY) || !area.contains(touchX,touchY)) return;
            if (prompt==null && kind()==Kind.HIDDEN_WINDOW) { pop(); return; }
            if (hiddenMenuDown) {
                if (FrameControls.hiddenMenuEdge(area.x(touchX),area.y(touchY),area.logicalWidth)) openGameMenu();
                return;
            }
            if (pressed!=null) {
                if (kind()==Kind.NORMAL && prompt==null && composedReading!=readingControlsKey(last)) return;
                if (pressed==target(touchX,touchY) && pressed.action!=null) pressed.action.run();
                return;
            }
            if (prompt==null && kind()==Kind.HISTORY && historyDown && surface!=null) {
                int i=surface.historyVoice(area.x(touchX),area.y(touchY),area.logicalWidth);
                if (i>=0) playHistory(i);
                return;
            }
            if (atEngine() && kind()==Kind.NORMAL && edge.input && target(touchX,touchY)==null) {
                // Ignored clicks during the pan must leave the update clock running.
                boolean cancelsPlayback=last.optBoolean("skip") || last.optBoolean("forced") ||
                        (last.optBoolean("auto") && !last.optBoolean("clickDuringAuto"));
                if (edge.timedMotion && !cancelsPlayback) return;
                // The page drawn on DOWN owns the edge even if an update was already queued.
                if (edge.matches(last)) command(LEFT,0,edge,HistoryAudio.KEEP,null);
                else expectedInputDrops++;
            }
        }
        private void movePointers(MotionEvent e,int newIndex) {
            for (int i=0;i<e.getPointerCount();++i)
                if (i!=newIndex) controls.pointerMove(e.getPointerId(i),unit(e.getX(i)),unit(e.getY(i)));
            if ((!historyDrag && multiple) || !historyDown || surface==null) return;
            int primary=e.findPointerIndex(downId);
            if (primary<0) return;
            float delta=e.getY(primary)-beginY;
            if (!historyDrag && Math.abs(delta)<=dp(10)) return;
            if (!historyDrag) {
                historyDrag=true;
                controls.claimDrag();
            }
            surface.scroll(scrollAtDown-delta/area.scale);
            historyScroll=surface.scroll;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int action=e.getActionMasked(), index=e.getActionIndex();
            if (action==MotionEvent.ACTION_CANCEL) { cancelTouches(); refresh(); return true; }
            if (action==MotionEvent.ACTION_DOWN) {
                cancelTouches();
                if (!canInteract()) {
                    controls.busyFrame(); expectedInputDrops++;
                    float x=e.getX(index), y=e.getY(index);
                    if (running && interactive() && last!=null && ui!=null && area.contains(x,y)) {
                        pointersLive=true;
                        controls.pointerDown(e.getPointerId(index),unit(x),unit(y),e.getEventTime(),
                                last.optInt("page"),last.optBoolean("typing"));
                    }
                    return true;
                }
                float x=e.getX(index), y=e.getY(index);
                beginX=x; beginY=y; hostDown=kind()!=Kind.MOVIE && hostHit.contains(x,y);
                if (!hostDown && !area.contains(x,y)) return true;
                downId=e.getPointerId(index); gesture=true; pointersLive=true;
                edge=new Edge(last,script); downUi=ui.revision();
                pressed=hostDown ? null : target(x,y);
                hiddenMenuDown=!hostDown && pressed==null && atEngine()
                        && (kind()==Kind.NORMAL || (kind()==Kind.CHOICE && script.code==6))
                        && last.optBoolean("hideButtons") && edge.input
                        && FrameControls.hiddenMenuEdge(area.x(x),area.y(y),area.logicalWidth);
                historyDown=kind()==Kind.HISTORY && prompt==null && surface!=null && area.contains(x,y)
                        && surface.historyPane(area.x(x),area.y(y),area.logicalWidth);
                scrollAtDown=surface==null ? 0 : surface.scroll;
                controls.pointerDown(downId,unit(x),unit(y),e.getEventTime(),edge.page,edge.typing);
                if (pressed!=null) invalidate();
                return true;
            }
            if (!pointersLive) return true;
            Entry previousPress=pressed;
            float previousScroll=historyScroll;
            switch (action) {
                case MotionEvent.ACTION_POINTER_DOWN:
                    // No child widget acts on DOWN; the same recognizer owns all pointers,
                    // including touches beginning on a menu row (or on different rows).
                    if (hostDown) {
                        cancelTouches(); refresh(); return true;
                    }
                    if (!area.contains(e.getX(index),e.getY(index))) return true;
                    movePointers(e,index);
                    multiple=true; pressed=null;
                    int p=edge!=null ? edge.page : (last==null ? 0 : last.optInt("page"));
                    boolean w=edge!=null ? edge.typing : (last!=null && last.optBoolean("typing"));
                    controls.pointerDown(e.getPointerId(index),unit(e.getX(index)),unit(e.getY(index)),e.getEventTime(),p,w);
                    break;
                case MotionEvent.ACTION_MOVE:
                    movePointers(e,-1);
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_UP:
                    movePointers(e,-1);
                    touchX=e.getX(index); touchY=e.getY(index);
                    int upId=e.getPointerId(index);
                    controls.pointerUp(upId,unit(touchX),unit(touchY),e.getEventTime());
                    if (upId==downId) historyDown=false;
                    if (action==MotionEvent.ACTION_UP) {
                        gesture=false; pointersLive=false; multiple=false; hostDown=false;
                        hiddenMenuDown=false; historyDown=false; historyDrag=false;
                        pressed=null; edge=null;
                        compose();
                    }
                    break;
                default: break;
            }
            if (drawPending || previousPress!=pressed || previousScroll!=historyScroll) {
                drawPending=false;
                invalidate();
            }
            return true;
        }
        @Override public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getActionMasked()==MotionEvent.ACTION_BUTTON_PRESS && e.getActionButton()==MotionEvent.BUTTON_SECONDARY) {
                MainActivity.this.rightClick(); return true;
            }
            if (e.getActionMasked()==MotionEvent.ACTION_SCROLL && canInteract() && e.getAxisValue(MotionEvent.AXIS_VSCROLL)!=0) {
                if (kind()==Kind.HISTORY && surface!=null) {
                    surface.scroll(surface.scroll-e.getAxisValue(MotionEvent.AXIS_VSCROLL)*42); historyScroll=surface.scroll; invalidate();
                } else if (kind()==Kind.NORMAL) openHistory();
                return true;
            }
            return super.onGenericMotionEvent(e);
        }
    }
}
