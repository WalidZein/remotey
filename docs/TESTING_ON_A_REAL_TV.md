# Testing on a real TV

The app is tested against simulated TVs. This list is for checking it on a real one, and takes
about ten minutes per TV. A brand can lose its Beta label (`beta = false` on its `TvBrand`) once
everything here works.

Install the debug build: `./gradlew installDebug`. It sits next to the normal app, and shows how
long the TV took to answer the last button, in milliseconds, next to the brand name.

## Every TV

1. **Finding it.** Open the app on the same Wi-Fi. The TV appears by itself with a "New" tag.
2. **Pairing.** Tap the TV. Follow what the TV asks; Roku asks nothing. Try one wrong code too.
3. **Speed.** Press the arrows quickly. The TV should keep up, and the number should stay under 200 ms.
4. **Every button** on the remote and under "More". Note any that does nothing or the wrong thing.
5. **Holding** an arrow and volume up: they repeat, and stop when you lift your finger.
6. **Swipe pad.** Swipes move, taps press OK, and a half-finished swipe does nothing.
7. **Phone volume buttons** change the TV's volume.
8. **Typing.** Open a search box on the TV, tap the keyboard, type a word, correct it, delete it.
9. **Apps.** Open one from the row. Star and unstar one under "Apps".
10. **Power.** Switch the TV off. The remote says it is off and does not wake it, also after you
    turn the phone sideways or come back later. Then try "Turn on the TV".
11. **Coming back.** Lock the phone for ten minutes, unlock, press a button.
12. **Wi-Fi.** Switch the phone's Wi-Fi off and on. The remote comes back by itself.

## Roku

- "Control by mobile apps" must be allowed in Settings > System > Advanced system settings.
- "Turn on the TV" needs Fast TV Start, and may not work on every model.
- Check what the Search button opens: some models start a voice search.

## Fire TV

- Pairing shows a PIN on the TV. No developer options or ADB debugging are needed.
- The first press after the TV has slept for a while is the one to watch for delay.
- Check the TV settings button and volume: sticks without TV control have no volume.
- Restart the Fire TV and open the app again. It should connect without a new PIN.
- If the app asks "Is this still your TV?" without a reset, please report it.

## Reporting

Open a TV report on GitHub with the model, what worked and the slowest number you saw. Leave out
pairing codes and addresses.
