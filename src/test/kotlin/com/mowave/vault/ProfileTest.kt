package com.mowave.vault

import com.mowave.vault.TestSupport.KEY
import com.mowave.vault.TestSupport.d
import com.mowave.vault.TestSupport.expectCode
import com.mowave.vault.TestSupport.openEnvelope
import com.mowave.vault.TestSupport.publicFromSpki
import com.mowave.vault.TestSupport.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

// Perfil, ações de reserva e desafio com a linha profile (PF3) contra os vetores do vault-core.
class ProfileTest {
    private val now = Instant.parse("2026-12-14T12:00:00Z")
    private val P: Map<String, Any?> = TestSupport.V.objOrNull("profile")!!
    private val deviceSpki = TestSupport.V.objOrNull("device")!!.str("public_spki")!!

    @Suppress("UNCHECKED_CAST")
    private fun objs(key: String): List<Map<String, Any?>> = P[key] as List<Map<String, Any?>>

    @Suppress("UNCHECKED_CAST")
    private fun strings(v: Any?): List<String> = v as List<String>

    private fun fields(plaintext: String): Map<String, String?> = Json.parse(plaintext).asObject().mapValues { it.value as String }

    @Test
    fun catalogMatchesTheVectors() {
        val c = P.objOrNull("catalog")!!
        assertEquals(strings(c["kinds"]), ProfileFields.KINDS)
        assertEquals(strings(c["field_types"]), ProfileFields.FIELD_TYPES)
        assertEquals(strings(c["roles"]), ProfileFields.ROLES)
        val kindTypes = c.objOrNull("kind_types")!!
        assertEquals(kindTypes.keys, ProfileFields.KIND_TYPES.keys)
        for ((k, v) in kindTypes) assertEquals(k, strings(v), ProfileFields.KIND_TYPES[k])
        for ((role, kinds) in c.objOrNull("role_kinds")!!) assertEquals(role, strings(kinds).toSet(), ProfileFields.kindsFor(role).toSet())
        assertEquals(c.str("item_id_pattern"), ProfileFields.ITEM_ID.pattern)
        assertEquals(c.long("max_people")!!.toInt(), ProfileFields.MAX_PEOPLE)
        val itemFields = c.objOrNull("item_fields")!!
        assertEquals(itemFields.keys, ProfileFields.ITEM_FIELDS.keys)
        for ((k, v) in itemFields) assertEquals(k, strings(v), ProfileFields.ITEM_FIELDS[k])
        val id = "vpi_01jf3k5m6n7p8q9r0s1t2v3w4a"
        assertEquals("veu_1:identity:$id", ProfileFields.binding("veu_1", "identity", id))
        expectCode("invalid_profile_kind") { ProfileFields.binding("veu_1", "preferences", id) }
        expectCode("invalid_profile_kind") { ProfileFields.binding("veu_1", "card", id) }
        expectCode("missing_end_user") { ProfileFields.binding("veu:1", "identity", id) }
        expectCode("missing_end_user") { ProfileFields.binding("", "identity", id) }
        for (bad in strings(P["invalid_item_ids"])) {
            assertFalse(bad, ProfileFields.isItemId(bad))
            expectCode("invalid_profile_item_id") { ProfileFields.binding("veu_1", "identity", bad) }
        }
    }

    @Test
    fun newItemIdsMatchThePattern() {
        val ids = (1..200).map { ProfileFields.newItemId() }
        for (id in ids) assertTrue(id, ProfileFields.isItemId(id))
        assertEquals(200, ids.toSet().size)
        // Os 10 primeiros caracteres são o tempo em ms, em base 32: em ordem com o relógio.
        assertEquals("vpi_0000000000", ProfileFields.newItemId(Instant.EPOCH).substring(0, 14))
        assertTrue(ProfileFields.newItemId(now).substring(4, 14) < ProfileFields.newItemId(now.plusSeconds(1)).substring(4, 14))
    }

    @Test
    fun sealVectorsByteForByte() {
        val seals = objs("seal")
        assertEquals(5, seals.size)
        for (s in seals) {
            val kind = s.str("profile_kind")!!
            assertEquals("profile", s.str("kind"))
            assertEquals(EnvelopeKind.PROFILE, EnvelopeKind.fromWire(s.str("kind")!!))
            val item = ProfileItemInput(kind, fields(s.str("plaintext")!!))
            assertNull(s.str("name"), Profiles.validate(item, now))
            assertEquals(s.str("name"), s.str("plaintext"), Profiles.plaintext(item))
            val binding = ProfileFields.binding("veu_vectors01", kind, s.str("item")!!)
            assertEquals(s.str("binding"), binding)
            val i = s.objOrNull("intermediate")!!
            assertEquals(i.str("aad"), String(Envelopes.aad("profile", s.str("kid")!!, binding), Charsets.UTF_8))
            val r = s.objOrNull("randomness")!!
            val rnd = SealRandomness(
                d(r.str("eph_private_d")!!), d(i.str("eph_public_point")!!), d(r.str("kem_m")!!),
                d(r.str("dek")!!), d(r.str("wrap_iv")!!), d(r.str("iv")!!),
            )
            val json = Envelopes.seal(KEY, "profile", binding, Bytes.utf8(Profiles.plaintext(item)), rnd)
            assertEquals(s.str("name"), s.str("envelope"), json)
            assertEquals(s.str("plaintext"), openEnvelope(json, "profile", binding))
        }
        // O envelope do contato com o dono de outro item não abre.
        val swapped = P.objOrNull("swapped_item")!!
        assertEquals("invalid_envelope", swapped.str("error"))
        assertOpenFails(swapped.str("envelope")!!, "profile", swapped.str("binding")!!)
    }

    @Test
    fun encryptsEveryKindAndKeepsOnlyTheMetadataInTheClear() {
        for (s in objs("seal")) {
            val kind = s.str("profile_kind")!!
            val uses = if (kind == "address") listOf("billing", "shipping") else null
            val e = Vault.encryptProfileItem(KEY, "veu_1", ProfileItemInput(kind, fields(s.str("plaintext")!!)), "Home", uses, now)
            assertTrue(ProfileFields.isItemId(e.id))
            assertEquals(s.str("plaintext"), openEnvelope(e.envelope, "profile", "veu_1:$kind:${e.id}"))
            // Um item não abre como outro tipo, de outro usuário final nem como outro item.
            assertOpenFails(e.envelope, "profile", "veu_2:$kind:${e.id}")
            assertOpenFails(e.envelope, "profile", "veu_1:$kind:${ProfileFields.newItemId()}")
            assertOpenFails(e.envelope, "profile", "veu_1:$kind")
            assertOpenFails(e.envelope, "contact", "veu_1")
            val given = Vault.encryptProfileItem(KEY, "veu_1", ProfileItemInput(kind, fields(s.str("plaintext")!!)), null, uses, now, s.str("item")!!)
            assertEquals(s.str("item"), given.id)
            assertEquals(s.str("plaintext"), openEnvelope(given.envelope, "profile", "veu_1:$kind:${s.str("item")}"))
            val body = Json.parse(e.toJson()).asObject()
            assertEquals(e.id, body.str("id"))
            assertEquals(kind, body.str("kind"))
            assertEquals("Home", body.str("label"))
            assertEquals(if (kind == "address") listOf("shipping", "billing") else null, body["uses"])
            assertEquals(if (kind == "loyalty") "LA" else null, body.str("program"))
            assertFalse(e.toJson().contains("Souza"))
        }
    }

    private fun assertOpenFails(json: String, kind: String, binding: String) {
        try {
            openEnvelope(json, kind, binding)
        } catch (e: IllegalStateException) {
            return
        }
        throw AssertionError("envelope opened")
    }

    @Test
    fun validatesBeforeSealing() {
        fun identity(vararg f: Pair<String, String>) = ProfileItemInput("identity", mapOf("given_name" to "Ana", *f))
        val bad = listOf(
            identity("cpf" to "52998224726") to ProfileProblem("cpf", "invalid_document"),
            identity("birth_date" to "1990-02-30") to ProfileProblem("birth_date", "invalid_birth_date"),
            identity("birth_date" to "1899-12-31") to ProfileProblem("birth_date", "invalid_birth_date"),
            identity("birth_date" to "2026-12-15") to ProfileProblem("birth_date", "invalid_birth_date"),
            identity("passport_number" to "FZ1", "passport_expiry" to "2026-12-13") to ProfileProblem("passport_expiry", "invalid_document_expiry"),
            identity("passport_country" to "BR") to ProfileProblem("passport_number", "invalid_document"),
            identity("passport_expiry" to "2027-01-01") to ProfileProblem("passport_number", "invalid_document"),
            ProfileItemInput("contact", mapOf("name" to "a".repeat(201))) to ProfileProblem("name", "invalid_field"),
            ProfileItemInput("contact", mapOf("name" to "Ana\u0007")) to ProfileProblem("name", "invalid_field"),
            ProfileItemInput("contact", mapOf("email" to "ana@b..co")) to ProfileProblem("email", "invalid_email"),
            identity("passport_number" to "FZ1", "passport_country" to "br") to ProfileProblem("passport_country", "invalid_country"),
            identity("nationality" to "BRA") to ProfileProblem("nationality", "invalid_country"),
            identity("gender" to "x") to ProfileProblem("gender", "invalid_gender"),
            identity("email" to "a@b.co") to ProfileProblem("email", "unknown_profile_field"),
            ProfileItemInput("traveler", mapOf("email" to "not an email")) to ProfileProblem("email", "invalid_email"),
            ProfileItemInput("contact", mapOf("phone" to "71 99999-0000")) to ProfileProblem("phone", "invalid_phone"),
            ProfileItemInput("address", mapOf("country" to "Brazil")) to ProfileProblem("country", "invalid_country"),
            ProfileItemInput("contact", mapOf("name" to "Ana\nSouza")) to ProfileProblem("name", "invalid_field"),
            ProfileItemInput("contact", mapOf("name" to " ")) to ProfileProblem("", "empty_profile_item"),
            ProfileItemInput("loyalty", mapOf("program" to "la", "account_number" to "1")) to ProfileProblem("program", "invalid_program"),
            ProfileItemInput("loyalty", mapOf("program" to "LATAMPASS9", "account_number" to "1")) to ProfileProblem("program", "invalid_program"),
            ProfileItemInput("loyalty", mapOf("program" to "LA")) to ProfileProblem("account_number", "invalid_field"),
        )
        for ((item, problem) in bad) {
            assertEquals(item.fields.toString(), problem, Profiles.validate(item, now))
            expectCode(problem.code) { Vault.encryptProfileItem(KEY, "veu_1", item, now = now) }
        }
        // Hoje vale como validade do passaporte e como nascimento; CPF com pontuação passa.
        assertNull(Profiles.validate(identity("passport_number" to "FZ1", "passport_expiry" to "2026-12-14", "birth_date" to "2026-12-14"), now))
        assertNull(Profiles.validate(identity("cpf" to "529.982.247-25"), now))
        assertNull(Profiles.validate(ProfileItemInput("contact", mapOf("name" to "a".repeat(200), "email" to "ana@b.c")), now))
        expectCode("invalid_profile_kind") { Vault.encryptProfileItem(KEY, "veu_1", ProfileItemInput("preferences", mapOf("seat" to "window")), now = now) }
        expectCode("invalid_profile_kind") { Vault.encryptProfileItem(KEY, "veu_1", ProfileItemInput("card", mapOf("name" to "a")), now = now) }
        val address = ProfileItemInput("address", mapOf("line1" to "Rua 1", "country" to "BR"))
        expectCode("invalid_uses") { Vault.encryptProfileItem(KEY, "veu_1", address, now = now) }
        expectCode("invalid_uses") { Vault.encryptProfileItem(KEY, "veu_1", address, uses = listOf("home"), now = now) }
        expectCode("invalid_uses") { Vault.encryptProfileItem(KEY, "veu_1", address, uses = listOf("billing", "billing"), now = now) }
        expectCode("invalid_uses") { Vault.encryptProfileItem(KEY, "veu_1", identity(), uses = listOf("billing"), now = now) }
        expectCode("invalid_label") { Vault.encryptProfileItem(KEY, "veu_1", identity(), label = "a".repeat(65), now = now) }
        expectCode("invalid_label") { Vault.encryptProfileItem(KEY, "veu_1", identity(), label = "Casa\nnova", now = now) }
        expectCode("missing_end_user") { Vault.encryptProfileItem(KEY, "", identity(), now = now) }
        expectCode("invalid_profile_item_id") { Vault.encryptProfileItem(KEY, "veu_1", identity(), now = now, id = "vpg_01jf3k5m6n7p8q9r0s1t2v3w4a") }
        assertFalse(ProfileItemInput("identity", mapOf("cpf" to "52998224725")).toString().contains("529"))
    }

    @Test
    fun bookingActionVectors() {
        val actions = objs("booking_actions")
        assertEquals(6, actions.size)
        assertEquals(2, actions.count { it["change_digest"] != null })
        for (a in actions) {
            val digest = a.str("change_digest")
            if (a.str("action") == "change") {
                @Suppress("UNCHECKED_CAST")
                val adds = (a["add_slices"] as List<Map<String, Any?>>).map { BookingSlice(null, it.str("origin")!!, it.str("destination")!!, it.str("departure_date")) }
                val change = Bookings.changeText(strings(a["remove_slices"]), adds, a.long("new_total_minor"), a.long("penalty_minor"))
                assertEquals(a.str("change_text"), change)
                assertEquals(digest, Bookings.changeDigest(change))
            }
            val text = Bookings.bookingText(
                a.str("action")!!, a.str("purchase")!!, a.str("reference")!!, a.long("refund_minor")!!, a.str("refund_to"),
                a.str("currency")!!, digest, a.long("issued_at")!!,
            )
            assertEquals(a.str("text"), text)
            assertTrue(verify(publicFromSpki(deviceSpki), text, d(a.str("signature_raw")!!)))
            // O aparelho monta o mesmo texto do JSON da ação, o mesmo que a tela mostra.
            @Suppress("UNCHECKED_CAST")
            val legs = (a["add_slices"] as List<Map<String, Any?>>?)?.let { l ->
                Json.Raw(l.joinToString(",", "[", "]") { Json.obj(*it.toList().toTypedArray()) })
            }
            val fields = a.filterKeys { it != "reference" && it != "add_slices" } + ("id" to a.str("reference")) + ("add_slices" to legs)
            val json = Json.obj(*fields.toList().toTypedArray())
            assertEquals(a.str("text"), Bookings.bookingText(BookingActionRequest.fromJson(json), a.long("issued_at")!!))
        }
        val hex = "0".repeat(64)
        expectCode("invalid_booking_action") { Bookings.bookingText("refund", "vpur_1", "vta_1", 1, null, "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "vta_1", -1, null, "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "vta_1", 1, null, "usd", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "", 1, null, "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "vta_1", 1, "Card", "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "vta_1", 1, "", "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("cancel", "vpur_1", "vta_1", 1, null, "USD", hex, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("change", "vpur_1", "vta_1", 1, null, "USD", null, 1) }
        expectCode("invalid_booking_action") { Bookings.bookingText("change", "vpur_1", "vta_1", 1, null, "USD", hex.uppercase().replace('0', 'A'), 1) }
        val leg = BookingSlice(null, "GRU", "LIS", "2027-03-12")
        Bookings.changeText(listOf("sli_1"), listOf(leg), null, null)
        for (
            (remove, add) in listOf(
                emptyList<String>() to listOf(leg),
                listOf("sli_1") to emptyList(),
                listOf("sli-1") to listOf(leg),
                listOf("sli_1") to listOf(leg.copy(origin = "gru")),
                listOf("sli_1") to listOf(leg.copy(destination = "LISB")),
                listOf("sli_1") to listOf(leg.copy(date = null)),
                listOf("sli_1") to listOf(leg.copy(date = "12/03/2027")),
            )
        ) {
            expectCode("invalid_booking_action") { Bookings.changeText(remove, add, 1, 0) }
        }
        expectCode("invalid_booking_action") { Bookings.changeText(listOf("sli_1"), listOf(leg), -1, 0) }
        expectCode("invalid_booking_action") { Bookings.changeText(listOf("sli_1"), listOf(leg), 1, -1) }
    }

    @Test
    fun signsTheBookingAction() {
        val key = SoftwareDeviceKey.generate()
        val action = BookingActionRequest.fromJson(
            """{"id":"vta_1","object":"vault.booking_action","action":"cancel","purchase":"vpur_1","status":"quoted",""" +
                """"refund_minor":16240,"refund_to":"card","currency":"USD"}""",
        )
        val signed = Bookings.signBookingAction(key, "vdev_1", action, now)
        val text = Bookings.bookingText("cancel", "vpur_1", "vta_1", 16240, "card", "USD", null, now.epochSecond)
        assertTrue(verify(publicFromSpki(key.publicKey()), text, d(signed.signature)))
        expectCode("change_requires_payment") {
            Bookings.signBookingAction(key, "vdev_1", action.copy(action = "change", refundMinor = 0, extraMinor = 500), now)
        }
        // Ação fechada nunca é assinada de novo, com o código da API; confirming (tentativa incerta) assina.
        for (status in listOf("confirmed", "failed", "expired")) {
            expectCode("booking_action_closed") { Bookings.signBookingAction(key, "vdev_1", action.copy(status = status), now) }
        }
        Bookings.signBookingAction(key, "vdev_1", action.copy(status = "confirming"), now)
        // Alteração: a linha change sai dos trechos e valores que a tela mostra; sem data no trecho novo não assina.
        val change = action.copy(
            action = "change", refundMinor = 0, refundTo = null, newTotalMinor = 98000, penaltyMinor = 7500,
            removeSlices = listOf("sli_back"), addSlices = listOf(BookingSlice("sli_new", "LIS", "GRU", "2027-03-19")),
        )
        val changed = Bookings.signBookingAction(key, "vdev_1", change, now)
        val digest = Bookings.changeDigest("remove:sli_back\nadd:LIS|GRU|2027-03-19\nnew_total:98000\npenalty:7500")
        val changeText = Bookings.bookingText("change", "vpur_1", "vta_1", 0, null, "USD", digest, now.epochSecond)
        assertTrue(changeText.contains("\nrefund_to:none\ncurrency:USD\nchange:$digest\nissued_at:"))
        assertTrue(verify(publicFromSpki(key.publicKey()), changeText, d(changed.signature)))
        expectCode("invalid_booking_action") {
            Bookings.signBookingAction(key, "vdev_1", change.copy(addSlices = listOf(BookingSlice("sli_new", "LIS", "GRU"))), now)
        }
        expectCode("invalid_booking_action") { Bookings.signBookingAction(key, "vdev_1", change.copy(removeSlices = emptyList()), now) }
        expectCode("invalid_booking_action") { BookingActionRequest.fromJson("[]") }
        expectCode("invalid_booking_action") { BookingActionRequest.fromJson("""{"id":"vta_1"}""") }
    }

    @Test
    fun bookingActionWithAMistypedFieldIsRejected() {
        val base = """"id":"vta_1","action":"change","purchase":"vpur_1","refund_minor":0,"currency":"USD""""
        assertEquals(null, BookingActionRequest.fromJson("""{$base,"status":null,"extra_minor":null,"refund_to":null}""").status)
        for (field in listOf(""""extra_minor":"500"""", """"new_total_minor":"x"""", """"penalty_minor":true""", """"status":7""", """"refund_to":1""")) {
            expectCode("invalid_booking_action") { BookingActionRequest.fromJson("{$base,$field}") }
        }
    }

    @Test
    fun refundAsAirlineCreditShowsItsOwnLabel() {
        val json = """{"id":"vta_1","action":"cancel","purchase":"vpur_1","status":"quoted","refund_minor":16240,"currency":"USD","refund_to":"voucher"}"""
        val voucher = BookingActionRequest.fromJson(json)
        assertEquals("voucher", voucher.refundTo)
        assertEquals("Goes back as credit with the airline" to "$162.40", BookingActionFormState(voucher, locale = "en").refundRow)
        assertEquals("Volta como crédito na companhia aérea", BookingActionFormState(voucher, locale = "pt").refundRow!!.first)
        assertEquals("Vuelve como crédito en la aerolínea", BookingActionFormState(voucher, locale = "es").refundRow!!.first)
        for (to in listOf("original_form_of_payment", "card")) {
            assertEquals("Back to your card", BookingActionFormState(voucher.copy(refundTo = to), locale = "en").refundRow!!.first)
        }
    }

    @Test
    fun refundDestinationsCannotBeChanged() {
        assertEquals(listOf("original_form_of_payment", "card", "voucher"), Bookings.REFUND_DESTINATIONS)
        // A lista pública não pode ser alterada por quem integra, nem por cast para MutableList.
        @Suppress("UNCHECKED_CAST")
        val mutable = Bookings.REFUND_DESTINATIONS as MutableList<String>
        try {
            mutable[0] = "balance"
            throw AssertionError("REFUND_DESTINATIONS accepted a set")
        } catch (_: UnsupportedOperationException) {
        }
        assertEquals("original_form_of_payment", Bookings.REFUND_DESTINATIONS[0])
    }

    @Test
    fun refundWithoutAKnownDestinationIsNeverShownNorSigned() {
        val key = SoftwareDeviceKey.generate()
        val base = BookingActionRequest("vta_1", "cancel", "vpur_1", 16240, "USD", "quoted", refundTo = "card")
        // Reembolso acima de zero só vai para o cartão ou vira crédito na companhia; o resto é ação torta.
        for (to in listOf("balance", null, "")) {
            val bad = base.copy(refundTo = to)
            expectCode("invalid_booking_action") { BookingActionFormState(bad, locale = "en") }
            expectCode("invalid_booking_action") { Bookings.signBookingAction(key, "vdev_1", bad, now) }
        }
        // Nada volta: refund_to nulo assina none; um valor qualquer é aceito e a tela diz que nada volta.
        for (to in listOf(null, "card")) {
            val zero = base.copy(refundMinor = 0, refundTo = to)
            val form = BookingActionFormState(zero, locale = "en")
            assertNull(form.refundRow)
            assertEquals("Nothing goes back to your card.", form.noRefundText)
            val signed = Bookings.signBookingAction(key, "vdev_1", zero, now)
            val text = Bookings.bookingText("cancel", "vpur_1", "vta_1", 0, to, "USD", null, now.epochSecond)
            assertTrue(verify(publicFromSpki(key.publicKey()), text, d(signed.signature)))
        }
    }

    @Test
    fun profileRoleKeepsTheKindOutOfEquality() {
        val withKind = ProfileRole("contact", "vpi_1", listOf("name"), "contact")
        assertEquals("contact", withKind.kind)
        assertEquals(ProfileRole("contact", "vpi_1", listOf("name")), withKind)
        assertEquals(ProfileRole("contact", "vpi_1", listOf("name")).hashCode(), withKind.hashCode())
        assertNull(ProfileRole("contact", "vpi_1", listOf("name")).kind)
        assertEquals("Contact", VaultStrings.kindText("en", withKind.kind!!))
    }

    @Test
    fun bookingChangeShowsWhatChanges() {
        val travel = """{"summary":{"kind":"flight","owner":"TP","slices":[""" +
            """{"id":"sli_out","origin":"GRU","destination":"LIS","segments":[{"departing_at":"2027-03-10T22:05:00"}]},""" +
            """{"id":"sli_back","origin":"LIS","destination":"GRU","segments":[{"departing_at":"2027-03-17T11:00:00"}]}],"passengers":1},""" +
            """"booking_reference":"ABC123","status":"booked","actions":[]}"""
        val change = """{"id":"vta_2","object":"vault.booking_action","action":"change","kind":"flight","purchase":"vpur_1",""" +
            """"status":"quoted","refund_minor":1500,"refund_to":"original_form_of_payment","extra_minor":0,"currency":"USD","new_total_minor":98000,"penalty_minor":7500,""" +
            """"remove_slices":["sli_back"],"add_slices":[{"id":"sli_new","origin":"LIS","destination":"GRU",""" +
            """"segments":[{"departing_at":"2027-03-19T09:30:00"}]}]}"""
        val en = BookingActionFormState(BookingActionRequest.fromJson(change, travel), locale = "en")
        assertEquals("GRU → LIS 2027-03-10, LIS → GRU 2027-03-17", en.bookingText)
        assertEquals(listOf("LIS → GRU 2027-03-17"), en.leavingLegs)
        assertEquals(listOf("LIS → GRU 2027-03-19"), en.joiningLegs)
        assertEquals("New total" to "$980.00", en.newTotalRow)
        assertEquals("$75.00", en.penalty)
        assertEquals("Back to your card" to "$15.00", en.refundRow)
        // Sem o travel: trecho que sai pelo id, e nenhuma reserva para mostrar.
        val bare = BookingActionFormState(BookingActionRequest.fromJson(change), locale = "pt")
        assertNull(bare.bookingText)
        assertEquals(listOf("sli_back"), bare.leavingLegs)
        assertEquals("Novo total", bare.newTotalRow!!.first)
        assertTrue(bare.newTotalRow!!.second, bare.newTotalRow!!.second.contains("980,00"))
        // Cancelamento não tem total novo, multa nem trechos.
        val cancel = BookingActionFormState(
            BookingActionRequest.fromJson("""{"id":"vta_1","action":"cancel","purchase":"vpur_1","status":"quoted","refund_minor":16240,"refund_to":"card","currency":"USD"}""", travel),
            locale = "en",
        )
        assertNull(cancel.newTotalRow)
        assertNull(cancel.penalty)
        assertTrue(cancel.leavingLegs.isEmpty() && cancel.joiningLegs.isEmpty())
        assertEquals("GRU → LIS 2027-03-10, LIS → GRU 2027-03-17", cancel.bookingText)
        val stay = """{"summary":{"kind":"stay","accommodation":{"name":"Hotel Sol"},"check_in_date":"2027-03-10","check_out_date":"2027-03-12","guests":2}}"""
        assertEquals("Hotel Sol, 2027-03-10 → 2027-03-12", BookingSummary.fromJson(stay)!!.text)
        expectCode("invalid_booking_action") { BookingActionRequest.fromJson(change, "not json") }
    }

    private fun challengeFields(c: Map<String, Any?>): ApprovalChallenge {
        val f = c.objOrNull("fields")!!
        @Suppress("UNCHECKED_CAST")
        val roles = (f["profile"] as List<Map<String, Any?>>).map { ProfileRole(it.str("role")!!, it.str("item")!!, strings(it["types"])) }
        return ApprovalChallenge(
            purchase = f.str("purchase")!!, attempt = f.long("attempt")!!.toInt(), endUser = f.str("end_user")!!,
            card = f.str("card")!!, store = f.str("store")!!, amount = f.long("amount")!!, currency = f.str("currency")!!,
            items = f.str("items")!!, nonce = f.str("nonce")!!, expiresAt = f.long("expires_at")!!,
            profile = roles,
        )
    }

    @Test
    fun challengeVectors() {
        val cs = objs("challenges")
        assertEquals(3, cs.size)
        for (c in cs) {
            @Suppress("UNCHECKED_CAST")
            val items = (c["item_list"] as List<Map<String, Any?>>).map {
                PurchaseItem(it.str("name")!!, it.long("quantity")!!, it.long("unit_amount_minor")!!, it.str("url"))
            }
            assertEquals(c.str("items_hash"), Challenges.itemsHash(items))
            val parsed = Challenges.parse(c.str("text")!!)
            assertEquals(challengeFields(c), parsed)
            assertEquals(c.str("text"), Challenges.encode(parsed))
        }
        val flight = Challenges.parse(cs[0].str("text")!!)
        assertEquals(listOf("contact", "passenger", "passenger", "loyalty"), flight.profile!!.map { it.base })
        assertEquals(listOf(null, 1, 2, 1), flight.profile!!.map { it.number })
        assertEquals(listOf("name", "gender", "birth_date", "passport"), flight.profile!![1].types)
        assertFalse(cs.any { it.str("text")!!.contains("\ngrant:") })
    }

    @Test
    fun invalidChallengeVectors() {
        val bad = P["invalid_challenges"] as List<*>
        assertEquals(11, bad.size)
        for (t in bad) expectCode("invalid_challenge") { Challenges.parse(t as String) }
        val base = challengeFields(objs("challenges")[1])
        // Sem perfil o texto é o de antes, sem a linha.
        assertFalse(Challenges.encode(base.copy(profile = null)).contains("profile"))
        expectCode("invalid_challenge") { Challenges.encode(base.copy(profile = emptyList())) }
        expectCode("invalid_challenge") { Challenges.encode(base.copy(profile = base.profile!!.reversed())) }
        val a = "vpi_01jf3k5m6n7p8q9r0s1t2v3w4a"
        for (bad in listOf(
            ProfileRole("passenger.10", a, listOf("name")),
            ProfileRole("contact", a, emptyList()),
            ProfileRole("contact", a, listOf("email", "name")),
            ProfileRole("contact", a, listOf("name", "name")),
            ProfileRole("contact", a, listOf("name", "visa")),
            ProfileRole("contact", a, listOf("passport")),
            ProfileRole("shipping_address", a, listOf("name")),
            ProfileRole("loyalty.1", a, listOf("name")),
            ProfileRole("contact", "vpi_01JF3K5M6N7P8Q9R0S1T2V3W4A", listOf("name")),
        )) {
            expectCode("invalid_challenge") { Challenges.encode(base.copy(profile = listOf(bad))) }
        }
        // A mesma fidelidade pode valer para dois passageiros; um viajante leva e-mail e telefone.
        val loyalty = listOf(
            ProfileRole("passenger.1", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4c", listOf("name", "email", "passport")),
            ProfileRole("loyalty.1", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4e", listOf("account")),
            ProfileRole("loyalty.2", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4e", listOf("account")),
        )
        assertEquals(loyalty, Challenges.parse(Challenges.encode(base.copy(profile = loyalty))).profile)
    }

    private fun purchaseFor(c: Map<String, Any?>, extra: String = ""): PurchaseForApproval {
        val f = c.objOrNull("fields")!!
        val items = (c["item_list"] as List<*>).joinToString(",") {
            val i = it.asObject()
            Json.obj("name" to i.str("name"), "quantity" to i.long("quantity"), "unit_amount_minor" to i.long("unit_amount_minor"), "url" to i.str("url"))
        }
        val json = """{"id":"${f.str("purchase")}","status":"requires_approval","attempt":1,"end_user":"${f.str("end_user")}",""" +
            """"card":"${f.str("card")}","store":"${f.str("store")}","amount_minor":${f.long("amount")},"currency":"${f.str("currency")}",""" +
            """"cvv_required":true,"items":[$items],"approval":{"challenge":${Json.quote(c.str("text")!!)}}$extra}"""
        return PurchaseForApproval.fromJson(json)
    }

    @Test
    fun checksTheProfileAgainstThePurchase() {
        val c = objs("challenges")[0]
        val before = Instant.ofEpochSecond(1796400000)
        val roles = """[{"role":"contact","item":"vpi_01jf3k5m6n7p8q9r0s1t2v3w4a","kind":"contact","types":["name","email","phone"]},""" +
            """{"role":"passenger.1","item":"vpi_01jf3k5m6n7p8q9r0s1t2v3w4c","kind":"identity","types":["name","gender","birth_date","passport"]},""" +
            """{"role":"passenger.2","item":"vpi_01jf3k5m6n7p8q9r0s1t2v3w4d","kind":"traveler","types":["name","email","phone","gender","birth_date","passport"]},""" +
            """{"role":"loyalty.1","item":"vpi_01jf3k5m6n7p8q9r0s1t2v3w4e","kind":"loyalty","types":["account"]}]"""
        val ok = purchaseFor(c, ""","profile":$roles""")
        assertEquals(4, ok.profile!!.get().size)
        // O kind do JSON da compra fica no papel para o kindText, fora da igualdade com o desafio.
        assertEquals(listOf("contact", "identity", "traveler", "loyalty"), ok.profile!!.get().map { it.kind })
        Vault.checkChallenge(ok, before)
        // Sem os campos no JSON vale o desafio; com eles, têm de bater.
        Vault.checkChallenge(purchaseFor(c), before)
        val swapped = roles.replace("w4c", "w4X").replace("w4d", "w4c").replace("w4X", "w4d")
        expectCode("challenge_mismatch") { Vault.checkChallenge(purchaseFor(c, ""","profile":$swapped"""), before) }
        // Os mesmos papéis em outra ordem que a do desafio não batem: a compra traz os papéis na ordem assinada.
        val parts = roles.removePrefix("[").removeSuffix("]").split("},{")
        val reordered = "[{" + listOf(parts[1], parts[0].removePrefix("{"), parts[2], parts[3].removeSuffix("}")).joinToString("},{") + "}]"
        expectCode("challenge_mismatch") { Vault.checkChallenge(purchaseFor(c, ""","profile":$reordered"""), before) }
        // Um tipo a mais do que o assinado também não bate.
        val moreTypes = roles.replace("""["name","gender","birth_date","passport"]""", """["name","gender","birth_date","cpf","passport"]""")
        expectCode("challenge_mismatch") { Vault.checkChallenge(purchaseFor(c, ""","profile":$moreTypes"""), before) }
        expectCode("challenge_mismatch") { Vault.checkChallenge(purchaseFor(c, ""","profile":null"""), before) }
        expectCode("invalid_purchase") { purchaseFor(c, ""","profile":[{"role":"contact","item":"vpi_01jf3k5m6n7p8q9r0s1t2v3w4a"}]""") }
        val key = SoftwareDeviceKey.generate()
        val s = ApprovalFormState(ok, "Acme", "en", before)
        assertEquals("Goes to the store or partner", s.sharesTitle)
        assertEquals(
            listOf(
                ProfileShareRow("Contact", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4a", listOf("Name", "Email", "Phone")),
                ProfileShareRow("Passenger 1", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4c", listOf("Name", "Gender on the document", "Date of birth", "Passport number, country and expiry")),
                ProfileShareRow("Passenger 2", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4d", listOf("Name", "Email", "Phone", "Gender on the document", "Date of birth", "Passport number, country and expiry")),
                ProfileShareRow("Loyalty account 1", "vpi_01jf3k5m6n7p8q9r0s1t2v3w4e", listOf("Loyalty number")),
            ),
            s.sharesRows,
        )
        assertEquals("Only these details go, and only now, when you approve. The values stay encrypted until then.", s.sharesNote)
        s.onCvvChange("123")
        val a = s.approve(key, "vdev_1", KEY, before)
        assertTrue(verify(publicFromSpki(key.publicKey()), c.str("text")!!, d(a.signature)))
        val pt = ApprovalFormState(purchaseFor(objs("challenges")[1]), locale = "pt", now = before)
        assertEquals(listOf("Contato", "Endereço de entrega"), pt.sharesRows.map { it.role })
        assertEquals(listOf("Endereço"), pt.sharesRows[1].fields)
        assertEquals("Vai para a loja ou parceiro", pt.sharesTitle)
    }

    @Test
    fun approvalWithoutProfileShowsNoShares() {
        val items = VaultTest.ITEMS
        val challenge = Challenges.encode(
            ApprovalChallenge("vpur_1", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", Challenges.itemsHash(items), "A".repeat(43), 1796400000),
        )
        assertFalse(challenge.contains("profile"))
        val p = PurchaseForApproval("vpur_1", "requires_approval", 1, "veu_1", "vcard_1", "everyday.mowave.test", 2599, "USD", false, items, challenge)
        val s = ApprovalFormState(p, locale = "en", now = Instant.parse("2026-12-04T12:00:00Z"))
        assertNull(s.sharesTitle)
        assertNull(s.sharesNote)
        assertTrue(s.sharesRows.isEmpty())
    }

    @Test
    fun stringsInThreeLocales() {
        for (l in listOf("en", "pt", "es")) {
            for (type in ProfileFields.FIELD_TYPES) assertTrue(VaultStrings.fieldTypeText(l, type).isNotBlank())
            for (role in listOf("contact", "shipping_address", "billing_address", "identity", "passenger.3", "guest.2", "loyalty.1")) {
                val t = VaultStrings.roleText(l, role)
                assertFalse(t, t.contains("{n}"))
            }
        }
        assertEquals("Passenger 3", VaultStrings.roleText("en", "passenger.3"))
        assertEquals("Hóspede 2", VaultStrings.roleText("pt", "guest.2"))
        assertEquals("Cuenta de fidelidad 1", VaultStrings.roleText("es", "loyalty.1"))
        assertEquals("Date of birth", VaultStrings.fieldTypeText("en", "birth_date"))
        assertEquals("Número, país e validade do passaporte", VaultStrings.fieldTypeText("pt", "passport"))
        assertEquals("Número de fidelidad", VaultStrings.fieldTypeText("es", "account"))
        assertEquals("Check the document number.", VaultStrings.profileErrorText("en", "invalid_document"))
        assertEquals("Esse passaporte está vencido.", VaultStrings.profileErrorText("pt", "invalid_document_expiry"))
        assertEquals("Usa el código del país de dos letras.", VaultStrings.profileErrorText("es", "invalid_country"))
        assertEquals("Confira a data de nascimento.", VaultStrings.profileErrorText("pt", "invalid_birth_date"))
        assertEquals("Choose the gender on the document.", VaultStrings.profileErrorText("en", "invalid_gender"))
        assertNull(VaultStrings.profileErrorText("en", "invalid_email"))
        // Nome do tipo do item: texto kind_* do strings.json quando houver, senão o tipo em inglês.
        for (l in listOf("en", "pt", "es")) {
            for (k in listOf("contact", "address", "identity", "traveler", "loyalty")) assertTrue(VaultStrings.kindText(l, k).isNotBlank())
        }
        assertEquals("Traveler", VaultStrings.kindText("en", "traveler"))
        assertEquals("custom", VaultStrings.kindText("en", "custom"))
        assertNull(VaultStrings.textOrNull("en", "no_such_key"))
    }

    @Test
    fun bookingFormInThreeLocales() {
        val cancel = BookingActionRequest("vta_1", "cancel", "vpur_1", 16240, "USD", "quoted", refundTo = "card")
        val en = BookingActionFormState(cancel, locale = "en-US")
        assertEquals("Cancel booking", en.title)
        assertEquals("Back to your card" to "$162.40", en.refundRow)
        assertNull(en.noRefundText)
        assertEquals("Confirm", en.confirmLabel)
        assertEquals("Not now", en.declineLabel)
        val change = cancel.copy(action = "change", refundMinor = 0, currency = "BRL")
        val pt = BookingActionFormState(change, locale = "pt-BR")
        assertEquals("Alterar reserva", pt.title)
        assertNull(pt.refundRow)
        assertEquals("Nada volta para o seu cartão.", pt.noRefundText)
        assertEquals("Confirmar", pt.confirmLabel)
        val es = BookingActionFormState(cancel.copy(currency = "BRL"), locale = "es")
        assertEquals("Cancelar reserva", es.title)
        assertEquals("Vuelve a tu tarjeta", es.refundRow!!.first)
        assertTrue(es.refundRow!!.second, es.refundRow!!.second.contains("162,40"))
        val key = SoftwareDeviceKey.generate()
        val signed = en.confirm(key, "vdev_1", now)
        val text = Bookings.bookingText("cancel", "vpur_1", "vta_1", 16240, "card", "USD", null, now.epochSecond)
        assertTrue(verify(publicFromSpki(key.publicKey()), text, d(signed.signature)))
        expectCode("booking_action_closed") { BookingActionFormState(cancel.copy(status = "confirmed")) }
        expectCode("invalid_booking_action") { BookingActionFormState(cancel.copy(action = "refund")) }
    }
}
