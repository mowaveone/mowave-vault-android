package com.mowave.vault

import java.time.Instant

/** Body of POST /v1/vault/travel/actions/{id}/confirm, signed by the device. */
data class SignedBookingAction(val device: String, val issuedAt: Long, val signature: String) {
    fun toJson(): String = Json.obj("device" to device, "issued_at" to issuedAt, "signature" to signature)
}

/** A leg of a flight: origin and destination IATA codes and the departure day (YYYY-MM-DD), when known. */
data class BookingSlice(val id: String?, val origin: String, val destination: String, val date: String? = null) {
    /** "GRU → LIS 2027-03-10". */
    val text: String get() = "$origin → $destination" + (date?.let { " $it" } ?: "")

    companion object {
        internal fun from(o: Map<String, Any?>): BookingSlice? {
            val origin = o.str("origin")?.takeIf { it.isNotBlank() } ?: return null
            val destination = o.str("destination")?.takeIf { it.isNotBlank() } ?: return null
            val first = (o["segments"] as? List<*>)?.firstOrNull() as? Map<*, *>
            val day = (o.str("departure_date") ?: first?.get("departing_at") as? String)?.takeIf { it.length >= 10 }?.substring(0, 10)
            return BookingSlice(o.str("id"), origin, destination, day)
        }
    }
}

/** Which booking an action is about, from the purchase's `travel.summary`: the legs of a flight or the hotel and dates. */
data class BookingSummary(
    val kind: String,
    val slices: List<BookingSlice> = emptyList(),
    val accommodation: String? = null,
    val checkIn: String? = null,
    val checkOut: String? = null,
) {
    /** "GRU → LIS 2027-03-10, LIS → GRU 2027-03-17" or "Hotel Sol, 2027-03-10 → 2027-03-12". */
    val text: String? get() = when {
        kind == "stay" && accommodation != null ->
            accommodation + if (checkIn != null && checkOut != null) ", $checkIn → $checkOut" else ""
        slices.isNotEmpty() -> slices.joinToString(", ") { it.text }
        else -> null
    }

    companion object {
        /** Reads the purchase's `travel` JSON or its `summary`; null when it has neither legs nor a hotel. */
        @JvmStatic
        fun fromJson(json: String): BookingSummary? {
            val root = Json.parse(json).asObject()
            val o = root.objOrNull("summary") ?: root
            val kind = o.str("kind") ?: return null
            val slices = (o["slices"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { m -> @Suppress("UNCHECKED_CAST") BookingSlice.from(m as Map<String, Any?>) } }
            val acc = o.objOrNull("accommodation")?.str("name") ?: o.str("accommodation")
            val summary = BookingSummary(kind, slices, acc, o.str("check_in_date"), o.str("check_out_date"))
            return if (summary.text == null) null else summary
        }
    }
}

/** The parts of a cancellation or change quote (`vault.booking_action`) the confirmation reads and shows. */
data class BookingActionRequest(
    val id: String,
    /** cancel or change. */
    val action: String,
    val purchase: String,
    /** What goes back to the card, in minor units. */
    val refundMinor: Long,
    val currency: String,
    val status: String? = null,
    /** What a change costs on top of the booking; above zero the device does not sign (change_requires_payment). */
    val extraMinor: Long = 0,
    /** Change only: the booking total after the change. */
    val newTotalMinor: Long? = null,
    /** Change only: the airline fee for the change. */
    val penaltyMinor: Long? = null,
    /** Change only: the new legs. */
    val addSlices: List<BookingSlice> = emptyList(),
    /** Change only: the ids of the legs that go away. */
    val removeSlices: List<String> = emptyList(),
    /** The booking, from the purchase's `travel`, to show which one and the legs that go away. */
    val booking: BookingSummary? = null,
    /**
     * Where the refund goes: original_form_of_payment or card (back to the card) or voucher (airline
     * credit). Null only when nothing goes back; a refund above zero with null or another value is
     * invalid_booking_action.
     */
    val refundTo: String? = null,
) {
    companion object {
        /**
         * Reads the booking action JSON your server forwarded from the API. Pass the purchase's `travel`
         * JSON as [travelJson] so the confirmation shows which booking and the legs that go away.
         */
        @JvmStatic
        @JvmOverloads
        fun fromJson(json: String, travelJson: String? = null): BookingActionRequest {
            fun bad(): Nothing = throw VaultError("invalid_booking_action", "The booking action JSON is missing fields.")
            val o = try {
                Json.parse(json).asObject()
            } catch (e: VaultError) {
                bad()
            }
            val add = when (val a = o["add_slices"]) {
                null -> emptyList()
                is List<*> -> a.map { (it as? Map<*, *>)?.let { m -> @Suppress("UNCHECKED_CAST") BookingSlice.from(m as Map<String, Any?>) } ?: bad() }
                else -> bad()
            }
            val remove = when (val r = o["remove_slices"]) {
                null -> emptyList()
                is List<*> -> r.map { it as? String ?: bad() }
                else -> bad()
            }
            // Campo presente e não nulo com o tipo errado é JSON quebrado, nunca o padrão.
            fun optLong(key: String): Long? = if (o[key] == null) null else o.long(key) ?: bad()
            fun optStr(key: String): String? = if (o[key] == null) null else o.str(key) ?: bad()
            val booking = travelJson?.let {
                try {
                    BookingSummary.fromJson(it)
                } catch (e: VaultError) {
                    throw VaultError("invalid_booking_action", "The travel JSON is not the purchase's travel block.")
                }
            }
            return BookingActionRequest(
                id = o.str("id") ?: bad(),
                action = o.str("action") ?: bad(),
                purchase = o.str("purchase") ?: bad(),
                refundMinor = o.long("refund_minor") ?: bad(),
                currency = o.str("currency") ?: bad(),
                status = optStr("status"),
                extraMinor = optLong("extra_minor") ?: 0,
                newTotalMinor = optLong("new_total_minor"),
                penaltyMinor = optLong("penalty_minor"),
                addSlices = add,
                removeSlices = remove,
                booking = booking,
                refundTo = optStr("refund_to"),
            )
        }
    }
}

// Cancelamento ou alteração de reserva (mowave-vault-booking/v1), montado igual ao SignedTexts do
// servidor, byte a byte. Fica a assinatura do aparelho: é ato de dinheiro que a aprovação da compra
// não cobre e o agente sozinho não desfaz.
object Bookings {
    const val BOOKING_HEADER = "mowave-vault-booking/v1"

    /** Value of the refund_to line when the API returns refund_to null (nothing goes back). */
    const val NO_REFUND_TO = "none"
    private val ID = Regex("^[\\x21-\\x7e]{1,128}$")
    private val CURRENCY = Regex("^[A-Z]{3}$")
    private val REFUND_TO = Regex("^[a-z][a-z_]{0,63}$")
    private val SLICE_ID = Regex("^[A-Za-z0-9_]{1,128}$")
    private val IATA = Regex("^[A-Z]{3}$")
    private val DATE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    private fun bad(): Nothing = throw VaultError("invalid_booking_action", "The booking action has a field out of format.")

    /**
     * The text the device signs to confirm a cancellation ([action] cancel) or a change (change).
     * [reference] is the booking action (vta_...), [refundMinor] what goes back, [refundTo] where
     * it goes exactly as the API returns refund_to (null signs none), and [changeDigest] the
     * [changeDigest] of the change, only on a change (null on a cancel).
     */
    @JvmStatic
    fun bookingText(
        action: String,
        purchase: String,
        reference: String,
        refundMinor: Long,
        refundTo: String?,
        currency: String,
        changeDigest: String?,
        issuedAt: Long,
    ): String {
        val to = refundTo ?: NO_REFUND_TO
        val change = action == "change"
        if ((action != "cancel" && !change) || !ID.matches(purchase) || !ID.matches(reference) ||
            refundMinor < 0 || !REFUND_TO.matches(to) || !CURRENCY.matches(currency) || issuedAt < 0 ||
            (if (change) changeDigest == null || !HEX64.matches(changeDigest) else changeDigest != null)
        ) {
            bad()
        }
        return "$BOOKING_HEADER\naction:$action\npurchase:$purchase\nreference:$reference\nrefund:$refundMinor" +
            "\nrefund_to:$to\ncurrency:$currency" + (if (change) "\nchange:$changeDigest" else "") + "\nissued_at:$issuedAt"
    }

    /**
     * Canonical text of what the change sheet shows, the input of [changeDigest]: remove: with the
     * ids of the legs that go away in API order joined by commas, one add:origin|destination|date
     * line per new leg in API order, new_total: (empty when null) and penalty: (0 when null).
     */
    @JvmStatic
    fun changeText(removeSlices: List<String>, addSlices: List<BookingSlice>, newTotalMinor: Long?, penaltyMinor: Long?): String {
        if (removeSlices.isEmpty() || addSlices.isEmpty() || (newTotalMinor ?: 0) < 0 || (penaltyMinor ?: 0) < 0) bad()
        if (!removeSlices.all { SLICE_ID.matches(it) }) bad()
        val adds = addSlices.map {
            val date = it.date
            if (!IATA.matches(it.origin) || !IATA.matches(it.destination) || date == null || !DATE.matches(date)) bad()
            "\nadd:${it.origin}|${it.destination}|$date"
        }
        return "remove:" + removeSlices.joinToString(",") + adds.joinToString("") +
            "\nnew_total:" + (newTotalMinor?.toString() ?: "") + "\npenalty:" + (penaltyMinor ?: 0)
    }

    /** SHA-256 of the UTF-8 of [changeText], lowercase hex: the value of the change line. */
    @JvmStatic
    fun changeDigest(changeText: String): String = Bytes.hex(Bytes.sha256(Bytes.utf8(changeText)))

    /** The text the device signs for [action] at [issuedAt]: the change line from the same legs and amounts the sheet shows. */
    @JvmStatic
    fun bookingText(action: BookingActionRequest, issuedAt: Long): String {
        val digest = if (action.action == "change") {
            changeDigest(changeText(action.removeSlices, action.addSlices, action.newTotalMinor, action.penaltyMinor))
        } else {
            null
        }
        return bookingText(action.action, action.purchase, action.id, action.refundMinor, action.refundTo, action.currency, digest, issuedAt)
    }

    /** Signs the cancellation or change on the device. Call it only after the end user tapped confirm. */
    @JvmStatic
    @JvmOverloads
    fun signBookingAction(device: DeviceKey, deviceId: String, action: BookingActionRequest, now: Instant = Instant.now()): SignedBookingAction {
        requireOpen(action)
        requireRefundTo(action)
        if (action.extraMinor > 0) {
            throw VaultError("change_requires_payment", "This change costs more than the booking. Cancel and book again.")
        }
        val issuedAt = now.epochSecond
        val text = bookingText(action, issuedAt)
        return SignedBookingAction(deviceId, issuedAt, sign(device, text))
    }

    /** Where a refund above zero can go: back to the card or airline credit. */
    @JvmField
    val REFUND_DESTINATIONS: List<String> =
        java.util.Collections.unmodifiableList(listOf("original_form_of_payment", "card", "voucher"))

    /**
     * A refund above zero names where it goes (original_form_of_payment, card or voucher); anything else,
     * null included, is invalid_booking_action before it is shown or signed. With nothing going back
     * refund_to is null and signs none.
     */
    internal fun requireRefundTo(action: BookingActionRequest) {
        if (action.refundMinor > 0 && action.refundTo !in REFUND_DESTINATIONS) {
            throw VaultError("invalid_booking_action", "A refund goes back to the card or as airline credit.")
        }
    }

    /** An action already confirmed, failed or expired is never signed again: booking_action_closed, the API's code. */
    internal fun requireOpen(action: BookingActionRequest) {
        if (action.status != null && action.status != "quoted" && action.status != "confirming") {
            throw VaultError("booking_action_closed", "This action is ${action.status}.")
        }
    }

    private fun sign(device: DeviceKey, text: String): String {
        val signature = device.sign(Bytes.utf8(text))
        if (signature.size != 64) throw VaultError("invalid_signature", "The device key must return a raw 64 byte signature.")
        return Bytes.b64url(signature)
    }
}

/**
 * Headless confirmation of a cancellation or change: title, which booking, the legs that go and come,
 * the new total and the fee of a change, what goes back to the card and the confirm button.
 */
class BookingActionFormState @JvmOverloads constructor(
    val action: BookingActionRequest,
    business: String = "",
    locale: String? = null,
) {
    val locale: String = VaultStrings.resolveLocale(locale)
    private val business = business

    init {
        if (action.action != "cancel" && action.action != "change") {
            throw VaultError("invalid_booking_action", "action is cancel or change.")
        }
        Bookings.requireOpen(action)
        Bookings.requireRefundTo(action)
    }

    fun text(key: String): String = VaultStrings.text(locale, key, business)

    private fun amount(minor: Long): String = Currencies.formatAmount(minor, action.currency, locale)

    /** Which booking: "GRU → LIS 2027-03-10" or "Hotel Sol, 2027-03-10 → 2027-03-12", when the travel JSON was passed. */
    val bookingText: String? get() = action.booking?.text

    /** Change only: the legs that go away, by the booking's legs when the travel JSON was passed, else by id. */
    val leavingLegs: List<String> get() = action.removeSlices.map { id ->
        action.booking?.slices?.firstOrNull { it.id == id }?.text ?: id
    }

    /** Change only: the new legs. */
    val joiningLegs: List<String> get() = action.addSlices.map { it.text }

    /** Label over [leavingLegs] when strings.json has it (booking_leaves), else null and the legs show struck through. */
    val leavingLabel: String? get() = if (leavingLegs.isEmpty()) null else VaultStrings.textOrNull(locale, "booking_leaves")

    /** Label over [joiningLegs] when strings.json has it (booking_joins), else null. */
    val joiningLabel: String? get() = if (joiningLegs.isEmpty()) null else VaultStrings.textOrNull(locale, "booking_joins")

    /** Change only: label and formatted total of the booking after the change. */
    val newTotalRow: Pair<String, String>? get() = action.newTotalMinor?.takeIf { action.action == "change" }?.let {
        text("booking_new_total") to amount(it)
    }

    /** Change only: the airline fee for the change, formatted, or null when there is none. */
    val penalty: String? get() = action.penaltyMinor?.takeIf { action.action == "change" && it > 0 }?.let { amount(it) }

    /** Label of [penalty] when strings.json has it (booking_penalty), else null. */
    val penaltyLabel: String? get() = if (penalty == null) null else VaultStrings.textOrNull(locale, "booking_penalty")

    val title: String get() = text(if (action.action == "cancel") "booking_cancel_title" else "booking_change_title")

    /**
     * Label and formatted amount of the refund, or null when nothing goes back: back to the card for
     * original_form_of_payment or card, credit with the airline for voucher.
     */
    val refundRow: Pair<String, String>? get() =
        if (action.refundMinor > 0) text(if (action.refundTo == "voucher") "booking_refund_voucher" else "booking_refund") to amount(action.refundMinor) else null

    /** Shown when nothing goes back to the card, or null. */
    val noRefundText: String? get() = if (action.refundMinor == 0L) text("booking_no_refund") else null
    val confirmLabel: String get() = text("booking_confirm")
    val declineLabel: String get() = text("decline")

    /** Signs after the end user tapped confirm. */
    @JvmOverloads
    fun confirm(deviceKey: DeviceKey, deviceId: String, now: Instant = Instant.now()): SignedBookingAction =
        Bookings.signBookingAction(deviceKey, deviceId, action, now)

    override fun toString(): String = "BookingActionFormState(action=${action.id})"
}
