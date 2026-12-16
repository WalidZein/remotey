# Adding a TV brand

A brand is one package of Kotlin, one string file, one simulated TV and their tests. You do not
write any screens. This guide adds a made-up brand, "Acme", that speaks HTTP.

Read [ARCHITECTURE.md](ARCHITECTURE.md) first, then the contract in
`app/src/main/kotlin/app/remotey/core/`. The comments there are the rules; this guide shows how to
follow them.

## Before you start

Work out, for your TV:

1. How it is found on the network (SSDP, mDNS, or only by asking an address).
2. A stable identifier that survives an IP address change (serial number, UUID or MAC).
3. How pairing works: none, "Allow" on the TV, or a code shown on the TV.
4. Which keys it has, whether it takes typed text, and whether it can list and launch apps.
5. How you know the connection dropped.

Only use protocols you may implement and distribute under GPL-3.0. Say where your knowledge of the
protocol came from in a comment, and do not paste code under an incompatible licence.

## Files

```
app/src/main/kotlin/app/remotey/remotes/acme/
    AcmeTvBrand.kt     what it is and what its remote looks like
    AcmeDiscovery.kt   finding it
    AcmeDriver.kt      talking to it
app/src/main/res/values/strings_acme.xml
tvsim/src/main/kotlin/app/remotey/tvsim/acme/FakeAcme.kt
app/src/test/kotlin/app/remotey/remotes/acme/AcmeDriverTest.kt
```

Brand code may use `core` and `net`. It must not touch `ui` or `data`, and nothing outside the
registry should mention it.

## 1. Describe the brand

```kotlin
val AcmeTv = TvBrand(
    id = "acme",              // lowercase, saved on users' phones, never changed
    displayName = "Acme",
    accent = 0xFF22C55E,      // ARGB
    beta = true,              // until someone confirms it on a real TV
    canWake = false,          // true only if Wake-on-LAN works; discovery must then supply the MAC
    layout = RemoteLayout(
        navigation = listOf(Back, Home, Menu),        // 2 or 3 keys
        keypad = listOf(Input, Info),                 // 0 to 4 keys
        channels = true,
        playback = listOf(Rewind, PlayPause, FastForward),
        more = listOf(KeyGroup(R.string.keys_numbers, KeyGroup.DIGITS)),
    ),
    popularApps = listOf(TvApp("netflix", "Netflix"), TvApp("youtube", "YouTube")),
    troubleshooting = listOf(R.string.acme_help_1, R.string.acme_help_2),
    discovery = { tools -> AcmeDiscovery(tools) },
    driver = { address, credentials -> AcmeDriver(address, credentials) },
)
```

`RemoteLayout` already includes the direction pad and OK. `power` and `volume` default to true.
`popularApps` are shown when the TV cannot list its own apps, and their ids must be ones your
driver can launch.

`strings_acme.xml` holds short troubleshooting steps in plain language:

```xml
<resources>
    <string name="acme_help_1">Check that the TV is on and on the same Wi-Fi as your phone.</string>
    <string name="acme_help_2">On the TV, open Settings &gt; Network and allow phone remotes.</string>
</resources>
```

## 2. Find it

```kotlin
class AcmeDiscovery(
    private val tools: DiscoveryTools,
    private val http: OkHttpClient = LanHttp.client,
    private val port: Int = 7000,
) : DeviceDiscovery {

    override fun discover(): Flow<DiscoveredTv> =
        tools.ssdp.search("urn:acme:service:remote:1").mapNotNull { identify(it.host) }

    override suspend fun identify(host: String): DiscoveredTv? {
        val xml = http.getOrNull("http://$host:$port/info") ?: return null
        val serial = Xml.text(xml, "serial") ?: return null
        return DiscoveredTv(
            id = serial,
            brandId = "acme",
            name = Xml.text(xml, "name") ?: "Acme TV",
            host = host,
        )
    }
}
```

- `discover()` keeps emitting until cancelled and never throws.
- `identify()` is called for **every** brand when someone types an address, and repeatedly for
  saved TVs. Return null quickly for anything that is not yours.
- `id` must be the same from both functions and must not be the IP address.
- Use `tools.mdns.browse("_acme._tcp")` for mDNS. Do not call Android APIs yourself.
- `net` has helpers: `LanHttp.client`, `getOrNull`, `fetchDeviceDescription` for UPnP, and `Xml`.

## 3. Drive it

A new driver is created for each connection, so it holds no state worth keeping. Anything that must
survive goes in `Credentials` with `get(name)` and `set(name, value)`.

```kotlin
class AcmeDriver(
    private val address: TvAddress,
    private val credentials: Credentials,
    private val http: OkHttpClient = LanHttp.client,
    private val port: Int = 7000,
) : RemoteDriver {

    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    private val order = Mutex()

    override suspend fun connect(intent: ConnectIntent) {
        state.value = ConnectionState.Connecting
        state.value = if (http.getOrNull(url("info")) == null) {
            ConnectionState.Failed(FailureReason.Unreachable)
        } else {
            ConnectionState.Connected(Capabilities(textInput = false))
        }
    }

    override suspend fun disconnect() {
        state.value = ConnectionState.Idle
    }

    override suspend fun send(command: RemoteCommand): Result<Unit> = order.withLock {
        val path = when (command) {
            is RemoteCommand.Press -> "key/${command.key.name}"
            is RemoteCommand.LaunchApp -> "launch/${command.appId}"
            is RemoteCommand.EditText -> return@withLock Result.failure(UnsupportedOperationException())
        }
        val request = Request.Builder().url(url(path)).post("".toRequestBody()).build()
        try {
            http.newCall(request).await().use {
                if (it.isSuccessful) Result.success(Unit) else Result.failure(IOException("HTTP ${it.code}"))
            }
        } catch (e: IOException) {
            state.value = ConnectionState.Failed(FailureReason.ConnectionLost)
            Result.failure(e)
        }
    }

    private fun url(path: String) = "http://${address.host}:$port/$path"
}
```

The rules that matter:

- **Never throw.** Report through `state` or a failed `Result`. Always let `CancellationException`
  through, so do not wrap suspending calls in `runCatching`.
- **`connect()` returns once the state has settled** on `Connected`, `Failed`, or
  `Pairing(PairingChallenge.EnterCode(...))`.
- **Do not reconnect by yourself.** When a connection drops, move to
  `Failed(ConnectionLost)`. The app retries.
- **Only wake the TV when asked.** `connect(intent)` says why the app connects. Send Wake-on-LAN
  only for `ConnectIntent.TurnOn`, or a TV that someone just switched off comes straight back on.
  Report a TV in standby as `Failed(TurnedOff)`.
- **Read replies with `cappedText()` or `cappedBytes()`,** so a broken device cannot fill the
  phone's memory.
- **Choose the right `FailureReason`.** `RemoteControlDisabled` and `Unsupported` help people far
  more than `Unreachable` when the TV did answer.
- **Capabilities are per TV.** Set `textInput` and `installedApps` only when true, and put keys
  this model lacks in `missingKeys`.
- **Text:** `EditText` gives `current` for protocols that replace the whole field, and `deletions`
  and `additions` for keystroke protocols. If the TV tells you what its text box holds, publish a
  new `TextBox` in `textBox` whenever another box opens, so the phone starts from the same text.
- Do your real key mapping with an explicit `when` over `RemoteKey`; the `key.name` shortcut above
  is only for the pretend protocol.

### Pairing

- **Approve on the TV:** set `Pairing(PairingChallenge.ApproveOnTv)`, wait for the answer, then
  `Connected`, `Failed(PairingRejected)` or `Failed(PairingTimedOut)`. If the TV remembers a
  refusal and never asks again, set `deniedHelp` on the brand to the steps that undo it.
- **Code:** set `Pairing(PairingChallenge.EnterCode(length, alphabet))` and return from
  `connect()`. Implement `submitPairingCode`; a wrong code goes back to `Pairing` with
  `wrongCode = true`.
- Store the token in `credentials`, never in logs.
- TVs use self-signed certificates. Use `PinningTrustManager` and `OkHttpClient.trusting`, save
  `seenFingerprint` after pairing, and pass it back on later connections. When `certificateChanged`
  is true, report `Failed(IdentityChanged)` and keep the old pairing: the app asks the user first.

## 4. Register it

Add it to `app/src/main/kotlin/app/remotey/remotes/TvBrands.kt`:

```kotlin
val all: List<TvBrand> = listOf(RokuTv, FireTv, GoogleTv, SamsungTv, LgTv, AcmeTv)
```

## 5. Simulate it

`:tvsim` plays the TV's side of the protocol, so anyone can work on your brand without your TV.
Implement `FakeTv`. `tvsim` already has OkHttp and `MockWebServer`.

```kotlin
class FakeAcme(private val port: Int = 7000) : FakeTv {
    override val name = "Acme"

    /** What the TV has been told to do, for tests. */
    val received = CopyOnWriteArrayList<String>()

    private val server = MockWebServer()

    /** The port actually in use, useful when started with port 0. */
    val boundPort: Int get() = server.port

    override fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/info" -> MockResponse().setBody("<tv><serial>FAKE1</serial><name>Fake Acme</name></tv>")
                else -> MockResponse().also { received += request.path.orEmpty() }
            }
        }
        server.start(port)
    }

    override fun close() = server.shutdown()
}
```

Add it to the map in `tvsim/src/main/kotlin/app/remotey/tvsim/Main.kt`:

```kotlin
"acme" to { FakeAcme() },
```

Simulate the awkward parts too: pairing, refusal, a wrong code, and the TV going away. A simulator
that only says yes proves little.

## 6. Test it

Start the fake on port 0 so tests can run anywhere. Use `runBlocking`: the sockets are real, so
virtual time does not help.

```kotlin
class AcmeDriverTest {
    private val tv = FakeAcme(port = 0).apply { start() }
    private val credentials = object : Credentials {
        private val values = mutableMapOf<String, String>()
        override suspend fun get(name: String) = values[name]
        override suspend fun set(name: String, value: String?) {
            if (value == null) values -= name else values[name] = value
        }
    }
    private val driver = AcmeDriver(TvAddress("127.0.0.1"), credentials, port = tv.boundPort)

    @After
    fun stop() = tv.close()

    @Test
    fun `a key reaches the TV`() = runBlocking {
        driver.connect()
        driver.send(RemoteCommand.Press(RemoteKey.Home)).getOrThrow()

        assertEquals(listOf("/key/Home"), tv.received.toList())
    }
}
```

Cover at least: connect, each way pairing can end, every key in `AcmeTv.layout.allKeys` being
accepted, a lost connection, and discovery with a fake `DiscoveryTools`.

```sh
./gradlew testDebugUnitTest :tvsim:test lint
```

## 7. Try it

```sh
./gradlew :tvsim:run --args="acme"
```

In the Android emulator, add a TV by the address `10.0.2.2`. Network search does not reach the
host from the emulator. If you have a real TV, say in the pull request which model you tried and
what worked.

## 8. Tell people

Add the brand to the table in `README.md`, the trademark disclaimer, the Play description and, if
it stores or sends something new, `PRIVACY.md`. Keep `beta = true` until a TV report confirms it.

## If you need a new key

Add it to `RemoteKey` and give it an icon and a label in
`app/src/main/kotlin/app/remotey/ui/remote/KeyLook.kt`. That is the one change a brand may need
outside its own package, so mention it in the pull request.
