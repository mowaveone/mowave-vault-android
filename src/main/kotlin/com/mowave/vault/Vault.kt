package com.mowave.vault

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The end user's consent to keep the card (credential on file, Terms 14.3). */
data class Consent(val version: String, val acceptedAt: String) {
    val accepted: Boolean = true

    internal fun toJson(): String = Json.obj("accepted" to true, "version" to version, "accepted_at" to acceptedAt)
}

/** Body of POST /v1/vault/cards. It carries no card data in the clear. */
data class CardEnrollment(
    val endUser: String,
    val envelope: String,
    val consent: Consent,
    val nickname: String? = null,
) {
    fun toJson(): String =
        Json.obj("end_user" to endUser, "envelope" to envelope, "consent" to Json.Raw(consent.toJson()), "nickname" to nickname)
}

/** Delivery contact. Every field is optional; empty ones are left out. toString shows nothing. */
class ContactInput @JvmOverloads constructor(
    val name: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val addressLine1: String? = null,
    val city: String? = null,
    val state: String? = null,
    val postalCode: String? = null,
    /** ISO 3166-1 alpha-2. */
    val country: String? = null,
    /** For flights and stores that ask: `cpf`, `passport` or `national_id`. */
    val documentType: String? = null,
    val documentNumber: String? = null,
    /** YYYY-MM-DD. */
    val birthDate: String? = null,
    /** Country that issued the document, ISO 3166-1 alpha-2. */
    val documentCountry: String? = null,
    /** YYYY-MM-DD, today or later. */
    val documentExpiry: String? = null,
    /** As on the document, for airlines: `m` or `f`. */
    val gender: String? = null,
) {
    override fun toString(): String = "ContactInput(redacted)"
}

/** Body of POST /v1/vault/contacts. Only [label] is in the clear. */
data class ContactEnrollment(val endUser: String, val envelope: String, val label: String? = null) {
    fun toJson(): String = Json.obj("end_user" to endUser, "envelope" to envelope, "label" to label)
}

/** The parts of the purchase (GET /v1/vault/purchases/{id}) the approval reads. */
data class PurchaseForApproval(
    val id: String,
    val status: String,
    val attempt: Int,
    val endUser: String,
    val card: String,
    val store: String,
    val amountMinor: Long,
    val currency: String,
    val cvvRequired: Boolean,
    val items: List<PurchaseItem>? = null,
    /** `approval.challenge`, the text the device signs. */
    val challenge: String? = null,
    /** True when the store showed a higher price: the items and the challenge carry the store price. */
    val priceChanged: Boolean = false,
    /** `approval.reason`: new, price_changed or installment_interest (the installment interest went above the approved total). */
    val approvalReason: String? = null,
    /** Installments, 1 when paid at once, null when the JSON did not carry it. The approval screen shows the number from the signed challenge. */
    val installments: Int? = null,
    /** queued, running, paying or awaiting_bank, only while status is processing. awaiting_bank: the end user approves the payment in their bank app. */
    val stage: String? = null,
    /**
     * Subscription renewal as the purchase JSON carried it: null when the JSON had no `recurring` field,
     * empty when it was JSON null. When present it has to match the signed challenge.
     */
    val recurring: java.util.Optional<Recurring>? = null,
    /**
     * `restricted_category` as the purchase JSON carried it: null when absent, empty when JSON null.
     * When present it has to match the category line of the signed challenge.
     */
    val restrictedCategory: java.util.Optional<String>? = null,
    /**
     * `profile` roles as the purchase JSON carried them (role, item and field types; the kind is not
     * signed): null when absent, empty when JSON null. When present they have to match the profile
     * line of the signed challenge.
     */
    val profile: java.util.Optional<List<ProfileRole>>? = null,
) {
    companion object {
        /** Reads the JSON of GET /v1/vault/purchases/{id} as your server forwarded it. */
        @JvmStatic
        fun fromJson(json: String): PurchaseForApproval {
            val o = Json.parse(json).asObject()
            fun bad(): Nothing = throw VaultError("invalid_purchase", "The purchase JSON is missing fields.")
            @Suppress("UNCHECKED_CAST")
            val items = (o["items"] as? List<Any?>)?.map {
                val i = it.asObject()
                PurchaseItem(i.str("name") ?: bad(), i.long("quantity") ?: bad(), i.long("unit_amount_minor") ?: bad(), i.str("url"))
            }
            return PurchaseForApproval(
                id = o.str("id") ?: bad(),
                status = o.str("status") ?: bad(),
                attempt = o.long("attempt")?.toInt() ?: bad(),
                endUser = o.str("end_user") ?: bad(),
                card = o.str("card") ?: bad(),
                store = o.str("store") ?: bad(),
                amountMinor = o.long("amount_minor") ?: bad(),
                currency = o.str("currency") ?: bad(),
                cvvRequired = o.bool("cvv_required") ?: false,
                items = items,
                challenge = o.objOrNull("approval")?.str("challenge"),
                priceChanged = o.bool("price_changed") ?: false,
                approvalReason = o.objOrNull("approval")?.str("reason"),
                installments = o.long("installments")?.toInt(),
                stage = o.str("stage"),
                recurring = if (!o.containsKey("recurring")) {
                    null
                } else {
                    java.util.Optional.ofNullable(
                        o["recurring"]?.let {
                            val r = it.asObject()
                            Recurring(
                                r.long("amount_minor") ?: bad(),
                                r.str("interval") ?: bad(),
                                r.long("interval_count")?.toInt() ?: bad(),
                            )
                        },
                    )
                },
                restrictedCategory = if (!o.containsKey("restricted_category")) {
                    null
                } else {
                    java.util.Optional.ofNullable(o["restricted_category"]?.let { it as? String ?: bad() })
                },
                profile = if (!o.containsKey("profile")) {
                    null
                } else {
                    java.util.Optional.ofNullable(
                        o["profile"]?.let { list ->
                            (list as? List<*> ?: bad()).map {
                                val r = it.asObject()
                                val types = (r["types"] as? List<*> ?: bad()).map { t -> t as? String ?: bad() }
                                ProfileRole(r.str("role") ?: bad(), r.str("item") ?: bad(), types, r["kind"]?.let { k -> k as? String ?: bad() })
                            }
                        },
                    )
                },
            )
        }
    }
}

/** Body of POST /v1/vault/purchases/{id}/approve. */
data class Approval(val device: String, val signature: String, val cvv: String? = null) {
    fun toJson(): String = Json.obj("device" to device, "signature" to signature, "cvv" to cvv)

    override fun toString(): String = "Approval(device=$device, cvv=${if (cvv != null) "sealed" else "none"})"
}

// Operações do app: cifrar cartão e contato, aprovar compra. Nada aqui fala com a API: o
// resultado vai para o servidor do cliente, que chama a API com a chave secreta.
object Vault {
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val COUNTRY = Regex("^[A-Z]{2}$")
    private val CVV = Regex("^[0-9]{3,4}$")

    /**
     * Validates and encrypts the card for [endUser]. Nothing is encrypted unless the end user
     * ticked the consent ([consentAccepted]). The card goes out as envelope version 2 and lists the
     * device keys allowed to approve purchases with it: [device], the key of this device, and
     * [otherDeviceKeys], public keys (SPKI in base64url) of the same end user's other devices, up to
     * 5 in all. A device that is not in the list needs the card saved again on it.
     */
    @JvmStatic
    @JvmOverloads
    fun encryptCard(
        encryptionKey: EncryptionKey,
        endUser: String,
        card: CardInput,
        consentAccepted: Boolean,
        device: DeviceKey,
        otherDeviceKeys: List<String> = emptyList(),
        consentAcceptedAt: Instant? = null,
        nickname: String? = null,
        now: Instant = Instant.now(),
    ): CardEnrollment {
        if (!consentAccepted) {
            throw VaultError("consent_required", "The end user must accept storing the card before it is encrypted.")
        }
        if (endUser.isEmpty()) throw VaultError("missing_end_user", "endUser is required.")
        Cards.validate(card, now)?.let { throw VaultError(it, "The card did not pass validation.") }
        if (nickname != null && (nickname.isBlank() || nickname.length > 64)) {
            throw VaultError("invalid_nickname", "nickname has 1 to 64 characters.")
        }
        val dkh = deviceKeyHashes(device, otherDeviceKeys)
        val plain = Bytes.utf8(Cards.plaintext(card, dkh))
        try {
            val envelope = Envelopes.seal(encryptionKey, EnvelopeKind.CARD, endUser, plain, Envelopes.CARD_VERSION)
            return CardEnrollment(endUser, envelope, Consent(VaultStrings.CONSENT_VERSION, ISO.format(consentAcceptedAt ?: now)), nickname)
        } finally {
            Bytes.wipe(plain)
        }
    }

    /** Chave deste aparelho primeiro, depois as outras; base64url inválido vira invalid_device_key. */
    private fun deviceKeyHashes(device: DeviceKey, others: List<String>): List<String> {
        val spkis = listOf(device.publicKeySpki()) + others.map {
            try {
                Bytes.fromB64url(it)
            } catch (e: Exception) {
                throw VaultError("invalid_device_key", "A device key is not an uncompressed P-256 SPKI.")
            }
        }
        return DeviceKeys.hashes(spkis)
    }

    private val CONTACT_FIELDS: List<Pair<String, (ContactInput) -> String?>> = listOf(
        "name" to { c -> c.name },
        "email" to { c -> c.email },
        "phone" to { c -> c.phone },
        "address_line1" to { c -> c.addressLine1 },
        "city" to { c -> c.city },
        "state" to { c -> c.state },
        "postal_code" to { c -> c.postalCode },
        "country" to { c -> c.country },
        "document_type" to { c -> c.documentType },
        "document_number" to { c -> c.documentNumber },
        "document_country" to { c -> c.documentCountry },
        "document_expiry" to { c -> c.documentExpiry },
        "birth_date" to { c -> c.birthDate },
        "gender" to { c -> c.gender },
    )

    private val CPF = Regex("^[0-9]{3}\\.?[0-9]{3}\\.?[0-9]{3}-?[0-9]{2}$")
    private val OTHER_DOCUMENT = Regex("^[A-Za-z0-9][A-Za-z0-9 ./-]{0,39}$")
    private val DATE = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})$")

    /** CPF check digits (with or without dots and hyphen). */
    @JvmStatic
    fun validCpf(value: String): Boolean {
        if (!CPF.matches(value)) return false
        val d = value.filter { it.isDigit() }.map { it - '0' }
        if (d.all { it == d[0] }) return false
        for (n in listOf(9, 10)) {
            var sum = 0
            for (i in 0 until n) sum += d[i] * (n + 1 - i)
            if (sum * 10 % 11 % 10 != d[n]) return false
        }
        return true
    }

    /** Document number for the type: CPF with its check digits; others 1 to 40 letters, digits, spaces, dots, slashes or hyphens. */
    @JvmStatic
    fun validDocument(type: String, number: String): Boolean = when (type) {
        "cpf" -> validCpf(number)
        "passport", "national_id" -> OTHER_DOCUMENT.matches(number)
        else -> false
    }

    /** A YYYY-MM-DD date that exists, from 1900 to 2100, or null. */
    private fun date(value: String): java.time.LocalDate? {
        val m = DATE.matchEntire(value) ?: return null
        val date = try {
            java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        } catch (e: java.time.DateTimeException) {
            return null
        }
        return date.takeIf { it.year in 1900..2100 }
    }

    internal fun validBirthDate(value: String, now: Instant): Boolean =
        date(value)?.let { !it.atStartOfDay(ZoneOffset.UTC).toInstant().isAfter(now) } ?: false

    /** Expiry today or later (UTC day). */
    internal fun validExpiry(value: String, now: Instant): Boolean =
        date(value)?.let { !it.isBefore(now.atZone(ZoneOffset.UTC).toLocalDate()) } ?: false

    /** Contact plaintext: compact JSON, fields in a fixed order, empty ones left out. */
    @JvmStatic
    fun contactPlaintext(contact: ContactInput): String =
        Json.obj(*CONTACT_FIELDS.map { (k, get) -> k to get(contact)?.takeIf { it.isNotBlank() } }.toTypedArray())

    @JvmStatic
    @JvmOverloads
    fun encryptContact(
        encryptionKey: EncryptionKey,
        endUser: String,
        contact: ContactInput,
        label: String? = null,
        now: Instant = Instant.now(),
    ): ContactEnrollment {
        if (endUser.isEmpty()) throw VaultError("missing_end_user", "endUser is required.")
        val text = contactPlaintext(contact)
        if (text == "{}") throw VaultError("empty_contact", "The contact has no fields.")
        if (contact.country != null && !COUNTRY.matches(contact.country)) {
            throw VaultError("invalid_country", "country is an ISO 3166-1 alpha-2 code, such as US or BR.")
        }
        val type = contact.documentType
        val number = contact.documentNumber
        if ((type == null) != (number == null) || (type != null && !validDocument(type, number!!))) {
            throw VaultError("invalid_document", "Send document_type (cpf, passport or national_id) with a valid document_number.")
        }
        val issuer = contact.documentCountry
        val expiry = contact.documentExpiry
        if ((issuer != null || expiry != null) && type == null) {
            throw VaultError("invalid_document", "document_country and document_expiry come with document_type and document_number.")
        }
        if (issuer != null && !COUNTRY.matches(issuer)) {
            throw VaultError("invalid_document", "document_country is an ISO 3166-1 alpha-2 code, such as US or BR.")
        }
        if (expiry != null && !validExpiry(expiry, now)) {
            throw VaultError("invalid_document_expiry", "document_expiry is today or a later date as YYYY-MM-DD.")
        }
        if (contact.birthDate != null && !validBirthDate(contact.birthDate, now)) {
            throw VaultError("invalid_birth_date", "birth_date is a past date as YYYY-MM-DD.")
        }
        if (contact.gender != null && contact.gender != "m" && contact.gender != "f") {
            throw VaultError("invalid_gender", "gender is m or f, as on the document.")
        }
        val plain = Bytes.utf8(text)
        try {
            return ContactEnrollment(endUser, Envelopes.seal(encryptionKey, EnvelopeKind.CONTACT, endUser, plain), label)
        } finally {
            Bytes.wipe(plain)
        }
    }

    /**
     * Validates and encrypts a profile item (contact, address, identity, traveler or loyalty) for
     * [endUser]. [id] is the item id (vpi_), created here when left out; the envelope is owned by
     * the end user, the kind and this id, so it opens only as this item. [label] is a name the end
     * user picks (1 to 64 characters); [uses] is required on an address (shipping, billing or both);
     * on a loyalty account the program also goes in the clear. Preferences are never sealed here.
     */
    @JvmStatic
    @JvmOverloads
    fun encryptProfileItem(
        encryptionKey: EncryptionKey,
        endUser: String,
        item: ProfileItemInput,
        label: String? = null,
        uses: List<String>? = null,
        now: Instant = Instant.now(),
        id: String? = null,
    ): ProfileItemEnrollment {
        if (endUser.isEmpty()) throw VaultError("missing_end_user", "endUser is required.")
        val itemId = id ?: ProfileFields.newItemId(now)
        val binding = ProfileFields.binding(endUser, item.kind, itemId)
        Profiles.validate(item, now)?.let { throw Profiles.error(it) }
        if (label != null && (label.isBlank() || label.length > 64 || label.any { it.isISOControl() })) {
            throw VaultError("invalid_label", "label has 1 to 64 characters, no line breaks.")
        }
        val orderedUses = if (item.kind == ProfileFields.ADDRESS) {
            if (uses == null || uses.isEmpty() || uses.toSet().size != uses.size || !ProfileFields.ADDRESS_USES.containsAll(uses)) {
                throw VaultError("invalid_uses", "uses lists shipping, billing or both.")
            }
            ProfileFields.ADDRESS_USES.filter { it in uses }
        } else {
            if (uses != null) throw VaultError("invalid_uses", "uses is only for an address.")
            null
        }
        val program = if (item.kind == ProfileFields.LOYALTY) item.fields["program"] else null
        val plain = Bytes.utf8(Profiles.plaintext(item))
        try {
            val envelope = Envelopes.seal(encryptionKey, EnvelopeKind.PROFILE, binding, plain)
            return ProfileItemEnrollment(itemId, endUser, item.kind, envelope, label, orderedUses, program)
        } finally {
            Bytes.wipe(plain)
        }
    }

    /**
     * Checks the challenge against the purchase shown to the end user. Everything on the approval
     * screen must come from here: the signature covers exactly these values.
     */
    @JvmStatic
    @JvmOverloads
    fun checkChallenge(purchase: PurchaseForApproval, now: Instant = Instant.now()): ApprovalChallenge {
        val text = purchase.challenge
        if (purchase.status != "requires_approval" || text.isNullOrEmpty()) {
            throw VaultError("not_awaiting_approval", "This purchase is not waiting for approval.")
        }
        val c = Challenges.parse(text)
        val same = c.purchase == purchase.id &&
            c.attempt == purchase.attempt &&
            c.endUser == purchase.endUser &&
            c.card == purchase.card &&
            c.store == purchase.store &&
            c.amount == purchase.amountMinor &&
            c.currency == purchase.currency &&
            // Compra que traz installments tem de bater com o desafio.
            (purchase.installments == null || c.installments == purchase.installments) &&
            // A5: assinatura e categoria restrita, quando a compra traz, batem com o desafio (null = nenhuma).
            (purchase.recurring == null || c.recurring == purchase.recurring.orElse(null)) &&
            (purchase.restrictedCategory == null || c.category == purchase.restrictedCategory.orElse(null)) &&
            // PF3: papéis, itens e tipos do perfil, quando a compra traz, batem com a linha do desafio.
            (purchase.profile == null || c.profile == purchase.profile.orElse(null))
        if (!same) throw VaultError("challenge_mismatch", "The approval challenge does not match the purchase.")
        // Sem itens não há o que mostrar nem conferir: recusar, nunca assinar o que a tela não viu.
        if (purchase.items == null || Challenges.itemsHash(purchase.items) != c.items) {
            throw VaultError("challenge_mismatch", "The items do not match the approval challenge.")
        }
        if (now.epochSecond >= c.expiresAt) {
            throw VaultError("approval_expired", "This approval has expired. Ask for the purchase again.")
        }
        return c
    }

    /**
     * Signs the approval with the device key. Call it only after the end user tapped approve.
     * [cvv] is used only when the purchase asks for it, sealed for this purchase and attempt.
     */
    @JvmStatic
    @JvmOverloads
    fun approvePurchase(
        purchase: PurchaseForApproval,
        deviceKey: DeviceKey,
        deviceId: String,
        cvv: String? = null,
        encryptionKey: EncryptionKey? = null,
        now: Instant = Instant.now(),
    ): Approval {
        val c = checkChallenge(purchase, now)
        var sealedCvv: String? = null
        if (purchase.cvvRequired) {
            if (cvv == null || !CVV.matches(cvv)) throw VaultError("cvv_required", "This store asks for the security code.")
            if (encryptionKey == null) {
                throw VaultError("missing_encryption_key", "encryptionKey is required to encrypt the security code.")
            }
            val plain = Bytes.utf8(cvv)
            try {
                sealedCvv = Envelopes.seal(encryptionKey, EnvelopeKind.CVV, Envelopes.cvvBinding(c.purchase, c.attempt), plain)
            } finally {
                Bytes.wipe(plain)
            }
        }
        // CVV mandado sem a loja pedir é descartado: nem sai do aparelho.
        val signature = deviceKey.sign(Bytes.utf8(purchase.challenge!!))
        if (signature.size != 64) throw VaultError("invalid_signature", "The device key must return a raw 64 byte signature.")
        return Approval(deviceId, Bytes.b64url(signature), sealedCvv)
    }
}
