package com.silas.simplecam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RtpTest {
    @Test fun h265FragmentedUnitIsReassembled() {
        // NAL IDR_W_RADL (type 19): header 0x26 0x01, payload AA BB CC DD
        val d = NalDepacketizer(true)
        val out = mutableListOf<ByteArray>()
        // FU: PayloadHdr type 49 -> 0x62 0x01; FU header S=1,type=19 -> 0x93 ; E=1 -> 0x53
        val a = byteArrayOf(0x62, 0x01, 0x93.toByte(), 0xAA.toByte(), 0xBB.toByte())
        val b = byteArrayOf(0x62, 0x01, 0x53, 0xCC.toByte(), 0xDD.toByte())
        d.push(a, 0, a.size, out); assertEquals(0, out.size)
        d.push(b, 0, b.size, out)
        assertEquals(1, out.size)
        assertArrayEquals(byteArrayOf(0x26, 0x01, 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte()), out[0])
        assertEquals(19, Nal.type(out[0], true))
    }

    @Test fun h265AggregationPacket() {
        val d = NalDepacketizer(true); val out = mutableListOf<ByteArray>()
        val ap = byteArrayOf(0x60, 0x01, 0, 3, 0x40, 0x01, 0x11, 0, 2, 0x42, 0x01)
        d.push(ap, 0, ap.size, out)
        assertEquals(2, out.size)
        assertEquals(32, Nal.type(out[0], true)); assertEquals(33, Nal.type(out[1], true))
    }

    @Test fun h264FuA() {
        val d = NalDepacketizer(false); val out = mutableListOf<ByteArray>()
        val a = byteArrayOf(0x7C, 0x85.toByte(), 1, 2); val b = byteArrayOf(0x7C, 0x45, 3)
        d.push(a, 0, a.size, out); d.push(b, 0, b.size, out)
        assertArrayEquals(byteArrayOf(0x65, 1, 2, 3), out[0])
    }

    @Test fun sdpUsesRtpmapNotFmtp() {
        val sdp = "v=0\nm=video 0 RTP/AVP 96\na=rtpmap:96 H265/90000\na=fmtp:96 sprop-parameter-sets=Z0IA\na=control:track1\nm=audio 0 RTP/AVP 8\na=control:track2"
        val v = Sdp.parseVideo(sdp)!!
        assertEquals(true, v.h265); assertEquals("track1", v.control)
        assertEquals("rtsp://h:554/onvif1/track1", Sdp.resolve("rtsp://h:554/onvif1", v.control))
    }
}
