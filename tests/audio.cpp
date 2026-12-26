#include "game.h"
#include "fixture.h"
#include <iostream>
#include <stdexcept>
using namespace mg;
struct Recorder : SilentAudio {
    int plays=0, stops=0, otherStops=0;
    double fade=-1;
    void play(int, const std::string&, float, bool, double ms) override { ++plays; fade=ms; }
    void stop(int slot, double ms) override { ++stops; if (slot>=kVoiceBase) ++otherStops; fade=ms; }
};
static void check(bool condition,const char* label) { if (!condition) throw std::runtime_error(label); }
int main() {
    auto rec = std::make_unique<Recorder>(); auto* r = rec.get();
    Game g(".",scratch("audio"),std::move(rec));
    g.flags.setGlobal("GAltBGMflowMaxNum",1);
    auto call = [&](const std::string& line) {
        auto f=compileScript("case","void main() { " + line + "; }");
        g.eval(f.code.at(0).expr);
    };
    call("ModAddBGMset(\"A\",\"A\",\"BGM\")");
    call("ModAddBGMset(\"B\",\"B\",\"OGBGM:BGM\")");
    call("ModAddSEset(\"S\",\"S\",\"SE\")");
    call("ModAddAudioset(\"A\",\"\",\"\",\"\",0,0,0,0)");
    call("ModAddAudioset(\"B\",\"\",\"\",\"\",1,1,0,0)");
    g.assets.media=[](const std::string& path){ return path=="OGBGM/fallback.ogg" ? std::string() : path; };
    call("ModPlayBGM(0,\"new\",128,500,0)");
    call("ModPlayBGM(0,\"old\",64,100,1)");
    check(r->plays==1 && r->fade==500 && g.music[1][0].name=="old" && g.slots[0].name=="new","flow isolation");
    call("ModFadeOutBGM(0,3000,1,1)");
    check(r->stops==0 && g.waitState()==Wait::None && !g.music[1].count(0),"inactive fade");
    call("PlayBGM(1,\"common\",128,0)");
    check(g.music[0][1].name=="common" && g.music[1][1].name=="common","plain track applies to all");
    call("StopBGM(1)");
    check(!g.music[0].count(1) && !g.music[1].count(1),"plain stop clears all");
    call("ModPlayBGM(0,\"old\",64,100,1)");
    check(g.selectAudioSet(1) && g.flags.getGlobal("GAudioSet")==2 && g.slots[0].path=="OGBGM/old.ogg" && !r->otherStops,"switch scope");
    call("ModPlayBGM(0,\"fallback\",64,100,1)");
    check(g.slots[0].path=="BGM/fallback.ogg","cascade");
    g.setSkipping(true);
    call("ModFadeOutBGM(0,3000,1,1)");
    check(g.waitState()==Wait::None && r->fade==0 && g.slots[0].name.empty(),"skip fade");
    call("ModPlayBGM(0,\"old\",64,500,1)");
    check(r->fade==500 && g.waitState()==Wait::None,"skip play");
    g.setSkipping(false);
    call("ModFadeOutBGM(0,3000,1,1)");
    check(r->fade==3000 && g.waitState()==Wait::Time,"blocking fade");
    check(!g.selectAudioSet(2) && g.flags.getGlobal("GAudioSet")==2,"invalid preset");
    std::cout << "10 audio checks passed\n";
}
