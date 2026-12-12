package com.silas.simplecam

import android.graphics.Bitmap
import android.view.TextureView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/**
 * Video no Android: UMA TextureView por camera, do tamanho da tela. O decoder (um so) desenha o quadro inteiro
 * (2 lentes empilhadas) numa textura e o OpenGL recorta e desenha cada lente no seu retangulo (GlVideoRenderer).
 */
val AndroidVideoLayer: VideoLayer = { engine, lens1, lens2, modifier ->
    val e = engine as AndroidCameraEngine
    val renderer = remember(e) { GlVideoRenderer(e.split) }
    val view = remember(e) { arrayOfNulls<TextureView>(1) }
    SideEffect { renderer.setRects(lens1.arr(), lens2.arr()) }
    val r1 by rememberUpdatedState(lens1) // o modo das lentes muda: a amostra de verde usa os retangulos atuais
    val r2 by rememberUpdatedState(lens2)
    DisposableEffect(renderer) {
        renderer.onInput = { s -> e.setSurface(s) }
        onDispose { e.setSurface(null); renderer.quit() }
    }
    LaunchedEffect(e) { // 1x por segundo: a imagem de cada lente esta toda verde? (decoder que se perdeu)
        while (true) {
            delay(1000)
            val tv = view[0] ?: continue
            if (!tv.isAvailable || !e.ui.value.live || tv.width <= 0 || tv.height <= 0) continue
            val bw = 96; val bh = maxOf(1, bw * tv.height / tv.width)
            val bmp = runCatching { tv.getBitmap(bw, bh) }.getOrNull() ?: continue
            val sx = bw.toFloat() / tv.width; val sy = bh.toFloat() / tv.height
            e.frameSample(0, isGreen(bmp, r1, sx, sy))
            if (e.split) e.frameSample(1, isGreen(bmp, r2, sx, sy))
            bmp.recycle()
        }
    }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { view[0] = it }.apply {
                isOpaque = false // fora das lentes fica transparente (varias cameras se sobrepoem)
                surfaceTextureListener = renderer
            }
        },
        modifier = modifier,
    )
}

private fun Rect.arr() = floatArrayOf(left, top, right, bottom)

/** Quadro "verde" do decoder que nao conseguiu decodificar (YUV zerado = verde): quase todos os pontos verdes. */
private fun isGreen(b: Bitmap, r: Rect, sx: Float, sy: Float): Boolean {
    val x0 = (r.left * sx).toInt().coerceIn(0, b.width - 1); val x1 = (r.right * sx).toInt().coerceIn(x0 + 1, b.width)
    val y0 = (r.top * sy).toInt().coerceIn(0, b.height - 1); val y1 = (r.bottom * sy).toInt().coerceIn(y0 + 1, b.height)
    var green = 0; var n = 0
    for (y in y0 until y1) for (x in x0 until x1) {
        val c = b.getPixel(x, y)
        val rr = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val bb = c and 0xff
        n++
        if (g > 90 && rr < 50 && bb < 50) green++
    }
    return n > 0 && green * 100 / n > 85
}
