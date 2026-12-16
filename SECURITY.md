# Security policy

## Reporting a vulnerability

Please do not open a public issue. Use
[a private security advisory](https://github.com/WalidZein/remotey/security/advisories/new)
(Security tab, "Report a vulnerability").

Say what you found, how to reproduce it, and which app version, phone and TV were involved. Leave
out real tokens and keys. This is a small project: expect a reply within a couple of weeks, and we
will tell you what we intend to do and credit you if you wish.

## Supported versions

Only the latest version on Google Play gets fixes.

## What to expect of the app

- Remotey is meant for a home network you trust. Some TV protocols, such as Roku's, are
  unencrypted and have no authentication; Remotey cannot add them.
- TVs use self-signed certificates. For encrypted pairing, Remotey is designed to remember the
  certificate seen at pairing and refuse a different one.
- Pairing secrets are kept in the app's private storage and excluded from backup.

A way for another device on the network to take over a pairing, read stored secrets, or make the
app send data off the local network is in scope. A TV's own vulnerabilities belong to its maker.
