// Synthetic compiled commands, with the same PC/line markers and user controls as the host.
#include "game.h"
#include "fixture.h"
#include "mgwrite.h"
#include <fstream>
#include <iostream>
using namespace mg;
static int checks, failures;
#define REQUIRE(test) do { ++checks; if (!(test)) { ++failures; std::cout << "FAIL " << __LINE__ << " " #test "\n"; } } while (0)
struct Voice : SilentAudio {
    bool live = true;
    bool playing(int s) override { return live && s == kVoiceBase; }
};
static void file(const std::string& dir, const std::string& name, const std::string& body) {
    fs::create_directories(fs::u8path(dir + "/CompiledScripts"));
    std::ofstream(fs::u8path(dir + "/CompiledScripts/" + name + ".mg"),std::ios::binary)
        << mgtest::encode(compileScript(name,"void main() { " + body + " }"));
}
static void start(Game& g) {
    std::string error;
    if (!g.startCompiled(mgOpcodes(), false, "fixture", error)) throw std::runtime_error(error);
    g.speedOverride = 100;
}
static void call(Game& g,const std::string& s) {
    g.eval(compileScript("cmd","void main(){" + s + ";}").code.at(0).expr);
}
int main() {
    const auto root=scratch("playback"), save=root+"/save";
    file(root,"init",R"(OutputLineAll(NULL,"A",0); CallScript("child"); OutputLineAll(NULL,"B",0); OutputLineAll(NULL,"C",0);)");
    file(root,"child",R"(OutputLineAll(NULL,"D",0);)");
    {
        Game g(root,save,nullptr); start(g);
        g.setSkipping(true); g.update(1);
        REQUIRE(!g.skipping() && g.waitingForClick() && g.text.en=="A"); // 05-01
        if (g.waitingForClick()) {
            g.adv_.w=1000; g.nvlInAdv_.w=900;
            REQUIRE(g.saveAtClick("01"));
            g.click(); REQUIRE(g.current().file=="child" && g.text.en=="D");
            call(g,"SetValidityOfSaving(FALSE)");
            REQUIRE(!g.saveAtClick("01")); // TV-11: must not replace A with D
            call(g,"SetValidityOfSaving(TRUE)");
            g.flags.setGlobal("GCensor",4); g.saveGlobals();
        }
    }
    {
        Game g(root,save,nullptr); start(g);
        REQUIRE(g.load("01")); REQUIRE(g.flags.getGlobal("GCensor")==4);
        REQUIRE(g.adv_.w==1000 && g.nvlInAdv_.w==900);
        g.setSkipping(true); g.update(1);
        REQUIRE(g.current().file=="child" && g.skipping());
        g.update(1); REQUIRE(!g.skipping() && g.text.en=="B"); // stop on first unread return
        g.setSkipping(true); call(g,"SetValidityOfSkipping(FALSE)"); REQUIRE(!g.skipping());
        g.setSkipping(true); REQUIRE(!g.skipping());
        call(g,"SetValidityOfSkipping(TRUE)"); g.setAuto(true); g.click();
        REQUIRE(!g.autoMode() && g.text.en=="B");
    }
    {
        Game g(root,"",nullptr);
        call(g,"DrawSprite(3,\"panel\",\"\",100,50,0,0,0,45,FALSE,FALSE,1,64,0,0,FALSE)");
        Layer* l=g.scene.layer(3);
        REQUIRE(l->active && l->alpha.to==0.75f && !l->centered);
        REQUIRE(l->angle.to==45 && l->priority==0);
        call(g,"MoveSprite(3,200,50,0,90,256,0,0,400,TRUE)");
        REQUIRE(l->alpha.to==0 && l->angle.to==90 && g.waitState()==Wait::Actions);
        g.scene.update(450); REQUIRE(!l->active);
        call(g,"DrawSprite(4,\"panel\",\"\",0,0,0,0,0,0,FALSE,FALSE,0,0,32,0,FALSE)");
        g.scene.drawScene("next","mask",.45f,0,500);
        REQUIRE(g.scene.layer(4)->active && g.scene.transition.progress.at(250)==.5f);
        g.scene.update(500); REQUIRE(!g.scene.transition.active);
        g.flags.setGlobal("GADVMode",1); g.nvlInAdv_.w=945;
        call(g,"ModEnableNVLModeInADVMode()");
        REQUIRE(g.advMode() && g.windowLayout().w==945 && g.flags.getGlobal("GLinemodeSp")==2);
        call(g,"ModDisableNVLModeInADVMode()"); REQUIRE(g.windowLayout().w==g.adv_.w);
    }
    {
        Game g(root,"",nullptr); start(g); g.speedOverride=-1;
        call(g,"OutputLineAll(NULL,\"slow\",4)"); REQUIRE(g.waitState()==Wait::Typing);
        g.waitSlot(kVoiceBase); g.text.finishTyping(); g.click(); REQUIRE(g.waitState()!=Wait::Slot);
    }
    {
        const auto r=scratch("automatic"); file(r,"init",R"(OutputLineAll(NULL,"HI",0); OutputLineAll(NULL,"END",0);)");
        auto v=std::make_unique<Voice>(); Voice* voice=v.get(); Game g(r,"",std::move(v)); start(g);
        g.setAuto(true); g.update(0); g.update(1019); REQUIRE(g.text.en=="HI");
        g.update(1); REQUIRE(g.text.en=="HI"); voice->live=false;
        g.update(1); REQUIRE(g.text.en=="END"); // no second reading delay after speech
    }
    for (int how : {0,1,2}) {
        const auto r=scratch("pan"); std::string script;
        for (int i=1;i<=4;++i) script += "DrawBustshot("+std::to_string(i)+",\"field\",0,0,0,FALSE,0,0,0,0,0,0,0,0,0,FALSE);";
        int layer=0;
        for (int y : {290,280,230,200}) {
            ++layer;
            script += "MoveBustshot("+std::to_string(layer)+",NULL,0,"+std::to_string(y)+",-480,1,10000,"+(layer==4?"TRUE":"FALSE")+");";
        }
        file(r,"init",script+"OutputLineAll(NULL,\"DONE\",0);");
        Game g(r,"",nullptr); start(g); g.update(0);
        REQUIRE(g.needsTick() && g.waitState()==Wait::Actions);
        const int panPc = g.current().pc;
        const Anim& pan = g.scene.layers[4].y;
        g.update(5000);
        REQUIRE(pan.at(g.now()) == 100 && g.needsTick());
        if (how == 1) {
            g.click();
            REQUIRE(pan.at(g.now()) == 100);
        }
        if (how == 2) {
            g.setForceSkipping(true);
            g.update(1);
            g.setForceSkipping(false);
            REQUIRE(pan.at(g.now()) > 100);
        }
        REQUIRE(g.waitState() == Wait::Actions && g.needsTick() && pan.at(g.now()) < 200);
        REQUIRE(g.current().pc == panPc && g.text.en.empty());
        g.update(pan.end() - g.now() - 1);
        REQUIRE(g.waitState() == Wait::Actions && g.needsTick() && pan.at(g.now()) < 200);
        REQUIRE(g.current().pc == panPc && g.text.en.empty());
        g.update(1);
        REQUIRE(g.scene.layers[4].y.at(g.now())==200);
        REQUIRE(!g.needsTick() && g.waitingForClick() && g.text.en=="DONE");
    }
    {
        Game g(root,save,nullptr); start(g); g.update(0);
        REQUIRE(!g.needsTick());
        g.scene.drawBg("move",g.now(),100); REQUIRE(g.needsTick());
        g.update(100); REQUIRE(!g.needsTick());
        g.setForceSkipping(true); g.update(1); REQUIRE(g.skipping() && g.current().file=="child");
        g.waitUi({UiRequest::Select,0,{"left","right"}}); REQUIRE(!g.skipping() && !g.needsTick());
        g.setForceSkipping(true); REQUIRE(!g.skipping());
    }
    {
        // Document native PC-parity clearing of forceSkip_ on SetValidityOfSkipping(FALSE/TRUE)
        // and SetValidityOfInput(FALSE/TRUE), ensuring host re-engagement preserves timed waits and voice.
        const auto r=scratch("force_validity");
        file(r,"init",
            R"(DrawBustshot(1,"field",0,0,0,FALSE,0,0,0,0,0,0,0,0,0,FALSE);)"
            R"(DrawBustshot(2,"field",0,0,0,FALSE,0,0,0,0,0,0,0,0,0,FALSE);)"
            R"(MoveBustshot(1,NULL,0,290,-480,1,10000,FALSE);)"
            R"(MoveBustshot(2,NULL,0,200,-480,1,10000,TRUE);)"
            R"(OutputLineAll(NULL,"AFTER",0);)");
        auto v=std::make_unique<Voice>(); Voice* voice=v.get();
        Game g(r,"",std::move(v)); start(g); g.update(0);
        REQUIRE(g.waitingForTimedMotion() && g.waitState()==Wait::Actions);
        g.setForceSkipping(true);
        REQUIRE(g.forceSkipping() && !g.normalSkipping());
        call(g,"SetValidityOfSkipping(FALSE)");
        REQUIRE(!g.forceSkipping() && !g.skipping());
        g.setForceSkipping(true);
        REQUIRE(!g.forceSkipping());
        call(g,"SetValidityOfSkipping(TRUE)");
        REQUIRE(!g.forceSkipping()); // commands.cpp:78 clears unconditionally; host re-engages
        g.setForceSkipping(true);
        REQUIRE(g.forceSkipping() && !g.normalSkipping());
        call(g,"SetValidityOfInput(FALSE)");
        REQUIRE(!g.forceSkipping() && !g.skipping());
        g.setForceSkipping(true);
        REQUIRE(!g.forceSkipping());
        call(g,"SetValidityOfInput(TRUE)");
        REQUIRE(g.inputEnabled);
        g.setForceSkipping(true);
        REQUIRE(g.forceSkipping());
        const Anim& pan = g.scene.layers[2].y;
        g.update(500);
        REQUIRE(g.waitingForTimedMotion() && g.waitState()==Wait::Actions && pan.at(g.now()) < 200);
        REQUIRE(voice->playing(kVoiceBase));
        g.update(pan.end() - g.now());
        REQUIRE(g.waitingForClick() && g.text.en=="AFTER" && g.forceSkipping());
    }
    std::cout<<checks<<" playback checks, "<<failures<<" failures\n"; return failures!=0;
}
