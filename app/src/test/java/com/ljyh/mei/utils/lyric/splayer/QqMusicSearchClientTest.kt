package com.ljyh.mei.utils.lyric.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqMusicSearchClientTest {
    @Test
    fun `zzc signature matches SPlayer reference payload`() {
        val payload = "{\"comm\":{\"ct\":11,\"cv\":14090008,\"v\":14090008,\"chid\":\"10003505\",\"os_ver\":\"15\",\"phonetype\":\"24122RKC7C\",\"tmeAppID\":\"qqmusic\",\"nettype\":\"NETWORK_WIFI\",\"udid\":\"0\",\"OpenUDID\":\"0\",\"QIMEI36\":\"0\",\"uin\":\"0\"},\"request\":{\"module\":\"test.module\",\"method\":\"Test\",\"param\":{\"text\":\"中文 /+=\"}}}"
        assertEquals(
            "zzc1e5fa52xvbbw2xnh0dllekgdd2hmt5j9ya7ea27b8",
            QqMusicSearchClient.computeZzcSign(payload),
        )
    }

    @Test
    fun `search id is a decimal numeric string`() {
        val id = QqMusicSearchClient.createSearchId()
        assertTrue(id.all { it.isDigit() })
        assertTrue(id.length in 10..20)
    }
}
