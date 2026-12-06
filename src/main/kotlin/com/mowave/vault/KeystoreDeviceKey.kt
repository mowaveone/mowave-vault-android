package com.mowave.vault

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Device key in the Android Keystore: P-256, sign only, never exportable. Uses StrongBox when
 * the device has it and falls back to the TEE. Attestation "android_key" only when the Keystore
 * reports the key inside secure hardware (TEE or StrongBox); a key kept in software (emulator,
 * device without a hardware keystore) declares "software", which Live refuses.
 *
 * Live also needs the attestation checked on the server: get an [AttestationChallenge] from your
 * server first and pass it to [getOrCreate]; the key is created with the nonce as its
 * attestation challenge and [registration] sends the Keystore certificate chain.
 *
 * With [requireUserAuthentication] the key only signs after the end user unlocks it: with
 * `authValiditySeconds = 0` pass [initSignature] to BiometricPrompt.CryptoObject and finish
 * with [signWith]; with a validity window [sign] works for that many seconds after an unlock.
 */
class KeystoreDeviceKey internal constructor(
    /** Alias in the Android Keystore. */
    val alias: String,
    /** True when the key was created in StrongBox. Known only for keys created in this process. */
    val strongBox: Boolean?,
    private val security: KeySecurity,
    /** Id of the attestation challenge the key was created with, or null. */
    val attestationChallengeId: String? = null,
) : DeviceKey {
    /** True when the Keystore reports the key inside the TEE or StrongBox. */
    val hardwareBacked: Boolean = security.hardwareBacked

    override val attestation: String = security.attestation

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun privateKey(): PrivateKey =
        keyStore().getKey(alias, null) as? PrivateKey ?: throw VaultError("device_key_deleted", "This device key was deleted.")

    override fun publicKeySpki(): ByteArray {
        val cert = keyStore().getCertificate(alias) ?: throw VaultError("device_key_deleted", "This device key was deleted.")
        return cert.publicKey.encoded
    }

    /** Signature ready for BiometricPrompt.CryptoObject when every use needs authentication. */
    fun initSignature(): Signature = Signature.getInstance("SHA256withECDSA").apply { initSign(privateKey()) }

    /** Finishes a signature unlocked by BiometricPrompt and returns raw r || s. */
    fun signWith(signature: Signature, data: ByteArray): ByteArray {
        signature.update(data)
        // O Keystore devolve DER; a API recebe r || s.
        return EcdsaSignatures.derToRaw(signature.sign())
    }

    override fun sign(data: ByteArray): ByteArray = signWith(initSignature(), data)

    /** Keystore certificate chain, leaf first, when the key was created here with a challenge in hardware. */
    override fun attestationProof(): AttestationProof? {
        val challenge = attestationChallengeId ?: return null
        if (!hardwareBacked) return null
        val chain = keyStore().getCertificateChain(alias) ?: return null
        if (chain.size < 2) return null
        return AttestationProof(challenge, chain.map { Bytes.b64url(it.encoded) })
    }

    override fun delete() {
        keyStore().deleteEntry(alias)
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"

        @JvmStatic
        fun aliasFor(endUserId: String): String = "mowave-vault:$endUserId"

        @JvmStatic
        fun exists(endUserId: String): Boolean =
            KeyStore.getInstance(PROVIDER).apply { load(null) }.containsAlias(aliasFor(endUserId))

        /**
         * Loads the end user's key, or creates it on first use. Throws `device_key_mismatch` when
         * [requireUserAuthentication] is true and the existing key was created without it: delete
         * the key, create it again and register the device again.
         *
         * [attestationChallenge] is the nonce your server got for this end user; a new key is
         * created with it and [registration] carries the attestation. An existing key was attested
         * (or not) when it was created: with a challenge, it throws `device_key_exists`, so delete
         * it first when the device has to be registered again.
         */
        @JvmStatic
        @JvmOverloads
        fun getOrCreate(
            context: Context,
            endUserId: String,
            requireUserAuthentication: Boolean = false,
            authValiditySeconds: Int = 0,
            attestationChallenge: AttestationChallenge? = null,
        ): KeystoreDeviceKey {
            if (endUserId.isEmpty()) throw VaultError("missing_end_user", "endUserId is required.")
            val alias = aliasFor(endUserId)
            if (KeyStore.getInstance(PROVIDER).apply { load(null) }.containsAlias(alias)) {
                if (attestationChallenge != null) {
                    throw VaultError(
                        "device_key_exists",
                        "This end user already has a device key. Delete it before creating one with a new attestation challenge.",
                    )
                }
                val security = securityOf(alias)
                security.checkExisting(requireUserAuthentication)
                return KeystoreDeviceKey(alias, null, security)
            }
            val challengeBytes = attestationChallenge?.nonceBytes()
            val wantStrongBox = Build.VERSION.SDK_INT >= 28 &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            if (wantStrongBox) {
                try {
                    generate(alias, true, requireUserAuthentication, authValiditySeconds, challengeBytes)
                    return KeystoreDeviceKey(alias, true, securityOf(alias), attestationChallenge?.id)
                } catch (e: ProviderException) {
                    // StrongBoxUnavailableException (API 28) é uma ProviderException: cai para o TEE.
                }
            }
            generate(alias, false, requireUserAuthentication, authValiditySeconds, challengeBytes)
            return KeystoreDeviceKey(alias, false, securityOf(alias), attestationChallenge?.id)
        }

        /** Lê o KeyInfo real da chave guardada: onde ela vive e se pede autenticação. */
        private fun securityOf(alias: String): KeySecurity {
            val key = KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as? PrivateKey
                ?: throw VaultError("device_key_deleted", "This device key was deleted.")
            val info = KeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java)
            return KeySecurity.of(AndroidKeyFacts(info))
        }

        private fun generate(alias: String, strongBox: Boolean, auth: Boolean, validity: Int, challenge: ByteArray?) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
            // Nonce do servidor dentro da KeyDescription da folha; o servidor confere a cadeia.
            if (challenge != null) spec.setAttestationChallenge(challenge)
            if (strongBox && Build.VERSION.SDK_INT >= 28) spec.setIsStrongBoxBacked(true)
            if (auth) {
                spec.setUserAuthenticationRequired(true)
                if (Build.VERSION.SDK_INT >= 30) {
                    spec.setUserAuthenticationParameters(
                        validity,
                        KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                    )
                } else if (validity > 0) {
                    @Suppress("DEPRECATION")
                    spec.setUserAuthenticationValidityDurationSeconds(validity)
                }
            }
            val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
            g.initialize(spec.build())
            g.generateKeyPair()
        }
    }
}

/** O que o Keystore diz da chave. Interface para os testes passarem um KeyInfo falso. */
internal interface KeyFacts {
    /** KeyProperties.SECURITY_LEVEL_*, ou null antes do Android 12, que não tem. */
    val securityLevel: Int?
    val insideSecureHardware: Boolean
    val userAuthenticationRequired: Boolean
}

internal class AndroidKeyFacts(private val info: KeyInfo, private val sdkInt: Int = Build.VERSION.SDK_INT) : KeyFacts {
    override val securityLevel: Int?
        get() = if (sdkInt >= 31) info.securityLevel else null

    @Suppress("DEPRECATION")
    override val insideSecureHardware: Boolean
        get() = info.isInsideSecureHardware

    override val userAuthenticationRequired: Boolean
        get() = info.isUserAuthenticationRequired
}

/** Onde a chave vive, lido do KeyInfo, e o que isso vira na atestação declarada. */
internal class KeySecurity(val hardwareBacked: Boolean, val userAuthenticationRequired: Boolean) {
    /** "android_key" só com a chave em hardware; o resto se declara "software". */
    val attestation: String get() = if (hardwareBacked) "android_key" else "software"

    /**
     * Chave que já existe e foi criada sem autenticação não serve quando o app agora pede
     * biometria: devolver a antiga assinaria sem desbloqueio, e recriar trocaria a chave
     * registrada no servidor sem o app saber.
     */
    fun checkExisting(requireUserAuthentication: Boolean) {
        if (requireUserAuthentication && !userAuthenticationRequired) {
            throw VaultError(
                "device_key_mismatch",
                "This device key was created without user authentication. Delete it, create a new one and register the device again.",
            )
        }
    }

    companion object {
        private val SECURE_LEVELS = setOf(
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
            KeyProperties.SECURITY_LEVEL_STRONGBOX,
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE,
        )

        /** Do Android 12 em diante vale o nível de segurança; antes, isInsideSecureHardware. */
        fun of(facts: KeyFacts): KeySecurity {
            val level = facts.securityLevel
            val hardware = if (level != null) level in SECURE_LEVELS else facts.insideSecureHardware
            return KeySecurity(hardware, facts.userAuthenticationRequired)
        }
    }
}
