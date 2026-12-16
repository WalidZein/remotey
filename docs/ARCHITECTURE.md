# Architecture

Remotey is one Android app module (`:app`) plus a small JVM module of pretend TVs (`:tvsim`).

| Package | What it does | May use |
| --- | --- | --- |
| `core` | The contract: keys, commands, drivers, discovery, layouts, brands | coroutines |
| `net` | Tools every brand shares: SSDP, mDNS, HTTP, TLS pinning, Wake-on-LAN | `core`, Android |
| `remotes.<brand>` | One brand: its definition, discovery and driver | `core`, `net` |
| `data` | Saved TVs, pairing credentials and settings in DataStore | `core` |
| `ui` | Screens and view models | everything except a brand by name |

The UI never mentions a brand. It only sees the `TvBrand`s listed in `remotes/TvBrands.kt`.

## A brand

- **`TvBrand`** describes it: name, accent colour, remote layout, popular apps, help text.
- **`DeviceDiscovery`** finds it on the network, and recognises it from an IP address. Discovered
  TVs carry an `id` that survives the TV changing address.
- **`RemoteDriver`** talks to one TV. `RemoteDriver.state` is the single source of truth:

```
Idle ─connect()─▶ Connecting ─▶ Connected ─(TV goes away)─▶ Failed(ConnectionLost)
                      │  ▲
                      ▼  │ submitPairingCode() / Allow pressed on the TV
                    Pairing
```

Drivers never throw, never reconnect by themselves, and only wake a TV when the user asked to turn
it on. `RemoteViewModel` owns retrying, so every brand behaves the same. It wraps each driver in
`BackgroundDriver`, which keeps network work off the main thread.

Pairing secrets go in `Credentials`. TV certificates are self-signed, so `PinningTrustManager`
remembers the one seen while pairing and refuses any other. The app then asks the user whether the
TV is still theirs before pairing again.

## Simulated TVs

`:tvsim` implements the TV side of each protocol. Driver unit tests run against it, and

```sh
./gradlew :tvsim:run
```

starts all of them on their real ports and prints every key, app and text they receive. In an
emulator, add a TV by the address `10.0.2.2`. Two brands cannot share that address, so start one at
a time: `--args="samsung"`. Type a command such as `samsung deny` to make that TV act.
