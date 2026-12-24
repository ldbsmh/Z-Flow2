package io.relimus.zflow.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class UidPolicyTest {

    @Test
    public void trustedUids() {
        assertTrue(UidPolicy.isTrustedUid(0, 10123, 10200, 10201));
        assertTrue(UidPolicy.isTrustedUid(1000, 10123, 10200, 10201));
        assertTrue("本应用", UidPolicy.isTrustedUid(10123, 10123, 10200, 10201));
        assertTrue("SystemUI", UidPolicy.isTrustedUid(10200, 10123, 10200, 10201));
        assertTrue("默认桌面", UidPolicy.isTrustedUid(10201, 10123, 10200, 10201));
        assertFalse("普通第三方", UidPolicy.isTrustedUid(10500, 10123, 10200, 10201));
        assertFalse("负 UID", UidPolicy.isTrustedUid(-1, 10123, 10200, 10201));
    }

    @Test
    public void unknownSystemUiOrHomeDoesNotMatch() {
        assertFalse(UidPolicy.isTrustedUid(10200, 10123, null, 10201));
        assertFalse(UidPolicy.isTrustedUid(10201, 10123, 10200, null));
        assertFalse(UidPolicy.isTrustedUid(10200, 10123, null, null));
    }

    @Test
    public void writeAndBulkRead() {
        assertTrue(UidPolicy.allowWrite(0, 10123));
        assertTrue(UidPolicy.allowWrite(1000, 10123));
        assertTrue(UidPolicy.allowWrite(10123, 10123));
        assertFalse(UidPolicy.allowWrite(10500, 10123));
        assertTrue(UidPolicy.allowBulkRead(10123, 10123, false, false));
        assertTrue(UidPolicy.allowBulkRead(1000, 10123, false, false));
        assertFalse("未允许时 SystemUI 也不能批量读", UidPolicy.allowBulkRead(10200, 10123, false, true));
        assertTrue(UidPolicy.allowBulkRead(10200, 10123, true, true));
        assertFalse("自称 SystemUI 但 UID 不是", UidPolicy.allowBulkRead(10500, 10123, true, false));
    }

    @Test
    public void negativeUidAlwaysRejected() {
        assertFalse(UidPolicy.allowWrite(-1, -1));
        assertFalse(UidPolicy.allowWrite(-1, 10123));
        assertFalse(UidPolicy.allowBulkRead(-1, -1, true, true));
        assertFalse(UidPolicy.isTrustedUid(-1, -1, -1, -1));
    }

}
