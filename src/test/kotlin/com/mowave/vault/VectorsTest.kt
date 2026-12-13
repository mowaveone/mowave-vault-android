package com.mowave.vault

import com.mowave.vault.TestSupport.KEY
import com.mowave.vault.TestSupport.ORG
import com.mowave.vault.TestSupport.V
import com.mowave.vault.TestSupport.d
import com.mowave.vault.TestSupport.expectCode
import com.mowave.vault.TestSupport.list
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// O SDK Android contra os vetores do vault-core: mesmo envelope byte a byte, mesmo desafio, mesmas bandeiras.
class VectorsTest {
    private fun rnd(s: Map<String, Any?>): SealRandomness {
        val r = s.objOrNull("randomness")!!
        val i = s.objOrNull("intermediate")!!
        return SealRandomness(
            ephPrivateD = d(r.str("eph_private_d")!!),
            ephPublicPoint = d(i.str("eph_public_point")!!),
            kemM = d(r.str("kem_m")!!),
            dek = d(r.str("dek")!!),
            wrapIv = d(r.str("wrap_iv")!!),
            iv = d(r.str("iv")!!),
        )
    }

    @Test
    fun sealVectorsByteForByte() {
        val seals = list("seal")
        assertEquals(3, seals.size)
        for (s in seals) {
            val json = Envelopes.seal(KEY, s.str("kind")!!, s.str("binding")!!, Bytes.utf8(s.str("plaintext")!!), rnd(s))
            assertEquals(s.str("name"), s.str("envelope"), json)
        }
    }

    @Test
    fun sealIntermediatesMatch() {
        for (s in list("seal")) {
            val i = s.objOrNull("intermediate")!!
            val kid = s.str("kid")!!
            assertEquals(i.str("aad"), String(Envelopes.aad(s.str("kind")!!, kid, s.str("binding")!!), Charsets.UTF_8))
            val kek = Envelopes.deriveKek(
                d(i.str("ecdh_shared_secret")!!), d(i.str("kem_shared_secret")!!),
                d(i.str("eph_public_point")!!), d(i.str("kem_ciphertext")!!), kid,
            )
            assertEquals(i.str("kek"), Bytes.b64url(kek))
            assertEquals(i.str("hkdf_info"), String(Envelopes.kekInfo(kid), Charsets.UTF_8))
            assertEquals(i.str("hkdf_salt"), Bytes.b64url(Bytes.sha256(Bytes.concat(d(i.str("eph_public_point")!!), d(i.str("kem_ciphertext")!!)))))
            // ECDH do efêmero dos vetores com a pública da organização.
            val priv = java.security.KeyFactory.getInstance("EC").generatePrivate(
                java.security.spec.ECPrivateKeySpec(java.math.BigInteger(1, d(s.objOrNull("randomness")!!.str("eph_private_d")!!)), Envelopes.p256Params()),
            )
            val z = Envelopes.ecdh(priv, Envelopes.checkKey(KEY).p256)
            assertEquals(i.str("ecdh_shared_secret"), Bytes.b64url(z))
        }
    }

    @Test
    fun decapsulatesKemCiphertextAndKeygenFromSeed() {
        val priv = TestSupport.kemPrivate()
        assertArrayEquals(d(ORG.str("mlkem768_public")!!), priv.publicKey)
        assertEquals(KEY.mlkem768PublicKey, ORG.str("mlkem768_public"))
        for (s in list("seal")) {
            val i = s.objOrNull("intermediate")!!
            assertEquals(i.str("kem_shared_secret"), Bytes.b64url(MLKEMExtractor(priv).extractSecret(d(i.str("kem_ciphertext")!!))))
        }
    }

    @Test
    fun aadVectors() {
        for (a in list("aad")) {
            val kind = a.str("kind")!!
            val kid = a.str("kid")!!
            val got = when (kind) {
                "wrap" -> Envelopes.wrapAad(kid)
                "kek_info" -> Envelopes.kekInfo(kid)
                else -> Envelopes.aad(kind, kid, a.str("binding")!!)
            }
            assertEquals(a.str("aad"), String(got, Charsets.UTF_8))
        }
        assertEquals("vpur_vectors01:2", Envelopes.cvvBinding("vpur_vectors01", 2))
    }

    @Test
    fun randomSealsOpenAndDifferEveryTime() {
        val plain = Bytes.utf8("123")
        val a = Envelopes.seal(KEY, EnvelopeKind.CVV, "vpur_x:1", plain)
        val b = Envelopes.seal(KEY, EnvelopeKind.CVV, "vpur_x:1", plain)
        assertNotEquals(a, b)
        assertEquals("123", TestSupport.openEnvelope(a, "cvv", "vpur_x:1"))
        assertOpenFails(a, "cvv", "vpur_x:2")
        assertOpenFails(a, "card", "vpur_x:1")
    }

    @Test
    fun refusesWrongKeys() {
        val plain = Bytes.utf8("1")
        expectCode("unsupported_envelope_algorithm") { Envelopes.seal(KEY.copy(alg = "RSA"), EnvelopeKind.CVV, "a:1", plain) }
        expectCode("invalid_encryption_key") { Envelopes.seal(KEY.copy(mlkem768PublicKey = KEY.mlkem768PublicKey.take(100)), EnvelopeKind.CVV, "a:1", plain) }
        expectCode("invalid_encryption_key") { Envelopes.seal(KEY.copy(p256PublicKey = "AAAA"), EnvelopeKind.CVV, "a:1", plain) }
        expectCode("invalid_encryption_key") { Envelopes.seal(KEY.copy(kid = "bad kid"), EnvelopeKind.CVV, "a:1", plain) }
        expectCode("invalid_binding") { Envelopes.seal(KEY, EnvelopeKind.CVV, "a|1", plain) }
        expectCode("invalid_plaintext") { Envelopes.seal(KEY, EnvelopeKind.CVV, "a:1", ByteArray(0)) }
        expectCode("invalid_plaintext") { Envelopes.seal(KEY, EnvelopeKind.CVV, "a:1", ByteArray(1025)) }
    }

    @Test
    fun refusesAnotherCurveOf256Bits() {
        // brainpoolP256r1 tem 256 bits como a P-256; com o BouncyCastle na frente o KeyFactory "EC"
        // lê a SPKI (como no Android), e a chave tem que parar na conferência, não no ECDH.
        val bc = org.bouncycastle.jce.provider.BouncyCastleProvider()
        java.security.Security.insertProviderAt(bc, 1)
        try {
            val g = java.security.KeyPairGenerator.getInstance("EC", bc)
            g.initialize(java.security.spec.ECGenParameterSpec("brainpoolP256r1"))
            val spki = Bytes.b64url(g.generateKeyPair().public.encoded)
            expectCode("invalid_encryption_key") { Envelopes.seal(KEY.copy(p256PublicKey = spki), EnvelopeKind.CVV, "a:1", Bytes.utf8("1")) }
            // A P-256 de verdade continua passando com o mesmo provedor.
            Envelopes.seal(KEY, EnvelopeKind.CVV, "a:1", Bytes.utf8("1"))
        } finally {
            java.security.Security.removeProvider(bc.name)
        }
    }

    @Test
    fun parsesEncryptionKeyResponse() {
        val k = EncryptionKey.fromJson(Json.obj(*TestSupport.KEY_JSON.map { (k, v) -> k to v }.toTypedArray()))
        assertEquals(KEY, k)
        expectCode("invalid_encryption_key") { EncryptionKey.fromJson("not json") }
    }

    private val cardV2: Map<String, Any?> get() = V.objOrNull("card_v2")!!

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.objs(key: String): List<Map<String, Any?>> = this[key] as List<Map<String, Any?>>

    @Test
    fun cardV2VersionAndLimit() {
        assertEquals(cardV2.long("version")!!.toInt(), Envelopes.CARD_VERSION)
        assertEquals(cardV2.long("max_device_keys")!!.toInt(), DeviceKeys.MAX)
    }

    @Test
    fun cardV2DeviceKeyHashes() {
        val keys = cardV2.objs("device_keys")
        assertEquals(2, keys.size)
        for (k in keys) {
            assertEquals(k.str("key_hash"), DeviceKeys.hash(k.str("public_spki")!!))
            assertEquals(k.str("key_hash"), DeviceKeys.hash(d(k.str("public_spki")!!)))
        }
    }

    @Test
    fun cardV2PayloadsByteForByte() {
        val payloads = cardV2.objs("payloads")
        assertEquals(2, payloads.size)
        for (p in payloads) {
            val input = p.objOrNull("input")!!
            @Suppress("UNCHECKED_CAST")
            val spkis = (input["device_public_keys"] as List<String>).map { d(it) }
            val card = CardInput(input.str("number")!!, input.long("exp_month")!!.toInt(), input.long("exp_year")!!.toInt(), input.str("name"))
            assertEquals(p.str("plaintext"), Cards.plaintext(card, DeviceKeys.hashes(spkis)))
        }
    }

    @Test
    fun cardV2RefusesZeroOrTooManyKeys() {
        expectCode("device_key_required") { DeviceKeys.hashes(emptyList()) }
        val six = (1..6).map { SoftwareDeviceKey.generate().publicKeySpki() }
        expectCode("too_many_device_keys") { DeviceKeys.hashes(six) }
        // Repetidas não contam: cinco distintas mais uma repetida cabem.
        assertEquals(5, DeviceKeys.hashes(six.take(5) + six[0]).size)
        expectCode("invalid_device_key") { DeviceKeys.hash(d(KEY.p256PublicKey).copyOf(60)) }
        expectCode("invalid_device_key") { DeviceKeys.hash("not base64url!") }
    }

    @Test
    fun cardV2Aad() {
        val a = cardV2.objOrNull("aad")!!
        assertEquals(a.str("aad"), String(Envelopes.aad(a.str("kind")!!, a.str("kid")!!, a.str("binding")!!, 2), Charsets.UTF_8))
    }

    @Test
    fun cardV2SealByteForByte() {
        val s = cardV2.objOrNull("seal")!!
        val i = s.objOrNull("intermediate")!!
        val kid = s.str("kid")!!
        assertEquals(i.str("aad"), String(Envelopes.aad(s.str("kind")!!, kid, s.str("binding")!!, 2), Charsets.UTF_8))
        val json = Envelopes.seal(KEY, s.str("kind")!!, s.str("binding")!!, Bytes.utf8(s.str("plaintext")!!), rnd(s), 2)
        assertEquals(s.str("envelope"), json)
        val e = Json.parse(json).asObject()
        assertEquals(i.str("ct"), e.str("ct"))
        assertEquals(i.str("wk"), e.str("wk"))
        assertEquals(i.str("kem_shared_secret"), Bytes.b64url(MLKEMExtractor(TestSupport.kemPrivate()).extractSecret(d(i.str("kem_ciphertext")!!))))
    }

    @Test
    fun sealsVersion2OnlyForCards() {
        val plain = Bytes.utf8("1")
        expectCode("unsupported_envelope_version") { Envelopes.seal(KEY, EnvelopeKind.CONTACT, "veu_1", plain, 2) }
        expectCode("unsupported_envelope_version") { Envelopes.seal(KEY, EnvelopeKind.CVV, "a:1", plain, 2) }
        expectCode("unsupported_envelope_version") { Envelopes.seal(KEY, EnvelopeKind.CARD, "veu_1", plain, 3) }
    }

    @Test
    fun cardV2OpenVectors() {
        val opens = cardV2.objs("open")
        assertEquals(4, opens.size)
        for (o in opens) {
            val plaintext = o.str("plaintext")
            if (plaintext != null) {
                assertEquals(o.str("name"), plaintext, TestSupport.openEnvelope(o.str("envelope")!!, o.str("kind")!!, o.str("binding")!!))
            } else {
                assertOpenFails(o.str("envelope")!!, o.str("kind")!!, o.str("binding")!!, o.str("error")!!)
            }
        }
    }

    private fun assertOpenFails(json: String, kind: String, binding: String, error: String = "invalid_envelope") {
        try {
            TestSupport.openEnvelope(json, kind, binding)
        } catch (e: IllegalStateException) {
            assertEquals(error, e.message)
            return
        }
        throw AssertionError("envelope opened")
    }

    @Test
    fun openVectors() {
        val opens = list("open")
        assertEquals(10, opens.size)
        for (o in opens) {
            val plaintext = o.str("plaintext")
            if (plaintext != null) {
                assertEquals(o.str("name"), plaintext, TestSupport.openEnvelope(o.str("envelope")!!, o.str("kind")!!, o.str("binding")!!))
            } else {
                assertOpenFails(o.str("envelope")!!, o.str("kind")!!, o.str("binding")!!, o.str("error")!!)
            }
        }
    }

    @Test
    fun payloadVectors() {
        for (p in list("payloads")) {
            val input = p.objOrNull("input")!!
            when (p.str("kind")) {
                "card" -> assertEquals(
                    p.str("plaintext"),
                    Cards.plaintext(CardInput(input.str("number")!!, input.long("exp_month")!!.toInt(), input.long("exp_year")!!.toInt(), input.str("name"))),
                )
                "contact" -> assertEquals(
                    p.str("plaintext"),
                    Vault.contactPlaintext(
                        ContactInput(
                            name = input.str("name"), email = input.str("email"), phone = input.str("phone"),
                            addressLine1 = input.str("address_line1"), city = input.str("city"), state = input.str("state"),
                            postalCode = input.str("postal_code"), country = input.str("country"),
                            documentType = input.str("document_type"), documentNumber = input.str("document_number"),
                            birthDate = input.str("birth_date"), documentCountry = input.str("document_country"),
                            documentExpiry = input.str("document_expiry"), gender = input.str("gender"),
                        ),
                    ),
                )
                "cvv" -> assertEquals(p.str("plaintext"), input.str("cvv"))
                else -> throw AssertionError("unknown payload kind")
            }
        }
    }

    @Test
    fun challengeVectors() {
        val cs = list("challenges")
        assertTrue(cs.isNotEmpty())
        for (c in cs) {
            @Suppress("UNCHECKED_CAST")
            val items = (c["item_list"] as List<Map<String, Any?>>).map {
                PurchaseItem(it.str("name")!!, it.long("quantity")!!, it.long("unit_amount_minor")!!, it.str("url"))
            }
            assertEquals(c.str("items_hash"), Challenges.itemsHash(items))
            val f = c.objOrNull("fields")!!
            val parsed = Challenges.parse(c.str("text")!!)
            val expected = ApprovalChallenge(
                purchase = f.str("purchase")!!, attempt = f.long("attempt")!!.toInt(), endUser = f.str("end_user")!!,
                card = f.str("card")!!, store = f.str("store")!!, amount = f.long("amount")!!, currency = f.str("currency")!!,
                items = c.str("items_hash")!!, nonce = f.str("nonce")!!, expiresAt = f.long("expires_at")!!,
                // Vetor à vista não traz installments: vale 1.
                installments = f.long("installments")?.toInt() ?: 1,
                // A5: linhas opcionais, ausentes no vetor quando não existem.
                category = f.str("category"),
                recurring = f.objOrNull("recurring")?.let {
                    Recurring(it.long("amount_minor")!!, it.str("interval")!!, it.long("interval_count")!!.toInt())
                },
            )
            assertEquals(expected, parsed)
            assertEquals(c.str("text"), Challenges.encode(parsed))
        }
    }

    @Test
    fun restrictedAndSubscriptionVectorsKeepTheJavaOrder() {
        val texts = list("challenges").map { it.str("text")!! }
        val gift = Challenges.parse(texts.first { it.contains("\ncategory:gift_cards\n") })
        assertEquals("gift_cards", gift.category)
        assertEquals(null, gift.recurring)
        val monthly = Challenges.parse(texts.first { it.contains("purchase:vpur_vectors05\n") })
        assertEquals(Recurring(999, "month", 1), monthly.recurring)
        assertEquals(null, monthly.category)
        val both = Challenges.parse(texts.first { it.contains("\ncategory:game_currency\nrecurring_amount:499\n") })
        assertEquals(Recurring(499, "week", 2), both.recurring)
        // Sem as linhas novas o texto é o de antes: os cinco primeiros vetores não mudam.
        for (t in texts.take(5)) {
            assertFalse(t.contains("\ncategory:") || t.contains("\nrecurring_"))
        }
    }

    @Test
    fun invalidChallengeVectors() {
        val bad = list("invalid_challenges")
        assertEquals(27, bad.size)
        for (c in bad) {
            try {
                Challenges.parse(c.str("text")!!)
                throw AssertionError("accepted ${c.str("name")}")
            } catch (e: VaultError) {
                assertEquals(c.str("name"), "invalid_challenge", e.code)
            }
        }
    }

    @Test
    fun deviceVectors() {
        val dev = V.objOrNull("device")!!
        assertEquals(dev.str("proof_text"), Challenges.deviceProofText(dev.str("end_user")!!, dev.str("public_spki")!!))
        val pub = TestSupport.publicFromSpki(dev.str("public_spki")!!)
        @Suppress("UNCHECKED_CAST")
        val sigs = dev["signatures"] as List<Map<String, Any?>>
        assertEquals(3, sigs.size)
        for (s in sigs) {
            val valid = s.bool("valid")!!
            val raw = d(s.str("signature_raw")!!)
            val der = d(s.str("signature_der")!!)
            assertEquals(valid, TestSupport.verify(pub, s.str("message")!!, raw))
            assertEquals(valid, TestSupport.verify(pub, s.str("message")!!, der))
            // DER do vetor convertido para cru dá o mesmo r || s, e volta ao mesmo DER.
            assertArrayEquals(raw, EcdsaSignatures.derToRaw(der))
            assertArrayEquals(der, EcdsaSignatures.rawToDer(raw))
        }
    }

    @Test
    fun deviceVectorKeySignsVerifiableProof() {
        val dev = V.objOrNull("device")!!
        val kf = java.security.KeyFactory.getInstance("EC")
        val pair = java.security.KeyPair(
            TestSupport.publicFromSpki(dev.str("public_spki")!!),
            kf.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(d(dev.str("private_pkcs8")!!))),
        )
        val key = SoftwareDeviceKey.fromKeyPair(pair)
        assertEquals(dev.str("public_spki"), key.publicKey())
        val reg = key.registration(dev.str("end_user")!!)
        assertTrue(TestSupport.verify(pair.public, dev.str("proof_text")!!, d(reg.proof)))
    }

    @Test
    fun cardVectors() {
        val cards = list("cards")
        assertTrue(cards.size >= 30)
        for (c in cards) {
            val number = c.str("number")!!
            assertEquals(number, c.str("brand"), Cards.brand(number).wire)
            assertEquals(number, c.bool("luhn"), Cards.luhn(number))
            val brand = CardBrand.entries.first { it.wire == c.str("brand") }
            assertEquals(number, c.long("cvv_length")!!.toInt(), Cards.cvvLength(brand))
        }
    }

    @Test
    fun currencyVectors() {
        val cur = V.objOrNull("currencies")!!
        assertTrue(cur.size >= 20)
        for ((code, digits) in cur) assertEquals(code, (digits as Long).toInt(), Currencies.currencyDigits(code))
        assertEquals(2, Currencies.currencyDigits("XYZ"))
    }
}
