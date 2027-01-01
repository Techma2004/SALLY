"""Channels, and what you do with messages: replies, reactions, pins, drafts.

Everything here lives in its own tables beside the chats. A chat without a row
is an unpinned chat in the main channel, so chats from before channels existed
need no conversion and their tables stay as they were.
"""

from __future__ import annotations

import sqlite3
import uuid
from collections.abc import Iterable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

MAIN = "main"
MAX_CHANNELS = 50


@dataclass(frozen=True)
class Draft:
    text: str
    reply_to: int | None


@dataclass(frozen=True)
class Channel:
    id: str
    name: str
    draft: Draft | None


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


class ChannelStore:
    def __init__(self, db_path: str | Path) -> None:
        self.db_path = Path(db_path)

        with self._connect() as connection:
            connection.executescript(
                """
                CREATE TABLE IF NOT EXISTS channels (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    name TEXT NOT NULL,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS conversation_places (
                    conversation_id TEXT PRIMARY KEY
                        REFERENCES conversations(id) ON DELETE CASCADE,
                    channel_id TEXT NOT NULL DEFAULT 'main',
                    pinned INTEGER NOT NULL DEFAULT 0
                );

                CREATE TABLE IF NOT EXISTS message_marks (
                    message_id INTEGER PRIMARY KEY
                        REFERENCES conversation_messages(id) ON DELETE CASCADE,
                    reply_to INTEGER,
                    reaction TEXT
                );

                CREATE TABLE IF NOT EXISTS channel_drafts (
                    user_id TEXT NOT NULL,
                    channel_id TEXT NOT NULL,
                    text TEXT NOT NULL,
                    reply_to INTEGER,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (user_id, channel_id)
                );

                CREATE TABLE IF NOT EXISTS task_places (
                    task_id TEXT PRIMARY KEY,
                    channel_id TEXT NOT NULL
                );
                """
            )

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        connection = sqlite3.connect(self.db_path, timeout=10)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA foreign_keys=ON")
        connection.execute("PRAGMA busy_timeout=5000")

        try:
            yield connection
            connection.commit()
        except BaseException:
            connection.rollback()
            raise
        finally:
            connection.close()

    # ---------- channels ----------

    def list(self, user_id: str) -> list[Channel]:
        """The main channel first, then the others in the order they were made."""
        with self._connect() as connection:
            rows = connection.execute(
                "SELECT id, name FROM channels WHERE user_id = ? "
                "ORDER BY created_at, rowid",
                (user_id,),
            ).fetchall()
            drafts = {
                row["channel_id"]: Draft(row["text"], row["reply_to"])
                for row in connection.execute(
                    "SELECT * FROM channel_drafts WHERE user_id = ?", (user_id,)
                )
            }

        named = [(MAIN, "Main"), *((row["id"], row["name"]) for row in rows)]
        return [Channel(id, name, drafts.get(id)) for id, name in named]

    def has(self, channel_id: str, user_id: str) -> bool:
        return any(channel.id == channel_id for channel in self.list(user_id))

    def create(self, name: str, user_id: str) -> Channel:
        if len(self.list(user_id)) > MAX_CHANNELS:
            raise ValueError(f"You can have up to {MAX_CHANNELS} channels.")

        channel = Channel(uuid.uuid4().hex, self._name(name), None)
        with self._connect() as connection:
            connection.execute(
                "INSERT INTO channels (id, user_id, name, created_at) "
                "VALUES (?, ?, ?, ?)",
                (channel.id, user_id, channel.name, _now()),
            )
        return channel

    def rename(self, channel_id: str, name: str, user_id: str) -> bool:
        with self._connect() as connection:
            return bool(
                connection.execute(
                    "UPDATE channels SET name = ? WHERE id = ? AND user_id = ?",
                    (self._name(name), channel_id, user_id),
                ).rowcount
            )

    def delete(self, channel_id: str, user_id: str) -> bool:
        """Remove a channel. Its chats and jobs go back to the main channel."""
        with self._connect() as connection:
            if not connection.execute(
                "DELETE FROM channels WHERE id = ? AND user_id = ?",
                (channel_id, user_id),
            ).rowcount:
                return False

            connection.execute(
                "UPDATE conversation_places SET channel_id = ? WHERE channel_id = ?",
                (MAIN, channel_id),
            )
            connection.execute(
                "DELETE FROM task_places WHERE channel_id = ?", (channel_id,)
            )
            connection.execute(
                "DELETE FROM channel_drafts WHERE channel_id = ?", (channel_id,)
            )
        return True

    @staticmethod
    def _name(name: str) -> str:
        name = " ".join(name.split())[:40]
        if not name:
            raise ValueError("A channel needs a name.")
        return name

    def save_draft(
        self, channel_id: str, user_id: str, text: str, reply_to: int | None = None
    ) -> None:
        """Keep an unsent message. An empty one removes the draft."""
        with self._connect() as connection:
            if not text.strip():
                connection.execute(
                    "DELETE FROM channel_drafts WHERE user_id = ? AND channel_id = ?",
                    (user_id, channel_id),
                )
                return

            connection.execute(
                "INSERT INTO channel_drafts VALUES (?, ?, ?, ?, ?) "
                "ON CONFLICT(user_id, channel_id) DO UPDATE SET "
                "text = excluded.text, reply_to = excluded.reply_to, "
                "updated_at = excluded.updated_at",
                (user_id, channel_id, text, reply_to, _now()),
            )

    # ---------- chats ----------

    def place(
        self,
        conversation_id: str,
        *,
        channel_id: str | None = None,
        pinned: bool | None = None,
    ) -> None:
        with self._connect() as connection:
            connection.execute(
                "INSERT OR IGNORE INTO conversation_places (conversation_id) VALUES (?)",
                (conversation_id,),
            )
            connection.execute(
                "UPDATE conversation_places SET "
                "channel_id = COALESCE(?, channel_id), pinned = COALESCE(?, pinned) "
                "WHERE conversation_id = ?",
                (channel_id, pinned, conversation_id),
            )

    def places(self, user_id: str) -> dict[str, tuple[str, bool]]:
        """Only the chats that differ from "main channel, not pinned"."""
        with self._connect() as connection:
            rows = connection.execute(
                "SELECT place.* FROM conversation_places AS place "
                "JOIN conversations ON conversations.id = place.conversation_id "
                "WHERE conversations.user_id = ?",
                (user_id,),
            ).fetchall()
        return {
            row["conversation_id"]: (row["channel_id"], bool(row["pinned"]))
            for row in rows
        }

    def pinned(self, user_id: str) -> list[str]:
        return [id for id, (_, pinned) in self.places(user_id).items() if pinned]

    def rename_chat(self, conversation_id: str, title: str, user_id: str) -> bool:
        title = " ".join(title.split())[:120]
        if not title:
            raise ValueError("A chat needs a name.")

        with self._connect() as connection:
            return bool(
                connection.execute(
                    "UPDATE conversations SET title = ? WHERE id = ? AND user_id = ?",
                    (title, conversation_id, user_id),
                ).rowcount
            )

    # ---------- messages ----------

    def mark_reply(self, message_id: int, reply_to: int) -> None:
        self._mark(message_id, "reply_to", reply_to)

    def react(self, message_id: int, reaction: str | None, user_id: str) -> bool:
        """One reaction for each message, as you see it. None takes it off."""
        with self._connect() as connection:
            owned = connection.execute(
                "SELECT 1 FROM conversation_messages AS message "
                "JOIN conversations ON conversations.id = message.conversation_id "
                "WHERE message.id = ? AND conversations.user_id = ?",
                (message_id, user_id),
            ).fetchone()

        if not owned:
            return False

        self._mark(message_id, "reaction", reaction)
        return True

    def _mark(self, message_id: int, column: str, value: object) -> None:
        # `column` is one of the two names above, never something from outside.
        with self._connect() as connection:
            connection.execute(
                f"INSERT INTO message_marks (message_id, {column}) VALUES (?, ?) "
                f"ON CONFLICT(message_id) DO UPDATE SET {column} = excluded.{column}",
                (message_id, value),
            )

    def marks(self, message_ids: Iterable[int]) -> dict[int, tuple[int | None, str | None]]:
        ids = list(message_ids)
        if not ids:
            return {}

        with self._connect() as connection:
            rows = connection.execute(
                "SELECT * FROM message_marks WHERE message_id BETWEEN ? AND ?",
                (min(ids), max(ids)),
            ).fetchall()
        return {row["message_id"]: (row["reply_to"], row["reaction"]) for row in rows}

    def delete_message(self, message_id: int, conversation_id: str) -> None:
        """For "try again": the old answer goes once the new one is saved."""
        with self._connect() as connection:
            connection.execute(
                "DELETE FROM conversation_messages WHERE id = ? AND conversation_id = ?",
                (message_id, conversation_id),
            )

    # ---------- jobs started without a chat ----------

    def place_task(self, task_id: str, channel_id: str) -> None:
        if channel_id == MAIN:
            return
        with self._connect() as connection:
            connection.execute(
                "INSERT OR REPLACE INTO task_places VALUES (?, ?)", (task_id, channel_id)
            )

    def task_places(self) -> dict[str, str]:
        with self._connect() as connection:
            return dict(
                tuple(row)
                for row in connection.execute("SELECT task_id, channel_id FROM task_places")
            )
