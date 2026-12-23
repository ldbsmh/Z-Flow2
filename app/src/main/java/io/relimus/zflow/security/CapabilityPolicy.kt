package io.relimus.zflow.security

import io.relimus.zflow.core.CapabilityToken
import io.relimus.zflow.core.UidPolicy

/** Pure policy: package names / sender extras are never evidence of Binder identity. */
object CapabilityPolicy {
    fun isTrustedUid(uid: Int, appUid: Int, systemUiUid: Int?, homeUid: Int?): Boolean =
        UidPolicy.isTrustedUid(uid, appUid, systemUiUid, homeUid)

    fun token(secret: ByteArray, uid: Int): String = CapabilityToken.token(secret, uid)

    fun matches(expected: String, supplied: String?): Boolean = CapabilityToken.matches(expected, supplied)
}
