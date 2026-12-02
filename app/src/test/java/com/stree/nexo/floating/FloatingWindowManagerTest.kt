package com.stree.nexo.floating

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingWindowManagerTest {

    private val selfPkg = "com.stree.nexo"

    @Test
    fun rejectsBlankAndSelfPackages() {
        assertFalse(isKillablePackage("", selfPkg))
        assertFalse(isKillablePackage("   ", selfPkg))
        assertFalse(isKillablePackage(selfPkg, selfPkg))
        assertFalse(isKillablePackage(" $selfPkg ", selfPkg))
    }

    @Test
    fun rejectsCriticalSystemPackages() {
        assertFalse(isKillablePackage("android", selfPkg))
        assertFalse(isKillablePackage("com.android.systemui", selfPkg))
    }

    @Test
    fun allowsRegularThirdPartyAndUserFacingPackages() {
        assertTrue(isKillablePackage("com.whatsapp", selfPkg))
        assertTrue(isKillablePackage("com.android.chrome", selfPkg))
        assertTrue(isKillablePackage("org.mozilla.firefox", selfPkg))
    }
}
