package com.stocktracker.core.data

import com.stocktracker.core.network.NewsSourceBody
import com.stocktracker.core.network.ReportsApi
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class CompanyReportsRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private fun reply(code: Int, body: String, type: String = "application/json"): Response<ResponseBody> {
        val content = body.toResponseBody(type.toMediaType())
        return if (code < 300) Response.success(code, content) else Response.error(code, content)
    }

    private fun answer(running: Boolean = false, checkedAt: String = "first") = reply(
        200,
        """{"version":1,"checkedAt":"$checkedAt","running":$running,"companies":{"AAA.XX":{"annual":{"2025-12-31":{"currency":"USD","revenue":5.0}}}}}""",
    )

    private inner class FakeApi : ReportsApi {
        var onGet: () -> Response<ResponseBody> = { answer() }
        var onRefresh: () -> Response<ResponseBody> = { reply(202, """{"running":true}""") }
        var onPut: () -> Response<ResponseBody> = { reply(200, """{"ok":true}""") }
        var gets = 0
        var refreshes = 0
        val sent = mutableListOf<NewsSourceBody>()
        val calls get() = gets + refreshes + sent.size

        override suspend fun get() = onGet().also { gets++ }
        override suspend fun refresh() = onRefresh().also { refreshes++ }
        override suspend fun setNewsSource(body: NewsSourceBody): Response<ResponseBody> {
            sent += body
            return onPut()
        }
    }

    private val api = FakeApi()
    private var serverUrl = "http://nas.local:4000"
    private var time = 1_000L
    private val file by lazy { folder.root.resolve("kept.json") }

    private fun repository() = CompanyReportsRepository(api, file, { serverUrl }, { time })

    @Test
    fun `a good answer is kept and read back without a connection`() = runTest {
        assertEquals(listOf(ReportsStatus.OK), repository().follow().toList())
        api.onGet = { throw IOException("offline") }

        val kept = repository().kept()!!

        assertEquals(serverUrl, kept.serverUrl)
        assertEquals(1_000L, kept.fetchedAt)
        assertEquals(5.0, kept.answer.companies.getValue("AAA.XX").annual.getValue("2025-12-31").revenue!!, 0.0)
        assertEquals("no temporary file is left", listOf("kept.json"), folder.root.list()!!.toList())
    }

    @Test
    fun `a web page with code 200 means the server is too old`() = runTest {
        assertFailure(ReportsStatus.SERVER_TOO_OLD) { reply(200, "<!doctype html>", "text/html") }
    }

    @Test
    fun `404 means the server is too old`() = runTest {
        assertFailure(ReportsStatus.SERVER_TOO_OLD) { reply(404, "Not found", "text/html") }
    }

    @Test
    fun `401 means the key was refused and the kept answer stays`() = runTest {
        assertFailure(ReportsStatus.KEY_REFUSED) { reply(401, """{"error":"Unauthorized"}""") }
    }

    @Test
    fun `an exception or a 500 is unreachable and the kept answer stays`() = runTest {
        assertFailure(ReportsStatus.UNREACHABLE) { throw IOException("offline") }
        assertFailure(ReportsStatus.UNREACHABLE) { reply(500, "{}") }
        assertFailure(ReportsStatus.UNREACHABLE) { reply(200, "{") }
        assertFailure(ReportsStatus.UNREACHABLE) { reply(200, """{"ok":true}""") }
    }

    private suspend fun assertFailure(expected: ReportsStatus, response: () -> Response<ResponseBody>) {
        api.onGet = { answer() }
        repository().follow().toList()
        val before = file.readText()
        api.onGet = response
        time += 5

        assertEquals(listOf(expected), repository().follow().toList())
        assertEquals(before, file.readText())
    }

    @Test
    fun `no server address sends nothing`() = runTest {
        serverUrl = ""
        val repository = repository()

        assertEquals(listOf(ReportsStatus.NO_SERVER), repository.follow().toList())
        assertEquals(ReportsStatus.NO_SERVER, repository.requestRun())
        assertEquals(
            "Set your server address in Settings to see company reports.",
            repository.saveNewsSource("AAA.XX", ""),
        )
        assertEquals(0, api.calls)
    }

    @Test
    fun `an answer kept from another server is not used`() = runTest {
        repository().follow().toList()
        serverUrl = "http://other.local:4000"

        assertNull(repository().kept())
    }

    @Test
    fun `a cut-off file is ignored`() = runTest {
        assertNull(repository().kept())
        repository().follow().toList()
        file.writeText(file.readText().dropLast(20))

        assertNull(repository().kept())
    }

    @Test
    fun `an answer is stale after one hour`() = runTest {
        val repository = repository()
        assertTrue(repository.isStale(null))
        repository.follow().toList()
        val kept = repository.kept()

        time += 3_600_000
        assertFalse(repository.isStale(kept))
        time += 1
        assertTrue(repository.isStale(kept))
    }

    @Test
    fun `a period with a date that does not exist is dropped`() = runTest {
        val periods = """{"2025-02-30":{"shares":1.0},"2024-12-31":{"shares":2.0}}"""
        api.onGet = {
            reply(200, """{"companies":{"AAA.XX":{"annual":$periods,"quarterly":$periods}}}""")
        }
        repository().follow().toList()

        val company = repository().kept()!!.answer.companies.getValue("AAA.XX")
        assertEquals(setOf("2024-12-31"), company.annual.keys)
        assertEquals(setOf("2024-12-31"), company.quarterly.keys)

        // A file written with such a date is cleaned when read as well.
        file.writeText(file.readText().replace("2024-12-31", "2024-13-01"))
        assertEquals(emptySet<String>(), repository().kept()!!.answer.companies.getValue("AAA.XX").annual.keys)
    }

    @Test
    fun `cancellation is passed on and is not a failure`() = runTest {
        api.onGet = { throw CancellationException("left the tab") }
        api.onRefresh = { throw CancellationException("left the tab") }
        api.onPut = { throw CancellationException("left the tab") }
        val repository = repository()

        val calls = listOf<suspend () -> Any?>(
            { repository.follow().toList() },
            { repository.requestRun() },
            { repository.saveNewsSource("AAA.XX", "") },
        )
        for (call in calls) {
            val thrown = runCatching { call() }.exceptionOrNull()
            assertTrue("got $thrown", thrown is CancellationException)
        }
    }

    @Test
    fun `an asked run is followed until it ends`() = runTest {
        val runs = ArrayDeque(listOf(true, true, false))
        api.onGet = { answer(running = runs.removeFirst()) }

        val repository = repository()
        assertEquals(ReportsStatus.OK, repository.requestRun())
        val statuses = repository.follow().toList()

        assertEquals(List(3) { ReportsStatus.OK }, statuses)
        assertEquals(1, api.refreshes)
        assertEquals(3, api.gets)
        assertEquals(6_000L, currentTime)
    }

    @Test
    fun `a run the server started itself is followed without asking for a new one`() = runTest {
        val runs = ArrayDeque(listOf(true, false))
        api.onGet = { answer(running = runs.removeFirst()) }

        assertEquals(List(2) { ReportsStatus.OK }, repository().follow().toList())
        assertEquals(0, api.refreshes)
        assertEquals(2, api.gets)
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `following stops at the first failure, and a refused run says why`() = runTest {
        val replies = ArrayDeque(listOf(answer(running = true), reply(500, "{}")))
        api.onGet = { replies.removeFirst() }
        assertEquals(listOf(ReportsStatus.OK, ReportsStatus.UNREACHABLE), repository().follow().toList())
        assertEquals(2, api.gets)

        api.onRefresh = { reply(401, "{}") }
        assertEquals(ReportsStatus.KEY_REFUSED, repository().requestRun())
        assertEquals("asking reads nothing", 2, api.gets)
    }

    @Test
    fun `an accepted news address leaves the reading to the caller`() = runTest {
        assertNull(repository().saveNewsSource("AAA.XX", "https://example.com/news"))

        assertEquals(listOf(NewsSourceBody("AAA.XX", "https://example.com/news")), api.sent)
        assertEquals(0, api.gets)
    }

    @Test
    fun `a refused news address gives the server's reason`() = runTest {
        api.onPut = { reply(400, """{"error":"This address is not on the public internet."}""") }

        assertEquals(
            "This address is not on the public internet.",
            repository().saveNewsSource("AAA.XX", "http://10.0.0.1"),
        )
        assertEquals(0, api.gets)
    }

    @Test
    fun `a news address that is not saved says why`() = runTest {
        suspend fun reason(response: () -> Response<ResponseBody>): String? {
            api.onPut = response
            return repository().saveNewsSource("AAA.XX", "")
        }

        assertEquals("Could not reach the server.", reason { throw IOException("offline") })
        assertEquals("Server not reachable.", reason { reply(500, "{}") })
        assertEquals("The server refused the API key. Check it in Settings.", reason { reply(401, "{}") })
        assertEquals("Your server needs an update to show company reports.", reason { reply(404, "", "text/html") })
        assertEquals(0, api.gets)
    }
}
