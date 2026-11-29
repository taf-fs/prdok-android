package io.tafdev.prdok.data.api

import io.tafdev.prdok.data.account.AccountUpdate
import io.tafdev.prdok.data.bonus.BonusParser
import io.tafdev.prdok.data.bonus.BonusStructure
import io.tafdev.prdok.data.model.Credentials
import io.tafdev.prdok.data.model.FreeShift
import io.tafdev.prdok.data.model.Shift
import io.tafdev.prdok.data.profile.Profile
import io.tafdev.prdok.data.profile.ProfileParser
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/** Outcome of `akce=pridatmoznost`, decided by exact Czech `err` strings. */
sealed class OfferOutcome {
    data object Saved : OfferOutcome()

    /** Refused because the day is on/before the facility freeze date. */
    data class Rejected(val serverMessage: String) : OfferOutcome()
    data class Unexpected(val serverMessage: String) : OfferOutcome()
}

/** Outcome of `akce=smazatmoznost`. */
sealed class RemoveOfferOutcome {
    data object Removed : RemoveOfferOutcome()

    /** The offer no longer exists server-side (e.g. already removed elsewhere). */
    data object NotFound : RemoveOfferOutcome()
    data class Unexpected(val serverMessage: String) : RemoveOfferOutcome()
}

/** Outcome of `akce=propojit_klicem` (pairing step 2). */
sealed class LinkOutcome {
    /**
     * Success is decided solely by non-empty `ulozsi.zamid` + `ulozsi.zamids`.
     * [provoz] and [lidauths] are null when the server sent them empty. [account] carries the
     * account links, which the linking response already includes.
     */
    data class Linked(
        val zamid: String,
        val zamids: String,
        val provoz: String?,
        val lidauths: String?,
        val account: AccountUpdate = AccountUpdate.NONE,
    ) : LinkOutcome()

    /** Wrong id/ids, no email on file, etc. — the reason is in [serverMessage]. */
    data class Failed(val serverMessage: String) : LinkOutcome()
}

/**
 * Client for the single JSON endpoint `POST {apiBaseURL}/zapp/hello.php`.
 *
 * Every request is form-encoded and always carries `klic`, `akce`, `parametr`, and
 * `provoz` — the server dies with an empty body if any of the first three is missing.
 * Every response is HTTP 200; business failures live inside the JSON (see [ApiEnvelope]).
 */
class PrdokApi(
    baseUrl: String,
    private val client: OkHttpClient = OkHttpClient(),
) {
    private val endpoint = baseUrl.trimEnd('/') + "/zapp/hello.php"

    /**
     * Low-level call: sends one action and returns the parsed envelope.
     * The typed methods below are thin wrappers around this.
     */
    suspend fun call(
        klic: String,
        provoz: String,
        akce: String,
        parametr: String = "",
        extras: Map<String, String> = emptyMap(),
    ): ApiEnvelope = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("klic", klic)
            .add("akce", akce)
            .add("parametr", parametr)
            .add("provoz", provoz)
            .apply { extras.forEach { (name, value) -> add(name, value) } }
            .build()
        val request = Request.Builder().url(endpoint).post(form).build()

        val body = try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw PrdokApiException("Server error (HTTP ${response.code})")
                }
                response.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw PrdokApiException("Network error: ${e.message}", e)
        }
        // die(0) produces "0" or an empty body — either way it's not a usable response.
        if (body.isBlank() || body == "0") {
            throw PrdokApiException("Empty response from server")
        }
        ApiEnvelope.parse(body)
    }

    /**
     * `akce=init` sent with the bootstrap [initKey] (pairing step 1). The server
     * auto-registers a new device and returns its real key in `ulozsi.klic`.
     * The accompanying "nerozpoznán zaměstnanec." message is expected here, not an error.
     */
    suspend fun initDevice(initKey: String, provoz: String): String {
        val envelope = call(initKey, provoz, akce = "init")
        return envelope.ulozsi["klic"]?.takeIf { it.isNotBlank() }
            ?: throw PrdokApiException("Server did not issue a device key")
    }

    /** `akce=propojit_klicem` (pairing step 2): links device [klic] to the employee account. */
    suspend fun linkDevice(klic: String, credentials: Credentials): LinkOutcome {
        val parametr = listOf(
            "zapp",
            klic,
            "${credentials.provoz}_zamestnanci",
            credentials.id,
            credentials.ids,
            credentials.provoz,
        ).joinToString("|")
        return linkDevice(klic, credentials.provoz, parametr)
    }

    /**
     * `akce=propojit_klicem` with a ready-made [parametr], such as a pairing key copied from the
     * employee site. Its one-time code is consumed on success, so it is sent exactly as given.
     */
    suspend fun linkDevice(klic: String, provoz: String, parametr: String): LinkOutcome {
        val envelope = call(klic, provoz, akce = "propojit_klicem", parametr = parametr)

        val zamid = envelope.ulozsi["zamid"]
        val zamids = envelope.ulozsi["zamids"]
        return if (!zamid.isNullOrBlank() && !zamids.isNullOrBlank()) {
            LinkOutcome.Linked(
                zamid = zamid,
                zamids = zamids,
                provoz = envelope.ulozsi["provoz"]?.takeIf { it.isNotBlank() },
                lidauths = envelope.ulozsi["lidauths"]?.takeIf { it.isNotBlank() },
                account = AccountUpdate.from(envelope),
            )
        } else {
            LinkOutcome.Failed(envelope.errText.ifBlank { "Pairing was refused by the server" })
        }
    }

    /**
     * `akce=nic` — does nothing on the server, but the response still carries the account links.
     * Not `init`: without `verze` that answers with an "update the app" error.
     */
    suspend fun fetchAccountState(klic: String, provoz: String): AccountUpdate =
        AccountUpdate.from(call(klic, provoz, akce = "nic"))

    /** `akce=odparovat` — unlink the device. Any 2xx counts as success. */
    suspend fun unpair(klic: String, provoz: String) {
        call(klic, provoz, akce = "odparovat")
    }

    /** `akce=mojesmeny` — all shifts (actual + planned + offered) for one month. */
    suspend fun fetchShifts(klic: String, provoz: String, month: YearMonth): List<Shift> {
        val envelope = call(
            klic, provoz,
            akce = "mojesmeny",
            extras = mapOf("kdy" to month.format(MONTH_FORMAT)),
        )
        requireEmployee(envelope)
        // A response without the roster is a failure, not a month with no shifts.
        val smeny = envelope["smeny"]
        if ((smeny as? JsonObject)?.get("plan") !is JsonArray) {
            throw PrdokApiException("The response has no shifts")
        }
        return ShiftParser.parseShifts(smeny)
    }

    /** `akce=smeny_handl` — open shifts available for pick-up. */
    suspend fun fetchFreeShifts(klic: String, provoz: String): List<FreeShift> {
        val envelope = call(klic, provoz, akce = "smeny_handl")
        requireEmployee(envelope)
        return ShiftParser.parseFreeShifts(envelope["smeny_handl"])
    }

    /** `akce=mojedata` — the employee's own profile. */
    suspend fun fetchProfile(klic: String, provoz: String): Profile {
        val envelope = call(klic, provoz, akce = "mojedata")
        requireEmployee(envelope)
        return ProfileParser.parse(envelope["mojedata"])
    }

    /**
     * `akce=otevrene_dny` — how many days the facility is open in [month], used as the
     * statistics coefficient. Throws [PrdokApiException] when unavailable;
     * the caller falls back to the calendar day count.
     */
    suspend fun fetchOpenDays(klic: String, provoz: String, month: YearMonth): Int {
        val envelope = call(
            klic, provoz,
            akce = "otevrene_dny",
            extras = mapOf("rokmesic" to month.format(MONTH_FORMAT)),
        )
        requireEmployee(envelope)
        return parseOpenDays(envelope["otevrenodnu"])
            ?: throw PrdokApiException(
                envelope.errMessages.firstOrNull() ?: "Open-day count unavailable"
            )
    }

    /**
     * `akce=mzdastruktura` — how [month] scored against the six bonus conditions. Future
     * months answer normally (zeros and `historie = 3`), so no month is special. Throws
     * [PrdokApiException] when the server sends no pay structure.
     */
    suspend fun fetchBonus(klic: String, provoz: String, month: YearMonth): BonusStructure {
        val envelope = call(
            klic, provoz,
            akce = "mzdastruktura",
            extras = mapOf("rokmesic" to month.format(MONTH_FORMAT)),
        )
        requireEmployee(envelope)
        val structure = envelope["mzdastruktura"] as? JsonObject
            ?: throw PrdokApiException(
                envelope.errMessages.firstOrNull() ?: "Pay structure unavailable"
            )
        return BonusParser.parse(structure)
    }

    /**
     * `akce=pridatmoznost` — offer availability for [date]. Hours are validated
     * client-side: start 7..24, end 8..25, start < end (values > 23
     * mean past midnight and are sent literally, e.g. "25:00:00").
     */
    suspend fun offerShift(
        klic: String,
        provoz: String,
        date: LocalDate,
        startHour: Int,
        endHour: Int,
    ): OfferOutcome {
        require(startHour in 7..24) { "startHour must be in 7..24, was $startHour" }
        require(endHour in 8..25) { "endHour must be in 8..25, was $endHour" }
        require(startHour < endHour) { "startHour must be before endHour" }

        val envelope = call(
            klic, provoz,
            akce = "pridatmoznost",
            extras = mapOf(
                "kdy" to date.format(DateTimeFormatter.ISO_LOCAL_DATE),
                "od" to String.format(Locale.ROOT, "%02d:00:00", startHour),
                "do" to String.format(Locale.ROOT, "%02d:00:00", endHour),
            ),
        )
        // `err` may come as a string or an array, so each line is matched on its own.
        val lines = envelope.errMessages
        val message = envelope.errText
        return when {
            ServerStrings.OFFER_SAVED in lines -> OfferOutcome.Saved
            lines.any { it.contains(ServerStrings.OFFER_REJECTED_FRAGMENT, ignoreCase = true) } ->
                OfferOutcome.Rejected(message)
            else -> OfferOutcome.Unexpected(message)
        }
    }

    /** `akce=smazatmoznost` — remove a previously offered availability. */
    suspend fun removeOffer(klic: String, provoz: String, shiftId: Int): RemoveOfferOutcome {
        val envelope = call(
            klic, provoz,
            akce = "smazatmoznost",
            extras = mapOf("smenaid" to shiftId.toString()),
        )
        val lines = envelope.errMessages
        return when {
            ServerStrings.OFFER_REMOVED in lines -> RemoveOfferOutcome.Removed
            ServerStrings.OFFER_NOT_FOUND in lines -> RemoveOfferOutcome.NotFound
            else -> RemoveOfferOutcome.Unexpected(envelope.errText)
        }
    }

    private fun requireEmployee(envelope: ApiEnvelope) {
        if (envelope.isUnrecognizedEmployee) {
            throw PrdokApiException("Device is not linked to an employee account")
        }
    }

    companion object {
        private val MONTH_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM")

        /**
         * `otevrenodnu` is polymorphic: a number, a numeric string, or `false`.
         *  Anything non-numeric reads as null.
         */
        internal fun parseOpenDays(element: JsonElement?): Int? = when (element) {
            null, JsonNull -> null
            is JsonPrimitive -> element.content.toIntOrNull()
            else -> null
        }
    }
}
