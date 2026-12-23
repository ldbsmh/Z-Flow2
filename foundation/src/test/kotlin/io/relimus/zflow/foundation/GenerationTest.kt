package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationTest {
    private class Menu(val packages: List<String>) {
        var icons: List<String> = emptyList()
        var attached = true
    }

    @Test
    fun resultQueuedBeforeRebuildCannotPublishToSameSizedReplacement() {
        val generation = Generation()
        val oldMenu = Menu(listOf("old.app"))
        val old = generation.next()
        val posted = { old.publish { oldMenu.icons = listOf("old.icon") } }
        assertTrue(old.isCurrent)

        old.stopResults()
        val replacement = Menu(listOf("new.app"))
        val current = generation.next()
        assertEquals(oldMenu.packages.size, replacement.packages.size)
        assertFalse(posted())
        assertEquals(emptyList<String>(), oldMenu.icons)
        assertTrue(current.publish { replacement.icons = listOf("new.icon") })
        assertEquals(listOf("new.icon"), replacement.icons)
    }

    @Test
    fun dismissStopsResultsBeforeExitAnimationFinishes() {
        val generation = Generation()
        val owner = generation.next()
        var published = false
        var releases = 0
        var finished = 0

        owner.stopResults()
        assertFalse(owner.isCurrent)
        assertFalse(owner.publish { published = true })
        assertFalse(published)
        assertTrue(owner.finish({ releases++ }, { finished++ }))
        assertEquals(1, releases)
        assertEquals(1, finished)
        assertFalse(owner.publish { published = true })
    }

    @Test
    fun oldExitReleasesOnlyItsWindowWithoutClearingNewBackdropOrFinishingNewGesture() {
        val generation = Generation()
        val oldMenu = Menu(listOf("old.app"))
        val old = generation.next()
        var backdrop = "old"
        var finished = 0
        old.stopResults()
        val exit = {
            old.finish(
                release = { oldMenu.attached = false },
                onCurrentFinished = { backdrop = "clear"; finished++ },
            )
        }

        val newMenu = Menu(listOf("new.app"))
        val current = generation.next()
        backdrop = "new"
        assertTrue(exit())
        assertFalse(oldMenu.attached)
        assertTrue(newMenu.attached)
        assertTrue(current.isCurrent)
        assertEquals("new", backdrop)
        assertEquals(0, finished)
        assertFalse(exit())

        current.stopResults()
        current.finish({ newMenu.attached = false }, { backdrop = "clear"; finished++ })
        assertFalse(newMenu.attached)
        assertEquals("clear", backdrop)
        assertEquals(1, finished)
    }

    @Test
    fun dismissWithoutActiveWindowInvalidatesPendingExit() {
        val generation = Generation()
        val owner = generation.next()
        owner.stopResults()
        generation.invalidate()
        var releases = 0
        var finished = 0
        owner.finish({ releases++ }, { finished++ })
        assertEquals(1, releases)
        assertEquals(0, finished)
        assertFalse(owner.isCurrent)
    }

    @Test
    fun duplicateAndReentrantExitReleaseAndCompleteOnce() {
        val generation = Generation()
        val owner = generation.next()
        var releases = 0
        var finished = 0
        assertTrue(owner.finish(
            release = {
                releases++
                assertFalse(owner.finish({ releases++ }, { finished++ }))
            },
            onCurrentFinished = { finished++ },
        ))
        assertFalse(owner.finish({ releases++ }, { finished++ }))
        assertEquals(1, releases)
        assertEquals(1, finished)
    }

    @Test
    fun replacementStartedDuringReleaseKeepsItsSharedState() {
        val generation = Generation()
        val old = generation.next()
        var replacement: Generation.Ownership? = null
        var finished = 0
        old.finish({ replacement = generation.next() }, { finished++ })
        assertTrue(replacement!!.isCurrent)
        assertEquals(0, finished)
    }

    @Test
    fun replacementStartedByCompletionRemainsCurrent() {
        val generation = Generation()
        val old = generation.next()
        var replacement: Generation.Ownership? = null
        old.finish({}, { replacement = generation.next() })
        assertFalse(old.isCurrent)
        assertTrue(replacement!!.isCurrent)
    }
}
