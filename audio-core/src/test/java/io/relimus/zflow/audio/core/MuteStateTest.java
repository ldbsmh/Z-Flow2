package io.relimus.zflow.audio.core;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class MuteStateTest {
    private enum Owner { WINDOW, OTHER }

    /** equals/hashCode 全相等但引用不同：同一性比较下必须是两个不同对象。 */
    private static final class EqualBox {
        @Override public boolean equals(Object other) { return other instanceof EqualBox; }
        @Override public int hashCode() { return 42; }
    }

    private static MuteState.Player player(int id, int uid) {
        return new MuteState.Player(id, uid, new Object());
    }

    private static Map<Integer, MuteState.Player> players(MuteState.Player... players) {
        Map<Integer, MuteState.Player> map = new LinkedHashMap<>();
        for (MuteState.Player player : players) map.put(player.playerId(), player);
        return map;
    }

    @Test public void muteThenSyncOnlyShapesDemandedUid() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.MUTE, target)),
                state.plan(players(target, player(2, 1000))));
        assertEquals(0, state.shapedCount());
    }

    @Test public void duplicateRequestsNeedOnlyOneRelease() {
        MuteState state = new MuteState();
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10123, Owner.WINDOW, false);
        state.setMuted(10123, Owner.WINDOW, false);
        assertFalse(state.isMuted(10123));
        assertFalse(state.shouldListen());
    }

    @Test public void duplicateReleaseCannotClearAnotherOwnerOrUid() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10123, Owner.OTHER, true);
        state.setMuted(10124, Owner.WINDOW, true);
        state.committedMute(target);
        state.setMuted(10123, Owner.WINDOW, false);
        state.setMuted(10123, Owner.WINDOW, false);
        assertTrue(state.isMuted(10123));
        assertTrue(state.isMuted(10124));
        assertTrue(state.plan(players(target)).isEmpty());
        state.setMuted(10123, Owner.OTHER, false);
        assertFalse(state.isMuted(10123));
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, target)), state.plan(players(target)));
        state.committedRelease(target);
        assertTrue(state.shouldListen());
        state.setMuted(10124, Owner.WINDOW, false);
        assertFalse(state.shouldListen());
    }

    @Test public void freshSnapshotOfSameEndpointDoesNotRemute() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(target);
        MuteState.Player snapshot = new MuteState.Player(1, 10123, target.instance());
        assertTrue(state.plan(players(snapshot)).isEmpty());
        assertEquals(1, state.shapedCount());
    }

    @Test public void failedMuteRemainsUncommittedAndRetries() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.plan(players(target));
        assertEquals(0, state.shapedCount());
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.MUTE, target)), state.plan(players(target)));
    }

    @Test public void releaseWithoutLivePlayerStillNamesOriginalEndpoint() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(target);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, target)), state.plan(players()));
        state.committedRelease(target);
        assertTrue(state.plan(players()).isEmpty());
        assertTrue(state.shouldListen());
    }

    @Test public void lastOwnerReleaseWaitsForShaperReleaseBeforeUnregistering() {
        MuteState state = new MuteState();
        MuteState.Player first = player(1, 10123), second = player(2, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(first);
        state.committedMute(second);
        state.setMuted(10123, Owner.WINDOW, false);
        assertFalse(state.hasAnyDemand());
        assertTrue(state.shouldListen());
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, first),
                new MuteState.Op(MuteState.Op.Kind.RELEASE, second)), state.plan(players(first, second)));
        state.committedRelease(first);
        assertTrue(state.shouldListen());
        state.committedRelease(second);
        assertFalse(state.shouldListen());
        assertTrue(state.plan(players(first, second)).isEmpty());
    }

    @Test public void reusedIdWithDifferentUidReleasesOldBeforeMutingNew() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10124);
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10124, Owner.OTHER, true);
        state.committedMute(old);
        List<MuteState.Op> ops = state.plan(players(replacement));
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.MUTE, replacement)), ops);
        state.committedRelease(old);
        state.committedMute(replacement);
        assertTrue(state.plan(players(replacement)).isEmpty());
    }

    @Test public void reusedIdWithUndemandedUidOnlyReleasesOld() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10124);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(old);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old)), state.plan(players(replacement)));
    }

    @Test public void sameIdAndUidWithNewEndpointMustBeRemuted() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(old);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.MUTE, replacement)), state.plan(players(replacement)));
    }

    @Test public void sameEndpointWithChangedUidStillNeedsNewIdentity() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123);
        MuteState.Player replacement = new MuteState.Player(1, 10124, old.instance());
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10124, Owner.WINDOW, true);
        state.committedMute(old);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.MUTE, replacement)), state.plan(players(replacement)));
    }

    @Test public void delayedOldReleaseCannotForgetNewInstance() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(old);
        state.committedRelease(old);
        state.committedMute(replacement);
        state.committedRelease(old);
        assertEquals(1, state.shapedCount());
        assertTrue(state.plan(players(replacement)).isEmpty());
    }

    @Test public void failedReleaseIsForgottenAfterAttempt() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(target);
        state.setMuted(10123, Owner.WINDOW, false);
        assertEquals(1, state.plan(players(target)).size());
        state.committedRelease(target); // WindowAudio reports even a failed RELEASE attempt.
        assertEquals(0, state.shapedCount());
        assertTrue(state.plan(players(target)).isEmpty());
        assertFalse(state.shouldListen());
    }

    @Test public void equalButDistinctOwnersAreSeparateDemands() {
        MuteState state = new MuteState();
        Object first = new EqualBox(), second = new EqualBox();
        assertEquals(first, second); // 前提：equals 相等，靠引用区分
        state.setMuted(10123, first, true);
        state.setMuted(10123, second, true);
        state.setMuted(10123, first, false);
        assertTrue("等值但不同引用的所有者需求不能被一并清除", state.isMuted(10123));
        state.setMuted(10123, second, false);
        assertFalse(state.isMuted(10123));
        // 同一引用重复申请仍幂等：一次关闭即清。
        state.setMuted(10123, first, true);
        state.setMuted(10123, first, true);
        state.setMuted(10123, first, false);
        assertFalse(state.isMuted(10123));
    }

    @Test public void equalButDistinctEndpointInstanceIsNotTheSamePlayer() {
        MuteState state = new MuteState();
        MuteState.Player old = new MuteState.Player(1, 10123, new EqualBox());
        MuteState.Player replacement = new MuteState.Player(1, 10123, new EqualBox());
        assertEquals(old, replacement); // record equals 相等，靠 instance 引用区分
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(old);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.MUTE, replacement)),
                state.plan(players(replacement)));
        // 等值冒充的 RELEASE 不能忘记真端点的记录。
        state.committedRelease(replacement);
        assertEquals(1, state.shapedCount());
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.MUTE, replacement)),
                state.plan(players(replacement)));
    }

    @Test public void overwrittenCommitStillReleasesDisplacedShaper() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(old);
        // 旧端点 RELEASE 失败/未确认时新端点已提交覆盖：旧 shaper 不能被丢弃泄漏。
        state.committedMute(replacement);
        assertEquals(2, state.shapedCount());
        assertTrue(state.shouldListen());
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old)),
                state.plan(players(replacement)));
        state.committedRelease(old);
        assertEquals(1, state.shapedCount());
        assertTrue(state.plan(players(replacement)).isEmpty());
    }

    @Test public void overwrittenCommitWithDemandRemovedReleasesBoth() {
        MuteState state = new MuteState();
        MuteState.Player old = player(1, 10123), replacement = player(1, 10124);
        state.setMuted(10123, Owner.WINDOW, true);
        state.setMuted(10124, Owner.OTHER, true);
        state.committedMute(old);
        state.committedMute(replacement);
        state.setMuted(10123, Owner.WINDOW, false);
        state.setMuted(10124, Owner.OTHER, false);
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, old),
                new MuteState.Op(MuteState.Op.Kind.RELEASE, replacement)),
                state.plan(players(replacement)));
        state.committedRelease(old);
        assertTrue(state.shouldListen());
        state.committedRelease(replacement);
        assertFalse(state.shouldListen());
        assertEquals(0, state.shapedCount());
    }

    @Test public void recommittingPendingEndpointCancelsItsRelease() {
        MuteState state = new MuteState();
        MuteState.Player first = player(1, 10123), second = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(first);
        state.committedMute(second); // first 待释放
        state.committedMute(first);  // first 又成当前记录，second 转待释放
        assertEquals(List.of(new MuteState.Op(MuteState.Op.Kind.RELEASE, second)),
                state.plan(players(first)));
        state.committedRelease(second);
        assertTrue(state.plan(players(first)).isEmpty());
        assertEquals(1, state.shapedCount());
    }

    @Test public void recommittingSameEndpointDoesNotQueueRelease() {
        MuteState state = new MuteState();
        MuteState.Player target = player(1, 10123);
        state.setMuted(10123, Owner.WINDOW, true);
        state.committedMute(target);
        state.committedMute(new MuteState.Player(1, 10123, target.instance()));
        assertEquals(1, state.shapedCount());
        assertTrue(state.plan(players(target)).isEmpty());
    }

    @Test(expected = NullPointerException.class)
    public void missingOwnerIsRejected() {
        new MuteState().setMuted(10123, null, true);
    }

    @Test(expected = NullPointerException.class)
    public void missingEndpointCannotDescribeAShapedPlayer() {
        new MuteState.Player(1, 10123, null);
    }
}
