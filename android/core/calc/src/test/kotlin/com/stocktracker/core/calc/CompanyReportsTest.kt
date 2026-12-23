package com.stocktracker.core.calc

import com.stocktracker.core.model.CompanyReport
import com.stocktracker.core.model.PeriodFigures
import com.stocktracker.core.model.Position
import com.stocktracker.core.model.PositionType
import com.stocktracker.core.model.PriceHistory
import com.stocktracker.core.model.ReportsAnswer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Runs the same case table as src/utils/companyReports.test.ts. */
class CompanyReportsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val cases = json.parseToJsonElement(
        File(System.getProperty("user.dir")).resolve("../../../test-fixtures/company-reports/cases.json").readText(),
    ).jsonObject

    private fun group(name: String) = cases.getValue(name).jsonArray.map { it.jsonObject }.also { assertTrue(name, it.isNotEmpty()) }

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.number(key: String) = get(key)?.jsonPrimitive?.doubleOrNull

    private fun history(e: JsonElement): PriceHistory =
        e.jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.double }

    private fun lots(e: JsonElement) = e.jsonArray.map {
        val o = it.jsonObject
        Position(
            id = "lot", ticker = "AAA.XX", name = "AAA", type = PositionType.STOCK,
            quantity = o.number("quantity")!!, buyPrice = 1.0, buyDate = o.text("buyDate")!!, currency = "EUR",
            sellPrice = o.number("sellPrice"), sellDate = o.text("sellDate"),
        )
    }

    private fun input(o: JsonObject) = ReportInput(
        report = json.decodeFromJsonElement<CompanyReport>(o.getValue("report")),
        lots = lots(o.getValue("lots")),
        view = ReportView.valueOf(o.text("view")!!.uppercase()),
        czk = o.getValue("czk").jsonPrimitive.boolean,
        today = o.text("today")!!,
        rates = o.getValue("rates").jsonObject.mapValues { history(it.value) },
        prices = history(o.getValue("prices")),
        priceCurrency = o.text("priceCurrency"),
        livePrice = o.number("livePrice"),
        livePriceCurrency = o.text("livePriceCurrency"),
    )

    @Test fun sharesHeld() = group("sharesHeld").forEach { c ->
        assertEquals(c.toString(), c.number("expected")!!, sharesHeldOn(lots(c.getValue("lots")), c.text("date")!!), 0.0)
    }

    @Test fun onOrBefore() = group("onOrBefore").forEach { c ->
        assertEquals(c.toString(), c.number("expected"), valueOnOrBefore(history(c.getValue("history")), c.text("date")!!))
    }

    @Test fun slots() = group("slots").forEach { c ->
        val rows = c.getValue("ends").jsonArray.map {
            PeriodRow(it.jsonPrimitive.content, "EUR", mapOf(FigureId.REVENUE to Cell(1.0, null)))
        }
        val want = c.getValue("labels").jsonArray.map {
            val label = it.jsonPrimitive.content
            PeriodSlot(label, if (label.isEmpty()) null else 1.0)
        }
        assertEquals(want, periodSlots(rows, FigureId.REVENUE, PeriodKind.valueOf(c.text("kind")!!.uppercase())))
    }

    @Test fun amounts() = group("amounts").forEach { c ->
        assertEquals(c.toString(), c.text("expected"), formatAmount(c.number("value")!!))
    }

    /** What the web prints where Java's own formatting would not, beyond the shared cases. */
    @Test fun amountsLikeTheWeb() {
        val expected = mapOf(
            -0.001 to "-0.00", -0.0 to "-0.00", 0.125 to "0.13", 1.005 to "1.01", -999999.995 to "-1,000,000.00",
            -2675000.0 to "-2.67M", Double.NaN to "NaN", Double.NEGATIVE_INFINITY to "-InfinityT",
        )
        for ((value, text) in expected) assertEquals("$value", text, formatAmount(value))
    }

    /** The shape server/reports.js sends: explicit nulls, a period with only a share count, unused fields. */
    @Test fun readsTheServerAnswer() {
        val answer = json.decodeFromString<ReportsAnswer>(
            """
            {"version":1,"checkedAt":null,"running":true,
             "companies":{"AAA.XX":{"checkedAt":"2026-01-02T03:04:05.000Z","error":null,
               "annual":{"2025-12-31":{"currency":"EUR","revenue":12000,"ebit":null,"depreciation":null,"earnings":-5,
                 "shares":1000,"operatingCashFlow":null,"investmentSpending":-1500,"netCashFlow":null}},
               "quarterly":{"2025-09-30":{"currency":null,"shares":1000}}}},
             "news":{"AAA.XX":{"checkedAt":null,"error":{"code":"refused","at":"2026-01-02T03:04:05.000Z"},
               "items":[{"url":"https://example.com/a","title":"A","date":"2026-01-01"}]}},
             "newsSources":{"AAA.XX":"https://example.com/news"},"addedLater":{"x":1}}
            """,
        )
        val company = answer.companies.getValue("AAA.XX")
        assertEquals(-1500.0, company.annual.getValue("2025-12-31").investmentSpending!!, 0.0)
        assertEquals(PeriodFigures(shares = 1000.0), company.quarterly.getValue("2025-09-30"))
        assertEquals("refused", answer.news.getValue("AAA.XX").error?.code)
        assertEquals("2026-01-01", answer.news.getValue("AAA.XX").items.single().date)
        assertEquals("https://example.com/news", answer.newsSources["AAA.XX"])
        assertTrue(answer.running)
    }

    @Test fun build() {
        val build = group("build")
        assertTrue("only ${build.size} build cases", build.size >= 20)
        val failures = build.mapNotNull { c ->
            runCatching { check(c) }.exceptionOrNull()?.let { "${c.text("name")}: ${it.message}" }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private fun check(c: JsonObject) {
        val figures = buildCompanyFigures(input(c.getValue("input").jsonObject))
        for ((path, element) in c.getValue("expect").jsonObject) {
            val want = element.jsonObject
            when (val got = lookUp(figures, path)) {
                is Cell -> {
                    val gap = want.text("gap")
                    if (gap != null) {
                        assertEquals(path, Triple(null, gap, want.number("raw")), Triple(got.value, got.gap?.id, got.raw))
                    } else {
                        assertNull(path, got.gap)
                        assertEquals(path, want.number("value")!!, got.value!!, 1e-9)
                    }
                }
                else -> {
                    val value = want.getValue("value")
                    val expected = if (value is JsonNull) null else value.jsonPrimitive.content
                    assertEquals(path, expected, got?.toString())
                }
            }
        }
    }

    /** annual.<end>.<figure>, quarterly.<end>.<figure>, latestYear.<figure|end>, peNow, peNow.basis, lender */
    private fun lookUp(figures: CompanyFigures, path: String): Any? {
        val keys = path.split('.')
        fun unknown(): Nothing = throw AssertionError("nothing at $path")
        fun cell(row: PeriodRow, key: String) = row.cells[FigureId.entries.firstOrNull { it.id == key }] ?: unknown()
        fun period(rows: List<PeriodRow>) =
            if (keys.size == 3) cell(rows.firstOrNull { it.end == keys[1] } ?: unknown(), keys[2]) else unknown()
        return when (keys[0]) {
            "annual" -> period(figures.annual)
            "quarterly" -> period(figures.quarterly)
            "latestYear" -> when {
                keys.size == 1 && figures.latestYear == null -> null
                keys.size == 2 && keys[1] == "end" -> figures.latestYear?.end ?: unknown()
                keys.size == 2 -> cell(figures.latestYear ?: unknown(), keys[1])
                else -> unknown()
            }
            "peNow" -> when {
                keys.size == 1 -> figures.peNow.cell
                keys == listOf("peNow", "basis") -> figures.peNow.basis?.name?.lowercase()
                else -> unknown()
            }
            "lender" -> if (keys.size == 1) figures.lender else unknown()
            else -> unknown()
        }
    }
}
