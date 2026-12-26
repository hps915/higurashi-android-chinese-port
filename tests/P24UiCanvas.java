package android.graphics;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Arc2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import javax.imageio.ImageIO;

// Source is installed as android/graphics/Canvas.java by the host runner.
public class Canvas {
    public static final class Blit {
        public final Bitmap bitmap;
        public final Rectangle source;
        public final Rectangle2D destination, visible;
        Blit(Bitmap bitmap, Rectangle source, Rectangle2D destination, Rectangle2D visible) {
            this.bitmap=bitmap;
            this.source=source;
            this.destination=destination;
            this.visible=visible;
        }
    }

    public static final class GlyphRun {
        public final String text;
        public final Rectangle2D bounds;
        GlyphRun(String text,Rectangle2D bounds) { this.text=text; this.bounds=bounds; }
    }

    public final ArrayList<Blit> blits=new ArrayList<>();
    public final ArrayList<GlyphRun> glyphs=new ArrayList<>();
    public final ArrayList<String> labels=new ArrayList<>();
    public int arcs, clips;
    private final BufferedImage output;
    private final ArrayList<Graphics2D> states=new ArrayList<>();

    public Canvas(int width,int height) {
        output=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics=output.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        states.add(graphics);
    }
    public Canvas(Bitmap bitmap) {
        output=bitmap.image;
        Graphics2D graphics=output.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        states.add(graphics);
    }
    private Graphics2D graphics() { return states.get(states.size()-1); }
    public int save() {
        int count=states.size();
        states.add((Graphics2D)graphics().create());
        return count;
    }
    public void restore() { states.remove(states.size()-1).dispose(); }
    public void restoreToCount(int count) { while (states.size()>count) restore(); }
    public int saveLayerAlpha(RectF r,int alpha) { throw new UnsupportedOperationException("scene layer alpha"); }
    public int saveLayer(RectF r,Paint paint) { throw new UnsupportedOperationException("scene layer effects"); }
    public void translate(float x,float y) { graphics().translate(x,y); }
    public void rotate(float angle) { graphics().rotate(Math.toRadians(angle)); }
    public void scale(float x,float y) { graphics().scale(x,y); }
    private static Rectangle2D rect(float l,float t,float r,float b) { return new Rectangle2D.Float(l,t,r-l,b-t); }
    public boolean clipRect(float l,float t,float r,float b) {
        clips++;
        graphics().clip(rect(l,t,r,b));
        return !graphics().getClipBounds().isEmpty();
    }
    public void drawColor(int color) {
        Graphics2D device=(Graphics2D)graphics().create();
        Shape clip=device.getClip();
        AffineTransform matrix=device.getTransform();
        device.setTransform(new AffineTransform());
        device.setClip(clip==null ? null : matrix.createTransformedShape(clip));
        device.setColor(new java.awt.Color(color,true));
        device.fillRect(0,0,output.getWidth(),output.getHeight());
        device.dispose();
    }
    private void shape(Shape shape,Paint paint) {
        Graphics2D graphics=graphics();
        if (paint.shader instanceof LinearGradient) {
            LinearGradient g=(LinearGradient)paint.shader;
            if (g.x0==g.x1) graphics.setPaint(new java.awt.GradientPaint(g.x0,g.y0,new java.awt.Color(g.c0,true),g.x1,g.y1,new java.awt.Color(g.c1,true)));
            else graphics.setPaint(new java.awt.GradientPaint(g.x0,g.y0,new java.awt.Color(g.c0,true),g.x1,g.y1,new java.awt.Color(g.c1,true)));
        } else {
            graphics.setColor(new java.awt.Color(paint.color,true));
        }
        if (paint.style==Paint.Style.FILL) graphics.fill(shape);
        else {
            graphics.setStroke(new BasicStroke(paint.stroke));
            graphics.draw(shape);
        }
    }
    public void drawRect(float l,float t,float r,float b,Paint paint) { shape(rect(l,t,r,b),paint); }
    public void drawRect(RectF r,Paint paint) { drawRect(r.left,r.top,r.right,r.bottom,paint); }
    public void drawRoundRect(float l,float t,float r,float b,float rx,float ry,Paint paint) {
        drawRoundRect(new RectF(l,t,r,b),rx,ry,paint);
    }
    public void drawRoundRect(RectF r,float rx,float ry,Paint paint) {
        shape(new java.awt.geom.RoundRectangle2D.Float(r.left,r.top,r.right-r.left,r.bottom-r.top,rx*2,ry*2),paint);
    }
    public void drawLine(float x0,float y0,float x1,float y1,Paint paint) {
        shape(new java.awt.geom.Line2D.Float(x0,y0,x1,y1),paint);
    }
    public void drawPath(Path path,Paint paint) { shape(path.shape,paint); }
    public void drawArc(float l,float t,float r,float b,float start,float sweep,boolean center,Paint paint) {
        arcs++;
        shape(new Arc2D.Float(l,t,r-l,b-t,-start,-sweep,center ? Arc2D.PIE : Arc2D.OPEN),paint);
    }
    public void drawText(String s,float x,float y,Paint paint) {
        labels.add(s);
        Graphics2D graphics=graphics();
        float offset=paint.align==Paint.Align.CENTER ? paint.measureText(s)/2 :
                paint.align==Paint.Align.RIGHT ? paint.measureText(s) : 0;
        graphics.setFont(paint.font());
        Shape ink=graphics.getFont().createGlyphVector(graphics.getFontRenderContext(),s).getOutline(x-offset,y);
        glyphs.add(new GlyphRun(s,graphics.getTransform().createTransformedShape(ink).getBounds2D()));
        graphics.setColor(new java.awt.Color(paint.color,true));
        graphics.drawString(s,x-offset,y);
    }
    public void drawBitmap(Bitmap bitmap,Rect src,RectF dst,Paint paint) {
        Rectangle region=src==null ? new Rectangle(0,0,bitmap.getWidth(),bitmap.getHeight()) :
                new Rectangle(src.left,src.top,src.right-src.left,src.bottom-src.top);
        Rectangle2D target=rect(dst.left,dst.top,dst.right,dst.bottom);
        if (!new Rectangle(0,0,bitmap.getWidth(),bitmap.getHeight()).contains(region) ||
                target.isEmpty()) throw new AssertionError("invalid bitmap blit");
        Graphics2D graphics=graphics();
        AffineTransform transform=graphics.getTransform();
        Area visible=new Area(target);
        Shape clip=graphics.getClip();
        if (clip!=null) visible.intersect(new Area(clip));
        blits.add(new Blit(bitmap,region,transform.createTransformedShape(target).getBounds2D(),
                transform.createTransformedShape(visible).getBounds2D()));
        BufferedImage pixels=bitmap.image.getSubimage(region.x,region.y,region.width,region.height);
        AffineTransform placement=AffineTransform.getTranslateInstance(dst.left,dst.top);
        placement.scale(target.getWidth()/region.width,target.getHeight()/region.height);
        graphics.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,(paint.color>>>24)/255f));
        graphics.drawImage(pixels,placement,null);
        graphics.setComposite(AlphaComposite.SrcOver);
    }
    public int pixel(int x,int y) { return output.getRGB(x,y); }
    public void writePreview(File file) throws IOException {
        if (states.size()!=1) throw new AssertionError("unbalanced Canvas state");
        graphics().dispose();
        if (!ImageIO.write(output,"PNG",file)) throw new IOException("PNG encoder unavailable");
    }
}
