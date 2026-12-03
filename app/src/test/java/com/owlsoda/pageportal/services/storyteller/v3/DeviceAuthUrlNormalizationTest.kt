package com.owlsoda.pageportal.services.storyteller.v3

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceAuthUrlNormalizationTest {

    @Test
    fun `rewrites Docker 0-0-0-0, localhost, relative, and internal host verification URLs onto user server URL`() {
        val userUrl = "https://storyteller.example.com"

        assertEquals(
            "https://storyteller.example.com/v3/device/start?code=ABCD-1234",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "http://0.0.0.0:8001/v3/device/start?code=ABCD-1234",
                userUrl
            )
        )
        assertEquals(
            "https://storyteller.example.com/v3/device/start?code=WXYZ",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "http://localhost:8001/v3/device/start?code=WXYZ",
                userUrl
            )
        )
        assertEquals(
            "https://storyteller.example.com/v3/device/start?code=REL",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "/v3/device/start?code=REL",
                userUrl
            )
        )
        assertEquals(
            "https://storyteller.example.com/v3/device/start?code=INT",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "http://storyteller:8001/v3/device/start?code=INT",
                userUrl
            )
        )
        // Preserves custom LAN IP + port when user entered a LAN IP
        assertEquals(
            "http://192.168.1.50:8001/v3/device/start?code=LAN",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "http://0.0.0.0:8001/v3/device/start?code=LAN",
                "http://192.168.1.50:8001"
            )
        )
        // Preserves valid external public URL when already configured
        assertEquals(
            "https://auth.example.com/v3/device/start?code=PUB",
            StorytellerDeviceAuthManager.normalizeVerificationUrl(
                "https://auth.example.com/v3/device/start?code=PUB",
                userUrl
            )
        )
    }
}
