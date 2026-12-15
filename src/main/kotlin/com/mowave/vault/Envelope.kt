package com.mowave.vault

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What an envelope holds. The kind is part of the AAD, so an envelope of one kind never opens as another. */
enum class EnvelopeKind(val wire: String) {
    CARD("card"),
    CONTACT("contact"),
    CVV("cvv"),

    /** A profile item (contact, address, identity, traveler or loyalty), owned by the end user, the kind and the item id. */
    PROFILE("profile"),
    ;

    companion object {
        fun fromWire(wire: String): EnvelopeKind =
            entries.firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("unknown envelope kind")
    }
}

/**
 * The organization key, as GET /v1/vault/encryption-key returns it. The key is public: your
 * server reads it with the secret API key and hands it to the app.
 */
data class EncryptionKey(
    val kid: String,
    val alg: String,
    val p256PublicKey: String,
    val mlkem768PublicKey: String,
    val version: Int? = null,
    val environment: String? = null,
) {
    companion object {
        /** Parses the JSON body of GET /v1/vault/encryption-key. */
        @JvmStatic
        fun fromJson(json: String): EncryptionKey {
            val o = try {
                Json.parse(json).asObject()
            } catch (e: VaultError) {
                throw VaultError("invalid_encryption_key", "The encryption key is not valid JSON.")
            }
            return EncryptionKey(
                kid = o.str("kid") ?: throw VaultError("invalid_encryption_key", "The encryption key has no valid kid."),
                alg = o.str("alg") ?: "",
                p256PublicKey = o.str("p256_public_key") ?: "",
                mlkem768PublicKey = o.str("mlkem768_public_key") ?: "",
                version = o.long("version")?.toInt(),
                environment = o.str("environment"),
            )
        }
    }
}

/** Aleatório do envelope; só os testes passam isto, para conferir os vetores byte a byte. */
internal class SealRandomness(
    val ephPrivateD: ByteArray,
    val ephPublicPoint: ByteArray,
    val kemM: ByteArray,
    val dek: ByteArray,
    val wrapIv: ByteArray,
    val iv: ByteArray,
)

/**
 * Vault envelope, byte compatible with the server and the web SDK. Version 1 for contacts and
 * CVVs, version 2 for cards: same key wrap, the version goes into the content AAD.
 */
object Envelopes {
    const val VERSION = 1

    /** Card envelope version: the card carries the authorized device key hashes (`dkh`). */
    const val CARD_VERSION = 2
    const val ALG = "ECDH-P256+ML-KEM-768/HKDF-SHA256/A256GCM"
    const val MLKEM768_PUBLIC_BYTES = 1184
    private const val MAX_PLAINTEXT = 1024
    private val KID = Regex("^[\\x21-\\x7e]{1,128}$")
    private val secureRandom by lazy { SecureRandom() }

    /** Content AAD. The version is in it, so the envelope cannot be relabeled to another version. */
    @JvmStatic
    @JvmOverloads
    fun aad(kind: String, kid: String, binding: String, version: Int = VERSION): ByteArray =
        Bytes.utf8("mowave-vault/v$version|$ALG|$kind|$kid|$binding")

    @JvmStatic
    fun wrapAad(kid: String): ByteArray = Bytes.utf8("mowave-vault/v1/wrap|$ALG|$kid")

    @JvmStatic
    fun kekInfo(kid: String): ByteArray = Bytes.utf8("mowave-vault/v1/kek|$kid")

    /** Owner of a CVV envelope: the purchase and the attempt, so it cannot be replayed on another approval. */
    @JvmStatic
    fun cvvBinding(purchaseId: String, attempt: Int): String = "$purchaseId:$attempt"

    internal class CheckedKey(val kid: String, val p256: PublicKey, val mlkem: MLKEMPublicKeyParameters)

    internal fun checkKey(key: EncryptionKey): CheckedKey {
        if (key.alg != ALG) {
            throw VaultError("unsupported_envelope_algorithm", "This encryption key uses an algorithm this SDK does not know. Update the SDK.")
        }
        if (!KID.matches(key.kid)) throw VaultError("invalid_encryption_key", "The encryption key has no valid kid.")
        val mlkem: ByteArray
        val p256: PublicKey
        try {
            mlkem = Bytes.fromB64url(key.mlkem768PublicKey)
            p256 = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Bytes.fromB64url(key.p256PublicKey)))
            if (!isP256((p256 as? ECPublicKey)?.params)) throw IllegalArgumentException("not P-256")
        } catch (e: Exception) {
            throw VaultError("invalid_encryption_key", "The encryption key is not a P-256 and ML-KEM-768 public key.")
        }
        if (mlkem.size != MLKEM768_PUBLIC_BYTES) {
            throw VaultError("invalid_encryption_key", "The ML-KEM-768 public key must have 1184 bytes.")
        }
        val params = try {
            MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, mlkem)
        } catch (e: Exception) {
            throw VaultError("invalid_encryption_key", "The ML-KEM-768 public key is not valid.")
        }
        return CheckedKey(key.kid, p256, params)
    }

    /**
     * Curva, gerador, ordem e cofator iguais aos da P-256: outra curva de 256 bits não passa.
     * Vale pelo `equals` de `EllipticCurve` (corpo, a e b) e de `ECPoint`, que comparam valores
     * no SunEC, no BouncyCastle e no Conscrypt; provedor novo precisa passar no teste da brainpool.
     */
    internal fun isP256(params: ECParameterSpec?): Boolean {
        if (params == null) return false
        val p = p256Params()
        return params.curve == p.curve && params.generator == p.generator && params.order == p.order && params.cofactor == p.cofactor
    }

    internal fun p256Params(): ECParameterSpec {
        val p = AlgorithmParameters.getInstance("EC")
        p.init(ECGenParameterSpec("secp256r1"))
        return p.getParameterSpec(ECParameterSpec::class.java)
    }

    /** Ponto não comprimido 04 || x || y, 65 bytes. */
    internal fun point(pub: ECPublicKey): ByteArray {
        val out = ByteArray(65)
        out[0] = 4
        fixed32(pub.w.affineX).copyInto(out, 1)
        fixed32(pub.w.affineY).copyInto(out, 33)
        return out
    }

    internal fun fixed32(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    private fun ephemeral(rnd: SealRandomness?): Pair<PrivateKey, ByteArray> {
        if (rnd != null) {
            val priv = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, rnd.ephPrivateD), p256Params()))
            return priv to rnd.ephPublicPoint.copyOf()
        }
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val pair = g.generateKeyPair()
        return pair.private to point(pair.public as ECPublicKey)
    }

    internal fun ecdh(priv: PrivateKey, pub: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(pub, true)
        return ka.generateSecret()
    }

    internal fun gcm(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray, additional: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(additional)
        return c.doFinal(data)
    }

    /** KEK = HKDF-SHA256(ikm = z || ss, salt = SHA-256(epk || kem), info = "mowave-vault/v1/kek|kid"). */
    internal fun deriveKek(z: ByteArray, ss: ByteArray, epk: ByteArray, kemCt: ByteArray, kid: String): ByteArray {
        val ikm = Bytes.concat(z, ss)
        try {
            val salt = Bytes.sha256(Bytes.concat(epk, kemCt))
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(ikm, salt, kekInfo(kid)))
            val out = ByteArray(32)
            hkdf.generateBytes(out, 0, 32)
            return out
        } finally {
            Bytes.wipe(ikm)
        }
    }

    /**
     * Seals [plaintext] for the organization key and returns the envelope JSON the API expects in
     * `envelope` (cards, contacts) or `cvv` (approval). Only the MoWave executor can open it.
     * [version] 2 is for cards only.
     */
    @JvmStatic
    @JvmOverloads
    fun seal(key: EncryptionKey, kind: EnvelopeKind, binding: String, plaintext: ByteArray, version: Int = VERSION): String =
        seal(key, kind.wire, binding, plaintext, null, version)

    internal fun seal(
        key: EncryptionKey,
        kind: String,
        binding: String,
        plaintext: ByteArray,
        rnd: SealRandomness?,
        version: Int = VERSION,
    ): String {
        if (version != VERSION && !(version == CARD_VERSION && kind == EnvelopeKind.CARD.wire)) {
            throw VaultError("unsupported_envelope_version", "Version 2 envelopes are for cards only.")
        }
        if (plaintext.isEmpty() || plaintext.size > MAX_PLAINTEXT) {
            throw VaultError("invalid_plaintext", "Nothing to encrypt, or too much.")
        }
        if (binding.isEmpty() || binding.any { it == '\r' || it == '\n' || it == '|' }) {
            throw VaultError("invalid_binding", "Invalid envelope owner.")
        }
        val k = checkKey(key)
        var z: ByteArray? = null
        var ss: ByteArray? = null
        var kek: ByteArray? = null
        val dek = rnd?.dek?.copyOf() ?: ByteArray(32).also { secureRandom.nextBytes(it) }
        try {
            val (ephPriv, epk) = ephemeral(rnd)
            z = ecdh(ephPriv, k.p256)
            // O ML-KEM lê exatamente 32 bytes (m) do gerador; nos testes vem dos vetores.
            val kemRandom = if (rnd != null) FixedRandom(rnd.kemM) else secureRandom
            val kem = MLKEMGenerator(kemRandom).generateEncapsulated(k.mlkem)
            ss = kem.secret
            val kemCt = kem.encapsulation
            kek = deriveKek(z, ss, epk, kemCt, k.kid)
            val wrapIv = rnd?.wrapIv?.copyOf() ?: ByteArray(12).also { secureRandom.nextBytes(it) }
            val wk = Bytes.concat(wrapIv, gcm(Cipher.ENCRYPT_MODE, kek, wrapIv, dek, wrapAad(k.kid)))
            val iv = rnd?.iv?.copyOf() ?: ByteArray(12).also { secureRandom.nextBytes(it) }
            val ct = gcm(Cipher.ENCRYPT_MODE, dek, iv, plaintext, aad(kind, k.kid, binding, version))
            // Mesma ordem de campos do servidor.
            return Json.obj(
                "v" to version,
                "alg" to ALG,
                "kid" to k.kid,
                "epk" to Bytes.b64url(epk),
                "kem" to Bytes.b64url(kemCt),
                "wk" to Bytes.b64url(wk),
                "iv" to Bytes.b64url(iv),
                "ct" to Bytes.b64url(ct),
            )
        } catch (e: VaultError) {
            throw e
        } catch (e: java.security.GeneralSecurityException) {
            throw VaultError("encryption_failed", "Could not encrypt on this device.")
        } finally {
            Bytes.wipe(z, ss, kek, dek)
        }
    }
}

/** Entrega bytes fixos, na ordem, e falha se pedirem outro tamanho. Só para os vetores. */
internal class FixedRandom(vararg chunks: ByteArray) : SecureRandom() {
    private val queue = ArrayDeque(chunks.map { it.copyOf() })

    override fun nextBytes(bytes: ByteArray) {
        val next = queue.removeFirstOrNull()
        check(next != null && next.size == bytes.size) { "unexpected randomness request of ${bytes.size} bytes" }
        next.copyInto(bytes)
    }
}
