package com.silas.simplecam

import java.io.ByteArrayOutputStream

/** Desempacota RTP H.264 (RFC 6184) / H.265 (RFC 7798) em NAL units (sem start code). */
class NalDepacketizer(private val h265: Boolean) {
    private var fu: ByteArrayOutputStream? = null

    fun reset() { fu = null }

    fun push(p: ByteArray, off: Int, len: Int, out: MutableList<ByteArray>) {
        if (len < 2) return
        if (h265) pushH265(p, off, len, out) else pushH264(p, off, len, out)
    }

    private fun pushH265(p: ByteArray, off: Int, len: Int, out: MutableList<ByteArray>) {
        val type = (p[off].toInt() shr 1) and 0x3f
        when (type) {
            48 -> { // AP
                var i = off + 2
                while (i + 2 <= off + len) {
                    val sz = ((p[i].toInt() and 0xff) shl 8) or (p[i + 1].toInt() and 0xff)
                    i += 2
                    if (sz <= 0 || i + sz > off + len) break
                    out.add(p.copyOfRange(i, i + sz)); i += sz
                }
            }
            49 -> { // FU
                if (len < 3) return
                val h = p[off + 2].toInt() and 0xff
                val start = h and 0x80 != 0; val end = h and 0x40 != 0; val ft = h and 0x3f
                if (start) {
                    fu = ByteArrayOutputStream().also {
                        it.write((p[off].toInt() and 0x81) or (ft shl 1)); it.write(p[off + 1].toInt())
                    }
                }
                val s = fu ?: return
                s.write(p, off + 3, len - 3)
                if (end) { out.add(s.toByteArray()); fu = null }
            }
            else -> out.add(p.copyOfRange(off, off + len))
        }
    }

    private fun pushH264(p: ByteArray, off: Int, len: Int, out: MutableList<ByteArray>) {
        when (p[off].toInt() and 0x1f) {
            24 -> { // STAP-A
                var i = off + 1
                while (i + 2 <= off + len) {
                    val sz = ((p[i].toInt() and 0xff) shl 8) or (p[i + 1].toInt() and 0xff)
                    i += 2
                    if (sz <= 0 || i + sz > off + len) break
                    out.add(p.copyOfRange(i, i + sz)); i += sz
                }
            }
            28 -> { // FU-A
                val h = p[off + 1].toInt() and 0xff
                val start = h and 0x80 != 0; val end = h and 0x40 != 0
                if (start) {
                    fu = ByteArrayOutputStream().also { it.write((p[off].toInt() and 0xe0) or (h and 0x1f)) }
                }
                val s = fu ?: return
                s.write(p, off + 2, len - 2)
                if (end) { out.add(s.toByteArray()); fu = null }
            }
            else -> out.add(p.copyOfRange(off, off + len))
        }
    }
}

object Nal {
    private val START = byteArrayOf(0, 0, 0, 1)
    fun type(n: ByteArray, h265: Boolean) = if (h265) (n[0].toInt() shr 1) and 0x3f else n[0].toInt() and 0x1f
    fun isKey(t: Int, h265: Boolean) = if (h265) t in 16..21 else t == 5
    fun isParam(t: Int, h265: Boolean) = if (h265) t in 32..34 else t == 7 || t == 8

    fun annexB(nals: List<ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        nals.forEach { o.write(START); o.write(it) }
        return o.toByteArray()
    }
}

data class SdpAudio(val alaw: Boolean, val rate: Int, val control: String?)

data class SdpVideo(val h265: Boolean, val codec: String, val control: String?)

object Sdp {
    /** Le a midia de video: codec (rtpmap) e a URL de controle. A fmtp da camera e ignorada (vem errada). */
    fun parseVideo(sdp: String): SdpVideo? {
        var inVideo = false; var codec: String? = null; var control: String? = null
        for (raw in sdp.lines()) {
            val l = raw.trim()
            if (l.startsWith("m=")) { if (inVideo) break; inVideo = l.startsWith("m=video"); continue }
            if (!inVideo) continue
            if (l.startsWith("a=rtpmap:")) codec = l.substringAfter(' ').substringBefore('/').uppercase()
            if (l.startsWith("a=control:")) control = l.substringAfter("a=control:")
        }
        val c = codec ?: return null
        return SdpVideo(h265 = c == "H265" || c == "HEVC", codec = c, control = control)
    }

    /** Midia de audio G.711 (PCMA/PCMU), se houver. A camera anuncia "PCMA/16000" (A-law a 16 kHz, mono). */
    fun parseAudio(sdp: String): SdpAudio? {
        var inAudio = false; var codec: String? = null; var rate = 8000; var control: String? = null
        for (raw in sdp.lines()) {
            val l = raw.trim()
            if (l.startsWith("m=")) { if (inAudio) break; inAudio = l.startsWith("m=audio"); continue }
            if (!inAudio) continue
            if (l.startsWith("a=rtpmap:")) {
                val enc = l.substringAfter(' ').split('/')
                codec = enc[0].uppercase(); rate = enc.getOrNull(1)?.toIntOrNull() ?: 8000
            }
            if (l.startsWith("a=control:")) control = l.substringAfter("a=control:")
        }
        val c = codec ?: return null
        if (c != "PCMA" && c != "PCMU") return null
        return SdpAudio(alaw = c == "PCMA", rate = rate, control = control)
    }

    fun resolve(base: String, control: String?): String = when {
        control == null || control == "*" -> base
        control.startsWith("rtsp://") -> control
        else -> base.trimEnd('/') + "/" + control
    }
}
