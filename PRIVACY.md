# Remotey privacy policy

Last updated: 16 December 2026

This policy covers the Android app Remotey (package `app.remotey`), "Remotey: TV Remote" on
Google Play.

**Remotey does not collect your data.** The developer receives nothing from the app. It has no
server, no account, no ads, no analytics and no crash-reporting code.

## What stays on your phone

| Data | Why |
| --- | --- |
| For each TV you have used: its name (and any name you gave it), brand, model, identifier, IP address, MAC address when known, when you last used it, your app shortcuts, and which buttons that TV does not have | To list your TVs, reconnect and wake them |
| Pairing secrets for each TV, such as tokens, keys and certificate fingerprints | So you only pair once, and so another device cannot pose as your TV |
| Your settings: appearance, swipe pad, volume buttons, vibration, and whether you have seen the welcome screen | To remember your choices |

This is stored in the app's private storage and is excluded from Android backup
(`allowBackup="false"`). On Android 12 and newer, some phone makers' device-to-device transfer
tools may still copy app data to your new phone.

To delete it, choose "Forget this TV" for a single TV, or clear the app's storage or uninstall the
app to remove everything.

## What goes over your network

Remotey talks to TVs on your local network:

- It searches for TVs, and asks TVs you have saved whether they are there.
- It sends a TV what you do on the remote: button presses, app launches, and text you type on the
  phone keyboard. It reads from the TV its name, model, identifiers, state and, on some TVs, the
  list of installed apps and their icons.
- During pairing, a TV may be told the app's name so it can show who is asking.
- To switch a sleeping TV on, it sends a Wake-on-LAN packet on your network.

Text you type is sent to the TV and is not stored by Remotey.

Not every TV offers an encrypted connection. Roku's remote interface is plain HTTP, for example.
Other devices on the same network could read unencrypted traffic, including text you type, so
avoid typing passwords on a network you do not trust. What the TV does with what it receives is
covered by the TV maker's own privacy policy.

Remotey does not send data to the developer or to any internet service.

## Permissions

| Permission | Use |
| --- | --- |
| Internet | Android requires it for any network connection, including to a TV in your home |
| View network connections | To know whether the phone is on Wi-Fi or a wired network |
| Allow Wi-Fi multicast | To hear TVs answering when Remotey searches |

Remotey asks for no access to your location, contacts, files, microphone or camera.

## Links and Google Play

The links in Settings (source code, privacy policy, report a problem) open GitHub in your browser,
which is covered by [GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement).
If you install from Google Play, Google handles the download and may give developers
installation statistics and crash reports, depending on your device settings. See
[Google's privacy policy](https://policies.google.com/privacy).

## Children

Remotey collects no personal data from anyone, including children.

## Changes and contact

Changes to this policy are published here, and its history is public. If the app ever starts to
handle data differently, this policy and the Google Play listing will be updated first.

Questions: open an issue at <https://github.com/WalidZein/remotey/issues>. Issues are public, so
do not include personal information. For anything private, use
[a private security advisory](https://github.com/WalidZein/remotey/security/advisories/new).
