package com.silas.simplecam

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigTest {
    private val json = """{"cameras":[{"name":"A","ip":"1.2.3.4","user":"admin","password":"p@ss!w d"},
        {"name":"B","ip":"1.2.3.5","quality":"hd","password":"x"}]}"""

    @Test fun urlEncodesPasswordAndPicksSdWhenDual() {
        val c = Config.parse(json)
        assertEquals("rtsp://admin:p%40ss%21w%20d@1.2.3.4:554/onvif2", c[0].url(2))
        assertEquals("rtsp://admin:p%40ss%21w%20d@1.2.3.4:554/onvif1", c[0].url(1))
    }

    @Test fun explicitQualityWins() {
        assertEquals("rtsp://admin:x@1.2.3.5:554/onvif1", Config.parse(json)[1].url(2))
    }

    @Test fun masksPassword() {
        assertEquals("fail ***", Config.parse(json)[0].mask("fail p%40ss%21w%20d"))
    }
}
