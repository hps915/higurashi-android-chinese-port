package org.higurashi.aplus.lab;
public class Controls implements FrameControls.Sink {
 String events="";boolean armed;
 @Override public void timer(boolean v){armed=v;}@Override public void tap(int p,boolean t){events+="tap("+p+","+t+")";}
 @Override public void menu(){events+="hostMenu";}@Override public void rightClick(){events+="right";}
 @Override public void history(){events+="history";}@Override public void hold(boolean d){events+=d?"+":"-";}
 @Override public void hold(boolean d,long e){events+=(d?"+":"-")+e;}
 void expect(String s){if(!events.equals(s)||armed)throw new AssertionError(events+" vs "+s+" armed="+armed);events="";}
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 static GameUiState.Frame f(GameUiState.Kind k,GameUiState.Kind p,String id,int pg,int d,String a,int pos,boolean skip){return new GameUiState.Frame(k,p,id,pg,d,a,pos,skip);}
 public static void main(String[]args){
  Controls c=new Controls();FrameControls t=new FrameControls(c);String text="甲\r\n𠮷\n乙";
  check(FrameControls.prefix(text,1)==3&&FrameControls.prefix(text,2)==6&&FrameControls.prefix(text,3)==text.length(),"Unicode offsets");
  t.pointerDown(7,50,60,0,23,true);t.pointerUp(7,50,60,1);t.fire();t.fire();c.expect("tap(23,true)");
  t.pointerDown(11,40,40,100,24,false);t.pointerDown(22,55,40,120,24,false);t.pointerUp(22,55,40,150);t.pointerUp(11,40,40,170);c.expect("right");
  t.pointerDown(11,40,40,200,24,false);t.pointerDown(22,95,40,220,24,false);t.pointerUp(22,95,40,250);t.pointerUp(11,40,40,270);c.expect("right");
  t.pointerDown(11,40,40,270,24,false);t.pointerDown(22,55,40,280,24,false);t.pointerUp(11,40,40,290);t.pointerDown(33,40,40,300,24,false);t.pointerUp(33,40,40,310);t.pointerUp(22,55,40,320);c.expect("");
  t.pointerDown(1,0,0,300,1,false);t.pointerDown(2,4,0,500,1,false);t.pointerUp(1,0,0,520);t.pointerUp(2,4,0,530);c.expect("");
  t.pointerDown(1,0,0,600,1,false);t.pointerDown(2,4,0,610,1,false);t.pointerMove(2,30,0);t.pointerUp(1,0,0,620);t.pointerUp(2,30,0,630);c.expect("");
  t.pointerDown(1,0,0,700,1,false);t.pointerDown(2,4,0,710,1,false);t.pointerUp(1,0,0,1000);t.pointerUp(2,4,0,1010);c.expect("");
  t.pointerDown(1,0,0,1100,1,false);t.pointerDown(2,4,0,1110,1,false);t.cancel();t.pointerUp(2,4,0,1120);c.expect("");
  t.pointerDown(1,1,1,1200,2,false);t.pointerDown(2,2,2,1201,2,false);t.pointerDown(3,3,3,1202,2,false);t.pointerUp(3,3,3,1203);c.expect("+1-1");t.pointerUp(1,1,1,1204);t.pointerUp(2,2,2,1205);
  c.expect("");
  t.pointerDown(1,1,1,1210,2,false);t.pointerDown(2,2,2,1211,2,false);t.pointerDown(3,3,3,1212,2,false);c.expect("+2");
  t.pointerDown(4,4,4,1213,2,false);t.pointerUp(4,4,4,1214);c.expect("");
  t.pointerUp(3,3,3,1215);c.expect("-2");
  t.pointerDown(3,3,3,1216,2,false);c.expect("+3");
  t.pointerUp(1,1,1,1217);c.expect("-3");
  t.pointerUp(3,3,3,1218);t.pointerUp(2,2,2,1219);c.expect("");
  t.pointerDown(1,1,1,1220,2,true);t.pointerUp(1,1,1,1221);c.expect("tap(2,true)");
  t.pointerDown(1,1,1,1222,2,false);t.pointerUp(1,1,1,1223);c.expect("tap(2,false)");
  t.setBusy(true);t.pointerDown(9,0,0,1300,41,true);t.busyFrame();t.pointerUp(9,0,0,1301);c.expect("");t.setBusy(false);t.pointerDown(9,0,0,1310,41,true);t.pointerUp(9,0,0,1311);c.expect("tap(41,true)");
  t.setAccepting(false);t.pointerDown(10,0,0,1400,42,false);t.pointerUp(10,0,0,1401);c.expect("");t.setAccepting(true);t.pointerDown(10,0,0,1500,42,false);t.cancel();c.expect("");
  t.pointerDown(1,80,100,1600,25,false);t.pointerMove(1,80,40);t.pointerUp(1,80,40,1620);c.expect("history");
  t.pointerDown(1,80,100,1700,25,false);t.pointerMove(1,80,180);t.pointerUp(1,80,180,1720);c.expect("history");
  t.pointerDown(1,0,0,1800,25,false);t.pointerMove(1,100,0);t.pointerUp(1,100,0,1810);c.expect("");
  t.pointerDown(1,50,100,1900,5,false);t.pointerMove(1,50,88);t.claimDrag();
  t.pointerDown(2,60,100,1950,5,false);t.pointerUp(2,60,100,1970);t.pointerUp(1,50,88,1990);c.expect("");
  t.pointerDown(1,50,100,2000,5,false);t.pointerMove(1,50,88);t.claimDrag();t.pointerUp(1,50,100,2020);c.expect("");
  t.pointerDown(1,50,100,2030,5,false);t.pointerDown(2,60,100,2040,5,false);
  t.pointerUp(2,60,100,2060);t.pointerUp(1,50,100,2070);c.expect("right");
  t.pointerDown(1,50,100,2080,5,false);t.pointerDown(2,60,100,2090,5,false);t.pointerDown(3,70,100,2100,5,false);
  t.setBusy(true);c.expect("+4-4");
  t.setBusy(false);c.expect("+5");
  t.pointerUp(1,50,100,2110);c.expect("-5");
  t.pointerUp(2,60,100,2120);t.pointerUp(3,70,100,2130);c.expect("");
  t.pointerDown(1,50,100,2140,6,false);t.pointerDown(2,60,100,2150,6,false);t.pointerDown(3,70,100,2160,6,false);c.expect("+6");
  t.setAccepting(false);c.expect("-6");
  t.setAccepting(true);c.expect("+7");
  t.pointerUp(3,70,100,2170);c.expect("-7");
  t.pointerDown(3,70,100,2180,7,true);c.expect("+8");
  t.cancel();c.expect("-8");
  t.pointerUp(1,50,100,2190);t.pointerUp(2,60,100,2200);t.pointerUp(3,70,100,2210);c.expect("");
  t.pointerDown(1,50,100,2220,8,false);t.setBusy(true);t.setBusy(false);t.pointerUp(1,50,100,2230);c.expect("");
  t.pointerDown(1,50,100,2240,9,false);t.pointerDown(2,60,100,2250,9,false);t.setAccepting(false);t.setAccepting(true);t.pointerUp(2,60,100,2260);t.pointerUp(1,50,100,2270);c.expect("");
  t.pointerDown(1,50,100,2280,10,false);t.pointerDown(2,60,100,2290,10,false);t.pointerDown(3,70,100,2300,10,false);c.expect("+9");
  t.suspendSurface();c.expect("");
  t.pointerUp(3,70,100,2310);c.expect("-9");
  t.pointerDown(3,70,100,2320,11,true);c.expect("+10");
  t.setAccepting(false);c.expect("-10");
  t.suspendSurface();c.expect("");
  t.setAccepting(true);c.expect("+11");
  t.pointerUp(1,50,100,2330);c.expect("-11");
  t.pointerUp(2,60,100,2340);t.pointerUp(3,70,100,2350);c.expect("");
  t.pointerDown(1,50,100,2360,12,false);t.suspendSurface();t.pointerUp(1,50,100,2370);c.expect("");
  t.pointerDown(1,50,100,2380,13,false);t.pointerDown(2,60,100,2390,13,false);t.suspendSurface();t.pointerUp(2,60,100,2400);t.pointerUp(1,50,100,2410);c.expect("");
  t.pointerDown(1,50,100,2420,14,false);t.pointerDown(2,60,100,2430,14,false);t.pointerUp(2,60,100,2660);t.pointerUp(1,50,100,2670);c.expect("");
  GameUiState ui=new GameUiState(f(GameUiState.Kind.NORMAL,null,"鬼隐篇",5,2,"bgm",900,false));
  ui.push(GameUiState.Kind.HISTORY,"鬼隐篇",5,2,"bgm",900,false);check(ui.isModal()&&ui.current().parent==GameUiState.Kind.NORMAL,"history parent");
  GameUiState.Frame restored=ui.pop();check(restored.kind==GameUiState.Kind.NORMAL&&restored.page==5&&restored.callDepth==2&&restored.audioTrack.equals("bgm")&&restored.audioPosition==900,"history restore");
  ui.push(GameUiState.Kind.CHOICE,"鬼隐篇",6,2,"bgm",1000,false);check(ui.pop().kind==GameUiState.Kind.NORMAL,"choice returns parent");
  ui.push(GameUiState.Kind.TITLE_SCREEN,"title",0,0,"title",0,false);ui.push(GameUiState.Kind.CONFIG,"title",0,0,"title",0,false);
  check(ui.pop().kind==GameUiState.Kind.TITLE_SCREEN,"config parent");check(ui.pop().kind==GameUiState.Kind.NORMAL&&ui.pop().kind==GameUiState.Kind.NORMAL,"no home transition");
  GameUiState.Frame extras=f(GameUiState.Kind.EXTRAS,null,"flow",5,2,"bgm",900,false);
  ui.replaceRoot(extras);
  ui.push(GameUiState.Kind.CHAPTER_JUMP,"flow",5,2,"bgm",900,false);
  check(ui.isModal()&&ui.current().parent==GameUiState.Kind.EXTRAS,"chapter list parent");
  check(ui.pop()==extras&&ui.depth()==1,"chapter list back retains exact Extras frame");
  check(GameUiState.listPageCount(0)==1&&GameUiState.listPageCount(8)==1&&GameUiState.listPageCount(9)==2
          &&GameUiState.listPageCount(17)==3,"eight items per list page");
  check(GameUiState.restoreListPage(1,9)==1&&GameUiState.restoreListPage(1,8)==0
          &&GameUiState.restoreListPage(-1,9)==0,"restore available list page");
  GameUiState.TipPages tips=new GameUiState.TipPages();
  tips.enter(2,20);tips.turn(2,20);
  check(tips.page()==2 && GameUiState.listPageCount(20)==3,"global list has a partial third page");
  tips.reading(2);tips.enter(2,20);
  check(tips.page()==2,"return from reading keeps its page");
  tips.reading(2);tips.enter(1,20);
  check(tips.page()==0,"different mode resets the page even when its length matches");
  tips.turn(2,20);tips.reading(1);tips.enter(1,8);
  check(tips.page()==0,"shortened list clamps the old page");
  tips.turn(1,20);tips.reading(1);tips.readingFailed();
  check(tips.page()==1,"rejected tip read preserves the current list page");
  tips.enter(1,20);
  check(tips.page()==0,"a rejected read never becomes a return-to-page token");
  tips.turn(1,20);tips.reset();tips.enter(1,20);
  check(tips.page()==0,"closing and reopening the same mode resets its page");
  for (float width : new float[]{640,853.333f}) {
   check(GameUiState.tipTop(0)==GameUiState.tipTop(3)
           && GameUiState.tipTop(4)==GameUiState.tipTop(7)
           && GameUiState.tipTop(4)>=GameUiState.tipTop(0)+GameUiState.TIP_HEIGHT,
           "two disjoint card rows");
   check(GameUiState.tipLeft(width,0)==GameUiState.tipLeft(width,4)
           && GameUiState.tipLeft(width,1)>GameUiState.tipLeft(width,0)+GameUiState.tipWidth(width)
           && GameUiState.tipLeft(width,3)+GameUiState.tipWidth(width)<width
           && GameUiState.tipTop(7)+GameUiState.TIP_HEIGHT<421,
           "four disjoint card columns fit above the footer");
   check(FrameControls.hiddenMenuEdge(width-1,450,width) && !FrameControls.hiddenMenuEdge(width-35,450,width)
           && !FrameControls.hiddenMenuEdge(width,450,width) && !FrameControls.hiddenMenuEdge(width-1,427,width),
           "hidden game menu has a bounded in-stage edge target");
  }
  check(FrameControls.queueTick(true,true,true,false) && !FrameControls.queueTick(true,true,true,true)
          && !FrameControls.queueTick(true,false,true,false)
          && !FrameControls.queueTick(false,true,true,false),"continuous pre-arm, one queued pulse, gated on focus");
  check(FrameControls.tickDelay(false,false,0)==0 && FrameControls.tickDelay(false,true,16)==14
          && FrameControls.tickDelay(false,true,32)==0 && FrameControls.tickDelay(true,false,20)==20,
          "display cadence for motion, time deadlines for lip-only and history");
  FrameControls.Viewport wide=new FrameControls.Viewport(2400,1080,480*16/9f);
  check(wide.left==240&&wide.width==1920&&wide.top==0&&wide.menuBar(120)==1,"20:9");
  check(new FrameControls.Viewport(1920,1080,480*16/9f).menuBar(120)==0,"16:9");check(new FrameControls.Viewport(2048,1536,480*16/9f).menuBar(120)==2,"4:3");
  check(!FrameControls.dismissOnBack(false,6)&&!FrameControls.dismissOnBack(false,3)&&FrameControls.dismissOnBack(true,0)&&FrameControls.dismissOnBack(false,1),"back");
  System.out.println("PASS pointer gestures, release gate, state parents, Unicode and viewport ratios");
  System.out.println("PASS 4x2 Tips layout and page return, hidden menu target, one-pulse scheduling and lip-only cadence");
 }
}