import { useEffect, useState } from "react";
import { ArrowLeft, Lock, Search } from "lucide-react";
import "./Brain.css";

const LINK = /\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]*))?\]\]/g;

const who = (author) => (author === "you" ? "You" : author.replace(/^./, (c) => c.toUpperCase()));

function day(value) {
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? value
    : date.toLocaleDateString([], { day: "numeric", month: "short", year: "numeric" });
}

/** Plain text only, so a note can't run anything. [[Links]] become buttons. */
function NoteText({ text, onLink }) {
  const parts = [];
  let at = 0;

  for (const match of text.matchAll(LINK)) {
    parts.push(text.slice(at, match.index));
    parts.push(
      <button
        key={match.index}
        className="note-link"
        onClick={() => onLink(match[1].trim())}
      >
        {match[2] || match[1]}
      </button>
    );
    at = match.index + match[0].length;
  }
  parts.push(text.slice(at));

  return <div className="note-text">{parts}</div>;
}

function Facts({ note }) {
  return (
    <small className="note-facts">
      <span>{who(note.author)}</span>
      <span>{day(note.created)}</span>
      {note.source && <span>From: {note.source}</span>}
      {note.private && (
        <span>
          <Lock size={12} aria-hidden="true" /> Private
        </span>
      )}
    </small>
  );
}

export function BrainPage({ api, onError }) {
  const [data, setData] = useState(null);
  const [query, setQuery] = useState("");
  const [note, setNote] = useState(null);
  const [draft, setDraft] = useState(null);
  const [saving, setSaving] = useState(false);

  const load = () =>
    api(`/brain?q=${encodeURIComponent(query.trim())}`)
      .then(setData)
      .catch((err) => onError(err.message));

  useEffect(() => {
    let current = true;
    const timer = window.setTimeout(() => {
      api(`/brain?q=${encodeURIComponent(query.trim())}`)
        .then((next) => current && setData(next))
        .catch((err) => current && onError(err.message));
    }, 250);

    return () => {
      current = false;
      window.clearTimeout(timer);
    };
  }, [query]);

  const open = (params) =>
    api(`/brain/note?${new URLSearchParams(params)}`)
      .then(setNote)
      .catch((err) => onError(err.message));

  const post = (path, body) =>
    api(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });

  const decide = (path, item) =>
    post(path, { id: item.id })
      .catch((err) => onError(err.message))
      .then(load);

  const save = (event) => {
    event.preventDefault();
    if (saving) return;
    setSaving(true);
    post("/brain/notes", draft)
      .then((saved) => {
        setDraft(null);
        setNote(saved);
        load();
      })
      .catch((err) => onError(err.message))
      .finally(() => setSaving(false));
  };

  if (note) {
    return (
      <main className="page">
        <button className="link back" onClick={() => setNote(null)}>
          <ArrowLeft size={14} /> All notes
        </button>
        <h1>{note.title}</h1>
        <Facts note={note} />
        <NoteText text={note.text} onLink={(link) => open({ link })} />
      </main>
    );
  }

  if (draft) {
    return (
      <main className="page">
        <h1>New note</h1>
        <form className="note-form" onSubmit={save}>
          <label>
            Title
            <input
              autoFocus
              required
              maxLength={120}
              value={draft.title}
              onChange={(event) => setDraft({ ...draft, title: event.target.value })}
            />
          </label>
          <label>
            Note
            <textarea
              required
              rows={8}
              maxLength={20000}
              value={draft.text}
              onChange={(event) => setDraft({ ...draft, text: event.target.value })}
            />
          </label>
          <label className="check">
            <input
              type="checkbox"
              checked={draft.private}
              onChange={(event) => setDraft({ ...draft, private: event.target.checked })}
            />
            Private: agents can't find this note
          </label>
          <div className="note-actions">
            <button className="primary" disabled={saving}>
              Save note
            </button>
            <button type="button" className="secondary" onClick={() => setDraft(null)}>
              Cancel
            </button>
          </div>
        </form>
      </main>
    );
  }

  const inbox = data?.inbox || [];
  const notes = data?.notes || [];

  return (
    <main className="page">
      <div className="page-head">
        <h1>Brain</h1>
        <button
          className="primary"
          onClick={() => setDraft({ title: "", text: "", private: false })}
        >
          New note
        </button>
      </div>
      <p className="muted">
        Notes that you and your agents share. What an agent saves waits in the
        inbox until you accept it.
      </p>

      <label className="search">
        <Search size={16} aria-hidden="true" />
        <input
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          placeholder="Search notes"
          aria-label="Search notes"
        />
      </label>

      {inbox.length > 0 && !query.trim() && (
        <section className="note-group">
          <h2>Inbox ({inbox.length})</h2>
          {inbox.map((item) => (
            <article className="note-card" key={item.id}>
              <strong>{item.title}</strong>
              <Facts note={item} />
              <NoteText text={item.text} onLink={(link) => open({ link })} />
              <div className="note-actions">
                <button
                  className="primary"
                  onClick={() => decide("/brain/accept", item)}
                  aria-label={`Accept: ${item.title}`}
                >
                  Accept
                </button>
                <button
                  className="secondary"
                  onClick={() => decide("/brain/refuse", item)}
                  aria-label={`Refuse: ${item.title}`}
                >
                  Refuse
                </button>
              </div>
            </article>
          ))}
        </section>
      )}

      <section className="note-group">
        <h2>{query.trim() ? "Results" : "Notes"}</h2>
        {data && notes.length === 0 && (
          <p className="empty">
            {query.trim() ? "No note matches that." : "No notes yet."}
          </p>
        )}
        {notes.map((item) => (
          <button
            className="note-card open"
            key={item.id}
            onClick={() => open({ id: item.id })}
          >
            <strong>{item.title}</strong>
            <Facts note={item} />
            <span className="note-start">{item.text}</span>
          </button>
        ))}
      </section>

      {data && (
        <p className="muted foot">
          Folder: {data.folder}
          <br />
          {data.agents.length > 0
            ? `Agents with a key: ${data.agents.map(who).join(", ")}`
            : "No agent has a key yet."}
        </p>
      )}
    </main>
  );
}
