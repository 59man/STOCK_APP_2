package com.stocktracker.core.network

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ReportsApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: ReportsApi
    private val fakeConfig = object : PersistApiConfig {
        override suspend fun serverUrl(): String = server.url("/").toString()
        override suspend fun apiKey(): String = "test-key-123"
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = createReportsApi(fakeConfig)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `the news address body carries both fields`() = runTest {
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))

        api.setNewsSource(NewsSourceBody(ticker = "AAA.XX", address = ""))

        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertEquals("/api/reports/news-source", recorded.path)
        assertEquals("test-key-123", recorded.getHeader("X-API-Key"))
        assertEquals("""{"ticker":"AAA.XX","address":""}""", recorded.body.readUtf8())
    }
}
