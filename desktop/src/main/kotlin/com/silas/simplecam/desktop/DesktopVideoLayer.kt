package com.silas.simplecam.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.silas.simplecam.VideoLayer
import kotlin.math.roundToInt

/** Video no PC: o quadro decodificado traz as 2 lentes empilhadas; cada lente desenha a sua metade (16:9). */
val DesktopVideoLayer: VideoLayer = { engine, lens1, lens2, modifier ->
    val e = engine as DesktopCameraEngine
    val bmp by e.frame.collectAsState()
    Canvas(modifier) {
        val b = bmp ?: return@Canvas
        // a lente maior primeiro: no modo "sobreposta" a pequena fica por cima
        if (lens1.width >= lens2.width) { lens(b, 0, lens1); lens(b, 1, lens2) } else { lens(b, 1, lens2); lens(b, 0, lens1) }
    }
}

private fun DrawScope.lens(b: ImageBitmap, index: Int, r: Rect) {
    val half = b.height / 2
    drawImage(
        b,
        srcOffset = IntOffset(0, index * half), srcSize = IntSize(b.width, half),
        dstOffset = IntOffset(r.left.roundToInt(), r.top.roundToInt()),
        dstSize = IntSize(r.width.roundToInt(), r.height.roundToInt()),
        filterQuality = FilterQuality.Medium,
    )
}
