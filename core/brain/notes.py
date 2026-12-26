from __future__ import annotations

import json
import os
import re
import sqlite3
import unicodedata
from contextlib import closing
from dataclasses import dataclass, replace
from datetime import datetime, timezone
from pathlib import Path
from threading import RLock

INBOX = "inbox"
TRUSTED = "notes"
TRASH = ".trash"  # Obsidian's own name for it, so it stays hidden there too

MAX_TITLE = 120
MAX_TEXT = 20_000
MAX_SOURCE = 300
MAX_INBOX = 200
MAX_FILE_BYTES = 1_000_000

LINK = re.compile(r"\[\[([^\[\]|#]+)(?:#[^\[\]|]*)?(?:\|[^\[\]]*)?\]\]")


class BrainError(ValueError):
    """The request can't be done; the message is safe to show."""


@dataclass(frozen=True)
class Note:
    id: str  # path inside the brain folder, like "notes/phone-prices.md"
    title: str
    text: str
    author: str
    created: str
    source: str = ""
    private: bool = False

    @property
    def checked(self) -> bool:
        return not self.id.startswith(INBOX + "/")

    @property
    def links(self) -> list[str]:
        return list(dict.fromkeys(name.strip() for name in LINK.findall(self.text)))


def _one_line(value: str, limit: int) -> str:
    return " ".join(value.split())[:limit]


def _slug(title: str) -> str:
    plain = unicodedata.normalize("NFKC", title).lower()
    return re.sub(r"[^\w]+", "-", plain).strip("-_")[:60] or "note"


def _split(raw: str) -> tuple[dict[str, str], str]:
    """Properties at the top of a note, and the text under them.

    Reads only simple "key: value" lines. Anything richer that Obsidian or
    the user adds is left alone in the file and ignored here.
    """
    lines = raw.splitlines()

    if not lines or lines[0].strip() != "---":
        return {}, raw

    for end, line in enumerate(lines[1:], start=1):
        if line.strip() == "---":
            break
    else:
        return {}, raw

    fields: dict[str, str] = {}
    for line in lines[1:end]:
        key, colon, value = line.partition(":")
        if not colon or key != key.strip():
            continue

        value = value.strip()
        if value.startswith('"'):
            try:
                value = str(json.loads(value))
            except ValueError:
                value = value.strip('"')
        fields[key.lower()] = value

    return fields, "\n".join(lines[end + 1 :]).strip()


class Brain:
    """Notes on disk are the truth; the SQLite index only makes search fast.

    The index is brought up to date before every read, by comparing each
    file's time and size. Edits made in Obsidian therefore show up at once,
    and the index file can be deleted at any time.
    """

    def __init__(self, folder: str | Path, index_path: str | Path) -> None:
        self.folder = Path(folder).resolve()
        self.index_path = Path(index_path)
        self._lock = RLock()

        for name in (INBOX, TRUSTED):
            (self.folder / name).mkdir(parents=True, exist_ok=True)
        self.index_path.parent.mkdir(parents=True, exist_ok=True)

        with self._connect() as db, db:
            db.executescript(
                """
                CREATE TABLE IF NOT EXISTS files (
                    id TEXT PRIMARY KEY, stamp TEXT NOT NULL, private INTEGER NOT NULL
                );
                CREATE VIRTUAL TABLE IF NOT EXISTS search USING fts5(
                    id UNINDEXED, title, text, author
                );
                """
            )

    def _connect(self) -> closing[sqlite3.Connection]:
        return closing(sqlite3.connect(self.index_path, timeout=10))

    # ---------- files ----------

    def _path(self, note_id: str) -> Path:
        """The file for an id, refusing anything outside the brain folder."""
        path = (self.folder / note_id).resolve()
        hidden = any(part.startswith(".") for part in Path(note_id).parts)

        if hidden or path.suffix != ".md" or not path.is_relative_to(self.folder):
            raise BrainError("That is not a note in the brain.")

        return path

    def _files(self) -> dict[str, str]:
        found = {}

        for root, folders, names in os.walk(self.folder):  # never follows links
            folders[:] = [name for name in folders if not name.startswith(".")]

            for name in names:
                path = Path(root, name)
                if path.suffix != ".md" or name.startswith(".") or path.is_symlink():
                    continue
                try:
                    stat = path.stat()
                except FileNotFoundError:
                    continue
                if stat.st_size <= MAX_FILE_BYTES:
                    note_id = path.relative_to(self.folder).as_posix()
                    found[note_id] = f"{stat.st_mtime_ns}:{stat.st_size}"

        return found

    def _read(self, note_id: str) -> Note:
        path = self._path(note_id)

        try:
            raw = path.read_text(encoding="utf-8", errors="replace")
            changed = path.stat().st_mtime
        except (FileNotFoundError, IsADirectoryError):
            raise BrainError("That note is no longer there.") from None

        fields, text = _split(raw)
        heading = re.match(r"#\s+(.+)", text)

        return Note(
            id=note_id,
            title=fields.get("title")
            or (heading.group(1).strip() if heading else path.stem),
            text=text,
            # A note with no author was typed by hand in the folder.
            author=fields.get("author") or "you",
            created=fields.get("created")
            or datetime.fromtimestamp(changed, timezone.utc).isoformat(timespec="seconds"),
            source=fields.get("source", ""),
            private=fields.get("private", "").lower() in {"true", "yes"},
        )

    def _write_new(self, folder: str, name: str, content: str) -> str:
        """Create a file without ever replacing one that is already there."""
        for number in range(1, 1000):
            note_id = f"{folder}/{name}{'' if number == 1 else f'-{number}'}.md"
            try:
                with self._path(note_id).open("x", encoding="utf-8") as file:
                    file.write(content)
                return note_id
            except FileExistsError:
                continue

        raise BrainError("Too many notes have this title.")

    # ---------- index ----------

    def _refresh(self, db: sqlite3.Connection) -> None:
        files = self._files()
        known = dict(db.execute("SELECT id, stamp FROM files"))

        with db:
            for note_id in known.keys() - files.keys():
                db.execute("DELETE FROM files WHERE id = ?", (note_id,))
                db.execute("DELETE FROM search WHERE id = ?", (note_id,))

            for note_id, stamp in files.items():
                if known.get(note_id) == stamp:
                    continue
                try:
                    note = self._read(note_id)
                except BrainError:
                    continue

                db.execute("DELETE FROM search WHERE id = ?", (note_id,))
                db.execute(
                    "INSERT OR REPLACE INTO files VALUES (?, ?, ?)",
                    (note_id, stamp, note.private),
                )
                db.execute(
                    "INSERT INTO search VALUES (?, ?, ?, ?)",
                    (note_id, note.title, note.text, note.author),
                )

    # ---------- what SALLY and the agents use ----------

    def search(
        self,
        query: str,
        *,
        limit: int = 20,
        unchecked: bool = False,
        private: bool = False,
    ) -> list[Note]:
        """Best matches first. Inbox and private notes only when asked for."""
        words = re.findall(r"\w+", query)[:20]

        if not words:
            return []

        where = "search MATCH ?"
        if not unchecked:
            where += f" AND search.id NOT LIKE '{INBOX}/%'"
        if not private:
            where += " AND files.private = 0"

        with self._lock, self._connect() as db:
            self._refresh(db)

            # Notes with every word first; if there are none, any of them.
            for joiner in (" AND ", " OR "):
                rows = db.execute(
                    "SELECT search.id FROM search JOIN files ON files.id = search.id "
                    f"WHERE {where} ORDER BY bm25(search, 0, 5, 1, 1) LIMIT ?",
                    (joiner.join(f'"{word}"*' for word in words), limit),
                ).fetchall()
                if rows:
                    break

        return self._load(note_id for (note_id,) in rows)

    def _load(self, note_ids) -> list[Note]:
        notes = []
        for note_id in note_ids:
            try:
                notes.append(self._read(note_id))
            except BrainError:
                continue  # removed a moment ago
        return notes

    def recent(self, limit: int = 50) -> list[Note]:
        """Checked notes, the newest change first."""
        files = {k: v for k, v in self._files().items() if not k.startswith(INBOX + "/")}
        newest = sorted(files, key=lambda k: int(files[k].split(":")[0]), reverse=True)
        return self._load(newest[:limit])

    def inbox(self) -> list[Note]:
        """Notes waiting for a decision, the oldest first."""
        waiting = [k for k in self._files() if k.startswith(INBOX + "/")]
        return sorted(self._load(waiting), key=lambda note: note.created)

    def get(self, note_id: str) -> Note:
        return self._read(note_id)

    def find_link(self, name: str) -> Note | None:
        """The checked note that a [[link]] points to, by file name or title."""
        wanted = name.strip().lower()
        ids = [k for k in self._files() if not k.startswith(INBOX + "/")]

        for note_id in ids:
            if wanted in (Path(note_id).stem.lower(), note_id[:-3].lower()):
                return self._read(note_id)

        return next((n for n in self._load(ids) if n.title.lower() == wanted), None)

    def add(
        self,
        title: str,
        text: str,
        *,
        author: str,
        source: str = "",
        checked: bool = False,
        private: bool = False,
    ) -> Note:
        title = _one_line(title, MAX_TITLE)
        text = text.strip()

        if not title or not text:
            raise BrainError("A note needs a title and some text.")
        if len(text) > MAX_TEXT:
            raise BrainError(f"A note can hold up to {MAX_TEXT:,} characters.")
        if not checked and len(self.inbox()) >= MAX_INBOX:
            raise BrainError("The inbox is full. Someone has to check it first.")

        fields = {
            "title": title,
            "author": _one_line(author, 60),
            "created": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "source": _one_line(source, MAX_SOURCE),
        }
        # JSON strings are valid YAML, so a title can't add properties.
        head = [f"{k}: {json.dumps(v, ensure_ascii=False)}" for k, v in fields.items() if v]
        if private:
            head.append("private: true")

        content = "\n".join(["---", *head, "---", "", text, ""])
        with self._lock:
            folder = TRUSTED if checked else INBOX
            return self._read(self._write_new(folder, _slug(title), content))

    def _move(self, note_id: str, folder: str) -> str:
        source = self._path(note_id)

        if not note_id.startswith(INBOX + "/") or not source.is_file():
            raise BrainError("That note is not in the inbox.")

        target_folder = self.folder / folder
        target_folder.mkdir(exist_ok=True)

        with self._lock:
            for number in range(1, 1000):
                extra = "" if number == 1 else f"-{number}"
                target = target_folder / f"{source.stem}{extra}.md"
                if not target.exists():
                    source.rename(target)
                    return f"{folder}/{target.name}"

        raise BrainError("Too many notes have this name.")

    def accept(self, note_id: str) -> Note:
        """Move an inbox note to the checked notes, unchanged."""
        return replace(self.get(note_id), id=self._move(note_id, TRUSTED))

    def refuse(self, note_id: str) -> None:
        """Take a note out of the inbox. It stays in the hidden trash folder."""
        self._move(note_id, TRASH)
