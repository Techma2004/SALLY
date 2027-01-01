<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/logo-dark.png">
  <img src="docs/readme/logo-light.png" width="380" alt="SALLY">
</picture>

### Your own assistant, on your phone and your PC

You ask. She hands the work to the right agent, and waits for your button before anything risky.

<a href="https://github.com/Techma2004/SALLY/releases/tag/phone-app"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/download-dark.svg"><img src="docs/readme/download-light.svg" width="280" alt="Download for Android"></picture></a>

<sub>Android 10 or newer. An early version.</sub>

[Set up the phone](#start-on-your-phone) &nbsp;|&nbsp; [Run it on a PC](#run-it-on-your-pc) &nbsp;|&nbsp; [Privacy](#permissions-and-privacy)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/readme/how-dark.svg">
  <img src="docs/readme/how-light.svg" width="520" alt="You ask Sally to text Ada. Sally shows the job and waits for your button. Mika does it on the phone.">
</picture>

</div>

## Sally on Android

<table>
  <tr>
    <td width="33%" align="center" valign="top">
      <img src="docs/screenshots/1-chat.png" width="240" alt="Chat with Sally. She can react to your message with an emoji."><br>
      <sub>Chat with Sally. She can react to your message with an emoji.</sub>
    </td>
    <td width="33%" align="center" valign="top">
      <img src="docs/screenshots/2-answers.png" width="240" alt="Answers come with steps and lists."><br>
      <sub>Answers come with steps and lists.</sub>
    </td>
    <td width="33%" align="center" valign="top">
      <img src="docs/screenshots/3-job-working.png" width="240" alt="When something needs your phone, Sally hands Mika a job. You can stop it."><br>
      <sub>When something needs your phone, Sally hands Mika a job. You can stop it.</sub>
    </td>
  </tr>
  <tr>
    <td width="33%" align="center" valign="top">
      <img src="docs/screenshots/4-job-done.png" width="240" alt="The result comes back in the chat. Here Mika turned on Do Not Disturb."><br>
      <sub>The result comes back in the chat. Here Mika turned on Do Not Disturb.</sub>
    </td>
    <td width="33%" align="center" valign="top">
      <img src="docs/screenshots/5-tasks.png" width="240" alt="Every job is kept on the Tasks page."><br>
      <sub>Every job is kept on the Tasks page.</sub>
    </td>
  </tr>
</table>

## What Sally does today

### On Android

- **Chats with a model you choose.** Use your own key for Gemini, OpenAI, OpenRouter and many others.
- **Hands jobs to [Mika](https://github.com/wangzan101/Mika)**, an agent that can use the apps on the same phone. You follow each job step by step, answer its questions and stop it.
- **Connects services through MCP.** Add Notion, Todoist, GitHub or any other server by its web address.
- **Learns skills.** Add skills and plugins from a link or write your own, and read what's inside before you install.
- **Remembers what you ask her to**, in the style and language you like.
- **Shows what it costs**, in tokens for each day, model and chat.

### On a PC

- **Runs a language model on your own computer**, with no cloud account.
- **Answers sums, dates, units and science questions exactly**, without guessing.
- **Keeps conversations and memory** in a local database you can search.
- **Hands jobs to Mika on your phone or [Hermes](https://github.com/NousResearch/hermes-agent) on your PC (beta).** Sally asks before a job that can't be taken back. It hasn't been tried with the real Mika and Hermes yet. [How to try it](docs/pc.md#background-tasks-beta).
- **Works in your browser**, and through Telegram or WhatsApp if you set them up.

### Planned, not here yet

- Memory that the phone, the PC and their agents share.
- Voice, pictures and attachments in the Android app.

## Start on your phone

1. **Download** the newest `sally-….apk` from the [release page](https://github.com/Techma2004/SALLY/releases/tag/phone-app) and open it. Android asks once if your browser may install apps.
2. **Give her a model:** open **Settings**, **Sally's model**, choose your service and paste your key. The service may charge you for each answer.
3. **Connect Mika**, if you want jobs done on the phone: open **Workers** and follow the guide there, or [read it here](https://github.com/Techma2004/SALLY/blob/feat/phone-app/phone/MIKA.md).

Later versions arrive in the app, under **Settings**, **App updates**. Your chats stay.

The app's code is on the [`feat/phone-app`](https://github.com/Techma2004/SALLY/tree/feat/phone-app/phone) branch for now.

## Run it on your PC

You need Python 3.11, [uv](https://docs.astral.sh/uv/), Rust and Node.js. The model needs about 4 GB of memory.

```bash
git clone https://github.com/Techma2004/SALLY.git
cd SALLY
uv sync
(cd web && npm install && npm run build)
cp .env.example .env
```

Put a GGUF model at `models/llama-3.2-1b-instruct-q4_k_m.gguf`, or write another path in `.env`. Then start her and open <http://127.0.0.1:5678>:

```bash
uv run python main.py
```

The [PC guide](docs/pc.md) has the settings, the design, the HTTP API and help when something goes wrong.

## Permissions and privacy

- **Risky steps wait for you.** On the phone, paying, sending, deleting, installing and anything unclear need your button. Plain rules decide that, not the model, so nothing a page or a message says can change it.
- **Looking something up can run by itself.** One switch makes Sally ask before that too.
- **What stays with you:** chats, jobs and memory are kept on your phone or PC. There is no Sally account and no Sally server.
- **What leaves the phone:** your messages go to the model service you chose, and a connected service sees what Sally asks it. What Mika finds stays on the phone, unless you agree to send one result for one answer.
- **Keys** are kept in Android's protected storage, and stay out of the backup file.

Found a weakness? Please [report it privately](https://github.com/Techma2004/SALLY/security).

## Contributing

SALLY is maintained by [Edima Bassey](https://github.com/Techma2004/SALLY), and changes go through him.

1. Work on a branch, and keep keys, databases and model files out of it.
2. Run `uv run pytest -q`, and build the web interface.
3. Open a pull request that says what changes for the person using Sally.

## Licence and thanks

SALLY is under the [SALLY Private Software License](LICENSE.md). It doesn't allow copying, sharing or changing the code without the owner's written permission.

She builds on the work of others, each under its own licence: [llama.cpp](https://github.com/ggml-org/llama.cpp) through [llama-cpp-python](https://github.com/abetlen/llama-cpp-python), [FastAPI](https://github.com/fastapi/fastapi), [PyO3](https://github.com/PyO3/pyo3), [React](https://github.com/facebook/react), [Lucide](https://github.com/lucide-icons/lucide), the [Barlow](https://github.com/jpt/barlow) typeface, the service list from [models.dev](https://github.com/sst/models.dev) and emoji names from [Emojibase](https://github.com/milesj/emojibase). Mika is a separate project by its own makers. Its front page inspired this one.
