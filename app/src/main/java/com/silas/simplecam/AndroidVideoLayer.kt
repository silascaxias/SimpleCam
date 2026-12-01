package com.silas.simplecam

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

/**
 * Video no Android: duas TextureViews (uma por lente) que recebem o MediaCodec direto, sem copiar quadros.
 * O quadro da camera dupla vem com as 2 lentes empilhadas (1920x2160); cada TextureView estica a sua metade (16:9).
 */
val AndroidVideoLayer: VideoLayer = { engine, lens1, lens2, modifier ->
    val e = engine as AndroidCameraEngine
    Box(modifier) {
        // a lente maior primeiro: no modo "sobreposta" a pequena fica por cima
        val order = if (lens1.width >= lens2.width) listOf(0 to lens1, 1 to lens2) else listOf(1 to lens2, 0 to lens1)
        for ((i, r) in order) key(i) { Lens(e, i, r) }
    }
}

@Composable
private fun Lens(engine: AndroidCameraEngine, index: Int, r: Rect) {
    val d = LocalDensity.current
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                addOnLayoutChangeListener { v, _, t, _, b, _, _, _, _ ->
                    val m = Matrix()
                    m.setScale(1f, 2f, 0f, if (index == 0) 0f else (b - t).toFloat()) // so a metade de cima / de baixo
                    (v as TextureView).setTransform(m)
                }
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { engine.setSurface(index, Surface(st)) }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { engine.setSurface(index, null); return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        modifier = Modifier
            .offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
            .size(with(d) { r.width.toDp() }, with(d) { r.height.toDp() })
            .clipToBounds(), // o zoom de 2x da TextureView nao pode vazar para a outra lente
    )
}
