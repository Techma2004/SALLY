# Sally on Android

The same screens as on a PC, running on the phone itself. Jobs go to
[Mika](https://github.com/wangzan101/Mika) on the same phone. There is no AI
model inside the app.

| Folder | What it is |
| --- | --- |
| `core` | Sally's own rules, storage and link to Mika, as plain Kotlin. `android/gradlew -p core test` tests it on any computer. |
| `android` | The app around it: the screen, Android's storage, notifications. |
| `web` | Connects the screens in `../web/src` to the core. |
| `test` | A pretend Mika, and a script that taps through the app on an emulator. |

GitHub builds and tests the app on every push to `feat/phone-app`
(`.github/workflows/phone-app.yml`). A build signs itself with a key that is
then thrown away, so remove an older build before you install a newer one.
