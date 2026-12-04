package com.liquidglass.app.core

import androidx.compose.runtime.Stable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

@Stable
fun interface ProgressConverter {
    fun convert(progress: Float): Float

    companion object {
        val Default: ProgressConverter = ProgressConverter { progress ->
            (1f - exp(-abs(progress))) * progress.sign
        }
    }
}
