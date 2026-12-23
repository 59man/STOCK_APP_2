package com.stocktracker.core.data

import com.stocktracker.core.model.PeriodFigures
import com.stocktracker.core.model.ReportsAnswer
import com.stocktracker.core.network.NewsSourceBody
import com.stocktracker.core.network.PersistJson
import com.stocktracker.core.network.ReportsApi
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody
import retrofit2.Response

private const val STALE_MS = 3_600_000L
private const val POLL_MS = 3_000L
private const val NOT_SENT = "Could not reach the server."

enum class ReportsStatus { OK, NO_SERVER, KEY_REFUSED, SERVER_TOO_OLD, UNREACHABLE }

/** The last answer, and which server it came from. */
@Serializable
data class KeptReports(val serverUrl: String, val fetchedAt: Long, val answer: ReportsAnswer)

/** Company reports from the owner's server. The phone never asks the figures source itself. */
class CompanyReportsRepository(
    private val api: ReportsApi,
    private val file: File,
    private val serverUrl: suspend () -> String,
    private val now: () -> Long,
) {
    // One fetch at a time, so an older answer never overwrites a newer one.
    private val fetching = Mutex()

    /** Null when nothing is kept, it is from another server or it cannot be read. */
    suspend fun kept(): KeptReports? {
        val url = serverUrl()
        val kept = withContext(Dispatchers.IO) {
            runCatching { PersistJson.decodeFromString<KeptReports>(file.readText()) }.getOrNull()
        }
        return kept?.takeIf { it.serverUrl == url }?.let { it.copy(answer = it.answer.withRealDates()) }
    }

    fun isStale(kept: KeptReports?): Boolean = kept == null || now() - kept.fetchedAt > STALE_MS

    /**
     * Reads the answer, and again every 3 s while the server says a run goes on. Ends with the run
     * or at the first failure. Each OK has saved its answer.
     */
    fun follow(): Flow<ReportsStatus> = flow {
        while (true) {
            val (status, answer) = load()
            emit(status)
            if (answer?.running != true) break
            delay(POLL_MS)
        }
    }

    /** Asks the server for a run, then follows it. */
    fun refresh(): Flow<ReportsStatus> = flow {
        if (serverUrl().isBlank()) return@flow emit(ReportsStatus.NO_SERVER)
        val asked = try {
            statusOf(api.refresh())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReportsStatus.UNREACHABLE
        }
        if (asked != ReportsStatus.OK) return@flow emit(asked)
        emitAll(follow())
    }

    /** Null when saved, else the reason. After a null the caller follows, to read the new headlines. */
    suspend fun saveNewsSource(ticker: String, address: String): String? {
        if (serverUrl().isBlank()) return reason(ReportsStatus.NO_SERVER)
        val response = try {
            api.setNewsSource(NewsSourceBody(ticker, address))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return NOT_SENT
        }
        if (response.code() == 400) {
            // Retrofit keeps an error body in memory, so reading it does not block.
            val words = runCatching {
                PersistJson.decodeFromString<Refusal>(response.errorBody()!!.string()).error
            }.getOrNull()
            if (words != null) return words
        }
        val status = statusOf(response)
        return if (status == ReportsStatus.OK) null else reason(status)
    }

    private suspend fun load(): Pair<ReportsStatus, ReportsAnswer?> = fetching.withLock {
        val url = serverUrl()
        if (url.isBlank()) return ReportsStatus.NO_SERVER to null
        try {
            val response = api.get()
            val status = statusOf(response)
            if (status != ReportsStatus.OK) return status to null
            val answer = withContext(Dispatchers.IO) {
                decode(response.body()!!.string()).also { save(KeptReports(url, now(), it)) }
            }
            ReportsStatus.OK to answer
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReportsStatus.UNREACHABLE to null
        }
    }

    private fun decode(text: String): ReportsAnswer {
        val json = PersistJson.parseToJsonElement(text).jsonObject
        // Every field has a default, so any JSON object would otherwise read as an empty answer.
        require("companies" in json) { "not a reports answer" }
        return PersistJson.decodeFromJsonElement<ReportsAnswer>(json).withRealDates()
    }

    private fun save(kept: KeptReports) {
        val temporary = File(file.path + ".tmp")
        temporary.writeText(PersistJson.encodeToString(kept))
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun statusOf(response: Response<ResponseBody>): ReportsStatus = when {
        response.code() == 401 -> ReportsStatus.KEY_REFUSED
        response.code() == 404 -> ReportsStatus.SERVER_TOO_OLD
        !response.isSuccessful -> ReportsStatus.UNREACHABLE
        // An older server answers an unknown address with the web app's page.
        response.body()?.contentType()?.subtype != "json" -> ReportsStatus.SERVER_TOO_OLD
        else -> ReportsStatus.OK
    }

    private fun reason(status: ReportsStatus): String = when (status) {
        ReportsStatus.NO_SERVER -> "Set your server address in Settings to see company reports."
        ReportsStatus.KEY_REFUSED -> "The server refused the API key. Check it in Settings."
        ReportsStatus.SERVER_TOO_OLD -> "Your server needs an update to show company reports."
        else -> "Server not reachable."
    }
}

@Serializable
private data class Refusal(val error: String? = null)

/**
 * The server checks only the shape of a period's end date and never deletes a period, so one like
 * 2025-02-30 would make the calculations throw on every start.
 */
private fun ReportsAnswer.withRealDates(): ReportsAnswer {
    fun Map<String, PeriodFigures>.real() = filterKeys { runCatching { LocalDate.parse(it) }.isSuccess }
    return copy(companies = companies.mapValues { (_, c) -> c.copy(annual = c.annual.real(), quarterly = c.quarterly.real()) })
}
