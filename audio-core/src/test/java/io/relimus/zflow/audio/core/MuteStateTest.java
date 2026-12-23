package io.relimus.zflow.audio.core;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class MuteStateTest {

    private static Map<Integer, Integer> players(int... pairs) {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    @Test
    public void muteThenSyncShapesMatchingPlayers() {
        MuteState state = new MuteState();
        state.mute(10123);
        List<MuteState.Op> ops = state.plan(players(1, 10123, 2, 1000));
        assertEquals("只压目标 UID 的播放器", 1, ops.size());
        assertEquals(MuteState.Op.Kind.MUTE, ops.get(0).kind());
        assertEquals(1, ops.get(0).playerId());
        assertEquals(10123, ops.get(0).uid());
    }

    @Test
    public void alreadyShapedPlayerIsNotMutedAgain() {
        MuteState state = new MuteState();
        state.mute(10123);
        List<MuteState.Op> ops = state.plan(players(1, 10123));
        assertEquals(1, ops.size());
        state.committedMute(1, 10123);
        assertTrue("已压住的播放器不再重复下发", state.plan(players(1, 10123)).isEmpty());
    }

    @Test
    public void releaseRestoresShapedPlayersOfUnmutedUid() {
        MuteState state = new MuteState();
        state.mute(10123);
        state.committedMute(1, 10123);
        state.committedMute(2, 10123);
        state.release(10123);
        List<MuteState.Op> ops = state.plan(players(1, 10123, 2, 10123));
        assertEquals(2, ops.size());
        assertEquals(MuteState.Op.Kind.RELEASE, ops.get(0).kind());
        assertEquals(MuteState.Op.Kind.RELEASE, ops.get(1).kind());
    }

    @Test
    public void playerGoneFromLiveListIsReleased() {
        MuteState state = new MuteState();
        state.mute(10123);
        state.committedMute(1, 10123);
        List<MuteState.Op> ops = state.plan(players());
        assertEquals("播放器已消失但要恢复", 1, ops.size());
        assertEquals(MuteState.Op.Kind.RELEASE, ops.get(0).kind());
    }

    @Test
    public void failedMuteIsRetriedNextSync() {
        MuteState state = new MuteState();
        state.mute(10123);
        state.plan(players(1, 10123)); // 这次压失败，没调 committedMute
        assertEquals("失败不记，下次还会压", 1, state.plan(players(1, 10123)).size());
    }

    @Test
    public void listenLifecycle() {
        MuteState state = new MuteState();
        assertFalse("没有需求也不用监听", state.shouldListen());
        state.mute(10123);
        assertTrue(state.shouldListen());
        state.release(10123);
        assertFalse("需求清空且没有已压播放器时注销监听", state.shouldListen());
    }

    @Test
    public void duplicateMuteAndReleaseAreHarmless() {
        MuteState state = new MuteState();
        state.mute(10123);
        state.mute(10123);
        state.release(10123);
        state.release(10123);
        assertFalse(state.isMuted(10123));
        assertTrue(state.plan(players(1, 10123)).isEmpty());
    }

    @Test
    public void twoOwnersShareOneUidDemand() {
        // 两个窗口都静音同一个 UID：释放一次后需求仍在，直到第二个也释放。
        MuteState state = new MuteState();
        state.mute(10123);
        state.mute(10123);
        state.release(10123);
        assertTrue("还有第二个需求未释放", state.isMuted(10123));
        state.release(10123);
        assertFalse(state.isMuted(10123));
    }
}
