package com.mowave.vault

import com.mowave.vault.TestSupport.d
import com.mowave.vault.TestSupport.expectCode
import com.mowave.vault.TestSupport.list
import com.mowave.vault.TestSupport.publicFromSpki
import com.mowave.vault.TestSupport.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

// Mandato, revogação e contato com documento (P11) contra os vetores do vault-core.
class MandateTest {
    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private val deviceSpki = TestSupport.V.objOrNull("device")!!.str("public_spki")!!

    @Suppress("UNCHECKED_CAST")
    private fun strings(v: Any?): List<String>? = v as List<String>?

    private fun limits(f: Map<String, Any?>) = MandateLimits(
        currency = f.str("currency")!!,
        maxPerPurchaseMinor = f.long("max_per_purchase_minor")!!,
        maxPerMonthMinor = f.long("max_per_month_minor")!!,
        maxPerDayMinor = f.long("max_per_day_minor"),
        allowedStores = strings(f["allowed_stores"]),
        allowedCategories = strings(f["allowed_categories"]),
        paused = f.bool("paused")!!,
    )

    @Test
    fun mandateVectors() {
        val ms = list("mandates")
        assertEquals(3, ms.size)
        for (m in ms) {
            val f = m.objOrNull("fields")!!
            val text = Mandates.mandateText(
                f.str("end_user")!!, f.str("device")!!, limits(f), f.long("issued_at")!!,
                f.long("server_approval_max_minor"), f.str("server_key_hash"),
            )
            assertEquals(m.str("text"), text)
            assertTrue(verify(publicFromSpki(deviceSpki), text, d(m.str("signature_raw")!!)))
        }
    }

    @Test
    fun refusesFieldsOutOfFormat() {
        val ok = MandateLimits("USD", 1, 1)
        expectCode("invalid_mandate") { Mandates.mandateText("veu_1", "vdev_1", MandateLimits("usd", 1, 1), 1) }
        expectCode("invalid_mandate") { Mandates.mandateText("veu_1", "vdev_1", MandateLimits("USD", -1, 1), 1) }
        expectCode("invalid_mandate") {
            Mandates.mandateText("veu_1", "vdev_1", MandateLimits("USD", 1, 1, allowedStores = listOf("A.com")), 1)
        }
        expectCode("invalid_mandate") { Mandates.mandateText("veu_1", "vdev_1", ok, 1, serverApprovalMaxMinor = 1) }
        expectCode("invalid_mandate") { Mandates.mandateText("veu\n1", "vdev_1", ok, 1) }
        expectCode("invalid_mandate") { Mandates.revocationText("veu_1", "", "vdev_1", 1) }
    }

    @Test
    fun signsMandateAndRevocation() {
        val device = SoftwareDeviceKey.generate()
        val hash = TestSupport.V.objOrNull("server_key")!!.str("key_hash")!!
        val limits = MandateLimits("USD", 5000, 20000, 8000, listOf("quickpay.mowave.test"))
        val signed = Mandates.signMandate(device, "vdev_1", "veu_1", limits, ServerApproval("vsk_1", hash, 3000), now)
        assertEquals(1796385600L, signed.issuedAt)
        val body = Json.parse(signed.toJson()).asObject()
        assertEquals("vsk_1", body.str("server_key"))
        assertEquals(listOf("quickpay.mowave.test"), body["allowed_stores"])
        assertEquals(false, body.bool("paused"))
        val text = Mandates.mandateText("veu_1", "vdev_1", limits, signed.issuedAt, 3000, hash)
        assertTrue(verify(publicFromSpki(device.publicKey()), text, d(signed.signature)))
        val plain = Mandates.signMandate(device, "vdev_1", "veu_1", MandateLimits("USD", 1, 1, paused = true), now = now)
        assertFalse(Json.parse(plain.toJson()).asObject().containsKey("server_key"))

        val revocation = Mandates.signRevocation(device, "vdev_1", "veu_1", "vdev_2", now)
        assertEquals("vdev_1", Json.parse(revocation.toJson()).asObject().str("by_device"))
        assertTrue(
            verify(
                publicFromSpki(device.publicKey()),
                Mandates.revocationText("veu_1", "vdev_2", "vdev_1", revocation.issuedAt), d(revocation.signature),
            ),
        )
    }

    @Test
    fun revocationVectors() {
        for (r in list("revocations")) {
            val text = Mandates.revocationText(r.str("end_user")!!, r.str("device")!!, r.str("by_device")!!, r.long("issued_at")!!)
            assertEquals(r.str("text"), text)
            assertTrue(verify(publicFromSpki(deviceSpki), text, d(r.str("signature_raw")!!)))
        }
    }

    @Test
    fun contactDocuments() {
        for (doc in list("documents")) {
            assertEquals(doc.str("document_number"), doc.bool("valid"), Vault.validDocument(doc.str("document_type")!!, doc.str("document_number")!!))
        }
        val e = Vault.encryptContact(
            TestSupport.KEY, "veu_1",
            ContactInput(name = "Ana", documentType = "cpf", documentNumber = "52998224725", birthDate = "1990-05-17"),
            now = now,
        )
        assertFalse(e.toJson().contains("52998224725"))
        assertEquals(
            "{\"name\":\"Ana\",\"document_type\":\"cpf\",\"document_number\":\"52998224725\",\"birth_date\":\"1990-05-17\"}",
            TestSupport.openEnvelope(e.envelope, "contact", "veu_1"),
        )
        val passport = ContactInput(
            name = "Ana", documentType = "passport", documentNumber = "FX123456", birthDate = "1990-05-17",
            documentCountry = "BR", documentExpiry = "2031-01-31", gender = "f",
        )
        assertEquals(
            "{\"name\":\"Ana\",\"document_type\":\"passport\",\"document_number\":\"FX123456\",\"document_country\":\"BR\"," +
                "\"document_expiry\":\"2031-01-31\",\"birth_date\":\"1990-05-17\",\"gender\":\"f\"}",
            TestSupport.openEnvelope(Vault.encryptContact(TestSupport.KEY, "veu_1", passport, now = now).envelope, "contact", "veu_1"),
        )
        val bad = listOf(
            ContactInput(name = "Ana", documentType = "passport", documentNumber = "FX1", documentCountry = "br") to "invalid_document",
            ContactInput(name = "Ana", documentCountry = "BR") to "invalid_document",
            ContactInput(name = "Ana", documentType = "passport", documentNumber = "FX1", documentExpiry = "2026-12-03") to "invalid_document_expiry",
            ContactInput(name = "Ana", documentType = "passport", documentNumber = "FX1", documentExpiry = "2031-02-30") to "invalid_document_expiry",
            ContactInput(name = "Ana", gender = "x") to "invalid_gender",
            ContactInput(name = "Ana", documentType = "cpf", documentNumber = "52998224726") to "invalid_document",
            ContactInput(name = "Ana", documentNumber = "52998224725") to "invalid_document",
            ContactInput(name = "Ana", documentType = "ssn", documentNumber = "1") to "invalid_document",
            ContactInput(name = "Ana", birthDate = "1990-02-30") to "invalid_birth_date",
            ContactInput(name = "Ana", birthDate = "2030-01-01") to "invalid_birth_date",
            ContactInput(name = "Ana", birthDate = "17/05/1990") to "invalid_birth_date",
        )
        for ((contact, code) in bad) {
            expectCode(code) { Vault.encryptContact(TestSupport.KEY, "veu_1", contact, now = now) }
        }
        assertFalse(Vault.validCpf("111.111.111-11"))
    }
}
