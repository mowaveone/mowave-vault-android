package com.mowave.vault

/**
 * The approval challenge (mowave-vault-approval/v1). The device signs its text exactly as received.
 * [installments] is 1 when paid at once; [amount] is the max total including interest.
 */
data class ApprovalChallenge @JvmOverloads constructor(
    val purchase: String,
    val attempt: Int,
    val endUser: String,
    val card: String,
    val store: String,
    val amount: Long,
    val currency: String,
    val items: String,
    val nonce: String,
    val expiresAt: Long,
    val installments: Int = 1,
    /** Restricted category (gift_cards, mobile_top_up or game_currency) or null. Only the device approves these. */
    val category: String? = null,
    /** Renewal the end user signs for a subscription, or null. */
    val recurring: Recurring? = null,
    /**
     * Profile items that go to the store or travel partner, one per role in the fixed order, each
     * with the field types that go (never the values), or null without profile data.
     */
    val profile: List<ProfileRole>? = null,
)

/**
 * One role of the profile line: what the item does in the action (contact, passenger.1...), the
 * item (vpi_...) and the field types that go to the store or partner (name, passport...), in the
 * order of ProfileFields.FIELD_TYPES.
 */
data class ProfileRole(val role: String, val item: String, val types: List<String>) {
    /**
     * Item kind as the purchase JSON carries it (contact, traveler...), for VaultStrings.kindText;
     * never part of the challenge nor of equality.
     */
    var kind: String? = null
        private set

    constructor(role: String, item: String, types: List<String>, kind: String?) : this(role, item, types) {
        this.kind = kind
    }

    /** The role without its number: contact, shipping_address, billing_address, identity, passenger, guest or loyalty. */
    val base: String get() = role.substringBefore('.')

    /** The number after the dot (passenger.2 is 2), or null for roles without one. */
    val number: Int? get() = if (role.contains('.')) role.substringAfter('.').toIntOrNull() else null
}

/** Subscription renewal in the signed challenge: amount per period in minor units, interval and interval count. */
data class Recurring(
    val amountMinor: Long,
    /** day, week, month or year. */
    val interval: String,
    /** 1 to 12: the store charges again every this many intervals. */
    val intervalCount: Int,
)

/** One line of the purchase, as GET /v1/vault/purchases/{id} returns it. */
data class PurchaseItem(
    val name: String,
    val quantity: Long,
    val unitAmountMinor: Long,
    val url: String? = null,
)

// Lido igual ao servidor e um pouco mais estrito, como o SDK web.
object Challenges {
    const val HEADER = "mowave-vault-approval/v1"
    private val BASE = listOf("purchase", "attempt", "end_user", "card", "store", "amount", "currency")
    private val TAIL = listOf("items", "nonce", "expires_at")
    private val RECURRING = listOf("recurring_amount", "recurring_interval", "recurring_interval_count")
    private val PROFILE = listOf("profile")

    /** Categories that carry the category line; only the device approves them. */
    @JvmField
    val RESTRICTED: List<String> = listOf("gift_cards", "mobile_top_up", "game_currency")

    /** Subscription intervals. */
    @JvmField
    val INTERVALS: List<String> = listOf("day", "week", "month", "year")
    const val MAX_INTERVAL_COUNT = 12

    private val PRINTABLE = Regex("^[\\x21-\\x7e]+$")
    private val CURRENCY = Regex("^[A-Z]{3}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val INTEGER = Regex("^(0|[1-9][0-9]*)$")
    private const val MAX_SAFE = 9007199254740991L

    private fun bad() = VaultError("invalid_challenge", "The approval challenge is malformed.")

    private fun integer(text: String): Long {
        if (!INTEGER.matches(text) || text.length > 16) throw bad()
        val n = text.toLongOrNull() ?: throw bad()
        if (n > MAX_SAFE) throw bad()
        return n
    }

    // Ordem fixa do servidor: installments (acima de 1), category (só restritas) e a recorrência
    // logo depois de currency. Sem elas o texto é o mesmo de antes, byte a byte.
    private fun fields(c: ApprovalChallenge): List<Pair<String, Any>> {
        if (c.installments < 1) throw bad()
        if (c.category != null && c.category !in RESTRICTED) throw bad()
        val r = c.recurring
        if (r != null && (r.amountMinor <= 0 || r.interval !in INTERVALS || r.intervalCount !in 1..MAX_INTERVAL_COUNT)) throw bad()
        val out = mutableListOf<Pair<String, Any>>(
            "purchase" to c.purchase, "attempt" to c.attempt, "end_user" to c.endUser, "card" to c.card,
            "store" to c.store, "amount" to c.amount, "currency" to c.currency,
        )
        if (c.installments > 1) out += "installments" to c.installments
        if (c.category != null) out += "category" to c.category
        if (r != null) {
            out += "recurring_amount" to r.amountMinor
            out += "recurring_interval" to r.interval
            out += "recurring_interval_count" to r.intervalCount
        }
        // PF3: a linha profile, depois da recorrência e antes de items.
        if (c.profile != null) out += "profile" to profileLine(c.profile)
        out += "items" to c.items
        out += "nonce" to c.nonce
        out += "expires_at" to c.expiresAt
        return out
    }

    @JvmStatic
    fun encode(c: ApprovalChallenge): String {
        val sb = StringBuilder(HEADER)
        for ((k, value) in fields(c)) {
            val v = value.toString()
            if (v.contains('\r') || v.contains('\n')) throw bad()
            sb.append('\n').append(k).append(':').append(v)
        }
        return sb.toString()
    }

    /** Parses the challenge text exactly as the API built it; any deviation throws invalid_challenge. */
    @JvmStatic
    fun parse(text: String): ApprovalChallenge {
        if (text.length > 2048) throw bad()
        val lines = text.split("\n")
        if (lines.size < BASE.size + TAIL.size + 1 || lines[0] != HEADER) throw bad()
        // Só chaves conhecidas, cada uma uma vez, na ordem fixa; o encode abaixo confere o resto.
        val known = BASE + listOf("installments", "category") + RECURRING + PROFILE + TAIL
        val v = HashMap<String, String>()
        var last = -1
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) throw bad()
            val k = line.substring(0, colon)
            val idx = known.indexOf(k)
            if (idx <= last) throw bad()
            last = idx
            v[k] = line.substring(colon + 1)
        }
        for (k in BASE + TAIL) if (k !in v) throw bad()
        for (k in listOf("purchase", "end_user", "card", "store")) {
            if (!PRINTABLE.matches(v.getValue(k))) throw bad()
        }
        if (!CURRENCY.matches(v.getValue("currency")) || !HEX64.matches(v.getValue("items"))) throw bad()
        val nonce = try {
            Bytes.fromB64url(v.getValue("nonce"))
        } catch (e: VaultError) {
            throw bad()
        }
        if (nonce.size != 32) throw bad()
        val attempt = integer(v.getValue("attempt"))
        if (attempt < 1 || attempt > Int.MAX_VALUE) throw bad()
        // installments:1 ou 0 não volta igual no encode e cai abaixo.
        val installments = v["installments"]?.let { integer(it) } ?: 1L
        if (installments < 1 || installments > Int.MAX_VALUE) throw bad()
        val category = v["category"]
        if (category != null && category !in RESTRICTED) throw bad()
        val recurring = if (RECURRING.any { it in v }) {
            if (RECURRING.any { it !in v }) throw bad()
            val amount = integer(v.getValue("recurring_amount"))
            val interval = v.getValue("recurring_interval")
            val count = integer(v.getValue("recurring_interval_count"))
            if (amount < 1 || interval !in INTERVALS || count < 1 || count > MAX_INTERVAL_COUNT) throw bad()
            Recurring(amount, interval, count.toInt())
        } else {
            null
        }
        val profile = v["profile"]?.let { parseProfileLine(it) }
        val c = ApprovalChallenge(
            purchase = v.getValue("purchase"),
            attempt = attempt.toInt(),
            endUser = v.getValue("end_user"),
            card = v.getValue("card"),
            store = v.getValue("store"),
            amount = integer(v.getValue("amount")),
            currency = v.getValue("currency"),
            items = v.getValue("items"),
            nonce = v.getValue("nonce"),
            expiresAt = integer(v.getValue("expires_at")),
            installments = installments.toInt(),
            category = category,
            recurring = recurring,
            profile = profile,
        )
        if (encode(c) != text) throw bad()
        return c
    }

    /**
     * The profile line: role=item:type+type entries separated by commas, roles valid and in the
     * fixed order (ProfileFields.ROLES, numbered roles by their number), each role once, items vpi_
     * ids, the same item in two roles only for loyalty accounts, and the field types known, not
     * empty, without repeats, in ProfileFields.FIELD_TYPES order and all of them types of an item
     * kind the role takes. Anything else throws invalid_challenge.
     */
    @JvmStatic
    fun profileLine(roles: List<ProfileRole>): String {
        if (roles.isEmpty()) throw bad()
        val seen = HashSet<String>()
        val people = HashSet<String>()
        var last: String? = null
        for (r in roles) {
            if (!r.role.startsWith("loyalty.") && !people.add(r.item)) throw bad()
            if (!ProfileFields.validRole(r.role) || !ProfileFields.isItemId(r.item) || !seen.add(r.role)) throw bad()
            if (last != null && ProfileFields.order(last) >= ProfileFields.order(r.role)) throw bad()
            if (!ProfileFields.typesInOrder(r.types) || !ProfileFields.typesFitRole(r.role, r.types)) throw bad()
            last = r.role
        }
        return roles.joinToString(",") { "${it.role}=${it.item}:${it.types.joinToString("+")}" }
    }

    private fun parseProfileLine(line: String): List<ProfileRole> {
        val out = line.split(",").map {
            val eq = it.indexOf('=')
            val colon = it.indexOf(':', eq + 1)
            if (eq <= 0 || colon <= eq) throw bad()
            ProfileRole(it.substring(0, eq), it.substring(eq + 1, colon), it.substring(colon + 1).split("+"))
        }
        if (profileLine(out) != line) throw bad()
        return out
    }

    /** SHA-256 hex of one line per item: name TAB quantity TAB unit price TAB url. */
    @JvmStatic
    fun itemsHash(items: List<PurchaseItem>): String {
        val text = items.joinToString("\n") { "${it.name}\t${it.quantity}\t${it.unitAmountMinor}\t${it.url ?: ""}" }
        return Bytes.hex(Bytes.sha256(Bytes.utf8(text)))
    }

    /** Text the device signs when it registers: proves it holds the private key. */
    @JvmStatic
    fun deviceProofText(endUserId: String, publicKeyB64: String): String =
        "mowave-vault-device/v1\nend_user:$endUserId\npublic_key:$publicKeyB64"
}
