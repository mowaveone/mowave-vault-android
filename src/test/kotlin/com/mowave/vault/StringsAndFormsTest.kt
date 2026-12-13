package com.mowave.vault

import com.mowave.vault.TestSupport.DEVICE
import com.mowave.vault.TestSupport.DKH
import com.mowave.vault.TestSupport.KEY
import com.mowave.vault.TestSupport.d
import com.mowave.vault.TestSupport.expectCode
import com.mowave.vault.TestSupport.openEnvelope
import com.mowave.vault.TestSupport.verify
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale

class StringsAndFormsTest {
    private val now = Instant.parse("2026-12-04T12:00:00Z")

    @Test
    fun shipsStringsJsonUnchanged() {
        val embedded = javaClass.classLoader!!.getResourceAsStream("com/mowave/vault/strings.json")!!.readBytes()
        assertArrayEquals(TestSupport.stringsBytes, embedded)
        val json = Json.parse(String(TestSupport.stringsBytes, Charsets.UTF_8)).asObject()
        assertEquals(json.str("consent_version"), VaultStrings.CONSENT_VERSION)
        assertEquals(json["locales"], VaultStrings.STRINGS)
    }

    @Test
    fun resolvesLocaleAndReplacesBusiness() {
        assertEquals("pt", VaultStrings.resolveLocale("pt-BR"))
        assertEquals("pt", VaultStrings.resolveLocale("PT"))
        assertEquals("es", VaultStrings.resolveLocale("es-419"))
        assertEquals("en", VaultStrings.resolveLocale("fr-FR"))
        assertEquals("en", VaultStrings.resolveLocale("en-US"))
        val consent = VaultStrings.text("pt", "consent", "Acme")
        assertTrue(consent.startsWith("Autorizo Acme a guardar"))
        assertFalse(consent.contains("{business}"))
    }

    @Test
    fun formatsAmounts() {
        assertEquals("$25.99", Currencies.formatAmount(2599, "USD", "en-US"))
        val brl = Currencies.formatAmount(9530, "BRL", "pt-BR")
        assertTrue(brl, brl.contains("95,30") && brl.contains("R$"))
        val jpy = Currencies.formatAmount(1500, "JPY", "en-US")
        assertTrue(jpy, jpy.contains("1,500") && !jpy.contains("."))
        assertTrue(Currencies.formatAmount(1234, "KWD", "en-US").contains("1.234"))
        assertEquals("25.99 ZZZ", Currencies.formatAmount(2599, "ZZZ", "en-US"))
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("$1.00", Currencies.formatAmount(100, "USD"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun cardFormMasksAndBrands() {
        val f = CardFormState("Acme", "pt-BR")
        assertEquals("pt", f.locale)
        assertEquals("4000 0000 0000 0010", f.onNumberChange("4000000000000010"))
        assertEquals("4000 0000 0000 0010", f.onNumberChange("4000-0000 0000a0010"))
        assertEquals(CardBrand.VISA, f.brand)
        assertEquals("3782 822463 10005", f.onNumberChange("378282246310005"))
        assertEquals(CardBrand.AMEX, f.brand)
        assertEquals(4, f.cvvLength)
        assertEquals("1", f.onExpiryChange("1"))
        assertEquals("12/3", f.onExpiryChange("123"))
        assertEquals("12/30", f.onExpiryChange("12/305"))
        assertEquals("MM/AA", f.expiryPlaceholder)
        assertEquals("Guardar este cartão", f.title)
        assertTrue(f.consentText.contains("Acme"))
        assertEquals("a".repeat(64), f.onNameChange("a".repeat(70)))
        assertFalse(f.toString().contains("3782"))
        expectCode("missing_business") { CardFormState(" ") }
    }

    @Test
    fun cardFormSubmitsAndClears() {
        val f = CardFormState("Acme", "en")
        f.onNumberChange("4000 0000 0000 0010")
        f.onExpiryChange("1230")
        f.onNameChange("  Ana Souza ")
        // Sem consentimento: nada é cifrado e o erro aparece no consentimento.
        expectCode("consent_required") { f.submit(KEY, "veu_1", DEVICE, now = now) }
        assertEquals(mapOf(CardFormState.Field.CONSENT to "To save the card, allow it above."), f.errors)
        assertEquals("4000 0000 0000 0010", f.number)
        f.onConsentChange(true)
        assertTrue(f.errors.isEmpty())
        val e = f.submit(KEY, "veu_1", DEVICE, nickname = "Personal", now = now)
        assertEquals("Personal", e.nickname)
        assertEquals("2026-12-04T12:00:00.000Z", e.consent.acceptedAt)
        assertEquals("""{"number":"4000000000000010","exp_month":12,"exp_year":2030,"name":"Ana Souza","dkh":["$DKH"]}""", openEnvelope(e.envelope, "card", "veu_1"))
        assertEquals("", f.number)
        assertEquals("", f.expiry)
        assertEquals("", f.name)
        assertFalse(f.consentAccepted)
    }

    @Test
    fun cardFormMapsErrorsToFields() {
        val f = CardFormState("Acme", "es", askName = false)
        f.onConsentChange(true)
        f.onNumberChange("4000000000000011")
        f.onExpiryChange("1230")
        expectCode("invalid_card_number") { f.submit(KEY, "veu_1", DEVICE, now = now) }
        assertEquals("Revisa el número de la tarjeta.", f.errors[CardFormState.Field.NUMBER])
        f.onNumberChange("1234567812345670")
        expectCode("card_not_supported") { f.submit(KEY, "veu_1", DEVICE, now = now) }
        assertEquals("Esta marca de tarjeta no se acepta.", f.errors[CardFormState.Field.NUMBER])
        f.onNumberChange("4000000000000010")
        f.onExpiryChange("1126")
        expectCode("card_expired") { f.submit(KEY, "veu_1", DEVICE, now = now) }
        assertEquals("Esta tarjeta está vencida.", f.errors[CardFormState.Field.EXPIRY])
        f.onExpiryChange("13")
        expectCode("invalid_expiry") { f.submit(KEY, "veu_1", DEVICE, now = now) }
        assertEquals("Revisa el vencimiento.", f.errors[CardFormState.Field.EXPIRY])
        // askName = false: o nome digitado não entra no cartão.
        f.onNameChange("Ana")
        f.onExpiryChange("1230")
        val e = f.submit(KEY, "veu_1", DEVICE, now = now)
        assertEquals("""{"number":"4000000000000010","exp_month":12,"exp_year":2030,"dkh":["$DKH"]}""", openEnvelope(e.envelope, "card", "veu_1"))
    }

    private fun purchase(cvvRequired: Boolean, expiresAt: Long = 1796400000): PurchaseForApproval {
        val items = VaultTest.ITEMS
        val challenge = Challenges.encode(
            ApprovalChallenge("vpur_1", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", Challenges.itemsHash(items), "A".repeat(43), expiresAt),
        )
        return PurchaseForApproval("vpur_1", "requires_approval", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", cvvRequired, items, challenge)
    }

    @Test
    fun approvalFormShowsTheChallengeAndSigns() {
        val key = SoftwareDeviceKey.generate()
        val s = ApprovalFormState(purchase(cvvRequired = true), "Acme", "en-US", now)
        assertEquals("everyday.mowave.test", s.store)
        assertEquals("$25.99", s.total)
        assertEquals(listOf("2 × Coffee beans 1 kg"), s.itemLines)
        assertEquals(null, s.priceChangedNotice)
        assertEquals(
            "O preço subiu na loja. Confira o novo total antes de aprovar.",
            ApprovalFormState(purchase(cvvRequired = false).copy(priceChanged = true), locale = "pt", now = now).priceChangedNotice,
        )
        // Juros das parcelas acima do aprovado têm texto próprio, mesmo com uma subida de preço antiga.
        assertEquals(
            "Os juros das parcelas passaram do total que você aprovou. Confira o novo total antes de aprovar.",
            ApprovalFormState(
                purchase(cvvRequired = false).copy(priceChanged = true, approvalReason = "installment_interest"),
                locale = "pt",
                now = now,
            ).priceChangedNotice,
        )
        assertEquals("Approve purchase", s.text("approve_title"))
        assertEquals("12", s.onCvvChange("1a2"))
        expectCode("cvv_required") { s.approve(key, "vdev_1", KEY, now) }
        assertEquals("Check the security code.", s.error)
        assertEquals("", s.cvv)
        s.onCvvChange("123")
        assertNull(s.error)
        val a = s.approve(key, "vdev_1", KEY, now)
        assertEquals("123", openEnvelope(a.cvv!!, "cvv", "vpur_1:1"))
        assertEquals("", s.cvv)
    }

    @Test
    fun approvalFormShowsInstallmentsFromTheChallenge() {
        val key = SoftwareDeviceKey.generate()
        val items = VaultTest.ITEMS
        val challenge = Challenges.encode(
            ApprovalChallenge("vpur_1", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", Challenges.itemsHash(items), "A".repeat(43), 1796400000, 6),
        )
        assertTrue(challenge.contains("\ncurrency:USD\ninstallments:6\nitems:"))
        // O JSON da compra não traz installments: o número vem do desafio assinado.
        val p = PurchaseForApproval("vpur_1", "requires_approval", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", false, items, challenge)
        val s = ApprovalFormState(p, locale = "pt", now = now)
        assertEquals(6, s.installments)
        assertEquals("Parcelas" to "6", s.installmentsRow)
        assertEquals("O total já inclui os juros que a loja cobra no parcelamento.", s.installmentsNote)
        val a = s.approve(key, "vdev_1", now = now)
        assertTrue(verify(TestSupport.publicFromSpki(key.publicKey()), challenge, d(a.signature)))
        // À vista: sem linha nem nota.
        val once = ApprovalFormState(purchase(cvvRequired = false), locale = "en", now = now)
        assertEquals(1, once.installments)
        assertNull(once.installmentsRow)
        assertNull(once.installmentsNote)
    }

    @Test
    fun approvalFormShowsCategoryAndRenewalFromTheChallenge() {
        val items = VaultTest.ITEMS
        fun form(category: String?, recurring: Recurring?, locale: String): ApprovalFormState {
            val challenge = Challenges.encode(
                ApprovalChallenge(
                    "vpur_1", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", Challenges.itemsHash(items),
                    "A".repeat(43), 1796400000, 1, category, recurring,
                ),
            )
            val p = PurchaseForApproval("vpur_1", "requires_approval", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", false, items, challenge)
            return ApprovalFormState(p, locale = locale, now = now)
        }
        val monthly = form(null, Recurring(999, "month", 1), "en")
        assertEquals("Renews every month at $9.99", monthly.renewalText)
        assertEquals("When you approve, the store can also charge this amount on each renewal.", monthly.recurringNote)
        assertNull(monthly.categoryRow)
        assertEquals("Renews every 3 months at $9.99", form(null, Recurring(999, "month", 3), "en").renewalText)
        assertEquals("Renews every 2 weeks at $4.99", form(null, Recurring(499, "week", 2), "en").renewalText)
        assertEquals("Renews every year at $9.99", form(null, Recurring(999, "year", 1), "en").renewalText)
        assertTrue(form(null, Recurring(999, "month", 3), "pt").renewalText!!.startsWith("Renova a cada 3 meses por "))
        assertTrue(form(null, Recurring(999, "day", 1), "es").renewalText!!.startsWith("Se renueva cada día por "))
        val gift = form("gift_cards", null, "en")
        assertEquals("Category" to "Gift card", gift.categoryRow)
        assertNull(gift.renewalText)
        assertNull(gift.recurringNote)
        assertEquals("Categoria" to "Recarga de celular", form("mobile_top_up", null, "pt").categoryRow)
        assertEquals("Categoría" to "Moneda de juego", form("game_currency", null, "es").categoryRow)
        assertEquals("Gift card", VaultStrings.categoryText("en", "gift_cards"))
    }

    @Test
    fun approvalFormRefusesExpired() {
        val key = SoftwareDeviceKey.generate()
        expectCode("approval_expired") { ApprovalFormState(purchase(false, now.epochSecond), locale = "pt", now = now) }
        val s = ApprovalFormState(purchase(false, now.epochSecond + 5), locale = "pt", now = now)
        expectCode("approval_expired") { s.approve(key, "vdev_1", now = now.plusSeconds(10)) }
        assertEquals("Essa aprovação venceu. Peça a compra de novo.", s.error)
    }
}
