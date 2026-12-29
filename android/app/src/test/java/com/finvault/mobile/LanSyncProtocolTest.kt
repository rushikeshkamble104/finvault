package com.finvault.mobile

import com.finvault.mobile.sync.LanSyncClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class LanSyncProtocolTest {

    @Test
    fun pbkdf2AndAesGcmRoundTripMatchesServerProtocol() {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val key = LanSyncClient.derivePairKey("482913", salt, 100_000)
        assertEquals(32, key.size)

        val payload = """{"deviceName":"Samsung S25 Ultra","platform":"ANDROID"}"""
        val (ivB64, ctB64) = LanSyncClient.aesGcmEncrypt(key, payload)
        assertTrue(ivB64.isNotBlank() && ctB64.isNotBlank())

        val recovered = LanSyncClient.aesGcmDecrypt(key, ivB64, ctB64)
        assertEquals(payload, recovered)
    }

    @Test(expected = Exception::class)
    fun wrongPairingCodeCannotDecryptPayload() {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val goodKey = LanSyncClient.derivePairKey("111222", salt, 100_000)
        val badKey = LanSyncClient.derivePairKey("999888", salt, 100_000)
        val (ivB64, ctB64) = LanSyncClient.aesGcmEncrypt(goodKey, "secret")
        LanSyncClient.aesGcmDecrypt(badKey, ivB64, ctB64)
    }
}
