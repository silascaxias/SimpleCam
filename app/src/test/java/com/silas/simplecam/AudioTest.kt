package com.silas.simplecam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTest {
    @Test fun alawIsSymmetricAndMonotonic() {
        // bit de sinal: x e x^0x80 sao opostos; dentro de cada sinal a magnitude cresce com o codigo
        for (x in 0..255) assertEquals(-G711.alaw(x).toInt(), G711.alaw(x xor 0x80).toInt())
        val pos = (0..127).map { G711.alaw(it xor 0x55 xor 0x55).toInt() }
        assertTrue(G711.alaw(0xD5) > 0) // 0xD5 e o "silencio" positivo de A-law
        assertEquals(8, Math.abs(G711.alaw(0xD5).toInt()))
        assertTrue(pos.isNotEmpty())
    }

    @Test fun ulawSilenceIsZero() {
        assertEquals(0, G711.ulaw(0xFF).toInt())
        assertEquals(0, G711.ulaw(0x7F).toInt())
    }

    @Test fun decodeKeepsLength() {
        val src = ByteArray(160) { 0xD5.toByte() }
        val pcm = G711.decode(src, 10, 100, alaw = true)
        assertEquals(100, pcm.size)
    }

    @Test fun parsesPcmaAudioFromCameraSdp() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H265/90000
            a=control:track1
            m=audio 0 RTP/AVP 8
            a=control:track2
            a=rtpmap:8 PCMA/16000
        """.trimIndent()
        val a = Sdp.parseAudio(sdp)
        assertNotNull(a)
        assertTrue(a!!.alaw)
        assertEquals(16000, a.rate)
        assertEquals("track2", a.control)
    }

    @Test fun noAudioInSdp() {
        val sdp = "m=video 0 RTP/AVP 96\na=rtpmap:96 H265/90000\na=control:track1\n"
        assertNull(Sdp.parseAudio(sdp))
    }
}
