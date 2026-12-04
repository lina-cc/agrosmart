package com.agrosmart.iot

import com.agrosmart.iot.security.SecurityManager
import org.junit.Assert.*
import org.junit.Test

class SecurityManagerTest {

    @Test
    fun pbkdf2PasswordHashing_verifiesCorrectAndRejectsWrongPassword() {
        val (hash, salt) = SecurityManager.hashPassword("AgroAdmin2026!")
        assertEquals(64, hash.length) // 32 bytes hex
        assertEquals(32, salt.length) // 16 bytes hex
        assertTrue(SecurityManager.verifyPassword("AgroAdmin2026!", hash, salt))
        assertFalse(SecurityManager.verifyPassword("WrongPass2026!", hash, salt))
    }

    @Test
    fun passwordPolicy_enforcesIso27400Complexity() {
        assertFalse(SecurityManager.validatePasswordPolicy("short1!").isValid)
        assertFalse(SecurityManager.validatePasswordPolicy("alllowercase1!").isValid)
        assertFalse(SecurityManager.validatePasswordPolicy("NoDigitsHere!").isValid)
        assertFalse(SecurityManager.validatePasswordPolicy("NoSymbol1234").isValid)
        assertTrue(SecurityManager.validatePasswordPolicy("AgroSmart2026!").isValid)
    }

    @Test
    fun httpsValidation_rejectsCleartextHttp() {
        assertTrue(SecurityManager.isSecureHttpsUrl("https://agrosmart.firebaseio.com/telemetry.json"))
        assertFalse(SecurityManager.isSecureHttpsUrl("http://agrosmart.example.com/telemetry"))
        assertFalse(SecurityManager.isSecureHttpsUrl("ftp://example.com"))
    }

    @Test
    fun maskIdentifier_pseudonymizesPersonalData() {
        assertEquals("o***r", SecurityManager.maskIdentifier("oscar"))
        assertEquals("c*****a", SecurityManager.maskIdentifier("catalina"))
        assertEquals("**", SecurityManager.maskIdentifier("ab"))
    }
}
