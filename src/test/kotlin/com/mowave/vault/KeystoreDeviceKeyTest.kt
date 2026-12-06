package com.mowave.vault

import android.security.keystore.KeyProperties
import com.mowave.vault.TestSupport.expectCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// A atestação declarada sai do KeyInfo real da chave, nunca fixa em android_key.
class KeystoreDeviceKeyTest {
    private class FakeKeyInfo(
        override val securityLevel: Int?,
        override val insideSecureHardware: Boolean = false,
        override val userAuthenticationRequired: Boolean = false,
    ) : KeyFacts

    private fun key(facts: KeyFacts) = KeystoreDeviceKey("mowave-vault:veu_1", null, KeySecurity.of(facts))

    @Test
    fun declaresAndroidKeyOnlyInsideSecureHardware() {
        for (level in listOf(
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
            KeyProperties.SECURITY_LEVEL_STRONGBOX,
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE,
        )) {
            val k = key(FakeKeyInfo(level))
            assertEquals("android_key", k.attestation)
            assertTrue(k.hardwareBacked)
        }
    }

    @Test
    fun keyInSoftwareDeclaresSoftware() {
        for (level in listOf(KeyProperties.SECURITY_LEVEL_SOFTWARE, KeyProperties.SECURITY_LEVEL_UNKNOWN, 99)) {
            // O nível do Android 12+ manda, mesmo que isInsideSecureHardware diga outra coisa.
            val k = key(FakeKeyInfo(level, insideSecureHardware = true))
            assertEquals("software", k.attestation)
            assertFalse(k.hardwareBacked)
        }
    }

    @Test
    fun beforeAndroid12UsesInsideSecureHardware() {
        assertEquals("android_key", key(FakeKeyInfo(null, insideSecureHardware = true)).attestation)
        assertEquals("software", key(FakeKeyInfo(null, insideSecureHardware = false)).attestation)
    }

    @Test
    fun existingKeyWithoutAuthenticationIsRefusedWhenAuthenticationIsAsked() {
        val noAuth = KeySecurity.of(FakeKeyInfo(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT))
        expectCode("device_key_mismatch") { noAuth.checkExisting(requireUserAuthentication = true) }
        noAuth.checkExisting(requireUserAuthentication = false)
        // Chave que já pede autenticação serve nos dois casos.
        val withAuth = KeySecurity.of(FakeKeyInfo(KeyProperties.SECURITY_LEVEL_STRONGBOX, userAuthenticationRequired = true))
        withAuth.checkExisting(requireUserAuthentication = true)
        withAuth.checkExisting(requireUserAuthentication = false)
    }
}
