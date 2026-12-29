package com.ljyh.mei.ui.model

import com.ljyh.mei.utils.lyric.splayer.LyricSearchCandidate

/** UI state for the SPlayer-style manual lyric match sheet. */
sealed interface LyricMatchUiState {
    data object Idle : LyricMatchUiState
    data object Loading : LyricMatchUiState
    data class Success(
        val results: List<LyricSearchCandidate>,
        val searching: Boolean = false,
    ) : LyricMatchUiState
    data class Error(val message: String) : LyricMatchUiState
}
