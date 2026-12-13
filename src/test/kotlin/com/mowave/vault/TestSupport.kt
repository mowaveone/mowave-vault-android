package com.mowave.vault

import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

// Vetores compartilhados e um "abrir" só de teste, com a privada da organização dos vetores.
object TestSupport {
    val dir: File = File(System.getProperty("mowave.vectors.dir") ?: "../vault-vectors")
    val vectorsText: String = File(dir, "vectors.json").readText()
    val V: Map<String, Any?> = Json.parse(vectorsText).asObject()
    val stringsBytes: ByteArray = File(dir, "strings.json").readBytes()
    val ORG = V.objOrNull("org_keys")!!
    val KEY_JSON: Map<String, Any?> = ORG.objOrNull("encryption_key_response")!!
    val KEY: EncryptionKey = EncryptionKey(
        kid = KEY_JSON.str("kid")!!,
        alg = KEY_JSON.str("alg")!!,
        p256PublicKey = KEY_JSON.str("p256_public_key")!!,
        mlkem768PublicKey = KEY_JSON.str("mlkem768_public_key")!!,
        version = KEY_JSON.long("version")?.toInt(),
        environment = KEY_JSON.str("environment"),
    )

    fun d(s: String): ByteArray = Bytes.fromB64url(s)

    /** Chave de aparelho dos testes e o hash dela no dkh do cartão. */
    val DEVICE: SoftwareDeviceKey = SoftwareDeviceKey.generate()
    val DKH: String = Bytes.b64url(Bytes.sha256(DEVICE.publicKeySpki()))

    @Suppress("UNCHECKED_CAST")
    fun list(key: String): List<Map<String, Any?>> = V[key] as List<Map<String, Any?>>

    fun kemPrivate(): MLKEMPrivateKeyParameters = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, d(ORG.str("mlkem768_seed")!!))

    private fun pointToKey(point: ByteArray): PublicKey {
        require(point.size == 65 && point[0].toInt() == 4)
        val w = ECPoint(BigInteger(1, point.copyOfRange(1, 33)), BigInteger(1, point.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(w, Envelopes.p256Params()))
    }

    /** Abre como o executor; qualquer falha vira o mesmo invalid_envelope. */
    fun openEnvelope(json: String, kind: String, binding: String): String {
        try {
            val e = Json.parse(json).asObject()
            // Como o executor: v2 só abre como cartão, e a versão do JSON entra no AAD.
            val v = e.long("v")?.toInt()
            require((v == 1 || (v == 2 && kind == "card")) && e.str("alg") == Envelopes.ALG)
            val kid = e.str("kid")!!
            val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(d(ORG.str("p256_private_pkcs8")!!)))
            val epk = d(e.str("epk")!!)
            val z = Envelopes.ecdh(priv, pointToKey(epk))
            val kem = d(e.str("kem")!!)
            require(kem.size == 1088)
            val ss = MLKEMExtractor(kemPrivate()).extractSecret(kem)
            val kek = Envelopes.deriveKek(z, ss, epk, kem, kid)
            val wk = d(e.str("wk")!!)
            require(wk.size == 60)
            val dek = Envelopes.gcm(Cipher.DECRYPT_MODE, kek, wk.copyOfRange(0, 12), wk.copyOfRange(12, wk.size), Envelopes.wrapAad(kid))
            val plain = Envelopes.gcm(Cipher.DECRYPT_MODE, dek, d(e.str("iv")!!), d(e.str("ct")!!), Envelopes.aad(kind, kid, binding, v!!))
            return String(plain, Charsets.UTF_8)
        } catch (t: Throwable) {
            throw IllegalStateException("invalid_envelope")
        }
    }

    fun publicFromSpki(spkiB64: String): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(d(spkiB64)))

    /** Confere ECDSA P-256 SHA-256; aceita r || s (64 bytes) ou DER. */
    fun verify(pub: PublicKey, message: String, sig: ByteArray): Boolean = try {
        val der = if (sig.size == 64) EcdsaSignatures.rawToDer(sig) else sig
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update(Bytes.utf8(message))
            verify(der)
        }
    } catch (e: Exception) {
        false
    }

    inline fun expectCode(code: String, block: () -> Unit): VaultError {
        try {
            block()
        } catch (e: VaultError) {
            org.junit.Assert.assertEquals(code, e.code)
            return e
        }
        throw AssertionError("expected VaultError $code")
    }
}
