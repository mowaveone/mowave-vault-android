package com.mowave.vault

import java.util.Locale

// Textos ao usuário final e versão do consentimento (Termos 14.3). Cópia fiel de
// packages/vault-vectors/strings.json; o teste confere que não divergem.
object VaultStrings {
    const val CONSENT_VERSION = "2026-12-04"

    /** Locale, then key, then text. Show these texts unchanged. */
    @JvmField
    val STRINGS: Map<String, Map<String, String>> = linkedMapOf(
        "en" to linkedMapOf(
            "title" to "Save this card",
            "notice" to "Your card number is encrypted on this device and stored by MoWave Vault. {business} never sees it in full. The security code is never stored. It is asked only when a store requires it, when you approve a purchase.",
            "consent" to "I allow {business} to save this card with MoWave Vault and to use it only for purchases I approve on my device.",
            "number_label" to "Card number",
            "expiry_label" to "Expiry (MM/YY)",
            "name_label" to "Name on card",
            "cvv_label" to "Security code",
            "cvv_notice" to "Used for this purchase only and never saved.",
            "save" to "Save card",
            "error_number" to "Check the card number.",
            "error_brand" to "This card brand is not supported.",
            "error_expiry" to "Check the expiry date.",
            "error_expired" to "This card has expired.",
            "error_name" to "Use up to 64 characters.",
            "error_cvv" to "Check the security code.",
            "error_consent" to "To save the card, allow it above.",
            "approve_title" to "Approve purchase",
            "approve_store" to "Store",
            "approve_total" to "Total",
            "approve_items" to "Items",
            "approve_installments" to "Installments",
            "approve_installments_note" to "The total includes any interest the store charges for installments.",
            "approve_price_changed" to "The price went up at the store. Check the new total before you approve.",
            "approve" to "Approve",
            "decline" to "Not now",
            "approval_expired" to "This approval has expired. Ask for the purchase again.",
            "awaiting_bank" to "Open your bank app to approve this payment.",
        ),
        "pt" to linkedMapOf(
            "title" to "Guardar este cartão",
            "notice" to "O número do cartão é cifrado neste aparelho e guardado pelo MoWave Vault. {business} nunca vê o número inteiro. O código de segurança nunca é guardado. Ele só é pedido quando a loja exige, na hora em que você aprova uma compra.",
            "consent" to "Autorizo {business} a guardar este cartão no MoWave Vault e a usá-lo só nas compras que eu aprovar no meu aparelho.",
            "number_label" to "Número do cartão",
            "expiry_label" to "Validade (MM/AA)",
            "name_label" to "Nome no cartão",
            "cvv_label" to "Código de segurança",
            "cvv_notice" to "Usado só nesta compra e nunca guardado.",
            "save" to "Guardar cartão",
            "error_number" to "Confira o número do cartão.",
            "error_brand" to "Essa bandeira não é aceita.",
            "error_expiry" to "Confira a validade.",
            "error_expired" to "Esse cartão está vencido.",
            "error_name" to "Use até 64 caracteres.",
            "error_cvv" to "Confira o código de segurança.",
            "error_consent" to "Para guardar o cartão, marque a autorização acima.",
            "approve_title" to "Aprovar compra",
            "approve_store" to "Loja",
            "approve_total" to "Total",
            "approve_items" to "Itens",
            "approve_installments" to "Parcelas",
            "approve_installments_note" to "O total já inclui os juros que a loja cobra no parcelamento.",
            "approve_price_changed" to "O preço subiu na loja. Confira o novo total antes de aprovar.",
            "approve" to "Aprovar",
            "decline" to "Agora não",
            "approval_expired" to "Essa aprovação venceu. Peça a compra de novo.",
            "awaiting_bank" to "Abra o app do seu banco para aprovar este pagamento.",
        ),
        "es" to linkedMapOf(
            "title" to "Guardar esta tarjeta",
            "notice" to "El número de la tarjeta se cifra en este dispositivo y lo guarda MoWave Vault. {business} nunca lo ve completo. El código de seguridad nunca se guarda. Solo se pide cuando el comercio lo exige, al aprobar una compra.",
            "consent" to "Autorizo a {business} a guardar esta tarjeta en MoWave Vault y a usarla solo en las compras que yo apruebe en mi dispositivo.",
            "number_label" to "Número de tarjeta",
            "expiry_label" to "Vencimiento (MM/AA)",
            "name_label" to "Nombre en la tarjeta",
            "cvv_label" to "Código de seguridad",
            "cvv_notice" to "Se usa solo en esta compra y nunca se guarda.",
            "save" to "Guardar tarjeta",
            "error_number" to "Revisa el número de la tarjeta.",
            "error_brand" to "Esta marca de tarjeta no se acepta.",
            "error_expiry" to "Revisa el vencimiento.",
            "error_expired" to "Esta tarjeta está vencida.",
            "error_name" to "Usa hasta 64 caracteres.",
            "error_cvv" to "Revisa el código de seguridad.",
            "error_consent" to "Para guardar la tarjeta, marca la autorización de arriba.",
            "approve_title" to "Aprobar compra",
            "approve_store" to "Comercio",
            "approve_total" to "Total",
            "approve_items" to "Artículos",
            "approve_installments" to "Cuotas",
            "approve_installments_note" to "El total ya incluye los intereses que el comercio cobra por las cuotas.",
            "approve_price_changed" to "El precio subió en la tienda. Revisa el nuevo total antes de aprobar.",
            "approve" to "Aprobar",
            "decline" to "Ahora no",
            "approval_expired" to "Esta aprobación venció. Pide la compra de nuevo.",
            "awaiting_bank" to "Abre la app de tu banco para aprobar este pago.",
        ),
    )

    /** Picks en, pt or es from a BCP 47 tag; English is the fallback. Defaults to the device language. */
    @JvmStatic
    @JvmOverloads
    fun resolveLocale(tag: String? = null): String {
        val t = (tag ?: Locale.getDefault().toLanguageTag()).lowercase(Locale.ROOT)
        return when {
            t.startsWith("pt") -> "pt"
            t.startsWith("es") -> "es"
            else -> "en"
        }
    }

    /** Text for the end user, with {business} replaced by your app or company name. */
    @JvmStatic
    @JvmOverloads
    fun text(locale: String, key: String, business: String = ""): String {
        val table = STRINGS[locale] ?: STRINGS.getValue("en")
        val raw = table[key] ?: throw IllegalArgumentException("unknown string key: $key")
        return raw.replace("{business}", business)
    }
}
