# Contributing to Remotey

## Ways to help

- **Tell us how your TV behaves.** This matters most for Beta brands. Use the
  [TV report](https://github.com/WalidZein/remotey/issues/new?template=tv_report.yml).
- **Report a bug** or **suggest a feature** with the issue forms.
- **Send a pull request.** For anything large, open an issue first so we can agree on the shape.

Never paste pairing tokens, keys or your public IP address into an issue or a log.

## Building and testing

You need JDK 17 and the Android SDK; see [Building](README.md#building). Before opening a pull
request, run what CI runs:

```sh
./gradlew lint testDebugUnitTest :tvsim:test assembleDebug assembleRelease
```

Lint warnings and Kotlin compiler warnings in the app fail the build. You do not need a TV:
`./gradlew :tvsim:run` starts simulated ones.

## Code

- Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). The interface never names a brand, and a brand
  lives in its own package.
- To add a kind of TV, follow [docs/ADDING_A_TV_BRAND.md](docs/ADDING_A_TV_BRAND.md).
- Kotlin official style, 120 columns (see `.editorconfig`).
- Text people read goes in string resources, in plain language.
- No ads, analytics or network calls to anything but the user's TVs. A change to that needs
  discussion first, and a change to what is stored or sent must update [PRIVACY.md](PRIVACY.md).
- Add a test for behaviour you change.

## Pull requests

Branch from `main`, keep each pull request to one subject, and say what you tested it on. Write
commit messages in the imperative ("Add LG input picker").

## Contributor licence agreement

To have code or documentation merged, you need to agree to [CLA.md](CLA.md). In your first pull
request, add a comment with this sentence:

> I have read CLA.md and I agree to it.

Why we ask: Remotey is GPL-3.0. The GPL lets anyone use and share the code on its terms, but it
does not let the maintainer offer other people's code on different terms. The agreement does. It
means the maintainer can change the licence later, or ship versions of Remotey that include
closed-source parts, using your contribution, without asking you again and without paying you.
No such change is planned as part of this text, and we are not promising there never will be one.

You keep the copyright in what you wrote and can use it however you like. Versions already released
under the GPL-3.0 stay available under it. If these terms are not for you, that is a fair choice:
bug reports and TV reports need no agreement, and the GPL lets you keep your own fork.

## Conduct and security

The [code of conduct](CODE_OF_CONDUCT.md) applies everywhere in the project. Report security
problems privately; see [SECURITY.md](SECURITY.md).
