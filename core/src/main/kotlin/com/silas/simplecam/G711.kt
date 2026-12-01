package com.silas.simplecam

/** Decodifica G.711 (A-law / u-law) para PCM 16 bits. */
object G711 {
    fun alaw(v: Int): Short {
        val a = v xor 0x55
        var t = (a and 0x0f) shl 4
        val seg = (a and 0x70) shr 4
        t = when (seg) { 0 -> t + 8; 1 -> t + 0x108; else -> (t + 0x108) shl (seg - 1) }
        return (if (a and 0x80 != 0) t else -t).toShort()
    }

    fun ulaw(v: Int): Short {
        val u = v.inv() and 0xff
        var t = ((u and 0x0f) shl 3) + 0x84
        t = t shl ((u and 0x70) shr 4)
        return (if (u and 0x80 != 0) 0x84 - t else t - 0x84).toShort()
    }

    private val ALAW = ShortArray(256) { alaw(it) }
    private val ULAW = ShortArray(256) { ulaw(it) }

    fun decode(src: ByteArray, off: Int, len: Int, alaw: Boolean): ShortArray {
        val table = if (alaw) ALAW else ULAW
        return ShortArray(len) { table[src[off + it].toInt() and 0xff] }
    }
}
