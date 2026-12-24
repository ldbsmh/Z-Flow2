package io.relimus.zflow.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageUtilsTest {

    @Test
    fun onlyNameNotFoundIsDefinitelyNotInstalled() {
        assertEquals(InstallState.NOT_INSTALLED, PackageUtils.stateForError(isNameNotFound = true))
        // 其它异常（用户锁定、PM 瞬时故障等）只能是未知，绝不能判定未安装。
        assertEquals(InstallState.UNKNOWN, PackageUtils.stateForError(isNameNotFound = false))
    }

    @Test
    fun onlyNotInstalledRemovesFavorite() {
        assertTrue(PackageUtils.shouldRemoveFavorite(InstallState.NOT_INSTALLED))
        assertFalse(PackageUtils.shouldRemoveFavorite(InstallState.UNKNOWN))
        assertFalse(PackageUtils.shouldRemoveFavorite(InstallState.INSTALLED))
    }

    @Test
    fun userIdOfUid() {
        assertEquals(0, PackageUtils.userIdOfUid(10234))
        assertEquals(0, PackageUtils.userIdOfUid(0))
        assertEquals(10, PackageUtils.userIdOfUid(1010234))
        assertEquals(999, PackageUtils.userIdOfUid(99910000))
    }
}
