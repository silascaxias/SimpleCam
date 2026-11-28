package com.silas.simplecam

import org.junit.Assert.assertEquals
import org.junit.Test

class RtspAuthTest {
    // Exemplo do RFC 2069
    @Test fun digestMatchesRfcVector() {
        val r = RtspAuth.digestResponse(
            "Mufasa", "testrealm@host.com", "Circle Of Life",
            "dcd98b7102dd2f0e8b11d0f600bfb0c093", "GET", "/dir/index.html",
        )
        assertEquals("670fd8c2df070c60b045671b8b24ff02", r)
    }
}
