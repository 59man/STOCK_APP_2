package com.stocktracker.feature.portfolio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stocktracker.core.calc.ReportView
import com.stocktracker.core.data.CompanyReportsRepository
import com.stocktracker.core.data.KeptReports
import com.stocktracker.core.data.QuoteRepository
import com.stocktracker.core.data.ReportsStatus
import com.stocktracker.core.model.PriceHistory
import com.stocktracker.core.model.Quote
import com.stocktracker.core.network.HistoryClient
import com.stocktracker.core.network.TickerHistoryResult
import com.stocktracker.core.network.loadReportPrices
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One company's news address on its way to the server, or why the last one was not saved. */
data class NewsSave(val saving: Boolean = false, val reason: String? = null)

data class CompanyReportsUiState(
    val kept: KeptReports? = null,
    val status: ReportsStatus? = null, // null while loading
    val refreshing: Boolean = false,
    val view: ReportView = ReportView.COMPANY,
    val czk: Boolean = false,
    val rates: Map<String, PriceHistory> = emptyMap(),
    val ratesFailed: Boolean = false,
    val prices: Map<String, TickerHistoryResult> = emptyMap(),
    val ratesPending: Boolean = false,
    val newsSaves: Map<String, NewsSave> = emptyMap(),
) {
    /** A run that was being watched when the connection was lost does not count. */
    val running: Boolean
        get() = refreshing || (kept?.answer?.running == true && (status == null || status == ReportsStatus.OK))
}

/** The overview and the detail screen share one, so opening a company loads nothing twice. */
@HiltViewModel
class CompanyReportsViewModel internal constructor(
    private val repository: CompanyReportsRepository,
    private val quotes: StateFlow<Map<String, Quote>>,
    private val fxHistory: suspend (String) -> PriceHistory,
    private val priceHistory: suspend (String, String?) -> TickerHistoryResult,
) : ViewModel() {
    @Inject
    constructor(repository: CompanyReportsRepository, quoteRepository: QuoteRepository) : this(
        repository,
        quoteRepository.quotes,
        HistoryClient::fetchFxHistory,
        { ticker, oldestEnd -> loadReportPrices(ticker, oldestEnd) },
    )

    private val state = MutableStateFlow(CompanyReportsUiState())
    val uiState: StateFlow<CompanyReportsUiState> = state

    private var following: Job? = null

    /** The user's Refresh on its way to the server. Not part of [following]: leaving the screen must not drop it. */
    private var asking = false

    // A count, because the detail screen opens before the overview it covers closes.
    private var watchers = 0

    /** A run or a new address was asked for and its result not read yet, or the last read failed. */
    private var unread = false

    private val ratesRunning = mutableSetOf<String>()
    // Since the screen was last opened or Refresh tapped; the client decides if that means a request.
    private val ratesAsked = mutableSetOf<String>()
    private val ratesMissing = mutableSetOf<String>()
    private val pricesAsked = mutableMapOf<String, String?>()

    init {
        viewModelScope.launch { quotes.collect { loadRates() } }
    }

    /** The tab became visible. */
    fun open() {
        watchers++
        ratesAsked.clear()
        ratesMissing.clear()
        state.update { it.copy(ratesFailed = false, refreshing = asking) }
        replaceFollowing {
            val kept = repository.kept()
            val follow = unread || repository.isStale(kept) || kept?.answer?.running == true
            state.update { it.copy(kept = kept, status = if (follow) null else ReportsStatus.OK) }
            loadRates()
            if (follow) repository.follow().show()
        }
    }

    /** The tab is no longer visible. Changes nothing on screen. */
    fun close() {
        if (--watchers > 0) return
        following?.cancel()
        state.update { it.copy(refreshing = asking) }
    }

    fun refresh() {
        if (asking) return
        asking = true
        following?.cancel()
        // A tap asks again for the rates, also for what could not be loaded while the phone was offline.
        ratesAsked.clear()
        ratesMissing.clear()
        state.update { it.copy(refreshing = true, ratesFailed = false) }
        loadRates()
        viewModelScope.launch {
            val asked = repository.requestRun()
            asking = false
            unread = true
            when {
                asked != ReportsStatus.OK -> state.update { it.copy(status = asked, refreshing = false) }
                watchers > 0 -> replaceFollowing { repository.follow().show() }
                else -> state.update { it.copy(refreshing = false) }
            }
        }
    }

    fun setView(view: ReportView) = state.update { it.copy(view = view) }

    fun setCzk(on: Boolean) = state.update { it.copy(czk = on) }

    /** Prices for one company's detail. A ticker without any is kept as empty and asked again next time. */
    fun loadPrices(ticker: String, oldestEnd: String?) {
        fun isAsked() = ticker in pricesAsked && pricesAsked[ticker] == oldestEnd
        if (isAsked()) return
        pricesAsked[ticker] = oldestEnd
        viewModelScope.launch {
            val found = try {
                priceHistory(ticker, oldestEnd)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TickerHistoryResult(emptyList(), null)
            }
            // A later call asked for another range; its answer counts, whichever comes first.
            if (!isAsked()) return@launch
            if (found.points.isEmpty()) {
                pricesAsked.remove(ticker)
                if (state.value.prices[ticker]?.points?.isNotEmpty() == true) return@launch
            }
            state.update { it.copy(prices = it.prices + (ticker to found)) }
            loadRates()
        }
    }

    /** Runs here and not in the screen, so turning the phone or going back does not cancel it. */
    fun saveNewsSource(ticker: String, address: String) {
        if (state.value.newsSaves[ticker]?.saving == true) return
        setNewsSave(ticker, NewsSave(saving = true))
        viewModelScope.launch {
            val reason = repository.saveNewsSource(ticker, address)
            setNewsSave(ticker, NewsSave(reason = reason))
            if (reason == null) {
                unread = true
                if (watchers > 0) replaceFollowing { repository.follow().show() }
            }
        }
    }

    fun clearNewsReason(ticker: String) {
        val save = state.value.newsSaves[ticker] ?: return
        setNewsSave(ticker, save.copy(reason = null))
    }

    private fun setNewsSave(ticker: String, save: NewsSave) =
        state.update { it.copy(newsSaves = it.newsSaves + (ticker to save)) }

    private fun replaceFollowing(block: suspend () -> Unit) {
        following?.cancel()
        following = viewModelScope.launch { block() }
    }

    private suspend fun Flow<ReportsStatus>.show() = collect { status ->
        unread = status != ReportsStatus.OK
        val kept = if (status == ReportsStatus.OK) repository.kept() else state.value.kept
        state.update { it.copy(kept = kept, status = status, refreshing = asking) }
        loadRates()
    }

    /** Every currency of a period, price or company's quote. Each is asked on its own. */
    private fun loadRates() {
        val current = state.value
        val companies = current.kept?.answer?.companies.orEmpty()
        val periods = companies.values.flatMap { it.annual.values + it.quarterly.values }
        // Quotes of other holdings, ETFs for example, need no rate here and must not report one missing.
        val companyQuotes = quotes.value.filterKeys { it.trim().uppercase() in companies }.values
        val currencies = periods.map { it.currency } +
            companyQuotes.map { it.currency } +
            current.prices.values.map { it.currency }
        for (currency in currencies.filterNotNull().distinct()) {
            if (currency.isEmpty() || currency == "CZK") continue
            if (currency in ratesAsked || !ratesRunning.add(currency)) continue
            ratesAsked += currency
            // Rates that are there stay in use meanwhile, so nothing has to wait for the newer ones.
            state.update { it.copy(ratesPending = ratesRunning.any { c -> c !in it.rates }) }
            viewModelScope.launch {
                val history = fxHistory(currency)
                ratesRunning -= currency
                // Missing means no rates at all, also after an earlier request of this currency failed.
                if (history.isEmpty() && currency !in state.value.rates) ratesMissing += currency else ratesMissing -= currency
                state.update {
                    it.copy(
                        rates = if (history.isEmpty()) it.rates else it.rates + (currency to history),
                        ratesPending = ratesRunning.any { c -> c !in it.rates },
                        ratesFailed = ratesMissing.isNotEmpty(),
                    )
                }
            }
        }
    }
}
