package io.relimus.zflow.service

import io.relimus.zflow.core.RequestAdmission

/** Atomic admission and completion; rejected duplicates never acquire an in-flight slot.
 *  规则实现在 zflow-core 的 [RequestAdmission]（可在 JVM 单测里验证）。 */
internal class RequestGate(maxRecent: Int = 256) {
    private val admission = RequestAdmission(maxRecent)

    fun acquire(key: String, now: Long, windowMs: Long): Boolean = admission.acquire(key, now, windowMs)

    fun complete(key: String, retryable: Boolean = false) = admission.complete(key, retryable)

    companion object {
        // Window manager coalesces by package and user, not by Activity or task ID.
        fun key(packageName: String, userId: Int): String = RequestAdmission.key(packageName, userId)
    }
}
