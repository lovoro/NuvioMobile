package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter

enum class AppIconResource {
    PlayerPlay,
    PlayerPause,
    PlayerAspectRatio,
    PlayerSubtitles,
    LanguageLearning,
    LanguageLearningGoogle,
    LanguageLearningAI,
    LanguageLearningDeepL,
    PlayerAudioFilled,
    PlayerSource,
    PlayerEpisodes,
    PlayerRepeatOne,
    PlayerMergeSubtitles,
    LibraryAddPlus,
}

@Composable
expect fun appIconPainter(icon: AppIconResource): Painter
