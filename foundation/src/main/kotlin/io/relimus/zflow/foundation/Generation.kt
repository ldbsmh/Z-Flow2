package io.relimus.zflow.foundation

/** A resource generation owns publication and shared cleanup until it is replaced. */
class Generation {
    private var current: Ownership? = null

    @Synchronized
    fun next(): Ownership = Ownership().also { current = it }

    /** Supersede a pending exit even when there is no longer an active resource. */
    @Synchronized
    fun invalidate() {
        current = null
    }

    inner class Ownership internal constructor() {
        private var acceptingResults = true
        private var finished = false

        val isCurrent: Boolean
            get() = synchronized(this@Generation) {
                current === this && acceptingResults && !finished
            }

        /** Stop late results immediately, while allowing this generation's exit to finish. */
        fun stopResults() = synchronized(this@Generation) {
            acceptingResults = false
        }

        fun publish(action: () -> Unit): Boolean = synchronized(this@Generation) {
            if (!isCurrent) return false
            action()
            true
        }

        /** Release this resource once; only the latest generation may touch shared state. */
        fun finish(release: () -> Unit, onCurrentFinished: () -> Unit): Boolean =
            synchronized(this@Generation) {
                if (finished) return false
                finished = true
                acceptingResults = false
                try {
                    release()
                } finally {
                    // Release can synchronously start a replacement or reenter finish().
                    if (current === this) {
                        current = null
                        onCurrentFinished()
                    }
                }
                true
            }
    }
}
