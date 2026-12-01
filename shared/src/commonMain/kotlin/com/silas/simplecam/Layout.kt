package com.silas.simplecam

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * Posicao das 2 lentes (cada uma 16:9) dentro de uma area:
 * 0 = lado a lado, 1 = empilhadas, 2 = lente 1 cheia + lente 2 pequena (40%) no canto superior direito,
 * 3 = o inverso (lente 2 cheia + lente 1 pequena). -1 = automatico (a disposicao que usa mais area).
 */
object DualLayout {
    const val MODES = 4
    private const val RATIO = 16f / 9f

    fun next(mode: Int) = (mode + 1).mod(MODES)

    /** Devolve (retangulo da lente 1, retangulo da lente 2) em pixels. [margin] = distancia da lente pequena ao canto. */
    fun rects(mode: Int, w: Float, h: Float, margin: Float): Pair<Rect, Rect> {
        val aw = minOf(w / 2, h * RATIO); val ah = aw / RATIO       // lado a lado
        val bh = minOf(h / 2, w / RATIO); val bw = bh * RATIO       // empilhadas
        val m = if (mode < 0) (if (aw * ah >= bw * bh) 0 else 1) else mode
        return when (m) {
            0 -> {
                val x0 = (w - aw * 2) / 2; val y0 = (h - ah) / 2
                Rect(Offset(x0, y0), Size(aw, ah)) to Rect(Offset(x0 + aw, y0), Size(aw, ah))
            }
            1 -> {
                val x0 = (w - bw) / 2; val y0 = (h - bh * 2) / 2
                Rect(Offset(x0, y0), Size(bw, bh)) to Rect(Offset(x0, y0 + bh), Size(bw, bh))
            }
            else -> {
                val mw = minOf(w, h * RATIO); val mh = mw / RATIO
                val mx = (w - mw) / 2; val my = (h - mh) / 2
                val sw = mw * 0.4f; val sh = sw / RATIO
                val big = Rect(Offset(mx, my), Size(mw, mh))
                val small = Rect(Offset(mx + mw - sw - margin, my + margin), Size(sw, sh))
                if (m == 2) big to small else small to big
            }
        }
    }

    /** Aspecto (largura/altura) ideal de uma janela que mostra as 2 lentes no modo [mode]. */
    fun aspect(mode: Int): Float = when (mode) {
        0 -> 2 * RATIO
        1 -> RATIO / 2
        else -> RATIO
    }
}
