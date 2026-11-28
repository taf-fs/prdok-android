package io.tafdev.prdok.data.pairing

import io.tafdev.prdok.data.model.Credentials
import java.net.URLDecoder

/** What a pairing attempt sends to the server. */
sealed interface PairingRequest {
    /** Facility the device is registered under; known before pairing starts. */
    val provoz: String

    /** Employee id and secret, from which the linking request is built. */
    data class WithCredentials(val credentials: Credentials) : PairingRequest {
        override val provoz get() = credentials.provoz
    }

    /** A pairing key copied from the employee site, forwarded to the server verbatim. */
    data class WithKey(val payload: String, override val provoz: String) : PairingRequest {
        // The payload holds a one-time code, so it must never end up in a log.
        override fun toString() = "WithKey(provoz=$provoz)"
    }
}

/**
 * Turns the three accepted pairing inputs into [Credentials]:
 *
 * - QR payload: exactly 6 pipe-separated parts
 *   `zapp|klic|<provoz>_zamestnanci|<id>|<ids>|<provoz>`. Part 3 is the employee table
 *   name, always derived from the facility — it is read past, never matched against a
 *   fixed value, since every facility has its own table.
 * - Link: any URL whose query has non-empty `id`, `ids`, and `provoz`
 * - Typed: the three fields directly
 *
 * All values are trimmed and must be non-empty. Returns null when the input is unusable.
 */
object PairingInput {

    fun fromQr(payload: String): Credentials? {
        val parts = payload.trim().split("|")
        if (parts.size != 6) return null
        return fromTyped(id = parts[3], ids = parts[4], provoz = parts[5])
    }

    fun fromLink(link: String): Credentials? {
        val query = link.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
        if (query.isEmpty()) return null
        val params = query.split('&')
            .mapNotNull { pair ->
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=', missingDelimiterValue = "")
                if (name.isEmpty()) null else name to URLDecoder.decode(value, "UTF-8")
            }
            .toMap()
        return fromTyped(
            id = params["id"] ?: return null,
            ids = params["ids"] ?: return null,
            provoz = params["provoz"] ?: return null,
        )
    }

    fun fromTyped(id: String, ids: String, provoz: String): Credentials? {
        val credentials = Credentials(id.trim(), ids.trim(), provoz.trim())
        if (credentials.id.isEmpty() || credentials.ids.isEmpty() || credentials.provoz.isEmpty()) return null
        return credentials
    }

    /** For scanned/pasted text of unknown shape: tries QR format first, then link. */
    fun parse(text: String): Credentials? = fromQr(text) ?: fromLink(text)

    /**
     * A pairing key copied from the employee site: the whole text must be
     * `zapp|klic|<table>|<placeholder>|<one-time code>|<provoz>`, with no empty parts and no
     * whitespace inside. Only the six-part form counts; part 6 is the facility. The parts are
     * not interpreted further, because the server tells the variants apart.
     */
    fun fromPastedKey(text: String): PairingRequest.WithKey? {
        val payload = text.trim()
        if (payload.length > MAX_KEY_LENGTH || !PAIRING_KEY.matches(payload)) return null
        return PairingRequest.WithKey(payload, provoz = payload.substringAfterLast('|'))
    }

    private const val MAX_KEY_LENGTH = 256

    // \p{Z} adds Unicode spaces, such as a non-breaking one. Keep to syntax that the device's
    // regex engine accepts too: it is not the one the desktop JVM uses in unit tests.
    private val PAIRING_KEY = Regex("""zapp(\|[^|\s\p{Z}]+){5}""")
}
