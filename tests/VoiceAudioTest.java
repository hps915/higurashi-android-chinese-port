package org.higurashi.aplus.lab;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor.PlaybackSource;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.MediaExtractor;
import android.media.MediaExtractor.Clip;
import android.media.MediaPlayer;
import android.os.Looper;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.json.JSONObject;
import static org.higurashi.aplus.lab.MediaTest.*;

/** Exercises the production envelope and slot logic with generated PCM and fake Android APIs. */
final class VoiceAudioTest {
    private static final String SHORT_URI = "content://test/pcm16", FLOAT_URI = "content://test/float";

    static void run() {
        MediaTest.run("PCM 分窗、并发、静音与播放位置", VoiceAudioTest::pcm);
        MediaTest.run("槽 14 的 SE0、普通语音与现场语音换代", VoiceAudioTest::sharedSlot);
        MediaTest.run("临时失焦保留准备及暂停槽的等待", VoiceAudioTest::waitDuringFocusLoss);
        MediaTest.run("临时失焦期间共享槽只恢复当前代次", VoiceAudioTest::replaceDuringFocusLoss);
        MediaTest.run("EOS 前只发布完整 50 ms 包络窗", VoiceAudioTest::incrementalPcm);
        MediaTest.run("包络期限后只保留已接收的完整窗", VoiceAudioTest::incrementalExpiry);
        MediaTest.run("同槽抢占拒绝在途 PCM 结果", VoiceAudioTest::stalePcm);
        MediaTest.run("PCM 解码失败保留原语音", VoiceAudioTest::pcmError);
        MediaTest.run("PCM 打开超时与销毁隔离", VoiceAudioTest::pcmTimeout);
        MediaTest.run("历史冻结、独立重播及恢复", VoiceAudioTest::historyAudio);
        MediaTest.run("历史关闭后不恢复已抢占实例", VoiceAudioTest::historyPreempted);
        MediaTest.run("失焦时停轮询、恢复时通知帧刷新", VoiceAudioTest::focusRefresh);
        MediaTest.run("慢 SAF 打开超时与迟到描述符回收", VoiceAudioTest::slowSource);
        MediaTest.run("设置源期间超时和退出保持播放器所有权", VoiceAudioTest::slowSetSource);
        MediaTest.run("画面缓存与历史操作透传", VoiceAudioTest::screenImages);
        MediaTest.run("图像预热、命中与代次清理", VoiceAudioTest::screenWarmup);
        MediaTest.run("帧配置复用、替换与会话隔离", VoiceAudioTest::screenConfiguration);
        MediaTest.run("翻页同时断开普通和共享声道的待播语音", VoiceAudioTest::retireVoiceBatch);
    }

    private static Object invoke(String name, Class<?>[] signature, Object... arguments) {
        try {
            Method method = bridge.getClass().getDeclaredMethod(name, signature);
            method.setAccessible(true);
            return call(method, arguments);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static float level(int slot) {
        return (Float) invoke("level", new Class<?>[]{int.class}, slot);
    }

    private static boolean pending(int slot) {
        return (Boolean) invoke("pending", new Class<?>[]{int.class}, slot);
    }

    private static MediaPlayer player(int index) {
        if (!await(() -> MediaPlayer.all.size() > index, 2000))
            throw new AssertionError("播放器未创建，索引 " + index + "，" + trouble());
        return MediaPlayer.all.get(index);
    }

    private static void history(boolean value) {
        invoke("setHistoryOpen", new Class<?>[]{boolean.class}, value);
    }

    private static float sampleAt(MediaPlayer player, int slot, int position) {
        player.positionMs = position;
        Looper.now += 30;
        Looper.drain();
        return level(slot);
    }

    private static boolean closeTo(float actual, float expected) {
        return Math.abs(actual - expected) < 0.00001f;
    }

    private static byte[] pcm16(short... values) {
        ByteBuffer data = ByteBuffer.allocate(2 * values.length).order(ByteOrder.nativeOrder());
        for (short value : values) data.putShort(value);
        return data.array();
    }

    private static byte[] pcmFloat(float... values) {
        ByteBuffer data = ByteBuffer.allocate(4 * values.length).order(ByteOrder.nativeOrder());
        for (float value : values) data.putFloat(value);
        return data.array();
    }

    private static Clip shorts() {
        Clip data = new Clip(8_000, 2, 0, new long[]{-125, 49_875, 151_000}, new byte[][]{
            pcm16(Short.MAX_VALUE, Short.MAX_VALUE),
            pcm16(Short.MIN_VALUE, (short) 9830, (short) 0, (short) 22938),
            pcm16(Short.MIN_VALUE, (short) -20000)
        });
        MediaExtractor.clips.put(SHORT_URI, data);
        return data;
    }

    private static Clip floats() {
        Clip data = new Clip(48_000, 2, AudioFormat.ENCODING_PCM_FLOAT,
                new long[]{0, 50_000, 100_000, 150_000}, new byte[][]{
            pcmFloat(0.3f, -0.99f), pcmFloat(-0.95f, 0.7f),
            pcmFloat(0.70001f, -0.91f), pcmFloat(Float.NaN, 1.2f)
        });
        data.declared = -1;
        MediaExtractor.clips.put(FLOAT_URI, data);
        return data;
    }

    private static boolean decoded(Clip clip) {
        return clip.openThread != Thread.currentThread() && clip.sliceVerified && clip.closed == 1
                && clip.codecReleases == 1 && clip.extractorReleases == 1 && clip.outputRead;
    }

    private static void pcm() {
        MediaPlayer.hold = true;
        Clip a = shorts(), b = floats();
        play(3, 6, SHORT_URI, .8f, false);
        MediaPlayer first = player(0);
        play(3, 7, FLOAT_URI, 1f, false);
        MediaPlayer second = player(1);
        check(active(6) && active(7) && level(6) == 0 && level(7) == 0,
                "准备中应参与等待并返回零峰值");
        check(await(() -> a.extractorReleases == 1 && b.extractorReleases == 1, 2000), "PCM 解码未结束");
        check(decoded(a) && decoded(b), "后台解码未按 AFD 范围读取并清理两个轨道");
        check(level(6) == 0 && level(7) == 0, "已解码但未开始播放的轨道返回了非零峰值");
        ready(first);
        ready(second);
        check(closeTo(sampleAt(first, 6, 49), 9830 / 32768f),
                "16 位 PCM 应取右声道正峰，忽略负峰、预卷和缓冲区填充");
        check(closeTo(sampleAt(first, 6, 50), 22938 / 32768f), "跨 50ms 边界分窗错误");
        check(sampleAt(first, 6, 100) == 0 && sampleAt(first, 6, 151) == 0,
                "PTS 间隙或负峰窗口出现了口型峰值");
        check(sampleAt(second, 7, 0) == .3f && sampleAt(second, 7, 50) == .7f
                && sampleAt(second, 7, 100) > .7f, "浮点 PCM 在严格阈值 0.3/0.7 处失真");
        check(sampleAt(second, 7, 150) == 1f && sampleAt(second, 7, 200) == 0,
                "浮点限幅或音轨结束的零值错误");
        check(sampleAt(first, 6, 50) > .7f && sampleAt(second, 7, 0) == .3f, "两个语音槽串音");
        volume(6, 0f);
        check(level(6) == 0 && active(6), "静音后应闭嘴但保留音频等待");
        volume(6, .2f);
        settle();
        check(level(6) > .7f, "非零音量不应缩小源峰值");
        first.outputSuspended = true;
        check(sampleAt(first, 6, 50) == 0 && active(6), "未实际播放时应闭嘴，等待信号仍有效");
        first.outputSuspended = false;
        check(sampleAt(first, 6, 50) > .7f, "实际播放恢复后应使用当前播放位置");
        foreground(false);
        check(level(6) == 0 && !active(6), "UI 切后台后仍报告当前峰值");
        pause(true);
        settle();
        check(level(6) == 0 && first.state == MediaPlayer.State.PAUSED, "后台暂停未归零");
        foreground(true);
        pause(false);
        settle();
        check(level(6) > .7f && first.transitions == 2, "回前台没有按冻结位置恢复当前语音");
        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        settle();
        check(level(6) == 0 && !active(6) && first.state == MediaPlayer.State.PAUSED, "短暂失焦未归零");
        AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
        settle();
        check(level(6) > .7f && first.transitions == 3, "焦点恢复没有从当前播放位置取得峰值");
        first.complete();
        settle();
        check(level(6) == 0 && !active(6) && first.releases == 1 && active(7),
                "自然结束没有及时清零或影响另一槽");
        stop(7);
        settle();
        check(level(7) == 0 && !active(7) && second.releases == 1, "停止后残留峰值");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }


    private static void sharedSlot() {
        Clip clip = shorts();
        play(0, 14, SHORT_URI, 1f, false);
        MediaPlayer se = player(0);
        check(se.contentType == AudioAttributes.CONTENT_TYPE_MUSIC && active(14) && level(14) == 0,
                "槽 14 的动作 0 应按 SE0 播放");
        play(4, 14, SHORT_URI, 1f, false);
        MediaPlayer plain14 = player(1);
        play(6, SHORT_URI, 1f, false);
        MediaPlayer plain6 = player(2);
        settle();
        check(se.releases == 1 && plain14.releases == 0 && plain14.transitions == 1 &&
                plain14.contentType == AudioAttributes.CONTENT_TYPE_SPEECH && pending(14),
                "槽 14 的动作 4 应抢占 SE0 并按普通语音播放");
        check(plain6.contentType == AudioAttributes.CONTENT_TYPE_SPEECH && active(6) &&
                clip.opens == 0 && level(6) == 0 && level(14) == 0,
                "普通语音或 SE0 提交了包络");
        play(3, 14, SHORT_URI, 1f, false);
        MediaPlayer lips14 = player(3);
        check(await(() -> clip.extractorReleases == 1, 2000) && decoded(clip) &&
                lips14.contentType == AudioAttributes.CONTENT_TYPE_SPEECH && plain14.releases == 1 &&
                sampleAt(lips14, 14, 50) > .7f, "共享槽的现场语音没有真实包络或未抢占旧实例");
        Runnable stale = lips14.capturedCallbacks();
        play(0, 14, SHORT_URI, 1f, false);
        check(pending(14) && level(14) == 0, "SE0 换代时没有立即清除现场包络");
        MediaPlayer replacement = player(4);
        stale.run();
        settle();
        check(lips14.capturedDeliveries == 1 && lips14.releases == 1 && replacement.releases == 0 &&
                active(14) && sampleAt(replacement, 14, 50) == 0 && clip.opens == 1 && warning().isEmpty(),
                "槽 14 前一代 PCM 或播放器回调污染了 SE0");
        stop(14);
        settle();
        check(!pending(14) && !active(14) && replacement.releases == 1 && active(6),
                "停止共享槽后状态未释放或影响相邻语音");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void waitDuringFocusLoss() {
        MediaPlayer.hold = true;
        play(6, "voice/current.ogg", 1f, false);
        MediaPlayer first = player(0);
        ready(first);
        play(4, 14, "voice/preparing.ogg", 1f, false);
        MediaPlayer second = player(1);
        check(pending(6) && active(6) && pending(14) && active(14),
                "播放和准备都应参与等待");
        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        settle();
        ready(second);
        check(!active(6) && !active(14) && pending(6) && pending(14) &&
                first.state == MediaPlayer.State.PAUSED && second.transitions == 0,
                "临时失焦将可恢复槽报告完成，或在失焦期间启动");
        AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
        settle();
        check(active(6) && active(14) && pending(6) && pending(14) &&
                first.transitions == 2 && second.transitions == 1, "获焦后未恢复原代次");
        first.error(MediaPlayer.MEDIA_ERROR_IO, 0);
        settle();
        check(!pending(6) && !active(6) && first.releases == 1 && pending(14),
                "错误仍占用等待槽或影响共享槽");
        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS);
        settle();
        check(!pending(14) && !active(14) && second.releases == 1 && !pending(-1) && !pending(24),
                "永久失焦或非法槽被报告为等待中");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void replaceDuringFocusLoss() {
        Clip clip = shorts();
        MediaPlayer.hold = true;
        play(3, 14, SHORT_URI, 1f, false);
        MediaPlayer previous = player(0);
        ready(previous);
        check(decoded(clip) && sampleAt(previous, 14, 50) > .7f, "旧现场语音未建立可用包络");
        Runnable stale = previous.capturedCallbacks();

        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        settle();
        check(pending(14) && !active(14) && level(14) == 0, "临时失焦应保留等待并停止口型");
        play(4, 14, SHORT_URI, 1f, false);
        MediaPlayer replacement = player(1);
        ready(replacement);
        stale.run();
        settle();
        check(previous.releases == 1 && previous.transitions == 1 && replacement.releases == 0 &&
                replacement.transitions == 0 && pending(14) && !active(14) && warning().isEmpty(),
                "临时失焦换代后旧回调干扰了可恢复的新语音");

        AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
        settle();
        check(active(14) && pending(14) && replacement.transitions == 1 && previous.transitions == 1 &&
                sampleAt(replacement, 14, 50) == 0 && clip.opens == 1, "恢复应只启动普通语音并保持口型关闭");
        replacement.complete();
        settle();
        check(!pending(14) && !active(14) && replacement.releases == 1, "新代次完成后仍占用等待槽");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void incrementalPcm() {
        Clip clip = new Clip(8_000, 1, 0, new long[]{49_875, 50_000, 450_000, 451_000}, new byte[][]{
            pcm16((short) 16384), pcm16((short) 24576), pcm16((short) 8192), pcm16((short) 22938)
        });
        MediaExtractor.clips.put(SHORT_URI, clip);
        clip.blockAtPacket = 2;
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer voice = player(0);
        check(await(() -> clip.blockedPacket == 2, 1000) && clip.extractorReleases == 0,
                "未捕获流式解码已读首窗、下一窗未收齐的状态");
        check(sampleAt(voice, 6, 49) == .5f && sampleAt(voice, 6, 50) == 0,
                "首个完整窗未在 EOS 前发布，或部分窗口提前露出");
        clip.blockAtPacket = 3;
        check(await(() -> clip.blockedPacket == 3, 1000) && clip.extractorReleases == 0,
                "第二批发布前没有停在 EOS 之前");
        check(sampleAt(voice, 6, 49) == .5f && sampleAt(voice, 6, 50) == .75f &&
                sampleAt(voice, 6, 149) == 0 && sampleAt(voice, 6, 450) == 0,
                "增量批次错误修改首窗、填坏时间戳间隙或露出部分窗口");
        clip.blockAtPacket = -1;
        check(await(() -> clip.extractorReleases == 1, 1000) && decoded(clip),
                "解码完成后未清理素材描述符和解码器");
        check(sampleAt(voice, 6, 450) > .7f && sampleAt(voice, 6, 500) == 0,
                "EOS 后最终短窗或有效范围不正确");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }


    private static void incrementalExpiry() {
        Clip clip = new Clip(8_000, 1, 0, new long[]{49_875, 50_000}, new byte[][]{
            pcm16((short) 16384), pcm16(Short.MAX_VALUE)
        });
        clip.blockAtPacket = 1;
        MediaExtractor.clips.put(SHORT_URI, clip);
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer voice = player(0);
        check(await(() -> clip.blockedPacket == 1, 1000) && sampleAt(voice, 6, 49) == .5f,
                "超时前没有实际接收首个完整窗");
        Looper.now += 4001;
        clip.blockAtPacket = -1;
        check(await(() -> clip.extractorReleases == 1 && clip.signal.isCanceled(), 1000) &&
                active(6) && pending(6) && voice.releases == 0,
                "包络过期未取消解码，或影响了现场声音");
        check(sampleAt(voice, 6, 49) == .5f && sampleAt(voice, 6, 50) == 0 && warning().isEmpty(),
                "过期结果覆盖了已接收窗口或污染了其后位置");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void stalePcm() {
        MediaPlayer.hold = true;
        Clip clip = shorts();
        clip.blockAtPacket = 1;
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer old = player(0);
        check(await(() -> clip.readBlocked, 2000), "未锁住旧包络的解码读");
        clip.blockAtPacket = -1;
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!Looper.myLooper().hasReadyTask() && System.nanoTime() < deadline) sleep(1);
        check(clip.extractorReleases == 1 && Looper.myLooper().hasReadyTask(),
                "没有捕获到已入队、尚未投递的旧 PCM 结果");
        play(6, "voice/no-envelope.ogg", 1f, false);
        MediaPlayer replacement = player(1);
        ready(replacement);
        check(await(() -> clip.signal != null && clip.signal.isCanceled(), 1000), "同槽抢占未取消已提交的旧解码");
        check(old.releases == 1 && old.transitions == 0 && replacement.transitions == 1
                && replacement.releases == 0 && active(6) && sampleAt(replacement, 6, 50) == 0,
                "旧解码的峰值写进了新播放器");
        check(warning().isEmpty() && threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void pcmError() {
        MediaPlayer.hold = true;
        Clip clip = new Clip(8000, 1, -1, new long[]{0}, new byte[][]{pcm16(Short.MAX_VALUE)});
        MediaExtractor.clips.put(SHORT_URI, clip);
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer voice = player(0);
        ready(voice);
        check(await(() -> clip.extractorReleases == 1, 2000) && decoded(clip),
                "不支持的 PCM 格式没有释放缓冲区、Codec、Extractor 和文件描述符");
        check(active(6) && level(6) == 0 && voice.releases == 0 && warning().isEmpty(),
                "仅口型解码失败时影响了原语音或提示");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void pcmTimeout() {
        MediaPlayer.hold = true;
        Clip clip = shorts();
        clip.holdOpen = true;
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer voice = player(0);
        ready(voice);
        check(await(() -> clip.signal != null, 2000), "没有打开测试解码源");
        Looper.now += 4001;
        check(await(() -> clip.openCancelled, 1000) && active(6) && level(6) == 0
                && voice.releases == 0 && voice.transitions == 1 && warning().isEmpty(),
                "PCM 读取超时停止了原语音、留下了口型或污染了提示");
        Clip other = floats();
        other.holdOpen = true;
        play(3, 7, FLOAT_URI, 1f, false);
        check(await(() -> other.signal != null, 2000), "没有启动待销毁的解码");
        dispose();
        check(await(() -> other.openCancelled, 1000) && !active(6) && !active(7)
                && level(6) == 0 && level(7) == 0 && voice.releases == 1,
                "dispose 未取消在途解码或保留了槽状态");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void historyAudio() {
        MediaPlayer.hold = true;
        Clip clip = shorts();
        play(0, "bgm/loop.ogg", 1f, true);
        MediaPlayer bgm = player(0);
        play(3, 6, SHORT_URI, 1f, false);
        MediaPlayer voice = player(1);
        play(7, "voice/pending.ogg", 1f, false);
        MediaPlayer pending = player(2);
        ready(bgm);
        ready(voice);
        voice.positionMs = 50;
        check(await(() -> level(6) > .7f, 2000), "进入历史前没有真实峰值");
        history(true);
        history(true);
        settle();
        check(bgm.pauses == 1 && voice.pauses == 1 && voice.positionMs == 50 && pending.pauses == 0
                && pending.state == MediaPlayer.State.PREPARING, "历史没有就地冻结原音轨和准备状态");
        ready(pending);
        check(!active(6) && level(6) == 0 && pending.starts == 0, "历史打开时原语音启动或张嘴");
        play(22, SHORT_URI, 1f, false);
        MediaPlayer replay = player(3);
        play(23, "voice/history-second.ogg", 1f, false);
        MediaPlayer replayPending = player(4);
        Runnable lateReplay = replayPending.capturedCallbacks();
        ready(replay);
        check(active(22) && active(23) && level(22) == 0 && level(23) == 0
                && clip.opens == 1 && bgm.starts == 1, "历史重播未隔离声道或启动了口型解码");
        pause(true);
        settle();
        check(replay.pauses == 1 && bgm.pauses == 1, "切后台后的重播与原音轨暂停状态不对");
        pause(false);
        settle();
        check(replay.transitions == 2 && bgm.transitions == 1 && voice.transitions == 1,
                "历史中的前台恢复误启原音轨");
        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        settle();
        check(replay.state == MediaPlayer.State.PAUSED && active(22) && active(23)
                && level(22) == 0 && level(23) == 0, "暂停被误报为回放完成，后续批次会覆盖当前回放");
        history(false);
        settle();
        check(replay.releases == 1 && replayPending.releases == 1 && bgm.starts == 1
                && !active(22) && !active(23), "失焦时关闭历史没有仅释放重播");
        lateReplay.run();
        AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
        settle();
        check(bgm.transitions == 2 && voice.transitions == 2 && pending.transitions == 1
                && voice.positionMs == 50 && level(6) > .7f,
                "获焦后没有单次恢复原音轨及准备中的语音");
        check(replayPending.starts == 0 && replayPending.capturedDeliveries == 1
                && replayPending.releases == 1 && warning().isEmpty(), "历史重播迟到回调污染了恢复");
        history(false);
        check(bgm.transitions == 2 && voice.transitions == 2, "重复关闭历史重新启动音轨");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }

    private static void historyPreempted() {
        MediaPlayer.hold = true;
        play(6, "voice/original.ogg", 1f, false);
        MediaPlayer old = player(0);
        ready(old);
        history(true);
        play(6, "voice/new.ogg", 1f, false);
        MediaPlayer current = player(1);
        ready(current);
        play(22, "voice/history.ogg", 1f, false);
        MediaPlayer replay = player(2);
        ready(replay);
        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS);
        pause(true);
        history(false);
        pause(false);
        settle();
        check(old.releases == 1 && old.transitions == 1 && current.transitions == 1 && active(6),
                "回前台时恢复了被抢占的原实例或收到了前一次焦点申请的丢失消息");
        check(replay.releases == 1 && !active(22), "回前台后历史语音仍在播放");
        check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
    }


    private static void slowSource() {
        PlaybackSource slow = new PlaybackSource("content://test/slow-open", 0, -1, 0);
        slow.holdOpen = true;
        slow.ignoreCancel = true;
        PlaybackSource next = new PlaybackSource("content://test/sliced-audio", 13, -1, 87);
        ContentResolver.playbackSources.put(slow.path, slow);
        ContentResolver.playbackSources.put(next.path, next);
        try {
            play(6, slow.path, 1f, false);
            check(await(() -> slow.signal != null, 1000) && slow.openThread != Thread.currentThread() &&
                    MediaPlayer.all.isEmpty() && pending(6) && active(6), "慢 SAF 打开占用游戏线程或提前创建了播放器");
            step(22, 0);
            check(NativeProbe.lastOp == 22 && pending(6), "打开在途时游戏刷新未完成");
            Looper.now += 4001;
            check(await(() -> slow.signal.isCanceled(), 1000) && !pending(6) && !active(6) &&
                    MediaPlayer.all.isEmpty() && warning().contains("准备超时"),
                    "准备超时没有覆盖打开阶段");
            step(22, 0);
            play(6, next.path, 1f, false);
            MediaPlayer replacement = player(0);
            check(replacement.ownerLooper() != Looper.myLooper() && replacement.transitions == 1 &&
                    next.sliceChecked && next.closes == 1 && pending(6), "挂起打开影响了后续播放或丢失描述符切片");
            slow.holdOpen = false;
            check(await(() -> slow.closes == 1, 1000) && MediaPlayer.all.size() == 1 &&
                    active(6) && replacement.releases == 0 && warning().isEmpty(),
                    "超时后迟到的描述符未回收或覆盖了新播放");
            check(threw == null && MediaPlayer.violations.isEmpty(), trouble());
        } finally { slow.holdOpen = false; }
    }

    private static void slowSetSource() throws InterruptedException {
        play(0, "bgm/owner.ogg", 1f, true);
        MediaPlayer other = player(0);
        Looper owner = other.ownerLooper();
        if (owner == Looper.myLooper()) throw new AssertionError("播放器未分配独立 Looper");
        PlaybackSource slow = new PlaybackSource("content://test/slow-setup", 13, 50, 87);
        slow.holdSetup = true;
        ContentResolver.playbackSources.put(slow.path, slow);
        Thread worker = new Thread(() -> {
            long deadline = System.nanoTime() + 2_000_000_000L;
            while (!slow.setupEntered && System.nanoTime() < deadline)
                if (!owner.dispatchOne()) sleep(1);
        }, "media-probe-owner");
        worker.setDaemon(true);
        MediaPlayer blocked;
        owner.pauseDispatch(true);
        try {
            play(3, slow.path, 1f, false);
            worker.start();
            check(await(() -> slow.setupEntered, 1000) && pending(3), "未捕获设置源期间的准备状态");
            blocked = MediaPlayer.all.get(1);
            Looper.now += 4001;
            Looper.drain();
            check(!pending(3) && !active(3) && blocked.releases == 0 && slow.closes == 0 &&
                    warning().contains("准备超时"), "设置源阻塞时未能超时，或并发释放了播放器");
            long closes = NativeProbe.closes;
            dispose();
            check(NativeProbe.closes == closes + 1 && !pending(0) && other.releases == 0,
                    "播放器阻塞时游戏退出未能完成");
        } finally {
            slow.holdSetup = false;
            worker.join(2000);
            owner.pauseDispatch(false);
        }
        check(!worker.isAlive() && blocked.releases == 1 && blocked.starts == 0 && !blocked.preparedAsync &&
                slow.closes == 1, "设置源返回后超时实例仍然准备、未释放或描述符残留");
        settle();
        check(other.releases == 1 && blocked.releases == 1 && threw == null &&
                MediaPlayer.violations.isEmpty(), trouble());
    }

    private static Object step(int op, int value) {
        return invoke("step", new Class<?>[]{int.class, int.class}, op, value);
    }

    private static JSONObject json(Object screen) throws ReflectiveOperationException {
        return (JSONObject) screen.getClass().getDeclaredField("json").get(screen);
    }

    private static void focusRefresh() throws ReflectiveOperationException {
        int[] notifications = {0};
        Looper owner = Looper.myLooper();
        Runnable listener = () -> {
            check(Looper.myLooper() == owner, "帧刷新通知不在游戏 Looper");
            notifications[0]++;
        };
        invoke("setAudioFrameListener", new Class<?>[]{Runnable.class}, listener);
        history(true);
        play(22, "voice/history.ogg", 1f, false);
        settle();
        check(active(22), "历史重播未开启");

        AudioManager.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        settle();
        JSONObject paused = json(step(23, 40));
        check(notifications[0] == 1 && active(22) && NativeProbe.lastOp == 22 &&
                NativeProbe.lastValue == 0 && paused.optString("historyPaused").equals("true"),
                "短暂失焦应保留历史槽并将过期轮询降为纯刷新");

        AudioManager.focus(AudioManager.AUDIOFOCUS_GAIN);
        settle();
        JSONObject resumed = json(step(23, 40));
        check(notifications[0] == 2 && active(22) && NativeProbe.lastOp == 23 &&
                NativeProbe.lastValue == 40 && resumed.optString("historyPaused").equals("false"),
                "焦点恢复没有通知帧刷新或仍挡住历史轮询");
    }

    private static void screenImages() throws ReflectiveOperationException {
        NativeProbe.withArt = true;
        Object first = step(8, 3);
        check(NativeProbe.lastOp == 8 && NativeProbe.lastValue == 3, "历史查询未原样传递给 JNI");
        Object title = first.getClass().getDeclaredField("titleArt").get(first);
        Object menu = first.getClass().getDeclaredField("menuSkin").get(first);
        check(title != null && menu == null && ContentResolver.imageOpens == 2, "标题和缺失菜单皮肤未安全加载");
        Object next = step(17, 4);
        check(NativeProbe.lastOp == 17 && NativeProbe.lastValue == 4
                && next.getClass().getDeclaredField("titleArt").get(next) == title
                && ContentResolver.imageOpens == 2, "重播命令被改写或当前画面重复打开图片");
        step(20, 5);
        check(NativeProbe.lastOp == 20 && NativeProbe.lastValue == 5 && ContentResolver.imageOpens == 2,
                "重播停止命令被改写或重新查询 SAF");
        step(15, 99);
        check(NativeProbe.lastOp == 22 && NativeProbe.lastValue == 0 && threw == null, "恢复音频 op15 应纯刷新");
        step(24, 0);
        check(NativeProbe.lastOp == 24 && NativeProbe.lastValue == 0, "右键设置未透传");
        step(25, 1);
        check(NativeProbe.lastOp == 25 && NativeProbe.lastValue == 1, "自动播放点击设置未透传");
        step(26, 7);
        check(NativeProbe.lastOp == 26 && NativeProbe.lastValue == 7, "章节编号被 Bridge 改写");
        for (int op = 27; op <= 37; ++op) {
            step(op, op + 10);
            check(NativeProbe.lastOp == op && NativeProbe.lastValue == op + 10, "阅读设置透传给 native 校验");
        }
        NativeProbe.withFallback = true;
        Object screen = step(22, 0);
        Object[] layers = (Object[]) screen.getClass().getDeclaredField("bitmaps").get(screen);
        check(layers.length == 1 && layers[0] != null && layers[0] != title &&
                ContentResolver.imageOpens == 4 && json(screen).optString("warning").isEmpty(),
                "主位图不可读时应绘制图层 21 的安全位图");
        Object repeated = step(22, 0);
        Object[] cached = (Object[]) repeated.getClass().getDeclaredField("bitmaps").get(repeated);
        check(cached == layers && ContentResolver.imageOpens == 4, "同 URI 帧应共享完整位图数组");
        NativeProbe.moved = true;
        Object moving = step(0, 16);
        check(moving != repeated && moving.getClass().getDeclaredField("bitmaps").get(moving) == cached,
                "运镜坐标变化应发布新帧并保留位图数组");
        int before = JSONObject.parses;
        NativeProbe.same = true;
        check(step(0, 16) == moving && JSONObject.parses == before, "未改变帧不重新解析 JSON 或分配画面");
        warning.set(bridge, "临时提示");
        Object notified = step(22, 0);
        check(notified != moving && json(notified).optString("warning").equals("临时提示") &&
                json(moving).optString("warning").isEmpty(), "复用 native 帧时仍发布警告并保留旧快照");
        Object cleared = step(22, 0);
        check(json(cleared).optString("warning").isEmpty() && json(notified).optString("warning").equals("临时提示"),
                "警告消失时不得改写已发布快照");
    }

    private static void screenConfiguration() throws Exception {
        NativeProbe.configuration = "{\"cutVoiceOnClick\":true,\"opacity\":63,\"presets\":[\"First\"]}";
        JSONObject first = json(step(22, 0));
        check(first.optBoolean("cutVoiceOnClick") && first.optString("opacity").equals("63") &&
                first.getJSONArray("presets").getString(0).equals("First") && first.isNull("_config"),
                "第一帧公开完整配置字段");
        NativeProbe.configuration = null;
        JSONObject moving = json(step(0, 16));
        check(moving.optBoolean("cutVoiceOnClick") && moving.optString("opacity").equals("63") &&
                moving.getJSONArray("presets") == first.getJSONArray("presets"),
                "运动帧应复用设置和已解析的预设");
        NativeProbe.configuration = "{\"cutVoiceOnClick\":false,\"opacity\":37,\"presets\":[\"Second\"]}";
        JSONObject loaded = json(step(4, 1));
        check(!loaded.optBoolean("cutVoiceOnClick") && loaded.optString("opacity").equals("37") &&
                loaded.getJSONArray("presets").getString(0).equals("Second") &&
                moving.optBoolean("cutVoiceOnClick") && moving.optString("opacity").equals("63"),
                "读档帧替换配置并保留已发布的旧帧");
        NativeProbe.configuration = null;
        fresh();
        check(json(step(22, 0)).isNull("opacity"), "新会话不沿用前一会话配置");
    }

    private static void retireVoiceBatch() {
        MediaPlayer.hold = true;
        play(6, "voice/first.ogg", 1f, false);
        MediaPlayer plain = player(0);
        play(4, 14, "voice/alias.ogg", 1f, false);
        MediaPlayer shared = player(1);
        ready(plain);
        Runnable late = shared.capturedCallbacks();
        check(plain.transitions == 1 && shared.transitions == 0 && pending(6) && pending(14),
                "同批次同时包含已播放和准备中的语音");
        stop(6);
        stop(14);
        play(0, 14, "se/replacement.ogg", 1f, false);
        MediaPlayer effect = player(2);
        ready(effect);
        late.run();
        settle();
        check(plain.releases == 1 && shared.releases == 1 && shared.transitions == 0 &&
                shared.capturedDeliveries == 1 && !pending(6) && pending(14) &&
                effect.transitions == 1 && effect.releases == 0 && warning().isEmpty() &&
                threw == null && MediaPlayer.violations.isEmpty(),
                "翻页换代后的旧回调不能复活语音或停止共享槽的新音效");
    }

    private static void screenWarmup() throws Exception {
        java.lang.reflect.Field field = bridge.getClass().getDeclaredField("warmImages");
        field.setAccessible(true);
        java.util.Map<?,?> tasks = (java.util.Map<?,?>) field.get(bridge);
        NativeProbe.warm = true;
        Object previous = step(22, 0);
        java.util.concurrent.Future<?> task = (java.util.concurrent.Future<?>) tasks.get("content://test/warm.png");
        int expectedOpens = android.os.Build.VERSION.SDK_INT >= 28 ? 1 : 2;
        check(task != null && await(task::isDone, 1000) && ContentResolver.warmOpens == expectedOpens &&
                ContentResolver.warmThread != Thread.currentThread(), "预热须在独立线程验证尺寸并完成解码");
        check(((Object[]) previous.getClass().getDeclaredField("bitmaps").get(previous)).length == 0,
                "预热结果不能提前进入旧画面");
        NativeProbe.warm = false;
        NativeProbe.useWarm = true;
        Object current = step(1, 0);
        Object[] bitmaps = (Object[]) current.getClass().getDeclaredField("bitmaps").get(current);
        check(bitmaps.length == 1 && bitmaps[0] != null && ContentResolver.warmOpens == expectedOpens && tasks.isEmpty(),
                "显示已预热的 URI 时不得重新读盘");

        fresh();
        expectedOpens = android.os.Build.VERSION.SDK_INT >= 28 ? 1 : 2;
        tasks = (java.util.Map<?,?>) field.get(bridge);
        NativeProbe.warm = true;
        step(22, 0);
        task = (java.util.concurrent.Future<?>) tasks.get("content://test/warm.png");
        check(task != null && await(task::isDone, 1000), "第二代预热建立");
        NativeProbe.warm = false;
        step(22, 0);
        check(tasks.isEmpty(), "已完成的预热应移交给有容量上限的后台图像缓存");
        NativeProbe.useWarm = true;
        step(1, 0);
        check(ContentResolver.warmOpens == expectedOpens && ContentResolver.warmThread != Thread.currentThread(),
                "已完成的预热在换场后仍可从缓存取用，无须同步重新解码");
    }
}
