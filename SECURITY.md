# Security

## Reporting a weakness

Please report it privately, so it can be fixed before others hear of it:

1. Open the [Security tab](https://github.com/Techma2004/SALLY/security) of this repository.
2. Choose **Report a vulnerability**.
3. Say what happens, which version you used, and the steps that show it.

Leave out real keys, tokens and private chats. Please don't open a public issue
or pull request for a weakness that isn't fixed yet. SALLY is a small project,
so an answer can take a while.

## Which versions get fixes

| Version | Fixes |
| --- | --- |
| The newest code on `main` | Yes |
| Anything older | No, please update |

## What SALLY protects

- **Your data stays with you.** Chats and memory are kept in a database on your own computer.
- **Local by default.** The server listens on `127.0.0.1`, so other devices can't reach it. It has
  no login of its own, so don't set `HOST` to a public or shared address.
- **Secrets stay out of the repository.** Keys belong in `.env`, which Git ignores, like databases and model files.
- **Messaging is off by default.** WhatsApp messages are accepted only with a valid signature.
  Your Telegram bot answers only the people you list, and nobody while the list is empty.

## What counts as a weakness

Reaching someone's chats, memory, files or keys without their permission, running
something they didn't ask for, or getting past a check that SALLY makes. A wrong or
strange answer from the language model is a bug, so an ordinary issue is right for that.
