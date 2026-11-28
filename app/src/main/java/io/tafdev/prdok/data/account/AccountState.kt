package io.tafdev.prdok.data.account

import io.tafdev.prdok.data.api.ApiEnvelope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The user's own Online vrchní account. [url] authenticates by itself, so it is a secret. */
data class OnlineVrchniLink(val url: String, val jmeno: String?) {
    override fun toString() = "OnlineVrchniLink(<redacted>)"
}

/** The user's own Brána account. Only managers have one; [lidids] is a secret. */
data class BranaCredentials(val lidid: String, val lidids: String) {
    override fun toString() = "BranaCredentials(<redacted>)"
}

/**
 * Account links that come with every `hello.php` response for a paired device.
 * A null field means the row is hidden in the Links tab.
 */
data class AccountState(
    val onlineVrchni: OnlineVrchniLink? = null,
    val brana: BranaCredentials? = null,
) {
    fun applying(update: AccountUpdate) = AccountState(
        onlineVrchni = when (val change = update.onlineVrchni) {
            Change.Keep -> onlineVrchni
            is Change.Set -> change.value
        },
        brana = when (val change = update.brana) {
            Change.Keep -> brana
            is Change.Set -> change.value
        },
    )

    companion object {
        val EMPTY = AccountState()
    }
}

/** What one response says about a stored value: nothing, or replace it (null deletes it). */
sealed interface Change<out T> {
    data object Keep : Change<Nothing>
    data class Set<T>(val value: T?) : Change<T>
}

/**
 * What one `hello.php` response says about the account links. A response that does not
 * mention a value keeps what is stored, so a missing key and an explicit "none" stay apart.
 */
data class AccountUpdate(
    val onlineVrchni: Change<OnlineVrchniLink>,
    val brana: Change<BranaCredentials>,
) {
    companion object {
        val NONE = AccountUpdate(Change.Keep, Change.Keep)

        fun from(envelope: ApiEnvelope) = AccountUpdate(
            onlineVrchni = onlineVrchni(envelope),
            brana = brana(envelope.ulozsi),
        )

        /**
         * `onlinevrchni` sits at the root. JSON `null` means the user has no active account, so the
         * link is deleted. A missing key (unverified device, no e-mail) or an object whose URL is
         * unusable says nothing, so the stored link stays.
         */
        private fun onlineVrchni(envelope: ApiEnvelope): Change<OnlineVrchniLink> =
            when (val element = envelope["onlinevrchni"]) {
                null -> Change.Keep
                JsonNull -> Change.Set(null)
                is JsonObject -> {
                    val url = (element["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    if (url != null && isOpenableUrl(url)) {
                        val jmeno = (element["jmeno"] as? JsonPrimitive)
                            ?.takeIf { it !is JsonNull }
                            ?.content?.trim()?.takeIf { it.isNotEmpty() }
                        Change.Set(OnlineVrchniLink(url, jmeno))
                    } else {
                        Change.Keep
                    }
                }
                else -> Change.Keep
            }

        /**
         * The URL comes whole from the server, so only what is needed to open it safely is
         * checked: an https URL with a host. Stricter checks have dropped valid links before.
         */
        internal fun isOpenableUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            return parsed.scheme == "https" && parsed.host.isNotEmpty()
        }

        /**
         * `lidid` and `lidids` are non-empty only for users with their own Brána account. Without
         * the `lidid` key (empty `ulozsi`, error branch) the response says nothing. `lidauths` is
         * ignored on purpose: for everyone else it holds a shared account that must not open Brána.
         */
        private fun brana(ulozsi: Map<String, String>): Change<BranaCredentials> {
            if ("lidid" !in ulozsi) return Change.Keep
            val lidid = ulozsi["lidid"].orEmpty().trim()
            val lidids = ulozsi["lidids"].orEmpty().trim()
            return Change.Set(
                if (lidid.isNotEmpty() && lidids.isNotEmpty()) BranaCredentials(lidid, lidids) else null
            )
        }
    }
}
