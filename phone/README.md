# Sally on Android

The same screens as on a PC, running on the phone itself. Jobs go to
[Mika](https://github.com/wangzan101/Mika) on the same phone. To chat,
Sally uses an online model that you choose in Settings, with your own key. What
Mika finds stays on the phone unless you agree to send it to that model.

Sally also does some things herself, without Mika: she reads web pages,
searches with your Gemini key, sets reminders, alarms and timers, keeps notes,
and fills in calendar events, texts and emails for you to send. Looking
something up runs at once. Anything that opens another app or changes something
waits for your button. The list is under What Sally can do, in Settings.

In Settings you can also connect services that speak
[MCP](https://modelcontextprotocol.io) over the web, and add skills
([SKILL.md](https://agentskills.io) folders) and plugins from a link. Sally may
read with a tool by herself. A tool that changes something waits for your button,
whatever the service, skill or plugin says. Programs in them don't run on a phone.

| Folder | What it is |
| --- | --- |
| `core` | Sally's own rules, storage, and links to Mika and the model, as plain Kotlin. `android/gradlew -p core test` tests it on any computer. |
| `android` | The app around it: the screen, Android's storage, notifications. |
| `web` | Connects the screens in `../web/src` to the core. |
| `test` | A pretend Mika, a pretend model, and scripts that tap through the app on an emulator. |
| `MIKA.md` | How to get Mika and connect it. |
| `release` | How a version is signed and put where phones find it. |

GitHub builds the app and runs the quick tests on every push to
`feat/phone-app`. The slow try-out on a pretend phone runs only when the commit
message holds `[pretend phone]`. Those builds
sign themselves with a key that is then thrown away, so they can't be installed
over each other. Real versions come from `phone-release.yml`; see
[release/README.md](release/README.md).
