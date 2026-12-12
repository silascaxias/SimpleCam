package com.silas.simplecam

import kotlin.test.Test
import kotlin.test.assertEquals

class SupervisorTest {
    @Test fun firstScanTakesFoundUpToMax() {
        assertEquals(listOf("10.0.0.5", "10.0.0.9"), CameraSupervisor.merge(emptyList(), listOf("10.0.0.5", "10.0.0.9", "10.0.0.20")))
    }

    @Test fun cameraBackWithNewIpKeepsItsPosition() {
        // a camera 1 voltou da queda de energia com outro IP; a 2 continua igual
        assertEquals(listOf("10.0.0.33", "10.0.0.9"), CameraSupervisor.merge(listOf("10.0.0.5", "10.0.0.9"), listOf("10.0.0.9", "10.0.0.33")))
    }

    @Test fun missingCameraWithoutReplacementStays() {
        // camera 2 ainda reiniciando: continua na lista (tentando) em vez de sumir da tela
        assertEquals(listOf("10.0.0.5", "10.0.0.9"), CameraSupervisor.merge(listOf("10.0.0.5", "10.0.0.9"), listOf("10.0.0.5")))
    }

    @Test fun singleCameraMovesToNewIp() {
        assertEquals(listOf("192.168.1.40"), CameraSupervisor.merge(listOf("192.168.1.12"), listOf("192.168.1.40"), max = 2).take(1))
    }

    @Test fun savesEachCameraWithItsPassword() {
        val json = Config.toJson(listOf(CameraFound("1.2.3.4", "admin", "a"), CameraFound("1.2.3.5", "admin", "b")), Options())
        assertEquals(listOf("a", "b"), Config.parse(json).map { it.password })
    }
}
