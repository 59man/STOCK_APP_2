package com.stocktracker.feature.portfolio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.stocktracker.core.calc.LotPnl
import com.stocktracker.core.calc.convert
import com.stocktracker.core.calc.lotPnl
import com.stocktracker.core.designsystem.NumericTypography
import com.stocktracker.core.designsystem.Spacing
import com.stocktracker.core.designsystem.StockTrackerColors
import com.stocktracker.core.designsystem.components.AppButton
import com.stocktracker.core.designsystem.components.AppButtonVariant
import com.stocktracker.core.designsystem.components.AppCard
import com.stocktracker.core.designsystem.components.Badge
import com.stocktracker.core.model.PortfolioRow
import com.stocktracker.core.model.Position
import java.util.Locale

/** Card-per-lot list — replaces the old fixed-column grid table, whose Price column wrapped
 * money values across multiple lines because it had no room to grow. */
@Composable
internal fun LotListSection(
    row: PortfolioRow,
    displayCurrency: String,
    rates: Map<String, Double>,
    onEdit: (Position) -> Unit,
    onCopy: (Position) -> Unit,
    onDelete: (Position) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        row.positions.forEach { lot ->
            LotCard(
                lot = lot,
                pnl = lotPnl(lot, row) { amount, from, to -> convert(amount, from, to, rates) }
                    ?.let { it.copy(amount = convert(it.amount, row.currency, displayCurrency, rates)) },
                pnlCurrency = displayCurrency,
                onEdit = { onEdit(lot) },
                onCopy = { onCopy(lot) },
                onDelete = { onDelete(lot) },
            )
        }
    }
}

/** [pnl] is already in [pnlCurrency]; null means there is no current price to work it out from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LotCard(
    lot: Position,
    pnl: LotPnl?,
    pnlCurrency: String,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val isSold = com.stocktracker.core.calc.isClosedLot(lot)
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDisplayDate(lot.buyDate), style = NumericTypography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1)
            Badge(
                if (isSold) "Sold" else "Open",
                containerColor = if (isSold) MaterialTheme.colorScheme.surfaceVariant else StockTrackerColors.gain.copy(alpha = 0.16f),
                contentColor = if (isSold) MaterialTheme.colorScheme.onSurfaceVariant else StockTrackerColors.gain,
            )
        }
        LotField("Quantity", formatQty(lot.quantity))
        LotField("Buy price", "${formatMoney(lot.buyPrice)} ${lot.currency}")
        if (isSold) {
            LotField("Sell date", formatDisplayDate(lot.sellDate!!))
            LotField("Sell price", "${formatMoney(lot.sellPrice!!)} ${lot.currency}")
        }
        LotField(
            "Profit / loss",
            pnl?.let { "${signedMoney(it.amount)} $pnlCurrency" } ?: "—",
            color = pnl?.let { pnlColorRounded(it.amount, decimals = 2) },
        )
        pnl?.percent?.let { LotField("Profit / loss %", signedPercent(it), color = pnlColorRounded(it)) }
        lot.broker?.let { LotField("Broker", it) }
        LotField("Czech tax", taxStatusText(com.stocktracker.core.calc.lotTaxStatus(lot, java.time.LocalDate.now().toString())))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            AppButton("Delete", onDelete, variant = AppButtonVariant.Danger)
            AppButton("Copy", onCopy, variant = AppButtonVariant.Primary)
            AppButton("Edit", onEdit, variant = AppButtonVariant.Primary)
        }
    }
}

/** The value drops below its label when both do not fit, as at a large system font. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LotField(label: String, value: String, color: Color? = null) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = Spacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, style = NumericTypography.labelMedium, color = color ?: Color.Unspecified, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun formatQty(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString()
    else String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
