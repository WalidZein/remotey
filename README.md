# Remotey

A TV remote for Android phones. Open it, pick your TV, and use your phone as the remote.
It works with Roku, Fire TV, Google TV and Android TV, Samsung and LG TVs on your home Wi-Fi.

Today there are no ads, no tracking and no account, and Remotey does not use the internet.
It talks to your TV over your own network.

Remotey is distributed through Google Play. The source code is here under the GPL-3.0.

## What it does

- Finds supported TVs on your Wi-Fi by itself. You can also enter a TV's IP address.
- Pairs once per TV. Some TVs ask you to choose "Allow", some show a code to type, and Roku needs no pairing.
- Shows a remote laid out for your TV's brand.
- Lets you type on the TV with your phone's keyboard, on TVs that support it.
- Uses your phone's volume buttons to change the TV's volume. You can turn this off.
- Offers a swipe pad in place of the arrow buttons.
- Has app shortcuts, and you choose your favourites.
- Comes in dark and light, or follows your phone.

You need Android 8.0 or newer, and the phone and TV on the same network.

## Supported TVs

| TV | Status | How it connects |
| --- | --- | --- |
| Roku TVs and players | Supported | Roku's External Control Protocol. No pairing. |
| Amazon Fire TV | Supported | The local interface Amazon's own phone app uses. Type the code the TV shows. No developer options needed. |
| Google TV and Android TV | Beta | Android TV Remote protocol, version 2. Type the code the TV shows. |
| Samsung, 2016 and newer | Beta | Local WebSocket. Choose "Allow" on the TV. |
| LG with webOS | Beta | Local WebSocket. Accept the request on the TV. |

**Beta** means nobody has yet confirmed it on a real TV. It is built and tested against
simulated TVs. If you have one, please
[tell us whether it works](https://github.com/WalidZein/remotey/issues/new?template=tv_report.yml).
Both "it works" and "it does not" help.
[This checklist](docs/TESTING_ON_A_REAL_TV.md) says what to try.

## Screenshots

| Roku remote | Your TVs | Samsung remote | Swipe pad |
| --- | --- | --- | --- |
| ![Roku remote](docs/screenshots/remote-roku.png) | ![List of TVs](docs/screenshots/tv-list.png) | ![Samsung remote](docs/screenshots/remote-samsung.png) | ![Swipe pad](docs/screenshots/swipe-pad.png) |

## Privacy

Remotey has no ads, analytics or crash-reporting code, asks for no account, and has no server.
The names, addresses and pairing keys of your TVs stay on your phone. The details are in the
[privacy policy](PRIVACY.md).

## Troubleshooting

**Remotey does not find the TV**

1. Turn the TV on and wait for its home screen.
2. Check that phone and TV are on the same Wi-Fi. Guest networks often keep devices apart,
   and so does the "client isolation" setting on some routers.
3. Switch off any VPN on the phone for a moment.
4. In the app, choose "Can't find your TV?" and enter the TV's IP address. You will find it in
   the TV's network settings.

**Roku:** on the TV, open Settings > System > Advanced system settings > Control by mobile apps,
and allow it.

**Fire TV:** press a button on the Fire TV remote to wake it, then try again.

**Google TV or Android TV:** restart the TV and try again.

**Samsung:** if you chose "Deny", open Settings > General > External Device Manager >
Device Connection Manager on the TV and allow Remotey. Menu names differ between model years.

**LG:** turn on LG Connect Apps, or Mobile TV On, in the TV's settings.

**The TV will not switch on from the phone.** Only some TVs can be woken over the network, and
usually a TV setting has to allow it. Use the TV's own remote if yours cannot.

Still stuck? [Report a problem](https://github.com/WalidZein/remotey/issues/new?template=bug_report.yml).

## Building

You need JDK 17 and the Android SDK (platform 36). Point Gradle at the SDK with `ANDROID_HOME`,
or create `local.properties`:

```
sdk.dir=/path/to/Android/sdk
```

Then:

```sh
./gradlew assembleDebug                    # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest :tvsim:test    # unit tests
./gradlew lint                             # lint
./gradlew :tvsim:run                       # start the simulated TVs
```

With the simulators running, the app in an Android emulator can add a TV at `10.0.2.2`.

The code is described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Releases are described in
[docs/RELEASING.md](docs/RELEASING.md).

## Contributing

Bug reports, TV reports and pull requests are welcome. Start with [CONTRIBUTING.md](CONTRIBUTING.md).
To support another kind of TV, follow [docs/ADDING_A_TV_BRAND.md](docs/ADDING_A_TV_BRAND.md).
Code contributions need agreement to the [contributor licence agreement](CLA.md).
Security problems go through [SECURITY.md](SECURITY.md).

## Trademarks

Remotey is an independent app. It is not made, sponsored or endorsed by any TV maker. Roku,
Amazon, Fire TV, Google TV, Android TV, Samsung, LG, webOS and other names belong to their
owners and are used only to say which TVs Remotey works with.

## Licence

Remotey is licensed under the [GNU General Public License v3.0](LICENSE). Third-party components
keep their own licences; see [NOTICE.md](NOTICE.md).
