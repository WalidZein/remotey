package app.remotey.remotes.googletv

import app.remotey.core.CodeAlphabet
import app.remotey.core.ConnectionState
import app.remotey.core.FailureReason
import app.remotey.core.PairingChallenge
import app.remotey.core.RemoteCommand
import app.remotey.core.RemoteKey
import app.remotey.core.TvAddress
import app.remotey.tvsim.googletv.FakeGoogleTv
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleTvDriverTest {

    private val tv: FakeGoogleTv = fakeTv()
    private val credentials = MemoryCredentials()
    private val driver = tv.driver(credentials)

    @After
    fun tearDown() = runBlocking {
        driver.disconnect()
        tv.close()
    }

    private suspend fun GoogleTvDriver.pairWith(tv: FakeGoogleTv) {
        connect()
        assertEquals(ConnectionState.Pairing(PairingChallenge.EnterCode(6, CodeAlphabet.Hexadecimal)), state.value)
        submitPairingCode(checkNotNull(tv.pairingCode))
        assertTrue(state.value is ConnectionState.Connected)
    }

    @Test
    fun `pairs with the code on the TV and connects`() = runBlocking {
        driver.pairWith(tv)

        assertEquals(1, tv.pairedDevices)
        assertTrue((driver.state.value as ConnectionState.Connected).capabilities.textInput)
        assertNotNull(credentials.values["client_certificate"])
        assertNotNull(credentials.values["tv_certificate"])
    }

    @Test
    fun `codes are accepted in lowercase`() = runBlocking {
        driver.connect()
        driver.submitPairingCode(checkNotNull(tv.pairingCode).lowercase())

        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `a mistyped code is caught without losing the code on screen`() = runBlocking {
        driver.connect()
        val code = checkNotNull(tv.pairingCode)
        val typo = (if (code[0] == '0') "1" else "0") + code.drop(1)

        driver.submitPairingCode(typo)

        assertEquals(ConnectionState.Pairing(PairingChallenge.EnterCode(6, CodeAlphabet.Hexadecimal, wrongCode = true)), driver.state.value)
        assertEquals(code, tv.pairingCode)
        driver.submitPairingCode(code)
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `a wrong code the TV refuses shows a fresh code`() = runBlocking {
        driver.connect()
        val code = checkNotNull(tv.pairingCode)
        val client = checkNotNull(ClientCertificate.load(credentials)).keyPair.public
        // Same check digits, other nonce: passes our check, fails the TV's.
        val wrong = (0..0xFFFF).map { code.take(2) + "%04X".format(it) }
            .first { it != code && PairingSecret.compute(client, tv.certificate.publicKey, it) != null }

        driver.submitPairingCode(wrong)

        assertEquals(ConnectionState.Pairing(PairingChallenge.EnterCode(6, CodeAlphabet.Hexadecimal, wrongCode = true)), driver.state.value)
        val fresh = checkNotNull(tv.pairingCode)
        driver.submitPairingCode(fresh)
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `dismissing the code on the TV rejects pairing`() = runBlocking {
        driver.connect()

        tv.dismissPairing()

        assertEquals(ConnectionState.Failed(FailureReason.PairingRejected), driver.awaitState { it is ConnectionState.Failed })
    }

    @Test
    fun `nobody typing the code times out`() = runBlocking {
        val driver = tv.driver(credentials, tv.settings(codeTimeoutMs = 200))
        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.PairingTimedOut), driver.awaitState { it is ConnectionState.Failed })
        eventually { tv.pairingCode == null }
    }

    @Test
    fun `saved credentials connect without pairing again`() = runBlocking {
        driver.pairWith(tv)
        driver.disconnect()

        val again = tv.driver(credentials)
        again.connect()

        assertTrue(again.state.value is ConnectionState.Connected)
        assertNull(tv.pairingCode)
        assertEquals(1, tv.pairedDevices)
        again.disconnect()
    }

    @Test
    fun `revoked credentials lead to pairing again`() = runBlocking {
        driver.pairWith(tv)
        driver.disconnect()
        tv.forgetPairedDevices()

        driver.connect()

        assertTrue(driver.state.value is ConnectionState.Pairing)
        driver.submitPairingCode(checkNotNull(tv.pairingCode))
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `one broken handshake does not cost the pairing`() = runBlocking {
        driver.pairWith(tv)
        driver.disconnect()
        tv.handshakesToBreak = 1

        driver.connect()

        assertTrue(driver.state.value is ConnectionState.Connected)
        assertNull(tv.pairingCode)
    }

    @Test
    fun `a TV with a new certificate is left for the user to judge`() = runBlocking {
        driver.pairWith(tv)
        val paired = credentials.values.toMap()
        driver.disconnect()
        tv.reset()

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.IdentityChanged), driver.state.value)
        assertEquals(paired, credentials.values.toMap())
        assertNull(tv.pairingCode)
    }

    @Test
    fun `every key on the remote reaches the TV`() = runBlocking {
        driver.pairWith(tv)
        val keys = GoogleTv.layout.allKeys + RemoteKey.Backspace + RemoteKey.Enter

        for (key in keys) assertTrue("$key", driver.send(RemoteCommand.Press(key)).isSuccess)

        eventually { tv.pressedKeys.size == keys.size }
        assertEquals(keys.map { AndroidKeys.code(it) }, tv.pressedKeys)
    }

    @Test
    fun `keys without an Android equivalent fail instead of sending something else`() = runBlocking {
        driver.pairWith(tv)

        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Exit)).isFailure)
    }

    @Test
    fun `power toggles the TV, which stays connected in standby`() = runBlocking {
        driver.pairWith(tv)

        driver.send(RemoteCommand.Press(RemoteKey.Power))

        eventually { !tv.isOn }
        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `typing follows the phone, including corrections`() = runBlocking {
        // Focused before connecting, so the field's counters arrive with the TV's greeting.
        tv.focusTextField()
        driver.pairWith(tv)

        for ((previous, current) in listOf("" to "the", "the" to "the of", "the of" to "the off", "the off" to "the office")) {
            assertTrue(driver.send(RemoteCommand.EditText(previous, current)).isSuccess)
            eventually { tv.text == current }
        }
        driver.send(RemoteCommand.EditText("the office", "the offic"))
        eventually { tv.text == "the offic" }
        driver.send(RemoteCommand.Press(RemoteKey.Enter))
        eventually { tv.submittedTexts == listOf("the offic") }
    }

    @Test
    fun `autocorrect replaces the changed end in one edit`() = runBlocking {
        tv.focusTextField()
        driver.pairWith(tv)
        driver.send(RemoteCommand.EditText("", "teh"))
        eventually { tv.text == "teh" }

        driver.send(RemoteCommand.EditText("teh", "the"))

        eventually { tv.text == "the" }
    }

    @Test
    fun `says what is in the text box on the TV`() = runBlocking {
        driver.pairWith(tv)
        tv.focusTextField("dune")
        eventually { driver.textBox.value?.text == "dune" }
        val box = driver.textBox.value
        assertTrue(driver.send(RemoteCommand.EditText("dune", "dune 2")).isSuccess)
        eventually { driver.textBox.value?.text == "dune 2" }
        assertTrue(box === driver.textBox.value)
    }

    @Test
    fun `text with no field focused is accepted and goes nowhere`() = runBlocking {
        driver.pairWith(tv)

        assertTrue(driver.send(RemoteCommand.EditText("", "hello")).isSuccess)
        assertNull(tv.text)
    }

    @Test
    fun `apps open by link, and package names through the Play Store link`() = runBlocking {
        driver.pairWith(tv)

        driver.send(RemoteCommand.LaunchApp("netflix://"))
        driver.send(RemoteCommand.LaunchApp("org.xbmc.kodi"))

        eventually { tv.launchedLinks.size == 2 }
        assertEquals(listOf("netflix://", "market://launch?id=org.xbmc.kodi"), tv.launchedLinks)
    }

    @Test
    fun `answering pings keeps the connection open`() = runBlocking {
        driver.pairWith(tv)

        // The simulator pings every 100 ms and hangs up after three unanswered pings.
        withContext(Dispatchers.IO) { Thread.sleep(600) }

        assertTrue(driver.state.value is ConnectionState.Connected)
        assertEquals(1, tv.connectedRemotes)
    }

    @Test
    fun `a dropped connection is noticed`() = runBlocking {
        driver.pairWith(tv)

        tv.dropConnections()

        assertEquals(ConnectionState.Failed(FailureReason.ConnectionLost), driver.awaitState { it is ConnectionState.Failed })
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Home)).isFailure)
    }

    @Test
    fun `a TV that goes silent is noticed`() = runBlocking {
        val driver = tv.driver(credentials, tv.settings(idleTimeoutMs = 300))
        driver.pairWith(tv)

        tv.silent = true

        assertEquals(ConnectionState.Failed(FailureReason.ConnectionLost), driver.awaitState { it is ConnectionState.Failed })
        driver.disconnect()
    }

    @Test
    fun `reconnects after a drop`() = runBlocking {
        driver.pairWith(tv)
        tv.dropConnections()
        driver.awaitState { it is ConnectionState.Failed }

        driver.connect()

        assertTrue(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `an address where nothing listens is unreachable`() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val driver = GoogleTvDriver(
            TvAddress("127.0.0.1"),
            credentials,
            GoogleTvSettings(remotePort = closedPort, pairingPort = closedPort, connectTimeoutMs = 500),
        )

        driver.connect()

        assertEquals(ConnectionState.Failed(FailureReason.Unreachable), driver.state.value)
    }

    @Test
    fun `disconnecting while the code is on screen closes the pairing`() = runBlocking {
        driver.connect()
        assertNotNull(tv.pairingCode)

        driver.disconnect()

        assertEquals(ConnectionState.Idle, driver.state.value)
        eventually { tv.pairingCode == null }
    }

    @Test
    fun `cancelling connect leaves no socket open`() = runBlocking {
        BlackHole().use { hole ->
            val driver = hole.driver()
            val connecting = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { driver.connect() }
            val accepted = withContext(Dispatchers.IO) { hole.accept() }

            connecting.cancelAndJoin()

            assertEquals(ConnectionState.Idle, driver.state.value)
            assertTrue(withContext(Dispatchers.IO) { accepted.isClosedByPeer() })
        }
    }

    @Test
    fun `disconnecting mid-connect stops it and leaves no socket open`() = runBlocking {
        BlackHole().use { hole ->
            val driver = hole.driver()
            val connecting = launch(Dispatchers.IO) { driver.connect() }
            val accepted = withContext(Dispatchers.IO) { hole.accept() }

            driver.disconnect()
            connecting.join()

            assertEquals(ConnectionState.Idle, driver.state.value)
            assertTrue(withContext(Dispatchers.IO) { accepted.isClosedByPeer() })
        }
    }

    @Test
    fun `sending before connecting fails`() = runBlocking {
        assertTrue(driver.send(RemoteCommand.Press(RemoteKey.Home)).isFailure)
        assertFalse(driver.state.value is ConnectionState.Connected)
    }

    @Test
    fun `client certificates are RSA and survive being stored`() = runBlocking {
        val created = ClientCertificate.create(credentials)
        val loaded = checkNotNull(ClientCertificate.load(credentials))

        assertEquals("RSA", loaded.keyPair.public.algorithm)
        assertEquals(created.certificate, loaded.certificate)
    }

    /** Accepts connections and never says a word, like a device that is not a TV. */
    private class BlackHole : AutoCloseable {
        private val server = ServerSocket(0)

        fun driver() = GoogleTvDriver(
            TvAddress("127.0.0.1"),
            MemoryCredentials(),
            GoogleTvSettings(remotePort = server.localPort, pairingPort = server.localPort, connectTimeoutMs = 10_000),
        )

        fun accept(): Socket = server.accept().apply { soTimeout = 3_000 }

        override fun close() = server.close()
    }

    /** Reads whatever the driver sent until it hangs up. */
    private fun Socket.isClosedByPeer(): Boolean = try {
        while (getInputStream().read() != -1) continue
        true
    } catch (_: SocketTimeoutException) {
        false
    } catch (_: java.io.IOException) {
        true
    }
}
