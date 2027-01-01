package org.higurashi.aplus.lab;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.util.function.Consumer;
import org.json.JSONObject;

// Deterministic engine responses for Stage routing tests. ReturnTitle separately uses real JNI.
final class Bridge {
    static final int REFRESH=22, HISTORY_POLL=23;
    final Bitmap title;
    String base;
    int op=-1, value, count;
    int nextScreen=-1;
    boolean closeMouth;
    Bridge(Bitmap title) { this.title=title; }
    Bridge(Context c,TreeData tree,File root,int checkpoint) { throw new AssertionError("unexpected startup"); }
    Bridge(Context c,TreeData tree,File root,int checkpoint,int chapter,String dataId) { throw new AssertionError("unexpected startup"); }
    String imageDiagnostics() { return ""; }
    void trimImages() { }
    void setDisplayHeight(int px) { }
    static final class Screen {
        final JSONObject json;
        final boolean deferred=false;
        final Bitmap skin=null, mask=null, titleArt, menuSkin=null;
        final Bitmap[] bitmaps, previous, masks;
        final int[] bitmapW, bitmapH, prevW, prevH;
        Screen(String text,Bitmap title) throws org.json.JSONException {
            json=new JSONObject(text);
            titleArt=title;
            int count=json.optJSONArray("layers")==null ? 0 : json.optJSONArray("layers").length();
            bitmaps=new Bitmap[count]; previous=new Bitmap[count]; masks=new Bitmap[count];
            bitmapW=new int[count]; bitmapH=new int[count]; prevW=new int[count]; prevH=new int[count];
            if (count>0) bitmaps[0]=title;
        }
    }

    Screen step(int op,int value) throws org.json.JSONException {
        this.op=op;
        this.value=value;
        count++;
        switch (op) {
            case 0:
                if (!closeMouth) throw new AssertionError("unexpected preview tick");
                return new Screen(base.replace("\"tick\":true", "\"tick\":false")
                        .replace("\"lipOnlyTick\":true", "\"lipOnlyTick\":false")+"}",title);
            case 16:
                return new Screen(base + ",\"saves\":[{\"slot\":\"1\",\"exists\":true,"
                        +"\"description\":\"本机预览测试档\",\"time\":0},{\"slot\":\"2\",\"exists\":false}]}",title);
            case 27:
                if (value!=0 && value!=1) throw new AssertionError("unexpected cut-voice value");
                return new Screen(base+",\"cutVoiceOnClick\":"+(value!=0)+"}",title);
            case 28:
                return new Screen(base+",\"messageSpeed\":"+value+"}",title);
            case 2:
                if (nextScreen<0) throw new AssertionError("unexpected script UI result");
                base=base.substring(0,base.indexOf(",\"ui\":"))+",\"ui\":"+nextScreen;
                nextScreen=-1;
                return new Screen(base+"}",title);
            default:
                throw new AssertionError("unexpected preview engine operation "+op);
        }
    }
    void foreground(boolean value) { }
    void pause(boolean value) { }
    void suspendGame() { }
    void setAudioFrameListener(Runnable r) { }
    void setHistoryOpen(boolean value) { }
    void movie(Consumer<Boolean> listener) { }
    void dispose() { }
}
