package com.scruple.wallet.network.pairing

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LanPairingClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun enforcesStrictPrivateLanUrlCheckByDefault() = runTest {
        val sender = OkHttpLanPairingSender()
        val payload = "xslms1:r:dummy"

        // MockWebServer runs on 127.0.0.1 (loopback) which MUST be rejected by RFC1918 guard
        val loopbackUrl = server.url("/pair").toString()
        assertTrue(sender.postPairingResponse(loopbackUrl, payload).isFailure)
        assertTrue(sender.postPairingResponse("http://8.8.8.8:8080/pair", payload).isFailure)
        assertTrue(sender.postPairingResponse("https://192.168.1.5:8080/pair", payload).isFailure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun postsRawResponseBodyAndDoesNotFollowRedirects() = runTest {
        val sender = OkHttpLanPairingSender(enforcePrivateLanCheck = false)
        val url = server.url("/pair").toString()
        val payload = "xslms1:r:AQABI0VniavN7w"

        // 200 OK succeeds
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        val ok = sender.postPairingResponse(url, payload)
        assertTrue("Expected 200 OK to succeed: ${ok.exceptionOrNull()}", ok.isSuccess)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/pair", recorded.path)
        assertEquals(payload, recorded.body.readUtf8())

        // 302 redirect MUST NOT be followed and must fail
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/other"))
        val redirected = sender.postPairingResponse(url, payload)
        assertTrue(redirected.isFailure)
        assertEquals(2, server.requestCount)

        // 400 error fails cleanly
        server.enqueue(MockResponse().setResponseCode(400).setBody("bad sig"))
        assertTrue(sender.postPairingResponse(url, payload).isFailure)

        // Non-response payload rejected before network call
        assertTrue(sender.postPairingResponse(url, "xslms1:i:not-a-response").isFailure)
        assertEquals(3, server.requestCount)
    }
}
