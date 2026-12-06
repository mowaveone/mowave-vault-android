package com.mowave.vault

/**
 * Every SDK error carries a stable [code], the same across the web and mobile SDKs.
 * Messages never contain the card number or the security code.
 */
class VaultError(val code: String, message: String) : Exception(message) {
    override fun toString(): String = "VaultError($code): $message"
}
