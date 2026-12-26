"""Who the Telegram bot answers, and that its private settings stay private."""

import asyncio
import sys
from types import ModuleType, SimpleNamespace

import pytest

from core import settings_schema as schema
from core.config import settings
from core.gateway import telegram

ME, STRANGER = 1001, 2002
TOKEN = "made-up-token-for-this-test"


class InvalidToken(Exception):
    pass


@pytest.fixture
def bot(monkeypatch):
    """The real adapter, with a stand-in for the python-telegram-bot package."""
    handlers = {}
    app = SimpleNamespace(
        add_handler=lambda handler: handlers.update([handler]), run_polling=lambda: None
    )
    builder = SimpleNamespace(token=lambda token: builder, build=lambda: app)
    package, errors, ext = (ModuleType(n) for n in ("telegram", "telegram.error", "telegram.ext"))
    package.Update = object
    errors.InvalidToken = InvalidToken
    ext.Application = SimpleNamespace(builder=lambda: builder)
    ext.ContextTypes = SimpleNamespace(DEFAULT_TYPE=object)
    ext.CommandHandler = lambda name, function: (name, function)
    ext.MessageHandler = lambda kind, function: ("message", function)
    ext.filters = SimpleNamespace(TEXT=1, COMMAND=2)
    for module in (package, errors, ext):
        monkeypatch.setitem(sys.modules, module.__name__, module)

    monkeypatch.setenv("TELEGRAM_BOT_TOKEN", TOKEN)
    asked = []

    def converse(text, **who):
        asked.append(text)
        return SimpleNamespace(answer="hello", error=None)

    def write(sender):
        """Send /start and a message as this person, and return what comes back."""
        replies = []

        async def note(text):
            replies.append(text)

        async def typing(_):
            replies.append("typing")

        update = SimpleNamespace(
            effective_user=SimpleNamespace(id=sender),
            message=SimpleNamespace(
                text="hi", reply_text=note, chat=SimpleNamespace(send_action=typing)
            ),
        )
        asyncio.run(handlers["start"](update, None))
        asyncio.run(handlers["message"](update, None))
        return replies

    return SimpleNamespace(
        app=app, asked=asked, write=write,
        run=lambda: telegram.run_telegram(SimpleNamespace(converse=converse)),
    )


def test_the_bot_answers_a_person_on_the_list(bot, monkeypatch):
    monkeypatch.setenv("TELEGRAM_ALLOWED_IDS", f"{ME}, 3003")
    bot.run()

    assert bot.write(ME)[-1] == "hello"
    assert bot.asked == ["hi"]


def test_a_stranger_gets_no_answer_at_all(bot, monkeypatch):
    monkeypatch.setenv("TELEGRAM_ALLOWED_IDS", str(ME))
    bot.run()

    assert bot.write(STRANGER) == []
    assert bot.asked == []


@pytest.mark.parametrize("value", [None, "", " , ", "not a number"])
def test_without_a_list_the_bot_answers_nobody_and_says_what_to_do(
    bot, monkeypatch, capsys, value
):
    if value is None:
        monkeypatch.delenv("TELEGRAM_ALLOWED_IDS", raising=False)
    else:
        monkeypatch.setenv("TELEGRAM_ALLOWED_IDS", value)
    bot.run()

    assert bot.write(ME) == [] and bot.write(STRANGER) == []
    assert bot.asked == []
    assert "Add your Telegram ID in Settings" in capsys.readouterr().out


def test_neither_the_token_nor_the_ids_are_printed(bot, monkeypatch, capsys):
    monkeypatch.setenv("TELEGRAM_ALLOWED_IDS", str(ME))

    def refuse():
        raise InvalidToken(f"The token `{TOKEN}` was rejected by the server.")

    bot.app.run_polling = refuse
    with pytest.raises(RuntimeError) as caught:
        bot.run()

    shown = capsys.readouterr()
    assert TOKEN not in str(caught.value) and caught.value.__suppress_context__
    assert TOKEN not in shown.out + shown.err and str(ME) not in shown.out + shown.err


def test_settings_explain_the_list_and_never_show_it():
    data = schema.describe(
        settings, {"TELEGRAM_ALLOWED_IDS": f"{ME},{STRANGER}", "TELEGRAM_BOT_TOKEN": TOKEN}
    )
    fields = {f["key"]: f for group in data["groups"] for f in group["fields"]}

    assert fields["TELEGRAM_ALLOWED_IDS"]["configured"] is True
    assert "nobody while this is empty" in fields["TELEGRAM_ALLOWED_IDS"]["help"]
    assert str(ME) not in str(data) and TOKEN not in str(data)


def test_the_list_takes_only_numbers_and_can_be_cleared():
    save = lambda text: schema.validate({"TELEGRAM_ALLOWED_IDS": text})  # noqa: E731

    assert save("1001, 2002") == {"TELEGRAM_ALLOWED_IDS": "1001, 2002"}
    assert save("") == {"TELEGRAM_ALLOWED_IDS": ""}
    for wrong in ("@name", "1001;2002", "1001,", "-5"):
        with pytest.raises(schema.SettingsError):
            save(wrong)
