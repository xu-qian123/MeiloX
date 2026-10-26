package com.ljyh.mei.ui.component.player.component

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricLineRenderTimeTest {
    @Test
    fun preservesEveryFrameOfActiveWordsAndTheAnimationTail() {
        for (time in listOf(9_300, 10_000, 10_016, 10_032, 12_000, 12_699)) {
            assertEquals(time, lyricLineRenderTime(time, 10_000, 12_000))
        }
    }

    @Test
    fun inactiveLinesStayConstantAndSeeksRestoreTheirCorrectState() {
        assertEquals(9_300, lyricLineRenderTime(0, 10_000, 12_000))
        assertEquals(9_300, lyricLineRenderTime(5_000, 10_000, 12_000))
        assertEquals(12_700, lyricLineRenderTime(15_000, 10_000, 12_000))
        assertEquals(12_700, lyricLineRenderTime(25_000, 10_000, 12_000))
        assertEquals(10_016, lyricLineRenderTime(10_016, 10_000, 12_000))
        assertEquals(9_300, lyricLineRenderTime(2_000, 10_000, 12_000))
    }

    @Test
    fun globalClockChangesInvalidateTheActiveLineButNotKeptAliveInactiveLines() {
        val position = mutableIntStateOf(10_000)
        val active = derivedStateOf { lyricLineRenderTime(position.intValue, 9_000, 12_000) }
        val future = derivedStateOf { lyricLineRenderTime(position.intValue, 20_000, 22_000) }
        val past = derivedStateOf { lyricLineRenderTime(position.intValue, 1_000, 2_000) }
        val observer = SnapshotStateObserver { it() }
        val changed = mutableSetOf<String>()
        val callback: (String) -> Unit = { changed.add(it) }
        observer.start()
        try {
            observer.observeReads("active", callback) { active.value }
            observer.observeReads("future", callback) { future.value }
            observer.observeReads("past", callback) { past.value }
            position.intValue = 10_016
            Snapshot.sendApplyNotifications()
            assertEquals(setOf("active"), changed)
        } finally {
            observer.stop()
            observer.clear()
        }
    }
}
