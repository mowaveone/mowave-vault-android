package com.mowave.vault

import java.security.MessageDigest
import java.util.Base64

// Base64 de URL sem preenchimento (o formato binário do cofre) e utilidades de bytes.
internal object Bytes {
    private val B64_TEXT = Regex("^[A-Za-z0-9_-]*$")

    fun b64url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Decodifica; recusa `=`, `+`, `/` e qualquer coisa fora do alfabeto, como o vault-core. */
    fun fromB64url(text: String): ByteArray {
        if (text.length % 4 == 1 || !B64_TEXT.matches(text)) throw VaultError("invalid_base64", "Not base64url.")
        return try {
            Base64.getUrlDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            throw VaultError("invalid_base64", "Not base64url.")
        }
    }

    fun utf8(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var o = 0
        for (p in parts) {
            p.copyInto(out, o)
            o += p.size
        }
        return out
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 15])
        }
        return sb.toString()
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /** Zera os buffers. Melhor esforço: a JVM pode ter feito cópias. */
    fun wipe(vararg buffers: ByteArray?) {
        for (b in buffers) b?.fill(0)
    }
}
