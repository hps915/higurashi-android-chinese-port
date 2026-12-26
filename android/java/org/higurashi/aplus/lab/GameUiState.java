package org.higurashi.aplus.lab;
import java.util.ArrayList;import java.util.Collections;import java.util.List;
final class GameUiState {
 static final int ROWS_PER_PAGE = 8;

 static int listPageCount(int rows) { return rows == 0 ? 1 : (rows - 1) / ROWS_PER_PAGE + 1; }
 static int restoreListPage(int page, int rows) {
  return page >= 0 && page < listPageCount(rows) ? page : 0;
 }
 static final int TIP_COLUMNS = 4;
 static final float TIP_TOP = 76, TIP_HEIGHT = 154, TIP_GAP = 12;

 static float tipWidth(float stageWidth) { return (stageWidth - 2 * tipMargin(stageWidth) - 3 * TIP_GAP) / TIP_COLUMNS; }
 static float tipLeft(float stageWidth, int slot) {
  return tipMargin(stageWidth) + (slot % TIP_COLUMNS) * (tipWidth(stageWidth) + TIP_GAP);
 }
 static float tipTop(int slot) { return TIP_TOP + slot / TIP_COLUMNS * (TIP_HEIGHT + TIP_GAP); }
 private static float tipMargin(float width) { return Math.min(44, width * .07f); }

 static final class TipPages {
  private int page, returnMode = -1;

  int page() { return page; }
  void turn(int next, int rows) { page = restoreListPage(next, rows); }
  void reading(int mode) { returnMode = mode; }
  void readingFailed() { returnMode = -1; }
  void enter(int mode, int rows) {
   page = returnMode == mode ? restoreListPage(page, rows) : 0;
   returnMode = -1;
  }
  void reset() { page = 0; returnMode = -1; }
 }

 enum Kind{TITLE,NORMAL,HIDDEN_WINDOW,GAME_MENU,HOST_MENU,CONFIG,SAVE_LOAD,HISTORY,CHOICE,MOVIE,TITLE_SCREEN,CHAPTER_PREVIEW,CHAPTER_SCREEN,TIPS,EXTRAS,CHAPTER_JUMP}
 static final class Frame{
  final Kind kind,parent;final String scriptId,audioTrack;final int page,callDepth,audioPosition;final boolean forceSkip;
  Frame(Kind k,Kind p,String s,int pg,int d,String a,int pos,boolean fs){if(k==null)throw new IllegalArgumentException("kind");kind=k;parent=p;scriptId=s;page=pg;callDepth=d;audioTrack=a;audioPosition=pos;forceSkip=fs;}
 }
 private final List<Frame> stack=new ArrayList<>();private long revision;
 GameUiState(Frame root){if(root==null||root.parent!=null)throw new IllegalArgumentException("root must not have a parent");stack.add(root);}
 Frame current(){return stack.get(stack.size()-1);}int depth(){return stack.size();}long revision(){return revision;}
 List<Frame> snapshot(){return Collections.unmodifiableList(new ArrayList<>(stack));}
 Frame push(Kind k,String s,int pg,int d,String a,int pos,boolean fs){Frame f=new Frame(k,current().kind,s,pg,d,a,pos,fs);stack.add(f);revision++;return f;}
 Frame pop(){if(stack.size()==1)return current();Frame child=stack.remove(stack.size()-1),parent=current();if(child.parent!=parent.kind)throw new IllegalStateException("broken UI parent chain");revision++;return parent;}
 void replaceRoot(Frame root){if(root==null||root.parent!=null)throw new IllegalArgumentException("root must not have a parent");stack.clear();stack.add(root);revision++;}
 boolean isModal(){switch(current().kind){case GAME_MENU:case HOST_MENU:case CONFIG:case SAVE_LOAD:case HISTORY:case CHOICE:case TITLE_SCREEN:case CHAPTER_PREVIEW:case CHAPTER_SCREEN:case TIPS:case EXTRAS:case CHAPTER_JUMP:return true;default:return false;}}
}