package com.mowave.vault

import com.mowave.vault.TestSupport.DEVICE
import com.mowave.vault.TestSupport.DKH
import com.mowave.vault.TestSupport.KEY
import com.mowave.vault.TestSupport.d
import com.mowave.vault.TestSupport.expectCode
import com.mowave.vault.TestSupport.openEnvelope
import com.mowave.vault.TestSupport.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

// Cadastro e aprovação de ponta a ponta no SDK, abrindo o que saiu com a privada dos vetores.
class VaultTest {
    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private val card = CardInput("4000 0000 0000 0010", 12, 2030, "Ana Souza")

    private fun openFails(json: String, kind: String, binding: String) {
        try {
            openEnvelope(json, kind, binding)
            fail("envelope opened")
        } catch (e: IllegalStateException) {
            assertEquals("invalid_envelope", e.message)
        }
    }

    @Test
    fun encryptsCardWithConsentVersionAndTime() {
        val at = Instant.parse("2026-12-04T11:59:00Z")
        val e = Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, consentAcceptedAt = at, nickname = "Work", now = now)
        assertEquals(Consent(VaultStrings.CONSENT_VERSION, "2026-12-04T11:59:00.000Z"), e.consent)
        assertTrue(e.consent.accepted)
        assertEquals("Work", e.nickname)
        val body = e.toJson()
        assertFalse(body.contains("4000000000000010"))
        val parsed = Json.parse(body).asObject()
        assertEquals("veu_1", parsed.str("end_user"))
        assertEquals(e.envelope, parsed.str("envelope"))
        assertEquals(mapOf("accepted" to true, "version" to "2026-12-04", "accepted_at" to "2026-12-04T11:59:00.000Z"), parsed["consent"])
        assertEquals(KEY.kid, Json.parse(e.envelope).asObject().str("kid"))
        assertEquals("""{"number":"4000000000000010","exp_month":12,"exp_year":2030,"name":"Ana Souza","dkh":["$DKH"]}""", openEnvelope(e.envelope, "card", "veu_1"))
        // O envelope de um usuário final não abre como de outro.
        openFails(e.envelope, "card", "veu_2")
        assertFalse(card.toString().contains("4000"))
    }

    @Test
    fun cardListsThisDeviceFirstThenOtherKeysWithoutRepeats() {
        val other = SoftwareDeviceKey.generate()
        val otherHash = Bytes.b64url(Bytes.sha256(other.publicKeySpki()))
        val e = Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, otherDeviceKeys = listOf(other.publicKey(), DEVICE.publicKey(), other.publicKey()), now = now)
        assertEquals(2L, Json.parse(e.envelope).asObject().long("v"))
        val plain = Json.parse(openEnvelope(e.envelope, "card", "veu_1")).asObject()
        assertEquals(listOf(DKH, otherHash), plain["dkh"])
        // O cartão v2 não abre como contato.
        openFails(e.envelope, "contact", "veu_1")
    }

    @Test
    fun cardRefusesMoreThanFiveDeviceKeysOrABadKey() {
        val others = (1..5).map { SoftwareDeviceKey.generate().publicKey() }
        expectCode("too_many_device_keys") {
            Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, otherDeviceKeys = others, now = now)
        }
        Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, otherDeviceKeys = others.take(4), now = now)
        expectCode("invalid_device_key") {
            Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, otherDeviceKeys = listOf("AAAA"), now = now)
        }
        expectCode("invalid_device_key") {
            Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, otherDeviceKeys = listOf("@@"), now = now)
        }
    }

    @Test
    fun encryptsNothingWithoutConsent() {
        expectCode("consent_required") { Vault.encryptCard(KEY, "veu_1", card, consentAccepted = false, device = DEVICE) }
        expectCode("missing_end_user") { Vault.encryptCard(KEY, "", card, consentAccepted = true, device = DEVICE, now = now) }
    }

    @Test
    fun validatesBeforeEncryptingWithoutEchoingTheNumber() {
        val cases = listOf(
            CardInput("4000000000000011", 12, 2030) to "invalid_card_number",
            CardInput("1234567812345670", 12, 2030) to "card_not_supported",
            CardInput("4000000000000010", 13, 2030) to "invalid_expiry",
            CardInput("4000000000000010", 12, 2101) to "invalid_expiry",
            CardInput("4000000000000010", 11, 2026) to "card_expired",
            CardInput("4000000000000010", 12, 2030, " ") to "invalid_name",
            CardInput("4000000000000010", 12, 2030, "a".repeat(65)) to "invalid_name",
            CardInput("4000000000000010", 12, 2030, "Ana\u0007") to "invalid_name",
        )
        for ((c, code) in cases) {
            val err = expectCode(code) { Vault.encryptCard(KEY, "veu_1", c, consentAccepted = true, device = DEVICE, now = now) }
            assertFalse(Regex("\\d{6}").containsMatchIn(err.message!!))
            assertFalse(err.toString().contains("4000000000000"))
        }
        expectCode("invalid_nickname") { Vault.encryptCard(KEY, "veu_1", card, consentAccepted = true, device = DEVICE, nickname = " ", now = now) }
        // Mês corrente ainda vale.
        Vault.encryptCard(KEY, "veu_1", CardInput("4000000000000010", 12, 2026), consentAccepted = true, device = DEVICE, now = now)
    }

    @Test
    fun keepsNonAsciiNamesRawInThePlaintext() {
        val e = Vault.encryptCard(KEY, "veu_1", CardInput("6363680000000015", 7, 2029, "José \"Zé\" Conceição"), consentAccepted = true, device = DEVICE, now = now)
        assertEquals("""{"number":"6363680000000015","exp_month":7,"exp_year":2029,"name":"José \"Zé\" Conceição","dkh":["$DKH"]}""", openEnvelope(e.envelope, "card", "veu_1"))
    }

    @Test
    fun encryptsContactAndKeepsOnlyTheLabelInTheClear() {
        val e = Vault.encryptContact(KEY, "veu_1", ContactInput(name = "Ana", country = "BR", city = ""), label = "Home")
        assertEquals("Home", e.label)
        assertEquals("""{"name":"Ana","country":"BR"}""", openEnvelope(e.envelope, "contact", "veu_1"))
        assertFalse(e.toJson().contains("Ana"))
        expectCode("empty_contact") { Vault.encryptContact(KEY, "veu_1", ContactInput()) }
        expectCode("invalid_country") { Vault.encryptContact(KEY, "veu_1", ContactInput(country = "Brasil")) }
        expectCode("missing_end_user") { Vault.encryptContact(KEY, "", ContactInput(name = "Ana")) }
    }

    @Test
    fun registrationProofVerifiesAgainstThePublicKey() {
        val key = SoftwareDeviceKey.generate()
        val reg = key.registration("veu_1", "Pixel")
        assertEquals("software", reg.attestation)
        assertEquals("Pixel", reg.name)
        val pub = TestSupport.publicFromSpki(reg.publicKey)
        assertTrue(verify(pub, "mowave-vault-device/v1\nend_user:veu_1\npublic_key:${reg.publicKey}", d(reg.proof)))
        assertEquals(64, d(reg.proof).size)
        assertEquals(
            mapOf("public_key" to reg.publicKey, "attestation" to "software", "proof" to reg.proof, "name" to "Pixel"),
            Json.parse(reg.toJson()),
        )
        key.delete()
        expectCode("device_key_deleted") { key.sign(ByteArray(1)) }
    }

    @Test
    fun attestationChallengeAndProofGoIntoTheRegistration() {
        val nonce = Bytes.b64url(ByteArray(32) { it.toByte() })
        val challenge = AttestationChallenge.fromJson("{\"id\":\"vatc_1\",\"object\":\"vault.attestation_challenge\",\"nonce\":\"$nonce\"}")
        assertEquals("vatc_1", challenge.id)
        assertEquals(32, challenge.nonceBytes().size)
        expectCode("invalid_attestation_challenge") { AttestationChallenge("", nonce) }
        expectCode("invalid_attestation_challenge") { AttestationChallenge("vatc_1", Bytes.b64url(ByteArray(16))) }
        expectCode("invalid_attestation_challenge") { AttestationChallenge("vatc_1", "not base64!") }
        expectCode("invalid_json") { AttestationChallenge.fromJson("[]") }

        // Chave de software não manda prova.
        assertNull(SoftwareDeviceKey.generate().registration("veu_1").attestationProof)
        // Chave com atestado: a prova vai em attestation_proof, com a cadeia na ordem dada.
        val inner = SoftwareDeviceKey.generate()
        // Sem delegação por "by": ela mandaria registration() para a chave de dentro.
        val attested = object : DeviceKey {
            override val attestation = "android_key"
            override fun publicKeySpki() = inner.publicKeySpki()
            override fun sign(data: ByteArray) = inner.sign(data)
            override fun delete() = inner.delete()
            override fun attestationProof() = AttestationProof("vatc_1", listOf("bGVhZg", "cm9vdA"))
        }
        val reg = attested.registration("veu_1", "Pixel")
        val json = Json.parse(reg.toJson()) as Map<*, *>
        assertEquals("android_key", json["attestation"])
        assertEquals(
            mapOf("challenge" to "vatc_1", "certificate_chain" to listOf("bGVhZg", "cm9vdA")),
            json["attestation_proof"],
        )
        assertFalse(reg.attestationProof.toString().contains("bGVhZg"))
    }

    private fun purchase(
        id: String = "vpur_1",
        status: String = "requires_approval",
        attempt: Int = 1,
        endUser: String = "veu_1",
        card: String = "vcard_1",
        store: String = "everyday.mowave.test",
        amount: Long = 2599,
        currency: String = "USD",
        cvvRequired: Boolean = false,
        items: List<PurchaseItem> = ITEMS,
        expiresAt: Long = 1796400000,
    ): PurchaseForApproval {
        val challenge = Challenges.encode(
            ApprovalChallenge("vpur_1", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", Challenges.itemsHash(ITEMS), "A".repeat(43), expiresAt),
        )
        return PurchaseForApproval(id, status, attempt, endUser, card, store, amount, currency, cvvRequired, items, challenge)
    }

    @Test
    fun signsTheChallengeExactlyAsReceived() {
        val key = SoftwareDeviceKey.generate()
        val p = purchase()
        val a = Vault.approvePurchase(p, key, "vdev_1", cvv = "123", now = now)
        assertEquals("vdev_1", a.device)
        // Loja sem CVV: o código nem sai do aparelho.
        assertNull(a.cvv)
        assertTrue(verify(TestSupport.publicFromSpki(key.publicKey()), p.challenge!!, d(a.signature)))
        assertEquals(64, d(a.signature).size)
        assertEquals(mapOf("device" to "vdev_1", "signature" to a.signature), Json.parse(a.toJson()))
    }

    @Test
    fun encryptsTheCvvForThisPurchaseAndAttemptOnly() {
        val key = SoftwareDeviceKey.generate()
        val p = purchase(cvvRequired = true)
        val a = Vault.approvePurchase(p, key, "vdev_1", cvv = "4321", encryptionKey = KEY, now = now)
        assertEquals("4321", openEnvelope(a.cvv!!, "cvv", "vpur_1:1"))
        openFails(a.cvv!!, "cvv", "vpur_1:2")
        assertFalse(a.toString().contains("4321"))
        expectCode("cvv_required") { Vault.approvePurchase(p, key, "vdev_1", encryptionKey = KEY, now = now) }
        expectCode("cvv_required") { Vault.approvePurchase(p, key, "vdev_1", cvv = "12a", encryptionKey = KEY, now = now) }
        expectCode("cvv_required") { Vault.approvePurchase(p, key, "vdev_1", cvv = "12345", encryptionKey = KEY, now = now) }
        expectCode("missing_encryption_key") { Vault.approvePurchase(p, key, "vdev_1", cvv = "123", now = now) }
    }

    @Test
    fun refusesAChallengeThatDoesNotMatchWhatIsShown() {
        val key = SoftwareDeviceKey.generate()
        val variants = listOf(
            purchase(amount = 2600), purchase(store = "other.test"), purchase(currency = "BRL"), purchase(card = "vcard_2"),
            purchase(endUser = "veu_2"), purchase(attempt = 2), purchase(id = "vpur_2"),
            purchase(items = listOf(ITEMS[0].copy(quantity = 3))),
            purchase(items = emptyList()),
            purchase().copy(installments = 3),
        )
        for (p in variants) expectCode("challenge_mismatch") { Vault.approvePurchase(p, key, "vdev_1", now = now) }
        // Sem itens não há o que conferir: recusa, nunca assina o que a tela não mostrou.
        expectCode("challenge_mismatch") { Vault.checkChallenge(purchase().copy(items = null), now) }
        // installments igual ao desafio (1) passa.
        Vault.checkChallenge(purchase().copy(installments = 1), now)
        // A5: compra que traz recurring ou restricted_category tem de bater com o desafio (null = nenhuma).
        val none = java.util.Optional.empty<Recurring>()
        Vault.checkChallenge(purchase().copy(recurring = none, restrictedCategory = java.util.Optional.empty()), now)
        expectCode("challenge_mismatch") {
            Vault.checkChallenge(purchase().copy(recurring = java.util.Optional.of(Recurring(2599, "month", 1))), now)
        }
        expectCode("challenge_mismatch") {
            Vault.checkChallenge(purchase().copy(restrictedCategory = java.util.Optional.of("gift_cards")), now)
        }
    }

    @Test
    fun checksRecurringAndRestrictedCategoryAgainstTheChallenge() {
        val base = purchase()
        val signed = Challenges.parse(base.challenge!!)
        val sub = Recurring(999, "month", 1)
        val text = Challenges.encode(signed.copy(category = "game_currency", recurring = sub))
        assertTrue(text.contains("\ncurrency:USD\ncategory:game_currency\nrecurring_amount:999\nrecurring_interval:month\nrecurring_interval_count:1\nitems:"))
        val p = base.copy(challenge = text)
        // Sem os campos no JSON não há o que comparar; o que aparece na tela vem do desafio.
        assertEquals(sub, Vault.checkChallenge(p, now).recurring)
        Vault.checkChallenge(p.copy(recurring = java.util.Optional.of(sub), restrictedCategory = java.util.Optional.of("game_currency")), now)
        val wrong = listOf(
            p.copy(recurring = java.util.Optional.empty()),
            p.copy(recurring = java.util.Optional.of(sub.copy(amountMinor = 1000))),
            p.copy(recurring = java.util.Optional.of(sub.copy(interval = "year"))),
            p.copy(recurring = java.util.Optional.of(sub.copy(intervalCount = 3))),
            p.copy(restrictedCategory = java.util.Optional.empty()),
            p.copy(restrictedCategory = java.util.Optional.of("gift_cards")),
        )
        for (w in wrong) expectCode("challenge_mismatch") { Vault.checkChallenge(w, now) }
        // Categoria fora das restritas ou recorrência inválida não vira texto.
        expectCode("invalid_challenge") { Challenges.encode(signed.copy(category = "subscriptions")) }
        expectCode("invalid_challenge") { Challenges.encode(signed.copy(recurring = sub.copy(intervalCount = 13))) }
        expectCode("invalid_challenge") { Challenges.encode(signed.copy(recurring = sub.copy(interval = "fortnight"))) }
    }

    @Test
    fun readsRecurringAndRestrictedCategoryFromThePurchaseJson() {
        val base = """{"id":"vpur_1","status":"requires_approval","attempt":1,"end_user":"veu_1","card":"vcard_1","store":"s.test","amount_minor":999,"currency":"USD""""
        val absent = PurchaseForApproval.fromJson("$base}")
        assertNull(absent.recurring)
        assertNull(absent.restrictedCategory)
        val nulls = PurchaseForApproval.fromJson("$base,\"recurring\":null,\"restricted_category\":null}")
        assertEquals(java.util.Optional.empty<Recurring>(), nulls.recurring)
        assertEquals(java.util.Optional.empty<String>(), nulls.restrictedCategory)
        val full = PurchaseForApproval.fromJson(
            "$base,\"recurring\":{\"amount_minor\":999,\"interval\":\"month\",\"interval_count\":3},\"restricted_category\":\"gift_cards\"}",
        )
        assertEquals(Recurring(999, "month", 3), full.recurring!!.get())
        assertEquals("gift_cards", full.restrictedCategory!!.get())
        expectCode("invalid_purchase") { PurchaseForApproval.fromJson("$base,\"recurring\":{\"interval\":\"month\"}}") }
        // Motivo da aprovação lido de approval.reason; sem ele fica nulo.
        assertNull(absent.approvalReason)
        assertEquals(
            "installment_interest",
            PurchaseForApproval.fromJson("$base,\"approval\":{\"challenge\":\"x\",\"reason\":\"installment_interest\"}}")
                .approvalReason,
        )
        expectCode("invalid_challenge") { Vault.checkChallenge(purchase().copy(challenge = "mowave-vault-approval/v1\n"), now) }
    }

    @Test
    fun refusesExpiredOrNotWaiting() {
        val key = SoftwareDeviceKey.generate()
        expectCode("approval_expired") { Vault.approvePurchase(purchase(expiresAt = now.epochSecond), key, "vdev_1", now = now) }
        Vault.checkChallenge(purchase(expiresAt = now.epochSecond + 1), now)
        expectCode("not_awaiting_approval") { Vault.approvePurchase(purchase(status = "processing"), key, "vdev_1", now = now) }
        expectCode("not_awaiting_approval") { Vault.approvePurchase(purchase().copy(challenge = null), key, "vdev_1", now = now) }
    }

    @Test
    fun readsThePurchaseJson() {
        val p = purchase()
        val json = Json.obj(
            "id" to p.id, "object" to "vault.purchase", "status" to p.status, "attempt" to p.attempt, "end_user" to p.endUser,
            "card" to p.card, "store" to p.store, "amount_minor" to p.amountMinor, "currency" to p.currency, "cvv_required" to false,
            "items" to Json.Raw(
                "[" + ITEMS.joinToString(",") {
                    Json.obj("name" to it.name, "quantity" to it.quantity, "unit_amount_minor" to it.unitAmountMinor, "url" to it.url)
                } + "]",
            ),
            "approval" to Json.Raw(Json.obj("challenge" to p.challenge, "expires_at" to "2026-12-04T12:10:00Z")),
        )
        assertEquals(p, PurchaseForApproval.fromJson(json))
        expectCode("invalid_purchase") { PurchaseForApproval.fromJson("{}") }
        // Preço que subiu na loja: o JSON traz price_changed e a compra segue igual no resto.
        val repriced = json.replaceFirst("{", "{\"price_changed\":true,\"review\":null,")
        assertEquals(p.copy(priceChanged = true), PurchaseForApproval.fromJson(repriced))
    }

    @Test
    fun aPurchaseWithAnUnknownOutcomeIsNotSigned() {
        expectCode("not_awaiting_approval") { Vault.checkChallenge(purchase().copy(status = "outcome_unknown"), now) }
    }

    @Test
    fun derSignaturesFromPlatformKeysBecomeRaw() {
        // r e s curtos (com zeros à esquerda) e com o byte de sinal 0x00.
        val r = ByteArray(32).also { it[31] = 1 }
        val s = ByteArray(32) { 0xff.toByte() }
        val raw = r + s
        val der = EcdsaSignatures.rawToDer(raw)
        assertEquals(listOf(0x30, 0x26, 0x02, 0x01, 0x01, 0x02, 0x21, 0x00), der.take(8).map { it.toInt() and 0xff })
        assertTrue(raw.contentEquals(EcdsaSignatures.derToRaw(der)))
        for (bad in listOf(ByteArray(0), byteArrayOf(0x30, 0x00), der.copyOf(der.size - 1), der + 0, byteArrayOf(0x31) + der.drop(1))) {
            expectCode("invalid_signature") { EcdsaSignatures.derToRaw(bad) }
        }
        // Inteiro negativo (sem o 0x00 de sinal) não é assinatura válida.
        expectCode("invalid_signature") { EcdsaSignatures.derToRaw(byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x81.toByte(), 0x02, 0x01, 0x01)) }
        expectCode("invalid_signature") { EcdsaSignatures.rawToDer(ByteArray(63)) }
    }

    @Test
    fun rejectsADeviceKeyThatReturnsDer() {
        val inner = SoftwareDeviceKey.generate()
        val derKey = object : DeviceKey by inner {
            override fun sign(data: ByteArray): ByteArray = EcdsaSignatures.rawToDer(inner.sign(data))
        }
        expectCode("invalid_signature") { Vault.approvePurchase(purchase(), derKey, "vdev_1", now = now) }
    }

    companion object {
        val ITEMS = listOf(PurchaseItem("Coffee beans 1 kg", 2, 1299, "http://everyday.mowave.test/products/coffee-1kg"))
    }
}
