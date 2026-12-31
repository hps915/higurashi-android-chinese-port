"""Graphics and text compatibility types for the Java2D host preview."""
GRAPHICS = {
    "Bitmap": """package android.graphics;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;
public final class Bitmap {
    public enum Config { ARGB_8888 }
    public enum CompressFormat { JPEG, PNG, WEBP }
    final BufferedImage image;
    private Bitmap(BufferedImage image) { this.image=image; }
    public static Bitmap createBitmap(int w,int h,Config config) {
        return new Bitmap(new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB));
    }
    public static Bitmap createBitmap(int[] colors,int w,int h,Config config) {
        BufferedImage image=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,w,h,colors,0,w);
        return new Bitmap(image);
    }
    public static Bitmap readLocal(File file) throws IOException {
        BufferedImage image=ImageIO.read(file);
        if (image==null) throw new IOException("unreadable preview PNG");
        return new Bitmap(image);
    }
    public boolean compress(CompressFormat format,int quality,java.io.OutputStream out) {
        try {
            if (format==CompressFormat.JPEG) {
                BufferedImage rgb=new BufferedImage(getWidth(),getHeight(),BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g=rgb.createGraphics(); g.drawImage(image,0,0,null); g.dispose();
                return ImageIO.write(rgb,"JPG",out);
            }
            return ImageIO.write(image,"PNG",out);
        } catch (IOException e) { return false; }
    }
    public int getWidth() { return image.getWidth(); }
    public int getHeight() { return image.getHeight(); }
    public int getPixel(int x,int y) { return image.getRGB(x,y); }
    public void recycle() { image.flush(); }
}""",
    "BitmapFactory": """package android.graphics;
import java.io.File;
import java.io.IOException;
public final class BitmapFactory {
    public static Bitmap decodeFile(String path) {
        try { return Bitmap.readLocal(new File(path)); } catch (IOException e) { return null; }
    }
}""",
    "Shader": """package android.graphics;
public class Shader {
    public enum TileMode { CLAMP, REPEAT, MIRROR }
}""",
    "LinearGradient": """package android.graphics;
public class LinearGradient extends Shader {
    final float x0,y0,x1,y1;
    final int c0,c1;
    public LinearGradient(float x0,float y0,float x1,float y1,int c0,int c1,TileMode tile) {
        this.x0=x0; this.y0=y0; this.x1=x1; this.y1=y1; this.c0=c0; this.c1=c1;
    }
}""",
    "Color": """package android.graphics;
public class Color {
    public static int argb(int a,int r,int g,int b) { return (a<<24)|(r<<16)|(g<<8)|b; }
}""",
    "Path": """package android.graphics;
import java.awt.geom.Path2D;
public class Path {
    final Path2D.Float shape=new Path2D.Float();
    public void reset() { shape.reset(); }
    public void moveTo(float x,float y) { shape.moveTo(x,y); }
    public void lineTo(float x,float y) { shape.lineTo(x,y); }
    public void close() { shape.closePath(); }
}""",
    "Rect": """package android.graphics;
public class Rect {
    public int left,top,right,bottom;
    public void set(int l,int t,int r,int b) { left=l; top=t; right=r; bottom=b; }
}""",
    "Typeface": """package android.graphics;
import java.awt.Font;
public class Typeface {
    public static final Typeface SERIF=new Typeface(), DEFAULT=new Typeface(), MONOSPACE=new Typeface();
    static final Font preview=select();
    private static Font select() {
        for (String name : new String[]{"Microsoft YaHei","DengXian","SimSun","Dialog"}) {
            Font f=new Font(name,Font.PLAIN,16);
            if (f.canDisplayUpTo("寒蝉设置语音返回")<0) return f;
        }
        throw new IllegalStateException("Host font missing required Chinese glyphs");
    }
}""",
    "Paint": """package android.graphics;
import java.awt.Font;
import java.awt.font.FontRenderContext;
public class Paint {
    public static final int ANTI_ALIAS_FLAG=1, FILTER_BITMAP_FLAG=2;
    public enum Align { LEFT,CENTER,RIGHT }
    public enum Style { FILL,STROKE }
    private static final FontRenderContext FRC=new FontRenderContext(null,true,true);
    int color=0xff000000;
    float size=16, stroke=1;
    Align align=Align.LEFT;
    Style style=Style.FILL;
    Shader shader;
    public Paint(int flags) { }
    Font font() { return Typeface.preview.deriveFont(size); }
    public void reset() { color=0xff000000; style=Style.FILL; align=Align.LEFT; size=16; stroke=1; shader=null; }
    public Shader setShader(Shader value) { shader=value; return value; }
    public void setColor(int value) { color=value; }
    public void setAlpha(int value) { color=(color&0xffffff)|(value<<24); }
    public void setTextSize(float value) { size=value; }
    public void setLetterSpacing(float value) { }
    public float getTextSize() { return size; }
    public Typeface setTypeface(Typeface face) { return face; }
    public void setStrokeWidth(float value) { stroke=value; }
    public void setStyle(Style value) { style=value; }
    public void setTextAlign(Align value) { align=value; }
    public void setShadowLayer(float radius,float dx,float dy,int value) { }
    public void setAntiAlias(boolean value) { }
    public void setFilterBitmap(boolean value) { }
    public Xfermode setXfermode(Xfermode mode) {
        if (mode!=null) throw new UnsupportedOperationException("scene mask");
        return mode;
    }
    public ColorFilter setColorFilter(ColorFilter filter) { return filter; }
    public float measureText(String s) { return (float)font().getStringBounds(s,FRC).getWidth(); }
    public int breakText(String s,boolean forward,float maxWidth,float[] measured) {
        if (!forward) throw new UnsupportedOperationException("backwards text");
        int end=0;
        while (end<s.length()) {
            int next=s.offsetByCodePoints(end,1);
            if (measureText(s.substring(0,next))>maxWidth) break;
            end=next;
        }
        if (measured!=null) measured[0]=measureText(s.substring(0,end));
        return end;
    }
    public float ascent() { return -font().getLineMetrics("中",FRC).getAscent(); }
    public float descent() { return font().getLineMetrics("中",FRC).getDescent(); }
}""",
}

TEXT = {
    "Layout": """package android.text;
public class Layout {
    public static final int BREAK_STRATEGY_SIMPLE=0;
    public enum Alignment { ALIGN_NORMAL, ALIGN_CENTER }
}""",
    "TextUtils": """package android.text;
public class TextUtils { public enum TruncateAt { END } }""",
    "StaticLayout": r"""package android.text;
import android.graphics.Canvas;
import java.util.ArrayList;
public final class StaticLayout extends Layout {
    private final ArrayList<String> lines=new ArrayList<>();
    private final ArrayList<Integer> starts=new ArrayList<>();
    private final int width,lineHeight;
    private final Alignment alignment;
    private final TextPaint paint;
    private StaticLayout(Builder b) {
        this.paint=b.paint; this.width=b.width; this.alignment=b.align;
        this.lineHeight=(int)Math.ceil(-paint.ascent()+paint.descent()+b.spacing);
        String remaining=b.text;
        int offset=0;
        while (!remaining.isEmpty()) {
            int newline=remaining.indexOf('\n');
            String paragraph=newline>=0 ? remaining.substring(0,newline) : remaining;
            int count=paint.breakText(paragraph,true,width,null);
            boolean last=lines.size()+1>=b.maxLines;
            String line=paragraph.substring(0,count);
            if (last && b.ellipsis && count<remaining.length()) {
                count=paint.breakText(paragraph,true,width-paint.measureText("…"),null);
                line=paragraph.substring(0,count)+"…";
            }
            lines.add(line); starts.add(offset);
            if (last) break;
            if (count==paragraph.length() && newline>=0) count++;
            if (count==0) throw new AssertionError("preview text box too narrow");
            remaining=remaining.substring(count);
            offset+=count;
        }
    }
    public int getHeight() { return lineHeight*lines.size(); }
    public int getWidth() { return width; }
    public int getLineTop(int row) { return row*lineHeight; }
    public int getLineBottom(int row) { return getLineTop(row+1); }
    public int getLineForOffset(int offset) {
        int row=0;
        while (row+1<starts.size() && starts.get(row+1)<=offset) row++;
        return row;
    }
    public int getLineStart(int row) { return starts.get(row); }
    public float getLineRight(int row) { return paint.measureText(lines.get(row)); }
    public int getLineBaseline(int row) { return getLineTop(row)+(int)Math.ceil(-paint.ascent()); }
    public float getPrimaryHorizontal(int offset) {
        int row=getLineForOffset(offset);
        String line=lines.get(row);
        return paint.measureText(line.substring(0,Math.min(line.length(),offset-getLineStart(row))));
    }
    public void draw(Canvas canvas) {
        for (int i=0;i<lines.size();++i) {
            String line=lines.get(i);
            float x=alignment==Alignment.ALIGN_CENTER ? (width-paint.measureText(line))/2 : 0;
            canvas.drawText(line,x,getLineTop(i)-paint.ascent(),paint);
        }
    }
    public static final class Builder {
        private final String text;
        private final int width;
        private final TextPaint paint;
        private boolean ellipsis;
        private int maxLines=Integer.MAX_VALUE;
        private float spacing;
        private Alignment align=Alignment.ALIGN_NORMAL;
        Builder(String text,TextPaint paint,int width) { this.text=text; this.paint=paint; this.width=width; }
        public static Builder obtain(CharSequence text,int start,int end,TextPaint paint,int width) {
            return new Builder(text.subSequence(start,end).toString(),paint,width);
        }
        public Builder setAlignment(Alignment value) { align=value; return this; }
        public Builder setIncludePad(boolean value) { return this; }
        public Builder setLineSpacing(float extra,float factor) { spacing=extra; return this; }
        public Builder setBreakStrategy(int value) { return this; }
        public Builder setMaxLines(int value) { maxLines=value; return this; }
        public Builder setEllipsize(TextUtils.TruncateAt value) { ellipsis=true; return this; }
        public StaticLayout build() { return new StaticLayout(this); }
    }
}""",
}
