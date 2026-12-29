package com.ljyh.mei.utils.lyric.splayer

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import com.ljyh.mei.constants.LyricAmllDbServerKey
import com.ljyh.mei.constants.LyricEnableLocalRepoKey
import com.ljyh.mei.constants.LyricEnableOnlineTtmlKey
import com.ljyh.mei.constants.LyricFormatOrderKey
import com.ljyh.mei.constants.LyricLocalRepoDirsKey
import com.ljyh.mei.constants.LyricSmartPreferOnlineKey
import com.ljyh.mei.constants.LyricSourceOrderKey
import com.ljyh.mei.constants.LyricSourcePreferenceKey
import com.ljyh.mei.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LyricSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val settings: Flow<LyricSettings> = context.dataStore.data
        .map { preferences -> preferences.toLyricSettings() }
        .distinctUntilChanged()

    suspend fun current(): LyricSettings = settings.first()

    private fun Preferences.toLyricSettings(): LyricSettings {
        val rawPreference = this[LyricSourcePreferenceKey]
        val sourcePreference = LyricSourcePreference.fromStorage(rawPreference)
        val legacyAmllPreference = rawPreference.equals("AMLL_TTML", ignoreCase = true)
        val defaultSources = listOf(LyricPlatform.Netease, LyricPlatform.QqMusic, LyricPlatform.Kugou)
        val sourceOrder = parseSourceOrder(this[LyricSourceOrderKey]).ifEmpty { defaultSources }
        val formatOrder = parseFormatOrder(this[LyricFormatOrderKey]).ifEmpty { supportedLyricFormatOrder }
        val repoDirs = this[LyricLocalRepoDirsKey]
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
            .orEmpty()
        return LyricSettings(
            sourcePreference = sourcePreference,
            sourceOrder = sourceOrder,
            formatOrder = formatOrder,
            smartPreferOnline = this[LyricSmartPreferOnlineKey] ?: true,
            enableOnlineTtml = this[LyricEnableOnlineTtmlKey] ?: legacyAmllPreference,
            amllDbServer = this[LyricAmllDbServerKey]?.trim().orEmpty(),
            enableLocalRepo = this[LyricEnableLocalRepoKey] ?: false,
            localRepoDirs = repoDirs,
        )
    }

    private fun parseSourceOrder(value: String?): List<LyricPlatform> {
        val defaults = listOf(LyricPlatform.Netease, LyricPlatform.QqMusic, LyricPlatform.Kugou)
        val parsed = value
            ?.split(',')
            ?.mapNotNull { LyricPlatform.fromWire(it.trim()) }
            ?.distinct()
            .orEmpty()
        return parsed + defaults.filterNot { it in parsed }
    }

    private fun parseFormatOrder(value: String?): List<LyricFormat> {
        val defaults = supportedLyricFormatOrder
        val parsed = value
            ?.split(',')
            ?.mapNotNull { LyricFormat.fromWire(it.trim()) }
            ?.filter { it.supported }
            ?.distinct()
            .orEmpty()
        return if (parsed.isEmpty()) defaults else parsed + defaults.filterNot { it in parsed }
    }
}
