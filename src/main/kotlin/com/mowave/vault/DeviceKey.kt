package com.mowave.vault

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Nonce your server got from POST /v1/vault/end-users/{id}/devices/attestation-challenge:
 * `id` (vatc_...) and `nonce` (32 bytes in base64url). Single use, valid for 10 minutes.
 */
data class AttestationChallenge(val id: String, val nonce: String) {
    init {
        if (id.isEmpty()) throw VaultError("invalid_attestation_challenge", "The attestation challenge id is required.")
        val bytes = try {
            Bytes.fromB64url(nonce)
        } catch (e: Exception) {
            throw VaultError("invalid_attestation_challenge", "The attestation nonce must be base64url.")
        }
        if (bytes.size != 32) throw VaultError("invalid_attestation_challenge", "The attestation nonce has 32 bytes.")
    }

    fun nonceBytes(): ByteArray = Bytes.fromB64url(nonce)

    companion object {
        /** Reads the API response your server forwards (`id` and `nonce`). */
        @JvmStatic
        fun fromJson(text: String): AttestationChallenge {
            val m = Json.parse(text) as? Map<*, *> ?: throw VaultError("invalid_json", "Invalid JSON.")
            return AttestationChallenge(m["id"] as? String ?: "", m["nonce"] as? String ?: "")
        }
    }
}

/**
 * `attestation_proof` of the registration. Android sends the Keystore certificate chain of the
 * device key (DER in base64url, leaf first); the server checks it up to Google's root.
 */
data class AttestationProof(val challenge: String, val certificateChain: List<String>) {
    fun toJson(): String = Json.obj("challenge" to challenge, "certificate_chain" to certificateChain)

    override fun toString(): String = "AttestationProof(challenge=$challenge, certificates=${certificateChain.size})"
}

/** What POST /v1/vault/end-users/{id}/devices expects. Send it to your server, which calls the API. */
data class DeviceRegistration(
    val publicKey: String,
    val attestation: String,
    val proof: String,
    val name: String? = null,
    val attestationProof: AttestationProof? = null,
) {
    fun toJson(): String = Json.obj(
        "public_key" to publicKey, "attestation" to attestation, "proof" to proof, "name" to name,
        "attestation_proof" to attestationProof?.let { Json.Raw(it.toJson()) },
    )
}

/**
 * The end user's device key: ECDSA P-256 whose private part never leaves the key store.
 * [KeystoreDeviceKey] keeps it in the Android Keystore; [SoftwareDeviceKey] keeps it in memory
 * for tests and Sandbox.
 */
interface DeviceKey {
    /** "android_key" for the Keystore, "software" for keys kept in memory. */
    val attestation: String

    /** P-256 public key as X.509 SubjectPublicKeyInfo (DER). */
    fun publicKeySpki(): ByteArray

    /** ECDSA P-256 with SHA-256 over [data], as raw r || s (64 bytes), the form the API accepts. */
    fun sign(data: ByteArray): ByteArray

    /** Deletes the private key. Revoke the device in the API too. */
    fun delete()

    /** SPKI in base64url, the `public_key` of the registration. */
    fun publicKey(): String = Bytes.b64url(publicKeySpki())

    /**
     * Hardware attestation of this key, when it has one: the Keystore chain of a key created with
     * an [AttestationChallenge]. Null for software keys and for keys created without a challenge.
     */
    fun attestationProof(): AttestationProof? = null

    /** Registration payload for the end user, with the proof of possession and the attestation, if any. */
    fun registration(endUser: String, name: String? = null): DeviceRegistration {
        if (endUser.isEmpty()) throw VaultError("missing_end_user", "endUser is required.")
        val publicKey = publicKey()
        val proof = Bytes.b64url(sign(Bytes.utf8(Challenges.deviceProofText(endUser, publicKey))))
        return DeviceRegistration(publicKey, attestation, proof, name?.takeIf { it.isNotEmpty() }, attestationProof())
    }
}

/** Conversões de assinatura ECDSA P-256: o Keystore devolve DER, a API recebe r || s. */
object EcdsaSignatures {
    /** DER SEQUENCE { INTEGER r, INTEGER s } to raw r || s with 32 bytes each. */
    @JvmStatic
    fun derToRaw(der: ByteArray): ByteArray {
        fun bad(): Nothing = throw VaultError("invalid_signature", "The device returned a malformed signature.")
        var i = 0
        fun byte(): Int = if (i < der.size) der[i++].toInt() and 0xff else bad()
        fun length(): Int {
            val first = byte()
            if (first < 0x80) return first
            if (first != 0x81) bad()
            return byte().also { if (it < 0x80) bad() }
        }
        fun integer(): ByteArray {
            if (byte() != 0x02) bad()
            val len = length()
            if (len < 1 || len > 33 || i + len > der.size) bad()
            val v = der.copyOfRange(i, i + len)
            i += len
            if (v[0].toInt() and 0x80 != 0) bad()
            val n = BigInteger(1, v)
            if (n.signum() == 0 || n.bitLength() > 256) bad()
            return Envelopes.fixed32(n)
        }
        if (byte() != 0x30) bad()
        val total = length()
        if (i + total != der.size) bad()
        val r = integer()
        val s = integer()
        if (i != der.size) bad()
        return r + s
    }

    /** Raw r || s to DER, for verifiers that only take DER. */
    @JvmStatic
    fun rawToDer(raw: ByteArray): ByteArray {
        if (raw.size != 64) throw VaultError("invalid_signature", "A raw P-256 signature has 64 bytes.")
        fun int(part: ByteArray): ByteArray {
            val v = BigInteger(1, part).toByteArray()
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val body = int(raw.copyOfRange(0, 32)) + int(raw.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }
}

/**
 * P-256 key kept in memory through the platform JCA. Attestation "software": enough for
 * Sandbox and tests. Live needs [KeystoreDeviceKey].
 */
class SoftwareDeviceKey private constructor(private var pair: KeyPair?) : DeviceKey {
    override val attestation: String = "software"

    override fun publicKeySpki(): ByteArray = current().public.encoded

    override fun sign(data: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(current().private)
        s.update(data)
        return EcdsaSignatures.derToRaw(s.sign())
    }

    override fun delete() {
        pair = null
    }

    private fun current(): KeyPair = pair ?: throw VaultError("device_key_deleted", "This device key was deleted.")

    companion object {
        @JvmStatic
        fun generate(): SoftwareDeviceKey {
            val g = KeyPairGenerator.getInstance("EC")
            g.initialize(ECGenParameterSpec("secp256r1"))
            return SoftwareDeviceKey(g.generateKeyPair())
        }

        /** Only for tests and migrations: wraps an existing P-256 pair. */
        @JvmStatic
        fun fromKeyPair(pair: KeyPair): SoftwareDeviceKey = SoftwareDeviceKey(pair)
    }
}
