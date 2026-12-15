package com.mowave.vault

import java.time.Instant

// Catálogo do perfil (PF3), igual ao ProfileFields do vault-core: tipos de item, campos dentro do
// envelope, tipos de campo que uma ação manda ao parceiro e papéis numa ação. O conteúdo é cifrado aqui e só abre no executor.
object ProfileFields {
    const val CONTACT = "contact"
    const val ADDRESS = "address"
    const val IDENTITY = "identity"
    const val TRAVELER = "traveler"
    const val LOYALTY = "loyalty"
    const val PREFERENCES = "preferences"

    /** Item kinds in catalog order. Preferences are saved by your server, never sealed on the device. */
    @JvmField
    val KINDS: List<String> = listOf(CONTACT, ADDRESS, IDENTITY, TRAVELER, LOYALTY, PREFERENCES)

    private val PERSON = listOf(
        "given_name", "family_name", "gender", "birth_date", "nationality", "cpf",
        "passport_number", "passport_country", "passport_expiry",
    )

    /** Fields inside the envelope of each kind, in the order they go into the plaintext. */
    @JvmField
    val ITEM_FIELDS: Map<String, List<String>> = linkedMapOf(
        CONTACT to listOf("name", "email", "phone"),
        ADDRESS to listOf("name", "line1", "line2", "city", "state", "postal_code", "country", "phone"),
        IDENTITY to PERSON,
        TRAVELER to PERSON + listOf("email", "phone"),
        LOYALTY to listOf("program", "account_number"),
    )

    /**
     * Field types an action sends to the store or travel partner, in the fixed order of the profile
     * line of the challenge. The device shows the type, never the value.
     */
    @JvmField
    val FIELD_TYPES: List<String> = listOf("name", "email", "phone", "address", "gender", "birth_date", "nationality", "cpf", "passport", "account")

    /** Field types each item kind has. */
    @JvmField
    val KIND_TYPES: Map<String, List<String>> = linkedMapOf(
        CONTACT to listOf("name", "email", "phone"),
        ADDRESS to listOf("address"),
        IDENTITY to listOf("name", "gender", "birth_date", "nationality", "cpf", "passport"),
        TRAVELER to listOf("name", "email", "phone", "gender", "birth_date", "nationality", "cpf", "passport"),
        LOYALTY to listOf("account"),
    )

    /** Uses of an address. */
    @JvmField
    val ADDRESS_USES: List<String> = listOf("shipping", "billing")

    /** Roles in an action, in this order in the challenge; numbered roles go from 1 to [MAX_PEOPLE]. */
    @JvmField
    val ROLES: List<String> = listOf("contact", "shipping_address", "billing_address", "identity", "passenger", "guest", "loyalty")
    const val MAX_PEOPLE = 9

    private val ROLE = Regex("^(contact|shipping_address|billing_address|identity|(passenger|guest|loyalty)\\.[1-9])$")

    /** Item id: vpi_ and a lowercase ULID, created on the device. */
    @JvmField
    val ITEM_ID: Regex = Regex("^vpi_[0-7][0-9abcdefghjkmnpqrstvwxyz]{25}$")
    private const val ULID_ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz"
    private val random = java.security.SecureRandom()

    /** True for an item id the API accepts: vpi_ and a lowercase ULID. */
    @JvmStatic
    fun isItemId(id: String?): Boolean = id != null && ITEM_ID.matches(id)

    /** A new item id: vpi_ and a lowercase ULID (milliseconds since 1970, then 80 random bits). */
    @JvmStatic
    @JvmOverloads
    fun newItemId(now: Instant = Instant.now()): String {
        val sb = StringBuilder("vpi_")
        var ms = now.toEpochMilli()
        val time = CharArray(10)
        for (i in 9 downTo 0) {
            time[i] = ULID_ALPHABET[(ms and 31).toInt()]
            ms = ms ushr 5
        }
        sb.append(time)
        val bytes = ByteArray(10)
        random.nextBytes(bytes)
        // 80 bits em 16 letras de 5 bits.
        var acc = 0L
        var bits = 0
        for (b in bytes) {
            acc = (acc shl 8) or (b.toLong() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(ULID_ALPHABET[((acc ushr bits) and 31).toInt()])
            }
        }
        return sb.toString()
    }

    /**
     * Owner of the envelope of an item: the end user, the kind and the item id, so an item never
     * opens as another kind, for another end user or in place of another item.
     */
    @JvmStatic
    fun binding(endUser: String, kind: String, itemId: String): String {
        if (kind !in KINDS || kind == PREFERENCES) throw VaultError("invalid_profile_kind", "This kind is not sealed on the device.")
        if (endUser.isEmpty() || endUser.contains(':')) throw VaultError("missing_end_user", "endUser is required, without colons.")
        if (!isItemId(itemId)) throw VaultError("invalid_profile_item_id", "The item id is vpi_ and a lowercase ULID.")
        return "$endUser:$kind:$itemId"
    }

    @JvmStatic
    fun validRole(role: String): Boolean = ROLE.matches(role)

    /** Position of a role in the challenge (numbered roles by their number). */
    @JvmStatic
    fun order(role: String): Int {
        val base = role.substringBefore('.')
        val n = if (role.contains('.')) role.substringAfter('.').toInt() else 0
        return ROLES.indexOf(base) * 100 + n
    }

    /** Item kinds each role takes. */
    @JvmStatic
    fun kindsFor(role: String): List<String> = when (role.substringBefore('.')) {
        "contact" -> listOf(CONTACT)
        "shipping_address", "billing_address" -> listOf(ADDRESS)
        "identity" -> listOf(IDENTITY)
        "passenger", "guest" -> listOf(IDENTITY, TRAVELER)
        "loyalty" -> listOf(LOYALTY)
        else -> emptyList()
    }

    /** True when every field type is a type of some item kind the role takes. */
    @JvmStatic
    fun typesFitRole(role: String, types: List<String>): Boolean = kindsFor(role).any { KIND_TYPES.getValue(it).containsAll(types) }

    /** True when the types are known, not empty, without repeats and in [FIELD_TYPES] order. */
    @JvmStatic
    fun typesInOrder(types: List<String>): Boolean {
        if (types.isEmpty()) return false
        var last = -1
        for (t in types) {
            val i = FIELD_TYPES.indexOf(t)
            if (i <= last) return false
            last = i
        }
        return true
    }
}

/** A field of a profile item that did not pass validation, and the error code. */
data class ProfileProblem(val field: String, val code: String)

/**
 * A profile item before it is sealed: the kind and its fields by catalog name, for example
 * `given_name` or `postal_code`. Empty fields are left out. toString shows only the kind.
 */
class ProfileItemInput(val kind: String, val fields: Map<String, String?>) {
    override fun toString(): String = "ProfileItemInput($kind, redacted)"
}

/**
 * Body of POST /v1/vault/profile-items. [id] is the item id created on the device and sealed into
 * the envelope. Only the label, the address uses and the loyalty program are in the clear.
 */
data class ProfileItemEnrollment(
    val id: String,
    val endUser: String,
    val kind: String,
    val envelope: String,
    val label: String? = null,
    val uses: List<String>? = null,
    val program: String? = null,
) {
    fun toJson(): String = Json.obj(
        "id" to id,
        "end_user" to endUser,
        "kind" to kind,
        "envelope" to envelope,
        "label" to label,
        "uses" to uses?.let { Mandates.array(it) },
        "program" to program,
    )
}

// Validação do perfil antes de cifrar, no estilo do contato: CPF com dígito, datas que existem,
// passaporte com validade de hoje em diante, país em duas letras maiúsculas, gênero m ou f.
object Profiles {
    private val COUNTRY = Regex("^[A-Z]{2}$")
    private val PROGRAM = Regex("^[A-Z0-9]{2,8}$")
    private val ACCOUNT = Regex("^[A-Za-z0-9][A-Za-z0-9 -]{0,39}$")
    private val EMAIL = Regex("^[^@\\s]{1,64}@[^@\\s.]+(\\.[^@\\s.]+)+$")
    private val PHONE = Regex("^\\+[1-9][0-9]{6,14}$")
    private const val MAX_FIELD = 200

    private fun present(fields: Map<String, String?>, key: String): String? = fields[key]?.takeIf { it.isNotBlank() }

    /** Plaintext of the item: compact JSON with the fields of the kind in catalog order, empty ones left out. */
    @JvmStatic
    fun plaintext(item: ProfileItemInput): String {
        val names = fieldsOf(item.kind)
        return Json.obj(*names.map { it to present(item.fields, it) }.toTypedArray())
    }

    private fun fieldsOf(kind: String): List<String> =
        ProfileFields.ITEM_FIELDS[kind] ?: throw VaultError("invalid_profile_kind", "kind is contact, address, identity, traveler or loyalty.")

    /**
     * First problem of the item, or null when it can be sealed. Codes: invalid_profile_kind,
     * unknown_profile_field, empty_profile_item, invalid_field, invalid_email, invalid_phone,
     * invalid_country, invalid_document, invalid_birth_date, invalid_document_expiry,
     * invalid_gender and invalid_program.
     */
    @JvmStatic
    @JvmOverloads
    fun validate(item: ProfileItemInput, now: Instant = Instant.now()): ProfileProblem? {
        val names = fieldsOf(item.kind)
        for (k in item.fields.keys) if (k !in names) return ProfileProblem(k, "unknown_profile_field")
        val f = names.associateWith { present(item.fields, it) }.filterValues { it != null }.mapValues { it.value!! }
        if (f.isEmpty()) return ProfileProblem("", "empty_profile_item")
        for ((k, v) in f) {
            if (v.length > MAX_FIELD || v.any { it.isISOControl() }) return ProfileProblem(k, "invalid_field")
        }
        f["email"]?.let { if (it.length > 254 || !EMAIL.matches(it)) return ProfileProblem("email", "invalid_email") }
        f["phone"]?.let { if (!PHONE.matches(it)) return ProfileProblem("phone", "invalid_phone") }
        for (k in listOf("country", "nationality", "passport_country")) {
            f[k]?.let { if (!COUNTRY.matches(it)) return ProfileProblem(k, "invalid_country") }
        }
        f["cpf"]?.let { if (!Vault.validCpf(it)) return ProfileProblem("cpf", "invalid_document") }
        f["birth_date"]?.let { if (!Vault.validBirthDate(it, now)) return ProfileProblem("birth_date", "invalid_birth_date") }
        f["gender"]?.let { if (it != "m" && it != "f") return ProfileProblem("gender", "invalid_gender") }
        val number = f["passport_number"]
        if (number != null && !Vault.validDocument("passport", number)) return ProfileProblem("passport_number", "invalid_document")
        if (number == null && (f["passport_country"] != null || f["passport_expiry"] != null)) {
            return ProfileProblem("passport_number", "invalid_document")
        }
        f["passport_expiry"]?.let { if (!Vault.validExpiry(it, now)) return ProfileProblem("passport_expiry", "invalid_document_expiry") }
        if (item.kind == ProfileFields.LOYALTY) {
            val program = f["program"]
            if (program == null || !PROGRAM.matches(program)) return ProfileProblem("program", "invalid_program")
            val account = f["account_number"]
            if (account == null || !ACCOUNT.matches(account)) return ProfileProblem("account_number", "invalid_field")
        }
        return null
    }

    private val MESSAGES = mapOf(
        "unknown_profile_field" to "This field is not part of this kind of item.",
        "empty_profile_item" to "The item has no fields.",
        "invalid_field" to "A field is too long or has line breaks.",
        "invalid_email" to "email is not a valid address.",
        "invalid_phone" to "phone is in E.164, such as +5571999990000.",
        "invalid_country" to "Countries and nationality are ISO 3166-1 alpha-2 codes, such as US or BR.",
        "invalid_document" to "Check the CPF check digits, and send passport_number with the passport country and expiry.",
        "invalid_birth_date" to "birth_date is a date from 1900 to today as YYYY-MM-DD.",
        "invalid_document_expiry" to "passport_expiry is today or a later date as YYYY-MM-DD.",
        "invalid_gender" to "gender is m or f, as on the document.",
        "invalid_program" to "program is the airline IATA code or the program code, 2 to 8 capital letters or digits.",
    )

    internal fun error(problem: ProfileProblem): VaultError =
        VaultError(problem.code, MESSAGES[problem.code] ?: "The profile item did not pass validation.")
}
