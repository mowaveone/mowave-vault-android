package com.mowave.vault

import java.time.Instant

/**
 * Headless card form: masks, validation, texts and the enrollment. Bind any UI (Views, Compose)
 * to it and show the texts unchanged. Keep the fields out of logs, analytics and saved state.
 */
class CardFormState @JvmOverloads constructor(
    /** Your app or company name, shown in the notice and the consent. */
    val business: String,
    /** en, pt or es, or any BCP 47 tag. Defaults to the device language. */
    locale: String? = null,
    /** Asks for the name on the card. */
    val askName: Boolean = true,
) {
    enum class Field { NUMBER, EXPIRY, NAME, CONSENT }

    val locale: String = VaultStrings.resolveLocale(locale)

    init {
        if (business.isBlank()) throw VaultError("missing_business", "business is required: the consent names who saves the card.")
    }

    /** Card number as shown, grouped (4-6-5 on Amex). */
    var number: String = ""
        private set

    /** Expiry as shown, MM/YY. */
    var expiry: String = ""
        private set

    var name: String = ""
        private set

    /** Starts unchecked. Nothing is encrypted until the end user ticks it. */
    var consentAccepted: Boolean = false
        private set

    private val errorTexts = LinkedHashMap<Field, String>()

    /** Error text per field, already translated, or empty. */
    val errors: Map<Field, String> get() = errorTexts.toMap()

    var busy: Boolean = false
        private set

    val brand: CardBrand get() = Cards.brand(Cards.normalizeNumber(number).padEnd(12, '0'))

    /** Max digits of the security code for the typed brand. */
    val cvvLength: Int get() = Cards.cvvLength(brand)

    fun text(key: String): String = VaultStrings.text(locale, key, business)

    val title: String get() = text("title")
    val notice: String get() = text("notice")
    val consentText: String get() = text("consent")
    val numberLabel: String get() = text("number_label")
    val expiryLabel: String get() = text("expiry_label")
    val nameLabel: String get() = text("name_label")
    val saveLabel: String get() = text("save")
    val expiryPlaceholder: String get() = if (locale == "en") "MM/YY" else "MM/AA"

    /** Applies the number mask (digits only, grouped) and returns what the field shows. */
    fun onNumberChange(input: String): String {
        number = Cards.formatNumber(input)
        errorTexts.remove(Field.NUMBER)
        return number
    }

    /** Applies the MM/YY mask and returns what the field shows. */
    fun onExpiryChange(input: String): String {
        val d = input.filter { it in '0'..'9' }.take(4)
        expiry = if (d.length > 2) "${d.take(2)}/${d.drop(2)}" else d
        errorTexts.remove(Field.EXPIRY)
        return expiry
    }

    fun onNameChange(input: String): String {
        name = input.take(64)
        errorTexts.remove(Field.NAME)
        return name
    }

    fun onConsentChange(accepted: Boolean) {
        consentAccepted = accepted
        errorTexts.remove(Field.CONSENT)
    }

    /** Clears every field and the consent. */
    fun clear() {
        number = ""
        expiry = ""
        name = ""
        consentAccepted = false
        errorTexts.clear()
    }

    /**
     * Validates and encrypts. On success clears the fields and returns the body for
     * POST /v1/vault/cards. On a problem sets [errors] and throws the [VaultError]. [device] and
     * [otherDeviceKeys] are the device keys allowed to approve purchases with the card (see Vault.encryptCard).
     */
    @JvmOverloads
    fun submit(
        encryptionKey: EncryptionKey,
        endUser: String,
        device: DeviceKey,
        otherDeviceKeys: List<String> = emptyList(),
        nickname: String? = null,
        now: Instant = Instant.now(),
    ): CardEnrollment {
        if (busy) throw VaultError("busy", "Already saving.")
        val exp = Cards.parseExpiry(expiry)
        val trimmed = name.trim()
        val card = CardInput(
            number = Cards.normalizeNumber(number),
            expMonth = exp?.first ?: 0,
            expYear = exp?.second ?: 0,
            name = if (askName && trimmed.isNotEmpty()) trimmed else null,
        )
        busy = true
        errorTexts.clear()
        try {
            val enrollment = Vault.encryptCard(encryptionKey, endUser, card, consentAccepted, device, otherDeviceKeys, now, nickname, now)
            clear()
            return enrollment
        } catch (e: VaultError) {
            when (e.code) {
                "consent_required" -> errorTexts[Field.CONSENT] = text("error_consent")
                "invalid_card_number" -> errorTexts[Field.NUMBER] = text("error_number")
                "card_not_supported" -> errorTexts[Field.NUMBER] = text("error_brand")
                "invalid_expiry" -> errorTexts[Field.EXPIRY] = text("error_expiry")
                "card_expired" -> errorTexts[Field.EXPIRY] = text("error_expired")
                "invalid_name" -> errorTexts[Field.NAME] = text("error_name")
            }
            throw e
        } finally {
            busy = false
        }
    }

    override fun toString(): String = "CardFormState(redacted)"
}

/**
 * Headless approval screen: store, total, installments and items read from the signed challenge, the CVV
 * field when the store asks for it, and the approval body.
 */
class ApprovalFormState @JvmOverloads constructor(
    val purchase: PurchaseForApproval,
    business: String = "",
    locale: String? = null,
    now: Instant = Instant.now(),
) {
    val locale: String = VaultStrings.resolveLocale(locale)
    private val business = business

    /** Throws challenge_mismatch, approval_expired or not_awaiting_approval before anything is shown. */
    val challenge: ApprovalChallenge = Vault.checkChallenge(purchase, now)

    val store: String get() = challenge.store
    val total: String get() = Currencies.formatAmount(challenge.amount, challenge.currency, locale)

    /** Installments the device signs, from the challenge (never the purchase JSON); 1 when paid at once. */
    val installments: Int get() = challenge.installments

    /** Label and number for the installments row, or null when paid at once. */
    val installmentsRow: Pair<String, String>? get() =
        if (challenge.installments > 1) text("approve_installments") to challenge.installments.toString() else null

    /** Shown under the installments row: the total includes the interest. Null when paid at once. */
    val installmentsNote: String? get() = if (challenge.installments > 1) text("approve_installments_note") else null

    /** Restricted category the device signs (gift_cards, mobile_top_up or game_currency), or null. */
    val category: String? get() = challenge.category

    /** Label and translated name for the restricted category row, or null. From the signed challenge. */
    val categoryRow: Pair<String, String>? get() =
        challenge.category?.let { text("approve_category") to VaultStrings.categoryText(locale, it) }

    /** Subscription renewal the device signs, or null. */
    val recurring: Recurring? get() = challenge.recurring

    /** "Renews every month at $9.99", from the signed challenge, or null when this is not a subscription. */
    val renewalText: String? get() = challenge.recurring?.let { VaultStrings.renewalText(locale, it, challenge.currency) }

    /** Shown under the renewal line: the store can charge again on each renewal. Null when not a subscription. */
    val recurringNote: String? get() = if (challenge.recurring != null) text("approve_recurring_note") else null

    /** Profile roles the device signs (what goes to the store or partner), empty without profile data. */
    val profile: List<ProfileRole> get() = challenge.profile.orEmpty()

    /** Heading of the profile rows ("Goes to the store or partner"), or null without profile data. */
    val sharesTitle: String? get() = if (challenge.profile != null) text("approve_shares") else null

    /**
     * One row per role, from the signed challenge: the role name ("Passenger 1"), the item id
     * (vpi_...) your app shows with the label the end user gave the item, and the names of the
     * field types that go ("Name", "Date of birth"), never the values.
     */
    val sharesRows: List<ProfileShareRow> get() = profile.map { r ->
        ProfileShareRow(VaultStrings.roleText(locale, r.role), r.item, r.types.map { VaultStrings.fieldTypeText(locale, it) })
    }

    /** Shown under the profile rows: only these details go, and only now. Null without profile data. */
    val sharesNote: String? get() = if (challenge.profile != null) text("approve_shares_note") else null

    /** "2 × Coffee beans 1 kg" per item. */
    val itemLines: List<String> get() = purchase.items.orEmpty().map { "${it.quantity} × ${it.name}" }
    val cvvRequired: Boolean get() = purchase.cvvRequired

    /**
     * Shown above the total when this is a new challenge because the store price or the installment
     * interest went up, or null.
     */
    val priceChangedNotice: String? get() = when {
        purchase.approvalReason == "installment_interest" -> VaultStrings.text(locale, "approve_installment_interest", business)
        purchase.priceChanged -> VaultStrings.text(locale, "approve_price_changed", business)
        else -> null
    }

    var cvv: String = ""
        private set

    /** Translated text for the status line (CVV problem or expired approval), or null. */
    var error: String? = null
        private set

    fun text(key: String): String = VaultStrings.text(locale, key, business)

    fun onCvvChange(input: String): String {
        cvv = input.filter { it in '0'..'9' }.take(4)
        error = null
        return cvv
    }

    /** Signs after the end user tapped approve. Clears the CVV either way. */
    @JvmOverloads
    fun approve(deviceKey: DeviceKey, deviceId: String, encryptionKey: EncryptionKey? = null, now: Instant = Instant.now()): Approval {
        try {
            if (cvvRequired && cvv.length !in 3..4) {
                error = text("error_cvv")
                throw VaultError("cvv_required", "This store asks for the security code.")
            }
            return Vault.approvePurchase(purchase, deviceKey, deviceId, if (cvvRequired) cvv else null, encryptionKey, now)
        } catch (e: VaultError) {
            if (e.code == "approval_expired") error = text("approval_expired")
            if (e.code == "cvv_required") error = text("error_cvv")
            throw e
        } finally {
            cvv = ""
        }
    }

    override fun toString(): String = "ApprovalFormState(purchase=${purchase.id})"
}

/** One row of the profile section of the approval: role name, item id and the field type names that go. */
data class ProfileShareRow(val role: String, val item: String, val fields: List<String>)
