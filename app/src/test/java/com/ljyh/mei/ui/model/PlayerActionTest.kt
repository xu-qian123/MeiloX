package com.ljyh.mei.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerActionTest {
    @Test
    fun `removing comments persists in toolbar settings`() {
        val selected = PlayerAction.defaultActions - PlayerAction.COMMENTS
        val stored = PlayerAction.toSettings(selected)
        assertEquals(selected, PlayerAction.fromSettings(stored))
        assertNull(PlayerAction.migrateMissingMore(stored))
    }

    @Test
    fun `default toolbar includes comments within visible limit`() {
        assertTrue(PlayerAction.COMMENTS in PlayerAction.defaultActions)
        assertTrue(PlayerAction.defaultActions.size <= PlayerAction.MAX_VISIBLE)
    }

    @Test
    fun `default toolbar already contains the more action`() {
        assertTrue(PlayerAction.defaultActions.contains(PlayerAction.MORE))
        assertNull(PlayerAction.migrateMissingMore(PlayerAction.toSettings(PlayerAction.defaultActions)))
    }

    @Test
    fun `legacy configuration without more gets it appended once`() {
        val migrated = PlayerAction.migrateMissingMore("mode,queue,lyrics")
        assertEquals("mode,queue,lyrics,more", migrated)
        // 迁移结果已经包含 MORE，再次迁移应返回 null（幂等）。
        assertNull(PlayerAction.migrateMissingMore(migrated!!))
    }

    @Test
    fun `append respects the visible limit by dropping the last legacy action`() {
        val migrated = PlayerAction.migrateMissingMore("mode,queue,lyrics,sleep,download")
        assertEquals("mode,queue,lyrics,sleep,more", migrated)
    }

    @Test
    fun `blank configuration uses defaults and needs no migration`() {
        assertNull(PlayerAction.migrateMissingMore(""))
    }
}
