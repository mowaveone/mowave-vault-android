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
)

/** One line of the purchase, as GET /v1/vault/purchases/{id} returns it. */
data class PurchaseItem(
    val name: String,
    val quantity: Long,
    val unitAmountMinor: Long,
    val url: String? = null,
)

// Lido igual ao vault-core e um pouco mais estrito, como o SDK web.
object Challenges {
    const val HEADER = "mowave-vault-approval/v1"
    private val KEYS = listOf("purchase", "attempt", "end_user", "card", "store", "amount", "currency", "items", "nonce", "expires_at")

    // Parcelado: a linha installments entra logo depois de currency, só quando passa de 1.
    private val KEYS_INSTALLMENTS = listOf(
        "purchase", "attempt", "end_user", "card", "store", "amount", "currency", "installments", "items", "nonce", "expires_at",
    )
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

    @JvmStatic
    fun encode(c: ApprovalChallenge): String {
        if (c.installments < 1) throw bad()
        val split = c.installments > 1
        val values = if (split) {
            listOf(c.purchase, c.attempt, c.endUser, c.card, c.store, c.amount, c.currency, c.installments, c.items, c.nonce, c.expiresAt)
        } else {
            listOf(c.purchase, c.attempt, c.endUser, c.card, c.store, c.amount, c.currency, c.items, c.nonce, c.expiresAt)
        }
        val sb = StringBuilder(HEADER)
        (if (split) KEYS_INSTALLMENTS else KEYS).forEachIndexed { i, k ->
            val v = values[i].toString()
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
        val keys = if (lines.size == KEYS_INSTALLMENTS.size + 1) KEYS_INSTALLMENTS else KEYS
        if (lines.size != keys.size + 1 || lines[0] != HEADER) throw bad()
        val v = HashMap<String, String>()
        keys.forEachIndexed { i, k ->
            val line = lines[i + 1]
            if (!line.startsWith("$k:")) throw bad()
            v[k] = line.substring(k.length + 1)
        }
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
        )
        if (encode(c) != text) throw bad()
        return c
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
