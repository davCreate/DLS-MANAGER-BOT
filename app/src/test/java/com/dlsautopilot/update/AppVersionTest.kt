package com.dlsautopilot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    @Test fun parsesTags() {
        assertEquals(AppVersion(0, 2, 1), AppVersion.parse("v0.2.1"))
        assertEquals(AppVersion(1, 4, 0), AppVersion.parse("1.4"))
        assertEquals(AppVersion(0, 3, 0), AppVersion.parse("DLS Autopilot v0.3.0-beta"))
        assertNull(AppVersion.parse("latest"))
    }

    @Test fun comparesNumericallyNotLexically() {
        assertTrue(AppVersion.parse("v0.10.0")!! > AppVersion.parse("v0.9.9")!!)
        assertTrue(AppVersion.parse("v1.0.0")!! > AppVersion.parse("v0.99.99")!!)
        assertEquals(0, AppVersion.parse("v0.1")!!.compareTo(AppVersion.parse("0.1.0")!!))
    }

    @Test fun requiresHttpsUpdateUrls() {
        assertTrue(UpdateManager.isSecureUpdateUrl("https://api.github.com/repos/davCreate/DLS-MANAGER-BOT/releases/latest"))
        assertTrue(UpdateManager.isSecureUpdateUrl("https://objects.githubusercontent.com/some/asset.apk"))
        assertFalse(UpdateManager.isSecureUpdateUrl("https://evil.example.com/update.apk"))
        assertFalse(UpdateManager.isSecureUpdateUrl("http://api.github.com/repos/davCreate/DLS-MANAGER-BOT/releases/latest"))
        assertFalse(UpdateManager.isSecureUpdateUrl("file:///sdcard/update.apk"))
        assertTrue(UpdateManager.isValidRepoSlug("davCreate/DLS-MANAGER-BOT"))
        assertFalse(UpdateManager.isValidRepoSlug("davCreate/DLS-MANAGER-BOT?x=1"))
    }
}
