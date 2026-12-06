package com.mowave.vault

import java.time.Instant

/**
 * Limits the end user chose on the device. Null lists allow any store or category; empty lists
 * allow none. toString shows only the currency.
 */
class MandateLimits @JvmOverloads constructor(
    val currency: String,
    val maxPerPurchaseMinor: Long,
    val maxPerMonthMinor: Long,
    val maxPerDayMinor: Long? = null,
    val allowedStores: List<String>? = null,
    val allowedCategories: List<String>? = null,
    val paused: Boolean = false,
) {
    override fun toString(): String = "MandateLimits($currency)"
}

/** Lets the client's server key approve purchases without a security code, up to [maxMinor]. */
data class ServerApproval(
    /** The `id` (vsk_...) of the server key. */
    val serverKey: String,
    /** Its `key_hash` from POST /v1/vault/server-keys. */
    val keyHash: String,
    val maxMinor: Long,
)

/** Body of PUT /v1/vault/end-users/{id}/mandate, signed by the device. */
class SignedMandate(
    val limits: MandateLimits,
    val device: String,
    val issuedAt: Long,
    val signature: String,
    val serverApproval: ServerApproval? = null,
) {
    fun toJson(): String = Json.obj(
        "currency" to limits.currency,
        "max_per_purchase_minor" to limits.maxPerPurchaseMinor,
        "max_per_day_minor" to limits.maxPerDayMinor,
        "max_per_month_minor" to limits.maxPerMonthMinor,
        "allowed_stores" to limits.allowedStores?.let { Mandates.array(it) },
        "allowed_categories" to limits.allowedCategories?.let { Mandates.array(it) },
        "paused" to limits.paused,
        "server_approval_max_minor" to serverApproval?.maxMinor,
        "server_key" to serverApproval?.serverKey,
        "device" to device,
        "issued_at" to issuedAt,
        "signature" to signature,
    )
}

/** Body of POST /v1/vault/devices/{id}/revoke. */
data class SignedRevocation(val byDevice: String, val issuedAt: Long, val signature: String) {
    fun toJson(): String = Json.obj("by_device" to byDevice, "issued_at" to issuedAt, "signature" to signature)
}

// Mandato e revogação assinados pelo aparelho (mowave-vault-mandate/v1 e mowave-vault-revoke/v1),
// montados igual ao vault-core, byte a byte.
object Mandates {
    const val MANDATE_HEADER = "mowave-vault-mandate/v1"
    const val REVOKE_HEADER = "mowave-vault-revoke/v1"
    private val ID = Regex("^[\\x21-\\x7e]{1,128}$")
    private val SLUG = Regex("^[a-z0-9][a-z0-9._-]{0,252}$")
    private val CURRENCY = Regex("^[A-Z]{3}$")
    private val HASH = Regex("^[A-Za-z0-9_-]{43}$")

    private fun bad() = VaultError("invalid_mandate", "The mandate has a field out of format.")

    internal fun array(values: List<String>): Json.Raw = Json.Raw(values.joinToString(",", "[", "]") { Json.quote(it) })

    private fun amount(n: Long): String {
        if (n < 0) throw bad()
        return n.toString()
    }

    private fun list(values: List<String>?): String {
        if (values == null) return "*"
        for (v in values) if (!SLUG.matches(v)) throw bad()
        return values.joinToString(",")
    }

    /** The text the device signs for PUT /v1/vault/end-users/{id}/mandate. */
    @JvmStatic
    @JvmOverloads
    fun mandateText(
        endUser: String,
        device: String,
        limits: MandateLimits,
        issuedAt: Long,
        serverApprovalMaxMinor: Long? = null,
        serverKeyHash: String? = null,
    ): String {
        if (!ID.matches(endUser) || !ID.matches(device) || !CURRENCY.matches(limits.currency)) throw bad()
        if ((serverApprovalMaxMinor == null) != (serverKeyHash == null) || (serverKeyHash != null && !HASH.matches(serverKeyHash))) {
            throw bad()
        }
        val values = listOf(
            "end_user" to endUser,
            "device" to device,
            "currency" to limits.currency,
            "max_per_purchase" to amount(limits.maxPerPurchaseMinor),
            "max_per_day" to (limits.maxPerDayMinor?.let { amount(it) } ?: "none"),
            "max_per_month" to amount(limits.maxPerMonthMinor),
            "stores" to list(limits.allowedStores),
            "categories" to list(limits.allowedCategories),
            "paused" to limits.paused.toString(),
            "server_approval" to (serverApprovalMaxMinor?.let { amount(it) } ?: "none"),
            "server_key" to (serverKeyHash ?: "none"),
            "issued_at" to amount(issuedAt),
        )
        return MANDATE_HEADER + values.joinToString("") { (k, v) -> "\n$k:$v" }
    }

    /**
     * Signs the mandate on the device. Call it only after the end user confirmed the limits. [now]
     * must be newer than the last signed mandate of this end user.
     */
    @JvmStatic
    @JvmOverloads
    fun signMandate(
        device: DeviceKey,
        deviceId: String,
        endUser: String,
        limits: MandateLimits,
        serverApproval: ServerApproval? = null,
        now: Instant = Instant.now(),
    ): SignedMandate {
        val issuedAt = now.epochSecond
        val text = mandateText(endUser, deviceId, limits, issuedAt, serverApproval?.maxMinor, serverApproval?.keyHash)
        val signature = Bytes.b64url(device.sign(Bytes.utf8(text)))
        return SignedMandate(limits, deviceId, issuedAt, signature, serverApproval)
    }

    /** Text a device signs to revoke [device] (itself or another device of the same end user). */
    @JvmStatic
    fun revocationText(endUser: String, device: String, byDevice: String, issuedAt: Long): String {
        if (!ID.matches(endUser) || !ID.matches(device) || !ID.matches(byDevice)) throw bad()
        return "$REVOKE_HEADER\nend_user:$endUser\ndevice:$device\nby_device:$byDevice\nissued_at:${amount(issuedAt)}"
    }

    /** Signs the revocation of [revoke] with this device ([deviceId]). */
    @JvmStatic
    @JvmOverloads
    fun signRevocation(device: DeviceKey, deviceId: String, endUser: String, revoke: String, now: Instant = Instant.now()): SignedRevocation {
        val issuedAt = now.epochSecond
        val text = revocationText(endUser, revoke, deviceId, issuedAt)
        return SignedRevocation(deviceId, issuedAt, Bytes.b64url(device.sign(Bytes.utf8(text))))
    }
}
