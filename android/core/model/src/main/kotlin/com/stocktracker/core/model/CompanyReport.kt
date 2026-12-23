package com.stocktracker.core.model

import kotlinx.serialization.Serializable

/*
 * The answer of GET /api/reports (server/reports.js, server/reportsFile.js). Read it with
 * `ignoreUnknownKeys`: it holds fields this app does not use and may gain more.
 */

/** [currency] is null for a period that holds only a share count. */
@Serializable
data class PeriodFigures(
    val currency: String? = null,
    val revenue: Double? = null,
    val ebit: Double? = null,
    val depreciation: Double? = null,
    val earnings: Double? = null,
    val shares: Double? = null,
    val operatingCashFlow: Double? = null,
    val investmentSpending: Double? = null,
    val netCashFlow: Double? = null,
)

@Serializable
data class ReportError(val code: String, val at: String)

/** [annual] and [quarterly] are keyed by the period's end date. */
@Serializable
data class CompanyReport(
    val checkedAt: String? = null,
    val error: ReportError? = null,
    val annual: Map<String, PeriodFigures> = emptyMap(),
    val quarterly: Map<String, PeriodFigures> = emptyMap(),
)

@Serializable
data class NewsItem(val url: String, val title: String, val date: String)

@Serializable
data class CompanyNews(
    val checkedAt: String? = null,
    val error: ReportError? = null,
    val items: List<NewsItem> = emptyList(),
)

/** [companies], [news] and [newsSources] are keyed by ticker. */
@Serializable
data class ReportsAnswer(
    val checkedAt: String? = null,
    val running: Boolean = false,
    val companies: Map<String, CompanyReport> = emptyMap(),
    val news: Map<String, CompanyNews> = emptyMap(),
    val newsSources: Map<String, String> = emptyMap(),
)
