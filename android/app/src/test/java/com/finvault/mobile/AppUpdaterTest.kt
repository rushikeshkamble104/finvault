package com.finvault.mobile

import com.finvault.mobile.update.AppUpdater
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun semverComparisonWorks() {
        assertEquals(1, AppUpdater.compareSemver("v1.0.1", "1.0.0"))
        assertEquals(0, AppUpdater.compareSemver("v1.0.0", "1.0.0"))
        assertEquals(-1, AppUpdater.compareSemver("1.0.0", "1.2.0"))
    }

    @Test
    fun hostAllowlistRejectsUntrustedHostsAndHttp() {
        assertTrue(AppUpdater.isAllowedHttpsUrl("https://api.github.com/repos/rushikeshkamble104/finvault/releases/latest"))
        assertTrue(AppUpdater.isAllowedHttpsUrl("https://objects.githubusercontent.com/abc"))
        assertFalse(AppUpdater.isAllowedHttpsUrl("http://api.github.com/repos/x/y"))
        assertFalse(AppUpdater.isAllowedHttpsUrl("https://evil.example/finvault.apk"))
        assertTrue(AppUpdater.isApiHost("https://api.github.com/repos/x/y"))
        assertFalse(AppUpdater.isApiHost("https://objects.githubusercontent.com/abc"))
    }

    @Test
    fun selectsFinVaultApkAndParsesChecksums() {
        val arr = JSONArray()
            .put(JSONObject().put("name", "app-debug.apk"))
            .put(JSONObject().put("name", "finvault.apk"))
            .put(JSONObject().put("name", "FinVault-1.0.0.dmg"))
        val picked = AppUpdater.selectApkAsset(arr)
        assertNotNull(picked)
        assertEquals("finvault.apk", picked?.getString("name"))

        val fakeHash = "a".repeat(64)
        assertEquals(fakeHash, AppUpdater.normalizeSha256("sha256:$fakeHash"))
        assertEquals(fakeHash, AppUpdater.parseChecksumForFile("$fakeHash  *finvault.apk\n", "finvault.apk"))
    }
}
