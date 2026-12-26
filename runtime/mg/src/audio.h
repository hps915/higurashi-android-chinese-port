// Audio channels as the scripts see them, on top of a playback backend (SDL_mixer on the
// device, a silent backend in tests). Slots: BGM 0-5, voice 6-13, SE 14-21, system 22-23.
#pragma once
#include <memory>
#include <string>

namespace mg {

constexpr int kBgmBase = 0, kBgmCount = 6;
constexpr int kVoiceBase = 6, kVoiceCount = 8; // physical voice slots and ordinary channels 0..7
constexpr int kVoiceChannelCount = kVoiceCount + 1; // logical channel 8 aliases physical SE slot 0
constexpr int kSeBase = 14, kSeCount = 8;
constexpr int kVoiceAliasChannel = kVoiceCount;
constexpr int kVoiceAliasSlot = kSeBase; // channel 8 and SE channel 0 intentionally compete here
constexpr int kSystemBase = kSeBase + kSeCount, kSlotCount = 24;
constexpr int kHistorySlotCount = kSlotCount - kSystemBase;

class AudioBackend {
public:
    virtual ~AudioBackend() = default;
    // `path` may be empty (file missing): the backend should treat the slot as silent/stopped.
    virtual void play(int slot, const std::string& path, float volume, bool loop, double fadeInMs) = 0;
    virtual void stop(int slot, double fadeOutMs) = 0;
    virtual void setVolume(int slot, float volume, double ms) = 0;
    // A request still owns the slot, including while its player is preparing.
    virtual bool playing(int slot) = 0;
    // True while preparing, playing, or temporarily paused and resumable.
    virtual bool pending(int slot) { return playing(slot); }
    // The positive peak in [0,1] at the current instance's playback position.
    // Zero while preparing, paused, ended, or without a usable sample.
    virtual float level(int slot) = 0;
    // Voice-only request; lips is true only for an eligible live request.
    virtual void playVoice(int slot, const std::string& path, float volume, bool lips) {
        play(slot, path, volume, false, 0);
    }
    // Backends with asynchronous preparation can keep `playing` true while not yet audible.
    virtual bool audible(int slot) { return playing(slot); }
    // Source playback position in milliseconds; -1 means unknown. Android reports this from
    // the same current player instance that owns audible()/level().
    virtual int positionMs(int) { return -1; }
};

class SilentAudio : public AudioBackend {
public:
    void play(int, const std::string&, float, bool, double) override {}
    void stop(int, double) override {}
    void setVolume(int, float, double) override {}
    bool playing(int) override { return false; }
    float level(int) override { return 0; }
};

// What is playing where; this is what saves store and what volume changes are applied to.
struct SlotState {
    std::string name;  // script name of the track ("" = nothing)
    std::string path;  // resolved file
    int scriptVolume = 0; // 0..128 (can exceed)
    bool loop = false;
};

} // namespace mg
