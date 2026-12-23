package com.iqscanner.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Scanner names in ISHTAR's words: the same rules as the PC (scanner/devices.py). */
class LabelTest {
    @Test
    fun namesAreThreeDScannerWordsOnly() {
        val cases = mapOf(
            "webcamproduct" to "ISHTAR 3D Scanner",
            "4K AI Camera" to "ISHTAR 4K 3D Scanner",
            "AI Webcam" to "ISHTAR 3D Scanner",
            "HD AI-Powered Webcam" to "ISHTAR HD 3D Scanner",
            "AI Smart Camera" to "ISHTAR 3D Scanner",
            "A.I. 4K Camera" to "ISHTAR 4K 3D Scanner",
            "4K Ultra HD Camera (AI)" to "ISHTAR 4K 3D Scanner",
            "Aiptek Camera" to "ISHTAR 3D Scanner",
            "AIDA Imaging" to "ISHTAR 3D Scanner",
            "USB 2.0 Camera" to "ISHTAR 3D Scanner",
            "Logitech BRIO" to "ISHTAR 3D Scanner",
            "HD Pro Webcam C920" to "ISHTAR HD 3D Scanner",
            "Full HD 1080P Webcam" to "ISHTAR Full HD 3D Scanner",
            "2K QHD cam" to "ISHTAR 2K 3D Scanner",
            "HDMI Capture Device" to "ISHTAR 3D Scanner",
            "UHD Model X" to "ISHTAR 4K 3D Scanner",
            "ISHTAR (simulated)" to "ISHTAR 3D Scanner",
            "" to "ISHTAR 3D Scanner")
        val banned = listOf("cam", "web", "ai", "a.i.", "model", "product", "imag", "photo", "captur", "usb")
        for ((name, want) in cases) {
            val got = ScannerId.scannerLabel(name)
            assertEquals(name, want, got)
            assertEquals(name, want, ScannerId.scannerLabel(got))      // the PC labels it again: the same
            for (w in got.split(" ")) for (b in banned) assertFalse(got, w.lowercase().contains(b))
        }
    }

    @Test
    fun aSavedLockIsDescribedInTodaysWords() {
        val id = ScannerId("0c45", "6366", "SN1", "4K AI Scanner")
        assertEquals("ISHTAR 4K 3D Scanner · 0C45:6366 · S/N SN1", id.describe())
        assertEquals("ISHTAR 3D Scanner · 1BCF:2C99", ScannerId("1bcf", "2c99", "", "webcamproduct").describe())
    }
}
