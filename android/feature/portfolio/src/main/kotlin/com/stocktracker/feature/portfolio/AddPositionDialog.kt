package com.stocktracker.feature.portfolio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.stocktracker.core.designsystem.StockTrackerColors
import com.stocktracker.core.designsystem.components.AppDialog
import com.stocktracker.core.model.Position
import com.stocktracker.core.model.PositionType
import com.stocktracker.core.network.QuoteClient
import com.stocktracker.core.network.YahooLookupClient
import com.stocktracker.core.network.mapQuoteTypeToPositionType
import kotlinx.coroutines.launch
import java.time.LocalDate

private val CURRENCIES = listOf("USD", "EUR", "GBP", "JPY", "CZK", "CHF", "CAD", "AUD")
private val BROKERS = listOf("XTB", "Revolut", "IBKR", "Fio banka", "Degiro", "Trading 212")

/** Field-for-field mirror of AddPositionModal — see the Mobile Sync Blueprint, Phase 4. */
@Composable
fun AddPositionDialog(
    portfolioId: String,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
    prefill: Position? = null,
    viewModel: AddPositionViewModel = hiltViewModel(),
) {
    AddPositionForm(onDismiss = onDismiss, prefill = prefill, onAdd = { viewModel.addPosition(portfolioId, it, onAdded) })
}

/** [prefill] opens the form as a copy of that trade; its id is ignored and a price of 0 starts blank. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AddPositionForm(onDismiss: () -> Unit, prefill: Position?, onAdd: (Position) -> Unit) {
    var ticker by rememberSaveable { mutableStateOf(prefill?.ticker ?: "") }
    var name by rememberSaveable { mutableStateOf(prefill?.name ?: "") }
    var type by rememberSaveable { mutableStateOf(prefill?.type ?: PositionType.STOCK) }
    var quantity by rememberSaveable { mutableStateOf(prefill?.quantity?.let(::plainNumber) ?: "") }
    var priceInput by rememberSaveable { mutableStateOf(prefill?.buyPrice?.takeIf { it > 0 }?.let(::plainNumber) ?: "") }
    var priceIsTotal by rememberSaveable { mutableStateOf(false) }
    var buyDate by rememberSaveable { mutableStateOf(prefill?.buyDate ?: LocalDate.now().toString()) }
    var currency by rememberSaveable { mutableStateOf(prefill?.currency ?: "USD") }
    // A copied trade already has the right currency, so only a fresh one follows the ticker.
    var currencyChosen by rememberSaveable { mutableStateOf(prefill != null) }
    var broker by rememberSaveable { mutableStateOf(prefill?.broker ?: "") }
    var isin by rememberSaveable { mutableStateOf(prefill?.isin ?: "") }
    var isClosed by rememberSaveable { mutableStateOf(false) }
    var sellDate by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var sellPrice by rememberSaveable { mutableStateOf("") }
    var fetchTest by remember { mutableStateOf<FetchTestState>(FetchTestState.Idle) }
    var tickerWasFocused by remember { mutableStateOf(false) }
    var resolvedTicker by rememberSaveable { mutableStateOf(prefill?.ticker ?: "") }
    var submitted by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val qty = parseDecimal(quantity) ?: 0.0
    val rawPrice = parseDecimal(priceInput) ?: 0.0
    val perSharePrice = if (priceIsTotal && qty > 0) rawPrice / qty else rawPrice
    val problem = addPositionProblem(ticker, quantity, priceInput, buyDate, isClosed, sellPrice, sellDate)

    AppDialog(
        onDismissRequest = onDismiss,
        // A tap beside the form must not throw away what was typed.
        dismissOnClickOutside = false,
        title = { Text(if (prefill != null) "Copy trade" else "Add position") },
        text = {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(
                        ticker, { ticker = it.uppercase(); fetchTest = FetchTestState.Idle },
                        label = { Text("Ticker") }, singleLine = true,
                        modifier = Modifier.weight(1f).onFocusChanged { focusState ->
                            // Mirrors AddPositionModal's ticker-blur autofill (web) — resolves an
                            // ISIN or bare ticker to its canonical symbol + name + type via Yahoo
                            // search, same lookup EditTickerDialog's "⟲" button uses (that dialog
                            // doesn't auto-set type, matching web's PortfolioTable edit-mode parity).
                            if (tickerWasFocused && !focusState.isFocused && ticker.isNotBlank() && ticker != resolvedTicker) {
                                val typed = ticker
                                resolvedTicker = typed
                                scope.launch {
                                    val hit = try { YahooLookupClient.lookupIsinWithName(typed) } catch (_: Exception) { null }
                                    // The answer is for what was typed then, not for a ticker retyped since.
                                    if (ticker != typed) return@launch
                                    if (hit != null) {
                                        ticker = hit.ticker.uppercase()
                                        resolvedTicker = ticker
                                        hit.name?.let { name = it }
                                        type = mapQuoteTypeToPositionType(hit.quoteType)
                                    }
                                    val resolved = ticker
                                    val quoted = try { QuoteClient.fetchQuote(resolved).currency } catch (_: Exception) { null }
                                    if (!currencyChosen && ticker == resolved && quoted in CURRENCIES) currency = quoted!!
                                }
                            }
                            tickerWasFocused = focusState.isFocused
                        },
                    )
                    TextButton(
                        enabled = ticker.isNotBlank() && fetchTest != FetchTestState.Loading,
                        onClick = {
                            fetchTest = FetchTestState.Loading
                            scope.launch {
                                fetchTest = try {
                                    val quote = QuoteClient.fetchQuote(ticker)
                                    FetchTestState.Ok("${quote.price} ${quote.currency}")
                                } catch (e: Exception) {
                                    FetchTestState.Error(e.message ?: "Failed")
                                }
                            }
                        },
                    ) { Text(if (fetchTest == FetchTestState.Loading) "…" else "▶ Test") }
                }
                when (val state = fetchTest) {
                    is FetchTestState.Ok -> Text("✓ ${state.msg}", style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = StockTrackerColors.gain)
                    is FetchTestState.Error -> Text("✗ ${state.msg}", style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = StockTrackerColors.loss)
                    else -> {}
                }

                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                var typeExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(expanded = typeExpanded, onExpandedChange = { typeExpanded = it }) {
                    OutlinedTextField(
                        value = type.name, onValueChange = {}, readOnly = true, label = { Text("Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = typeExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(),
                    )
                    DropdownMenu(expanded = typeExpanded, onDismissRequest = { typeExpanded = false }) {
                        PositionType.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.name) }, onClick = { type = option; typeExpanded = false })
                        }
                    }
                }

                DecimalField(quantity, { quantity = it }, "Quantity")

                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    DecimalField(priceInput, { priceInput = it }, if (priceIsTotal) "Total price" else "Price / share", Modifier.weight(1f))
                    // Names what a tap does; it used to name the current mode, which the label already shows.
                    TextButton(onClick = { priceIsTotal = !priceIsTotal }) { Text(if (priceIsTotal) "Use / share" else "Use total") }
                }
                if (priceIsTotal && qty > 0 && rawPrice > 0) {
                    Text("= ${String.format(java.util.Locale.US, "%.4f", perSharePrice)} / share", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                }

                OutlinedTextField(buyDate, { buyDate = it }, label = { Text("Buy date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                var currencyExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(expanded = currencyExpanded, onExpandedChange = { currencyExpanded = it }) {
                    OutlinedTextField(
                        value = currency, onValueChange = {}, readOnly = true, label = { Text("Currency") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = currencyExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(),
                    )
                    DropdownMenu(expanded = currencyExpanded, onDismissRequest = { currencyExpanded = false }) {
                        CURRENCIES.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { currency = option; currencyChosen = true; currencyExpanded = false }) }
                    }
                }

                OutlinedTextField(broker, { broker = it }, label = { Text("Broker") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow { BROKERS.forEach { b -> TextButton(onClick = { broker = b }) { Text(b, style = androidx.compose.material3.MaterialTheme.typography.labelSmall) } } }

                OutlinedTextField(isin, { isin = it }, label = { Text("ISIN (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = isClosed, onCheckedChange = { isClosed = it })
                    Text("Closed position")
                }
                if (isClosed) {
                    OutlinedTextField(sellDate, { sellDate = it }, label = { Text("Sell date") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    DecimalField(sellPrice, { sellPrice = it }, "Sell price")
                }
            }
            problem?.let {
                Text(
                    it, style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                // The dialog closes only after the save, so a second tap would add the trade twice.
                enabled = problem == null && !submitted,
                onClick = {
                    submitted = true
                    onAdd(
                        Position(
                            id = "", ticker = ticker.trim(), name = name.ifBlank { ticker.trim() }, type = type,
                            quantity = qty, buyPrice = perSharePrice, buyDate = buyDate, currency = currency,
                            broker = broker.ifBlank { null }, isin = isin.ifBlank { null },
                            sellPrice = if (isClosed) parseDecimal(sellPrice) else null,
                            sellDate = if (isClosed) sellDate else null,
                        ),
                    )
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
