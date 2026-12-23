package com.stocktracker.feature.portfolio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import com.stocktracker.core.calc.isIsoDate
import java.math.BigDecimal

private val DECIMAL = Regex("""[+-]?(\d+\.?\d*|\.\d+)""")

/**
 * A number typed on a phone. A comma is always the decimal point here, because that is the key a
 * Czech keyboard offers. Broker files are different: parseBrokerNumber reads `1,000` as a thousand.
 */
internal fun parseDecimal(text: String): Double? =
    text.filterNot(Char::isWhitespace).replace(',', '.').takeIf(DECIMAL::matches)?.toDoubleOrNull()

/** [value] as field text: no trailing zeros and never `1.2E7`, which nobody can edit. */
internal fun plainNumber(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

@Composable
internal fun DecimalField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    OutlinedTextField(
        value, onValueChange, label = { Text(label) }, singleLine = true,
        isError = value.isNotBlank() && parseDecimal(value) == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

/** The first thing stopping this trade from being added, or null when it can be. */
internal fun addPositionProblem(
    ticker: String,
    quantity: String,
    price: String,
    buyDate: String,
    isClosed: Boolean,
    sellPrice: String,
    sellDate: String,
): String? = when {
    ticker.isBlank() -> "Enter a ticker"
    (parseDecimal(quantity) ?: 0.0) <= 0 -> "Enter a quantity above 0"
    (parseDecimal(price) ?: 0.0) <= 0 -> "Enter a price above 0"
    !isIsoDate(buyDate) -> "Buy date must be a real date, like 2026-01-31"
    !isClosed -> null
    // 0 is a real sell price: a worthless delisting.
    (parseDecimal(sellPrice) ?: -1.0) < 0 -> "Enter the sell price"
    !isIsoDate(sellDate) -> "Sell date must be a real date, like 2026-01-31"
    else -> null
}
