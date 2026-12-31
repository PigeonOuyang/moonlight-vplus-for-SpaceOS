package com.limelight.nvstream.http

import com.limelight.spatial.HostWindowInfo
import com.limelight.spatial.WindowStreamContract
import com.limelight.spatial.WindowStreamHostPolicy
import com.limelight.spatial.WindowStreamPlacement
import com.limelight.spatial.WindowStreamPlacementStore
import com.limelight.spatial.WindowStreamSide
import java.io.IOException
import java.security.PrivateKey
import java.security.cert.X509Certificate
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer

class SunshineWindowHostTest {
    @Test
    fun parsesWindowsAndStringIdsIntoLongs() {
        val json = """
            {"windows":[
              {"id":"140737488355328","title":"Notepad","process_name":"notepad.exe",
               "class_name":"Notepad","x":-32000,"y":10,"width":800,"height":600,
               "client_x":8,"client_y":31,"client_width":784,"client_height":561,
               "visible":true,"minimized":false,"extra":"ignored"},
              {"id":"42","title":"","process_name":"","class_name":"","x":0,"y":0,
               "width":1,"height":2,"client_x":3,"client_y":4,"client_width":5,
               "client_height":6,"visible":false,"minimized":true}
            ]}
        """.trimIndent()
        val windows = SunshineWindowHost.parseHostWindows(json)
        assertEquals(2, windows.size)
        assertEquals(
            HostWindowInfo(
                140737488355328L, "Notepad", "notepad.exe", "Notepad",
                -32000, 10, 800, 600, 8, 31, 784, 561, true, false
            ),
            windows[0]
        )
        assertEquals(
            HostWindowInfo(
                42L, "", "", "",
                0, 0, 1, 2, 3, 4, 5, 6, false, true
            ),
            windows[1]
        )
    }

    @Test
    fun emptyWindowsArrayReturnsEmptyList() {
        assertTrue(SunshineWindowHost.parseHostWindows("""{"windows":[]}""").isEmpty())
    }

    @Test
    fun missingOrWrongTypeFieldsAreRejected() {
        val requiredFields = listOf(
            "id", "title", "process_name", "class_name", "x", "y", "width", "height",
            "client_x", "client_y", "client_width", "client_height", "visible", "minimized"
        )
        for (field in requiredFields) {
            val entry = validEntry()
            entry.remove(field)
            val json = wrap(entry)
            assertThrows(IOException::class.java) { SunshineWindowHost.parseHostWindows(json) }
        }

        for (badJson in listOf(
            "{}",
            """{"windows":null}""",
            """{"windows":{}}""",
            """{"windows":[1]}""",
            """{"windows":[null]}"""
        )) {
            assertThrows(IOException::class.java) { SunshineWindowHost.parseHostWindows(badJson) }
        }

        val wrongTypes = listOf<Pair<String, Any?>>(
            "title" to 5,
            "process_name" to JSONObject.NULL,
            "class_name" to true,
            "x" to "10",
            "y" to 1.5,
            "width" to 2147483648L,
            "height" to true,
            "client_x" to JSONObject.NULL,
            "visible" to "true",
            "minimized" to 0,
            "id" to 123
        )
        for ((field, value) in wrongTypes) {
            val entry = validEntry().put(field, value)
            val json = wrap(entry)
            assertThrows(IOException::class.java) { SunshineWindowHost.parseHostWindows(json) }
        }
    }

    @Test
    fun invalidWindowIdsAndMalformedJsonAreRejected() {
        for (id in listOf("", "abc", "-1", "+1", "1.5", " 1", "0", "9223372036854775808")) {
            val entry = validEntry().put("id", id)
            val json = wrap(entry)
            assertThrows(IOException::class.java) { SunshineWindowHost.parseHostWindows(json) }
        }
        for (badJson in listOf("", "not json", "[]", "{", """{"windows":[""")) {
            assertThrows(IOException::class.java) { SunshineWindowHost.parseHostWindows(badJson) }
        }
    }

    @Test
    fun actionPayloadAndResponseParsingAreStrict() {
        assertEquals(
            setOf(SunshineWindowHost.ACTION_MINIMIZE, SunshineWindowHost.ACTION_RESTORE,
                SunshineWindowHost.ACTION_RETURN),
            SunshineWindowHost.WINDOW_ACTIONS
        )
        assertEquals("return", SunshineWindowHost.ACTION_RETURN)
        for (action in SunshineWindowHost.WINDOW_ACTIONS) {
            val payload = JSONObject(SunshineWindowHost.buildWindowActionJson(42L, action))
            assertEquals("42", payload.get("id"))
            assertTrue(payload.get("id") is String)
            assertEquals(action, payload.get("action"))
        }
        for (action in listOf("", "MINIMIZE", "maximize", "close", "close ")) {
            assertThrows(IllegalArgumentException::class.java) {
                SunshineWindowHost.buildWindowActionJson(42L, action)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SunshineWindowHost.buildWindowActionJson(0L, "return")
        }

        assertTrue(SunshineWindowHost.parseWindowActionResponse("""{"ok":true}"""))
        assertFalse(SunshineWindowHost.parseWindowActionResponse("""{"ok":false}"""))
        assertFalse(SunshineWindowHost.parseWindowActionResponse("""{"ok":"true"}"""))
        assertFalse(SunshineWindowHost.parseWindowActionResponse("""{"ok":1}"""))
        assertFalse(SunshineWindowHost.parseWindowActionResponse("""{}"""))
        assertFalse(SunshineWindowHost.parseWindowActionResponse("not json"))
        assertFalse(SunshineWindowHost.parseWindowActionResponse(""))
    }

    @Test
    fun windowStreamDisplayNamesRoundTripAndRejectInvalidValues() {
        assertEquals("winid:123", WindowStreamContract.displayNameFor(123L))
        assertEquals(123L, WindowStreamContract.parseWindowId("winid:123"))
        assertEquals(140737488355328L, WindowStreamContract.parseWindowId("winid:140737488355328"))
        for (invalid in listOf<String?>(
            null, "", "winid:", "winid:-1", "winid:+1", "winid:1.0", "winid: 1",
            "winid:abc", "WINID:1", "winid:0", "winid:9223372036854775808", "display1"
        )) {
            assertNull(WindowStreamContract.parseWindowId(invalid))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WindowStreamContract.displayNameFor(0L)
        }
    }

    @Test
    fun windowStreamSlotExtrasStayWithinOneThroughEight() {
        for (index in 0 until WindowStreamContract.WINDOW_SLOT_MAX) {
            val extra = WindowStreamContract.windowSlotExtra(index)
            assertEquals(index + 1, extra)
            assertEquals(index + 1, WindowStreamContract.parseWindowSlot(extra))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WindowStreamContract.windowSlotExtra(WindowStreamContract.WINDOW_SLOT_MAX)
        }
        for (invalid in listOf(-1, 0, 9, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertNull(WindowStreamContract.parseWindowSlot(invalid))
        }
    }

    @Test
    fun spatialControlsOnlyAttachToMainSpatialStreams() {
        assertTrue(WindowStreamContract.shouldAttachSpatialStreamControls(
            isWindowStream = false, isSpatialPlatform = true))
        assertFalse(WindowStreamContract.shouldAttachSpatialStreamControls(
            isWindowStream = true, isSpatialPlatform = true))
        assertFalse(WindowStreamContract.shouldAttachSpatialStreamControls(
            isWindowStream = false, isSpatialPlatform = false))
        assertFalse(WindowStreamContract.shouldAttachSpatialStreamControls(
            isWindowStream = true, isSpatialPlatform = false))
    }

    @Test
    fun hostReturnIsSentOnceOnlyForRealWindowStreamClose() {
        assertTrue(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = false,
            changingConfigurations = false, changingResolution = false,
            activityDestroyed = false, userRequest = true, isFinishing = true))
        assertTrue(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = false,
            changingConfigurations = false, changingResolution = false,
            activityDestroyed = true, userRequest = false, isFinishing = false))
        assertFalse(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = true,
            changingConfigurations = false, changingResolution = false,
            activityDestroyed = false, userRequest = true, isFinishing = true))
        assertFalse(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = false, alreadyRequested = false,
            changingConfigurations = false, changingResolution = false,
            activityDestroyed = false, userRequest = true, isFinishing = true))
        assertFalse(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = false,
            changingConfigurations = true, changingResolution = false,
            activityDestroyed = false, userRequest = true, isFinishing = true))
        assertFalse(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = false,
            changingConfigurations = false, changingResolution = true,
            activityDestroyed = false, userRequest = true, isFinishing = true))
        assertFalse(WindowStreamHostPolicy.shouldReturnHostWindow(
            isWindowStream = true, alreadyRequested = false,
            changingConfigurations = false, changingResolution = false,
            activityDestroyed = false, userRequest = false, isFinishing = true))
    }

    @Test
    fun hostVisibilityActionsStopWhenClosingOrFinishing() {
        assertTrue(WindowStreamHostPolicy.canSendVisibilityAction(
            isWindowStream = true, closing = false, finishing = false,
            destroying = false, destroyed = false))
        assertFalse(WindowStreamHostPolicy.canSendVisibilityAction(
            isWindowStream = false, closing = false, finishing = false,
            destroying = false, destroyed = false))
        for (state in listOf(
            listOf(true, false, false, false),
            listOf(false, true, false, false),
            listOf(false, false, true, false),
            listOf(false, false, false, true)
        )) {
            assertFalse(WindowStreamHostPolicy.canSendVisibilityAction(
                isWindowStream = true, closing = state[0], finishing = state[1],
                destroying = state[2], destroyed = state[3]))
        }
    }

    @Test
    fun placementStoreReturnsOnlyFreshUnconsumedPlacements() {
        val container = 4242
        val placement = WindowStreamPlacement(WindowStreamSide.LEFT, container, 24)
        WindowStreamPlacementStore.put(container, placement)
        assertEquals(placement, WindowStreamPlacementStore.take(container))
        assertNull(WindowStreamPlacementStore.take(container))

        val stale = WindowStreamPlacement(
            WindowStreamSide.TOP,
            container,
            16,
            createdMillis = System.nanoTime() / 1_000_000L - 3001L
        )
        WindowStreamPlacementStore.put(container, stale)
        assertNull(WindowStreamPlacementStore.take(container))
        assertNull(WindowStreamPlacementStore.take(container))
    }

    @Test(timeout = 10_000)
    fun getHostWindowsUsesPairedHttpsAndRejectsHostErrors() = withPairedServer { server, http ->
        server.enqueue(
            MockResponse.Builder()
                .body("""{"windows":[{"id":"99","title":"Game","process_name":"game.exe","class_name":"Game","x":1,"y":2,"width":3,"height":4,"client_x":5,"client_y":6,"client_width":7,"client_height":8,"visible":true,"minimized":false}]}""")
                .build()
        )
        val windows = http.getHostWindows()
        assertEquals(1, windows.size)
        assertEquals(99L, windows[0].id)
        assertEquals("Game", windows[0].title)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/windows", request.url.encodedPath)
        assertNull(request.url.query)

        server.enqueue(MockResponse.Builder().code(500).body("""{"windows":[]}""").build())
        val error = assertThrows(HostHttpResponseException::class.java) { http.getHostWindows() }
        assertEquals(500, error.getErrorCode())
        server.takeRequest()
    }

    @Test(timeout = 10_000)
    fun getHostWindowIconReturnsNullOn404AndBytesOnSuccess() = withPairedServer { server, http ->
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        server.enqueue(MockResponse.Builder().code(404).build())
        assertNull(http.getHostWindowIcon(4660L))
        val notFound = server.takeRequest()
        assertEquals("GET", notFound.method)
        assertEquals("/window-icon", notFound.url.encodedPath)
        assertEquals("4660", notFound.url.queryParameter("id"))

        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(png)).build())
        assertArrayEquals(png, http.getHostWindowIcon(4660L))
        val success = server.takeRequest()
        assertEquals("/window-icon", success.url.encodedPath)
        assertEquals("4660", success.url.queryParameter("id"))

        server.enqueue(MockResponse.Builder().code(500).build())
        val error = assertThrows(HostHttpResponseException::class.java) {
            http.getHostWindowIcon(4660L)
        }
        assertEquals(500, error.getErrorCode())
        server.takeRequest()
    }

    @Test(timeout = 20_000)
    fun getHostWindowIconRejectsOversizedResponses() = withPairedServer { server, http ->
        val oversized = ByteArray((SunshineWindowHost.MAX_WINDOW_ICON_BYTES + 1).toInt())
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(oversized)).build())
        assertThrows(IOException::class.java) { http.getHostWindowIcon(1L) }
        server.takeRequest()
    }

    @Test(timeout = 10_000)
    fun requestHostWindowActionPostsJsonAndHonorsOk() = withPairedServer { server, http ->
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())
        assertTrue(http.requestHostWindowAction(12345L, "minimize"))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/window/action", request.url.encodedPath)
        assertTrue(request.headers["Content-Type"].orEmpty().startsWith("application/json"))
        val body = JSONObject(requireNotNull(request.body).utf8())
        assertEquals("12345", body.get("id"))
        assertTrue(body.get("id") is String)
        assertEquals("minimize", body.get("action"))

        server.enqueue(MockResponse.Builder().code(500).body("""{"ok":true}""").build())
        assertFalse(http.requestHostWindowAction(12345L, "return"))
        server.takeRequest()

        server.enqueue(MockResponse.Builder().body("""{"ok":false}""").build())
        assertFalse(http.requestHostWindowAction(12345L, "restore"))
        server.takeRequest()

        server.enqueue(MockResponse.Builder().body("not json").build())
        assertFalse(http.requestHostWindowAction(12345L, "restore"))
        server.takeRequest()
    }

    @Test(timeout = 10_000)
    fun returnHostWindowPostsReturnAction() = withPairedServer { server, http ->
        server.enqueue(MockResponse.Builder().body("""{"ok":true}""").build())
        assertTrue(http.returnHostWindow(77L))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/window/action", request.url.encodedPath)
        val body = JSONObject(requireNotNull(request.body).utf8())
        assertEquals("77", body.get("id"))
        assertEquals("return", body.get("action"))
    }

    @Test(timeout = 10_000)
    fun requestHostWindowActionRejectsUnsupportedActionsBeforeNetwork() = withPairedServer { server, http ->
        for (action in listOf("", "MINIMIZE", "maximize", "close", "close ")) {
            assertThrows(IllegalArgumentException::class.java) {
                http.requestHostWindowAction(1L, action)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            http.requestHostWindowAction(0L, "return")
        }
        assertEquals(0, server.requestCount)
    }

    private fun validEntry(): JSONObject = JSONObject(
        """{"id":"12","title":"T","process_name":"p.exe","class_name":"C","x":0,"y":0,"width":10,"height":20,"client_x":1,"client_y":2,"client_width":3,"client_height":4,"visible":true,"minimized":false}"""
    )

    private fun wrap(entry: JSONObject): String =
        JSONObject().put("windows", JSONArray().put(entry)).toString()

    private fun withPairedServer(block: (MockWebServer, NvHTTP) -> Unit) {
        val hostCert = certificate("host")
        val clientCert = certificate("client")
        MockWebServer().use { server ->
            val certificates = HandshakeCertificates.Builder()
                .heldCertificate(hostCert)
                .addTrustedCertificate(clientCert.certificate)
                .build()
            server.useHttps(certificates.sslSocketFactory())
            server.requireClientAuth()
            server.start()
            val http = NvHTTP(
                ComputerDetails.AddressTuple(server.hostName, server.port),
                server.port,
                "test-client-id",
                "test-client",
                hostCert.certificate,
                TestCryptoProvider(clientCert)
            )
            block(server, http)
        }
    }

    private fun certificate(commonName: String): HeldCertificate {
        return HeldCertificate.Builder()
            .commonName(commonName)
            .addSubjectAlternativeName("localhost")
            .build()
    }

    private class TestCryptoProvider(
        private val identity: HeldCertificate
    ) : LimelightCryptoProvider {
        override fun getClientCertificate(): X509Certificate = identity.certificate

        override fun getClientPrivateKey(): PrivateKey = identity.keyPair.private

        override fun getPemEncodedClientCertificate(): ByteArray =
            identity.certificatePem().toByteArray(Charsets.UTF_8)

        override fun encodeBase64String(data: ByteArray): String =
            java.util.Base64.getEncoder().encodeToString(data)
    }
}
