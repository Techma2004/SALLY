import { useEffect, useState } from "react";
import { Lock, Plus, Search } from "lucide-react";
import { api, post, when } from "./lib.js";
import { PHONE } from "./phone.js";
import { BackButton, Empty, Loading, Split, Top } from "./ui.jsx";

const LINK = /\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]*))?\]\]/g;
const NEW = ":new";
const BLANK = { title: "", text: "", private: false };

const who = (author) =>
  author === "you" ? "You" : author.replace(/^./, (c) => c.toUpperCase());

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
    <small className="note-facts" data-worker={note.author}>
      <span className="note-author">{who(note.author)}</span>
      <time dateTime={note.created}>{when(note.created)}</time>
      {note.source && <span>From: {note.source}</span>}
      {note.private && (
        <span>
          <Lock size={12} aria-hidden="true" /> Private
        </span>
      )}
    </small>
  );
}

function NoteForm({ onSaved, onCancel, onError }) {
  const [draft, setDraft] = useState(BLANK);
  const [saving, setSaving] = useState(false);

  const save = (event) => {
    event.preventDefault();
    if (saving) return;
    setSaving(true);
    post("/brain/notes", draft)
      .then(onSaved)
      .catch((err) => onError(err.message))
      .finally(() => setSaving(false));
  };

  return (
    <form className="detail enter-side note-form" onSubmit={save}>
      <BackButton onClick={onCancel}>All notes</BackButton>
      <h1>New note</h1>
      <label className="field">
        Title
        <input
          autoFocus
          required
          maxLength={120}
          value={draft.title}
          onChange={(event) => setDraft({ ...draft, title: event.target.value })}
        />
      </label>
      <label className="field">
        Note
        <textarea
          required
          rows={9}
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
      <div className="actions">
        <button className="primary" disabled={saving}>
          {saving ? "Saving…" : "Save note"}
        </button>
        <button type="button" className="secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </form>
  );
}

export function BrainPage({ item, go, onClose, onError, onInbox }) {
  const [data, setData] = useState(null);
  const [query, setQuery] = useState("");
  const [note, setNote] = useState(null);
  const [leaving, setLeaving] = useState({});

  const load = () =>
    api(`/brain?q=${encodeURIComponent(query.trim())}`)
      .then(setData)
      .catch((err) => onError(err.message));

  useEffect(() => {
    let current = true;
    const timer = window.setTimeout(
      () => {
        api(`/brain?q=${encodeURIComponent(query.trim())}`)
          .then((next) => current && setData(next))
          .catch((err) => current && onError(err.message));
      },
      data ? 250 : 0
    );

    return () => {
      current = false;
      window.clearTimeout(timer);
    };
  }, [query]);

  useEffect(() => {
    if (!item || item === NEW || note?.id === item) return undefined;

    let current = true;
    api(`/brain/note?${new URLSearchParams({ id: item })}`)
      .then((next) => current && setNote(next))
      .catch((err) => {
        if (!current) return;
        onError(err.message);
        onClose();
      });
    return () => {
      current = false;
    };
  }, [item]);

  const show = (next) => {
    setNote(next);
    go("brain", next.id);
  };
  const openLink = (link) =>
    api(`/brain/note?${new URLSearchParams({ link })}`)
      .then(show)
      .catch((err) => onError(err.message));

  // The card leaves first, then the list is read again.
  const decide = (path, entry) => {
    const way = path.endsWith("accept") ? "accepted" : "refused";
    setLeaving((now) => ({ ...now, [entry.id]: way }));
    window.setTimeout(() => {
      post(path, { id: entry.id })
        .catch((err) => onError(err.message))
        .then(load)
        .then(() => setLeaving(({ [entry.id]: _, ...rest }) => rest));
    }, 150);
  };

  // The dot on the bar follows what's still in the inbox.
  useEffect(() => {
    if (data) onInbox(data.inbox.length);
  }, [data]);

  const searching = Boolean(query.trim());
  const inbox = searching ? [] : data?.inbox || [];
  const notes = data?.notes || [];

  const list = (
    <>
      <Top title="Brain">
        <button className="icon" onClick={() => go("brain", NEW)} aria-label="New note" title="New note">
          <Plus size={22} />
        </button>
      </Top>
      <div className="page-in">

      <label className="search">
        <Search size={18} aria-hidden="true" />
        <input
          type="search"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          placeholder="Search notes"
          aria-label="Search notes"
        />
      </label>

      {!data && <Loading />}

      {inbox.length > 0 && (
        <section className="group">
          <h2>
            Inbox <span className="count">{inbox.length}</span>
          </h2>
          <p className="muted">Agents saved these. They join the brain when you accept them.</p>
          {inbox.map((entry) => (
            <article className={`inbox-note ${leaving[entry.id] || ""}`} key={entry.id}>
              <strong>{entry.title}</strong>
              <Facts note={entry} />
              <NoteText text={entry.text} onLink={openLink} />
              <div className="actions">
                <button
                  className="primary"
                  disabled={Boolean(leaving[entry.id])}
                  onClick={() => decide("/brain/accept", entry)}
                  aria-label={`Accept: ${entry.title}`}
                >
                  Accept
                </button>
                <button
                  className="secondary"
                  disabled={Boolean(leaving[entry.id])}
                  onClick={() => decide("/brain/refuse", entry)}
                  aria-label={`Refuse: ${entry.title}`}
                >
                  Refuse
                </button>
              </div>
            </article>
          ))}
        </section>
      )}

      {data && (
        <section className="group">
          <h2>{searching ? "Results" : "Notes"}</h2>
          {notes.length === 0 &&
            (searching ? (
              <Empty title="No note matches that">Try one word from the note.</Empty>
            ) : (
              <Empty title="No notes yet">
                Write one, or accept what your agents save.
              </Empty>
            ))}
          <div className="note-list">
            {notes.map((entry) => (
              <button
                className={entry.id === item ? "note-row current" : "note-row"}
                key={entry.id}
                onClick={() => go("brain", entry.id)}
                aria-current={entry.id === item ? "true" : undefined}
              >
                <strong>{entry.title}</strong>
                <span className="note-start">{entry.text}</span>
                <Facts note={entry} />
              </button>
            ))}
          </div>
        </section>
      )}

      {data && !searching && (
        <p className="muted foot">
          {PHONE ? (
            "Kept in this app. Mika can't read them yet."
          ) : (
            <>
              Kept in the folder <code>{data.folder}</code> on your PC.{" "}
              {data.agents.length > 0
                ? `${data.agents.map(who).join(" and ")} can connect.`
                : "No agent has a key yet."}
            </>
          )}
        </p>
      )}
      </div>
    </>
  );

  let detail = <Empty title="Choose a note">It opens here, beside the list.</Empty>;
  if (item === NEW) {
    detail = (
      <NoteForm
        onCancel={onClose}
        onError={onError}
        onSaved={(saved) => {
          show(saved);
          load();
        }}
      />
    );
  } else if (item && note?.id !== item) {
    detail = (
      <div className="detail">
        <Loading />
      </div>
    );
  } else if (item) {
    detail = (
      <article className="detail enter-side" key={note.id}>
        <BackButton onClick={onClose}>All notes</BackButton>
        <h1>{note.title}</h1>
        <Facts note={note} />
        <NoteText text={note.text} onLink={openLink} />
      </article>
    );
  }

  return <Split open={Boolean(item)} label="Note" list={list} detail={detail} />;
}
