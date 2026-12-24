package io.relimus.zflow.security

import io.relimus.zflow.core.CapabilityToken
import io.relimus.zflow.core.UidPolicy

/** Pure policy: package names / sender extras are never evidence of Binder identity. */
object CapabilityPolicy {
    fun isTrustedUid(uid: Int, appUid: Int, systemUiUid: Int?, homeUid: Int?): Boolean =
        UidPolicy.isTrustedUid(uid, appUid, systemUiUid, homeUid)

    fun token(secret: ByteArray, uid: Int): String = CapabilityToken.token(secret, uid)

    fun windowToken(secret: ByteArray, uid: Int, nowMs: Long): String =
        CapabilityToken.token(secret, uid, CapabilityToken.windowOf(nowMs))

    fun matchesWindow(secret: ByteArray, uid: Int, supplied: String?, nowMs: Long): Boolean =
        CapabilityToken.matchesWindow(secret, uid, supplied, nowMs)

    fun matches(expected: String, supplied: String?): Boolean = CapabilityToken.matches(expected, supplied)
}
