package com.ljyh.mei.ui.component.player.component.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import com.ljyh.mei.R
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.ui.component.player.PlayerViewModel
import com.ljyh.mei.ui.glass.IosTypography
import com.ljyh.mei.ui.glass.LocalGlassColors
import com.ljyh.mei.ui.glass.LocalGlassDimensions
import com.ljyh.mei.ui.glass.SfIcon
import com.ljyh.mei.ui.glass.segmentedControlBackground
import com.ljyh.mei.ui.model.LyricMatchUiState
import com.ljyh.mei.utils.lyric.splayer.LyricCandidateSource
import com.ljyh.mei.utils.lyric.splayer.LyricCandidateTag
import com.ljyh.mei.utils.lyric.splayer.LyricSearchCandidate
import java.util.Locale

/**
 * SPlayer-style manual lyric match: pick one platform, search candidates and
 * apply the chosen one as a permanent manual match.
 */
@Composable
internal fun ColumnScope.LyricMatchContent(
    viewModel: PlayerViewModel,
    metadata: MediaMetadata,
    onApply: (LyricSearchCandidate) -> Unit,
) {
    val colors = LocalGlassColors.current
    var keyword by remember(metadata.id) {
        mutableStateOf("${metadata.title} ${metadata.artists.firstOrNull()?.name.orEmpty()}".trim())
    }
    var selectedSource by remember(metadata.id) {
        mutableStateOf(LyricCandidateSource.Netease)
    }
    val matchState by viewModel.lyricMatchState.collectAsState()

    LaunchedEffect(metadata.id, selectedSource) {
        viewModel.searchLyricCandidates(metadata, selectedSource, keyword)
    }

    LyricKeywordField(
        value = keyword,
        onValueChange = { keyword = it },
        onSearch = { viewModel.searchLyricCandidates(metadata, selectedSource, keyword) },
        placeholder = stringResource(R.string.lyrics_match_hint),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LyricCandidateSource.entries.forEach { source ->
            val selected = source == selectedSource
            Text(
                text = lyricMatchSourceLabel(source),
                color = if (selected) Color.White else colors.content,
                style = IosTypography.subheadline,
                modifier = Modifier
                    .background(
                        if (selected) colors.prominentContainer.copy(alpha = 1f)
                        else colors.segmentedControlBackground,
                        Capsule(),
                    )
                    .clickable(interactionSource = null, indication = null) {
                        selectedSource = source
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }

    when (val state = matchState) {
        LyricMatchUiState.Idle -> LyricMatchHint(stringResource(R.string.lyrics_match_hint))
        LyricMatchUiState.Loading -> Box(
            Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        is LyricMatchUiState.Error -> LyricMatchHint(stringResource(R.string.lyrics_match_failed))

        is LyricMatchUiState.Success -> {
            val results = state.results
            if (state.searching) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
            if (results.isEmpty()) {
                LyricMatchHint(stringResource(R.string.lyrics_match_empty))
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(
                        items = results,
                        key = { match -> "${match.platform.wire}-${match.id}-${match.name}" },
                    ) { match ->
                        LyricMatchResultRow(
                            match = match,
                            expectedDurationMs = metadata.duration,
                            onClick = { onApply(match) },
                        )
                    }
                }
            }
        }
    }
}

/** Capsule search field matching [com.ljyh.mei.ui.glass.GlassSearchBar]'s resting look. */
@Composable
internal fun LyricKeywordField(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(LocalGlassDimensions.current.controlHeight)
            .background(colors.segmentedControlBackground, Capsule())
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon("magnifyingglass", null, size = 19.dp, tint = colors.content)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = IosTypography.body.copy(color = colors.content),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = IosTypography.body, color = colors.tertiaryContent)
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun ColumnScope.LyricMatchHint(text: String) {
    Box(
        Modifier.fillMaxWidth().weight(1f),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = LocalGlassColors.current.secondaryContent)
    }
}

@Composable
private fun LyricMatchResultRow(
    match: LyricSearchCandidate,
    expectedDurationMs: Long,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = match.name,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (match.best) {
                LyricMatchBadge(stringResource(R.string.lyrics_match_best), tint = Color(0xFF34C759))
            }
            if (match.autoMatched) {
                Spacer(Modifier.width(4.dp))
                LyricMatchBadge(stringResource(R.string.lyrics_match_auto))
            }
        }
        Text(
            text = listOfNotNull(
                match.artist.takeIf { it.isNotBlank() },
                match.album?.takeIf { it.isNotBlank() },
            ).joinToString(" · "),
            style = IosTypography.caption,
            color = colors.secondaryContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (LyricCandidateTag.Name in match.tags) {
                LyricMatchTag(stringResource(R.string.lyrics_match_tag_name))
            }
            if (LyricCandidateTag.Artist in match.tags) {
                LyricMatchTag(stringResource(R.string.lyrics_match_tag_artist))
            }
            if (LyricCandidateTag.Duration in match.tags) {
                LyricMatchTag(stringResource(R.string.lyrics_match_tag_duration))
            }
            val durationMs = match.durationMs
            if (durationMs != null && durationMs > 0L && expectedDurationMs > 0L) {
                val deltaMs = durationMs - expectedDurationMs
                LyricMatchTag(String.format(Locale.ROOT, "%+.1fs", deltaMs / 1000.0))
            }
        }
    }
}

@Composable
private fun LyricMatchBadge(text: String, tint: Color? = null) {
    val colors = LocalGlassColors.current
    Text(
        text = text,
        style = IosTypography.caption,
        color = tint ?: colors.accent,
        modifier = Modifier
            .background(
                (tint ?: colors.accent).copy(alpha = 0.16f),
                Capsule(),
            )
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun LyricMatchTag(text: String, tint: Color? = null) {
    val colors = LocalGlassColors.current
    Text(
        text = text,
        style = IosTypography.caption,
        color = tint ?: colors.secondaryContent,
        modifier = Modifier
            .background(
                tint?.copy(alpha = 0.16f) ?: colors.segmentedControlBackground,
                Capsule(),
            )
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
internal fun lyricMatchSourceLabel(source: LyricCandidateSource): String = stringResource(
    when (source) {
        LyricCandidateSource.Netease -> R.string.lyrics_match_source_netease
        LyricCandidateSource.QqMusic -> R.string.lyrics_match_source_qq
        LyricCandidateSource.Kugou -> R.string.lyrics_match_source_kugou
        LyricCandidateSource.Ttml -> R.string.lyrics_match_source_amll
    },
)
