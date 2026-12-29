package com.finvault.mobile

import com.finvault.mobile.crypto.VaultCryptoEngine
import org.junit.Assert.*
import org.junit.Test

class VaultCryptoEngineTest {

    @Test
    fun roundTripEncryptDecryptAndZeroizeOnLock() {
        val engine = VaultCryptoEngine(defaultIterations = 100_000)
        val cfg = engine.createConfig("StrongPass#2026")
        assertTrue(engine.isUnlocked())
        assertEquals(VaultCryptoEngine.KDF_ALGO, cfg.kdfAlgorithm)

        val secret = "{\"fullName\":\"Aarav Verma\",\"mobileNumber\":\"9876543210\"}"
        val enc = engine.encrypt(secret)
        assertEquals(secret, engine.decrypt(enc.cipherB64, enc.ivB64))

        engine.lock()
        assertFalse(engine.isUnlocked())
        try {
            engine.decrypt(enc.cipherB64, enc.ivB64)
            fail("Expected VaultLockedException")
        } catch (_: VaultCryptoEngine.VaultLockedException) {
            // expected
        }

        assertFalse(engine.unlock("WrongPass#1", cfg))
        assertTrue(engine.unlock("StrongPass#2026", cfg))
        assertEquals(secret, engine.decrypt(enc.cipherB64, enc.ivB64))
    }

    @Test
    fun enforcesBruteForceLockoutAndRejectsKdfDowngrade() {
        val engine = VaultCryptoEngine(defaultIterations = 100_000)
        val cfg = engine.createConfig("StrongPass#2026")
        engine.lock()

        repeat(5) {
            assertFalse(engine.unlock("BadPass#99", cfg))
        }
        try {
            engine.unlock("StrongPass#2026", cfg)
            fail("Expected VaultRateLimitException after 5 failed attempts")
        } catch (_: VaultCryptoEngine.VaultRateLimitException) {
            // expected
        }

        val weak = cfg.copy(kdfIterations = 1000)
        try {
            engine.validateConfig(weak)
            fail("Expected IllegalArgumentException for weak KDF iterations")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun dedupHashMatchesDesktopCanonicalFormat() {
        val h1 = VaultCryptoEngine.computeTxnDedupHash("2026-12-16", "Swiggy", 640.00, "debit", "pdf")
        val h2 = VaultCryptoEngine.computeTxnDedupHash("2026-12-16", "SWIGGY", 640.0, "DEBIT", "PDF")
        assertEquals(h1, h2)
        assertEquals(64, h1.length)
    }
}
