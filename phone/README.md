# Sally on Android

The same screens as on a PC, running on the phone itself. Jobs go to
[Mika](https://github.com/wangzan101/Mika) on the same phone. There is no AI
model inside the app.

| Folder | What it is |
| --- | --- |
| `core` | Sally's own rules, storage and link to Mika, as plain Kotlin. `android/gradlew -p core test` tests it on any computer. |
| `android` | The app around it: the screen, Android's storage, notifications. |
| `web` | Connects the screens in `../web/src` to the core. |
| `test` | A pretend Mika, and scripts that tap through the app on an emulator. |
| `release` | How a version is signed and put where phones find it. |

GitHub builds and tests the app on every push to `feat/phone-app`. Those builds
sign themselves with a key that is then thrown away, so they can't be installed
over each other. Real versions come from `phone-release.yml`; see
[release/README.md](release/README.md).
