package io.github.madtreasures.slicy.ui

import android.graphics.Bitmap

internal enum class ForeignStage { FETCH, EXTRACT, READ, MISSING, CONFIRM, STORAGE, TOO_LARGE, BROKEN, TRANSFER, CANCELLED, READY }

internal data class ForeignState(
    val stage: ForeignStage = ForeignStage.FETCH,
    val percent: Int = -1,
    val bytes: Long = 0L,
    val thumbnail: Bitmap? = null,
    val scene: JobSceneState.Ready? = null,
)
