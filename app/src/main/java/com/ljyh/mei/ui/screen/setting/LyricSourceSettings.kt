package com.ljyh.mei.ui.screen.setting

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.LyricAmllDbServerKey
import com.ljyh.mei.constants.LyricEnableLocalRepoKey
import com.ljyh.mei.constants.LyricEnableOnlineTtmlKey
import com.ljyh.mei.constants.LyricFormatOrderKey
import com.ljyh.mei.constants.LyricLocalRepoDirsKey
import com.ljyh.mei.constants.LyricSmartPreferOnlineKey
import com.ljyh.mei.constants.LyricSourceOrderKey
import com.ljyh.mei.constants.LyricSourcePreferenceKey
import com.ljyh.mei.ui.glass.GlassButton
import com.ljyh.mei.ui.glass.GlassCard
import com.ljyh.mei.ui.glass.GlassToggle
import com.ljyh.mei.ui.glass.IosPinnedListPage
import com.ljyh.mei.ui.glass.IosPopupButton
import com.ljyh.mei.ui.glass.IosReorderableGroup
import com.ljyh.mei.ui.glass.IosTypography
import com.ljyh.mei.ui.glass.LocalGlassColors
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.utils.lyric.splayer.LyricFormat
import com.ljyh.mei.utils.lyric.splayer.LyricPlatform
import com.ljyh.mei.utils.lyric.splayer.LyricSourcePreference
import com.ljyh.mei.utils.lyric.splayer.supportedLyricFormatOrder
import com.ljyh.mei.utils.rememberPreference

@Composable
fun LyricSourceSettings() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()

    val (sourcePreferenceRaw, onSourcePreferenceRaw) = rememberPreference(
        LyricSourcePreferenceKey,
        LyricSourcePreference.Auto.storage,
    )
    val sourcePreference = LyricSourcePreference.fromStorage(sourcePreferenceRaw)
    val (smartPreferOnline, onSmartPreferOnline) = rememberPreference(LyricSmartPreferOnlineKey, true)
    val (sourceOrderRaw, onSourceOrderRaw) = rememberPreference(
        LyricSourceOrderKey,
        defaultPlatformOrder().joinToString(",") { it.wire },
    )
    val (formatOrderRaw, onFormatOrderRaw) = rememberPreference(
        LyricFormatOrderKey,
        supportedLyricFormatOrder.joinToString(",") { it.wire },
    )
    val (enableOnlineTtml, onEnableOnlineTtml) = rememberPreference(
        LyricEnableOnlineTtmlKey,
        sourcePreferenceRaw.equals("AMLL_TTML", ignoreCase = true),
    )
    val (amllDbServer, onAmllDbServer) = rememberPreference(LyricAmllDbServerKey, "")
    val (enableLocalRepo, onEnableLocalRepo) = rememberPreference(LyricEnableLocalRepoKey, false)
    val (localRepoDirsRaw, onLocalRepoDirsRaw) = rememberPreference(LyricLocalRepoDirsKey, "")

    val sourceOrder = parsePlatformOrder(sourceOrderRaw)
    val formatOrder = parseFormatOrder(formatOrderRaw)
    val localRepoDirs = localRepoDirsRaw.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    val directoryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val updated = (localRepoDirs + uri.toString()).distinct()
            onLocalRepoDirsRaw(updated.joinToString("\n"))
        }
    }

    IosPinnedListPage(
        title = stringResource(R.string.lyrics_source_advanced_title),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.lyrics_source_settings)) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.lyrics_source_preference),
                            modifier = Modifier.weight(1f),
                        )
                        IosPopupButton(
                            selected = sourcePreference,
                            items = LyricSourcePreference.entries,
                            onSelected = {
                                onSourcePreferenceRaw(it.storage)
                                onEnableOnlineTtml(enableOnlineTtml)
                            },
                            label = { lyricSourcePreferenceLabel(it) },
                        )
                    }
                }
                if (sourcePreference == LyricSourcePreference.Auto) {
                    LyricsToggleRow(
                        stringResource(R.string.lyrics_smart_online),
                        smartPreferOnline,
                        onSmartPreferOnline,
                    )
                }
            }
        }
        item {
            OrderEditorGroup(
                title = stringResource(R.string.lyrics_source_order),
                items = sourceOrder,
                label = { platformLabel(it) },
                onReorder = { reordered ->
                    onSourceOrderRaw(reordered.joinToString(",") { it.wire })
                },
            )
        }
        item {
            OrderEditorGroup(
                title = stringResource(R.string.lyrics_format_order),
                items = formatOrder,
                label = { format -> format.name },
                onReorder = { reordered ->
                    onFormatOrderRaw(reordered.joinToString(",") { it.wire })
                },
            )
        }
        item {
            SettingsGroup(stringResource(R.string.lyrics_match_source_amll)) {
                LyricsToggleRow(
                    stringResource(R.string.lyrics_enable_online_ttml),
                    enableOnlineTtml,
                    onEnableOnlineTtml,
                )
                if (enableOnlineTtml) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(stringResource(R.string.lyrics_amll_server))
                            BasicTextField(
                                value = amllDbServer,
                                onValueChange = onAmllDbServer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorationBox = { inner ->
                                    if (amllDbServer.isEmpty()) {
                                        Text(
                                            stringResource(R.string.lyrics_amll_server_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    inner()
                                },
                            )
                        }
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.lyrics_local_repo)) {
                LyricsToggleRow(
                    stringResource(R.string.lyrics_local_repo_enabled),
                    enableLocalRepo,
                    onEnableLocalRepo,
                )
                if (enableLocalRepo) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            if (localRepoDirs.isEmpty()) {
                                Text(
                                    stringResource(R.string.lyrics_local_repo_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                localRepoDirs.forEach { dir ->
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = dir,
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                        )
                                        Text(
                                            text = stringResource(R.string.lyrics_remove),
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier
                                                .clickable {
                                                    onLocalRepoDirsRaw(
                                                        localRepoDirs.filterNot { it == dir }.joinToString("\n"),
                                                    )
                                                }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(4.dp))
                            GlassButton(onClick = { directoryPicker.launch(null) }) {
                                Text(stringResource(R.string.lyrics_local_repo_add))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> OrderEditorGroup(
    title: String,
    items: List<T>,
    label: @Composable (T) -> String,
    onReorder: (List<T>) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionTitle(title)
        IosReorderableGroup(
            items = items,
            onReorder = onReorder,
            dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
            moveUpLabel = stringResource(R.string.move_up),
            moveDownLabel = stringResource(R.string.move_down),
        ) { item ->
            Text(
                text = label(item),
                style = IosTypography.body,
                color = LocalGlassColors.current.content,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
        }
    }
}

private fun defaultPlatformOrder(): List<LyricPlatform> =
    listOf(LyricPlatform.Netease, LyricPlatform.QqMusic, LyricPlatform.Kugou)

private fun parsePlatformOrder(value: String): List<LyricPlatform> {
    val defaults = defaultPlatformOrder()
    val parsed = value.split(',').mapNotNull { LyricPlatform.fromWire(it.trim()) }.distinct()
    return parsed + defaults.filterNot { it in parsed }
}

private fun parseFormatOrder(value: String): List<LyricFormat> {
    val defaults = supportedLyricFormatOrder
    val parsed = value.split(',').mapNotNull { LyricFormat.fromWire(it.trim()) }
        .filter { it.supported }
        .distinct()
    return if (parsed.isEmpty()) defaults else parsed + defaults.filterNot { it in parsed }
}

@Composable
private fun platformLabel(platform: LyricPlatform): String = stringResource(
    when (platform) {
        LyricPlatform.Netease -> R.string.lyrics_match_source_netease
        LyricPlatform.QqMusic -> R.string.lyrics_match_source_qq
        LyricPlatform.Kugou -> R.string.lyrics_match_source_kugou
    },
)

@Composable
private fun lyricSourcePreferenceLabel(preference: LyricSourcePreference): String = stringResource(
    when (preference) {
        LyricSourcePreference.Auto -> R.string.lyrics_source_automatic
        LyricSourcePreference.Netease -> R.string.lyrics_match_source_netease
        LyricSourcePreference.QqMusic -> R.string.lyrics_match_source_qq
        LyricSourcePreference.Kugou -> R.string.lyrics_match_source_kugou
        LyricSourcePreference.Self -> R.string.lyrics_source_self
    },
)

@Composable
private fun LyricsToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, modifier = Modifier.weight(1f))
            GlassToggle(checked, onCheckedChange)
        }
    }
}
