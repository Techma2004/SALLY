import { createContext, useContext, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { ArrowLeft, Check, ChevronDown, Menu as MenuIcon, Search, X } from "lucide-react";
import { TOUCH } from "./lib.js";
import { useDrag } from "./motion.js";

// Sally's own emblem, redrawn from logo.png so it stays sharp at any size.
const EMBLEM =
  "M14.3 2.8a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M16 4.6L16 9.2M3.4 12.1A13.2 13.2 0 0 1 13.25 3.1M6.8 12a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M10.3 12L12.1 12L14.4 14.3M27.5 16a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M27.4 16L22.8 16M19.9 3.4A13.2 13.2 0 0 1 28.9 13.25M18.3 8.5a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M20 10.3L20 12.1L17.7 14.4M14.3 29.2a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M16 27.4L16 22.8M28.6 19.9A13.2 13.2 0 0 1 18.75 28.9M21.8 20a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M21.7 20L19.9 20L17.6 17.7M1.1 16a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M4.6 16L9.2 16M12.1 28.6A13.2 13.2 0 0 1 3.1 18.75M10.3 23.5a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0 -3.4 0M12 21.7L12 19.9L14.3 17.6M16 13.8V18.2M13.8 16H18.2";

export function Mark({ size = 30 }) {
  return (
    <svg className="mark" width={size} height={size} viewBox="0 0 32 32" aria-hidden="true">
      <linearGradient id="sally-line" gradientUnits="userSpaceOnUse" x1="4" y1="16" x2="30" y2="16">
        <stop offset="0" stopColor="var(--mark-from)" />
        <stop offset="1" stopColor="var(--mark-to)" />
      </linearGradient>
      <path d={EMBLEM} stroke="url(#sally-line)" />
    </svg>
  );
}

/**
 * A panel over the page. The browser's own <dialog> keeps the keyboard inside,
 * closes on Escape (and on a phone's Back) and gives focus back. Pull its top
 * down to close it.
 */
export function Sheet({ open, onClose, title, kind = "", head, done, children }) {
  const ref = useRef(null);
  const headRef = useRef(null);

  useEffect(() => {
    const el = ref.current;
    if (open && !el.open) {
      el.showModal();
      el.querySelector("textarea, [data-first]")?.focus();
    }
    if (!open && el.open) el.close();
  }, [open]);

  useDrag(headRef, {
    axis: "y",
    start: (distance) => distance > 0,
    move: (distance) => {
      ref.current.style.transition = "none";
      ref.current.style.transform = `translateY(${Math.max(0, distance)}px)`;
    },
    end: (distance, speed) => {
      ref.current.style.transition = "";
      ref.current.style.transform = "";
      if (distance > 110 || speed > 0.6) onClose();
    },
  });

  return (
    <dialog
      ref={ref}
      className={`sheet ${kind}`}
      aria-label={title}
      onClose={(event) => event.target === ref.current && onClose()}
      onClick={(event) => event.target === ref.current && onClose()}
    >
      <div className="sheet-body">
        <header className="sheet-head" ref={headRef}>
          {head || <h2>{title}</h2>}
          {done ? (
            <button type="button" className="done" onClick={onClose}>
              {done}
            </button>
          ) : (
            <button type="button" className="icon" onClick={onClose} aria-label="Close">
              <X size={20} />
            </button>
          )}
        </header>
        {children}
      </div>
    </dialog>
  );
}

/** A small menu that grows out of the button that opened it. */
export function Menu({ at, onClose, title, items }) {
  const ref = useRef(null);
  const [shown, setShown] = useState({ at: null, items: [] });
  const current = at ? { at, items, title } : shown;

  useEffect(() => {
    const el = ref.current;
    if (at) {
      setShown({ at, items, title });
      if (!el.open) el.showModal();
    } else if (el.open) el.close();
  }, [at, title]);

  const place = {};
  if (current.at) {
    const { left, right, top, bottom } = current.at;
    const width = window.innerWidth;
    if ((left + right) / 2 > width / 2) place.right = Math.max(12, width - right);
    else place.left = Math.max(12, left);
    // Low on the screen it opens upwards.
    if (bottom > window.innerHeight * 0.6) place.bottom = window.innerHeight - top + 8;
    else place.top = bottom + 8;
    place.transformOrigin = `${place.right != null ? "100%" : "0"} ${place.top != null ? "0" : "100%"}`;
  }

  return (
    <dialog
      ref={ref}
      className="menu"
      style={place}
      aria-label={current.title}
      onClose={onClose}
      onClick={(event) => event.target === ref.current && onClose()}
    >
      <ul className="menu-list">
        {current.title && <li className="menu-title">{current.title}</li>}
        {current.items.filter(Boolean).map(({ label, hint, Icon, run, danger, on }) => (
          <li key={label}>
            <button
              className={danger ? "danger" : ""}
              aria-pressed={on}
              onClick={() => {
                onClose();
                run();
              }}
            >
              {Icon && <Icon size={19} aria-hidden="true" />}
              <span>
                {label}
                {hint && <small>{hint}</small>}
              </span>
              {on && <Check size={18} aria-hidden="true" />}
            </button>
          </li>
        ))}
      </ul>
    </dialog>
  );
}

/**
 * ask({title, text, action}) answers true or false. With `value` it asks for
 * a name instead, and answers the name, or null.
 */
export function useAsk() {
  const [question, setQuestion] = useState(null);
  const [open, setOpen] = useState(false);
  const [value, setValue] = useState("");

  const named = question?.value != null;
  const ask = (next) =>
    new Promise((resolve) => {
      setQuestion({ ...next, resolve });
      setValue(next.value ?? "");
      setOpen(true);
    });
  const settle = (yes) => {
    setOpen(false);
    question?.resolve(named ? (yes && value.trim()) || null : yes);
  };

  const dialog = (
    <Sheet open={open} onClose={() => settle(false)} title={question?.title || ""} kind="ask">
      <form
        onSubmit={(event) => {
          event.preventDefault();
          settle(true);
        }}
      >
        {question?.text && <p className="muted">{question.text}</p>}
        {named && (
          <label className="field">
            Name
            <input
              data-first
              value={value}
              maxLength={question.max || 80}
              onChange={(event) => setValue(event.target.value)}
            />
          </label>
        )}
        <div className="actions">
          <button className={named ? "primary" : "primary danger"} disabled={named && !value.trim()}>
            {question?.action}
          </button>
          <button type="button" className="secondary" onClick={() => settle(false)}>
            {question?.keep || (named ? "Cancel" : "Keep it")}
          </button>
        </div>
      </form>
    </Sheet>
  );

  return [ask, dialog];
}

/** Things every screen can reach: the drawer, and a word at the bottom. */
export const Shell = createContext({ openDrawer: () => {}, say: () => {}, openLink: () => {} });

/** The row that floats over the top of every screen. */
export function Top({ title, sub, alert, onTitle, label, plain, children }) {
  const { openDrawer } = useContext(Shell);
  const Tag = onTitle ? "button" : "div";
  const Title = plain ? "h2" : "h1";

  return (
    <header className="top">
      <button className="round narrow" onClick={openDrawer} aria-label="Open your channels and chats">
        <MenuIcon size={21} />
      </button>
      {title && (
        <Tag className="top-title" onClick={onTitle} aria-label={label}>
          <Title>{title}</Title>
          {sub && <small className={alert ? "alert" : ""}>{sub}</small>}
        </Tag>
      )}
      {children && <div className="top-actions">{children}</div>}
    </header>
  );
}

/** One screen with one column. */
export function Page({ title, about, action, children }) {
  return (
    <main className="page">
      <Top title={title}>{action}</Top>
      <div className="page-in">
        {about && <p className="muted">{about}</p>}
        {children}
      </div>
    </main>
  );
}

/** A short word that shows over everything, sheets too, and leaves by itself. */
export function Toast({ word }) {
  const ref = useRef(null);

  useEffect(() => {
    const el = ref.current;
    if (!word || !el.showPopover) return undefined;
    if (el.matches(":popover-open")) el.hidePopover();
    el.showPopover();
    const timer = window.setTimeout(() => el.isConnected && el.hidePopover(), 2200);
    return () => window.clearTimeout(timer);
  }, [word]);

  return (
    <div className="toast" popover="manual" role="status" ref={ref}>
      {word?.text}
    </div>
  );
}

/** What a settings page shows inside the sheet. */
export function Panel({ about, action, children }) {
  return (
    <div className="panel">
      {(about || action) && (
        <div className="panel-about">
          {about && <p className="muted">{about}</p>}
          {action}
        </div>
      )}
      {children}
    </div>
  );
}

/**
 * A list with the open thing beside it. On a phone only one of the two shows.
 */
export function Split({ list, detail, open, label }) {
  return (
    <main className={open ? "split open" : "split"}>
      <div className="split-list">{list}</div>
      <section className="split-detail" aria-label={label}>
        {detail}
      </section>
    </main>
  );
}

export function BackButton({ onClick, children }) {
  return (
    <button className="back" onClick={onClick}>
      <ArrowLeft size={18} aria-hidden="true" /> {children}
    </button>
  );
}

export function Empty({ title, children, action }) {
  return (
    <div className="empty">
      <span className="empty-line" aria-hidden="true">
        <i />
      </span>
      <strong>{title}</strong>
      {children && <p>{children}</p>}
      {action}
    </div>
  );
}

export function Loading({ rows = 3 }) {
  return (
    <div className="loading" role="status" aria-label="Loading">
      {Array.from({ length: rows }, (_, index) => (
        <span key={index} />
      ))}
    </div>
  );
}

/** A row with a name, a line about it, and a switch. */
export function Switch({ label, about, on, onChange }) {
  return (
    <label className="setting-row toggle">
      <span>
        <strong>{label}</strong>
        {about && <small>{about}</small>}
      </span>
      <input type="checkbox" checked={on} onChange={(event) => onChange(event.target.checked)} />
    </label>
  );
}

/** A tile with the first letter of a name, in its own part of the logo's range. */
export function Tile({ name }) {
  const hue = 188 + ([...name].reduce((sum, letter) => sum + letter.codePointAt(0), 0) * 37) % 92;
  return (
    <i className="tile" style={{ "--h": hue }} aria-hidden="true">
      {(name.match(/[\p{L}\p{N}]/u) || ["?"])[0].toUpperCase()}
    </i>
  );
}

const MANY = 8;

/**
 * Choosing one thing from a list, in a sheet of its own. An option is
 * {value, label, hint, always}, and one with `always` stays in every search.
 * `free` takes what you typed as well, and `foot` goes under the list.
 */
export function Pick({ label, bare, id, value, options, onChange, placeholder = "Choose one", tiles, free, foot, disabled }) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const listRef = useRef(null);
  const chosen = options.find((option) => option.value === value);
  const shown = chosen?.label || value;

  const typed = query.trim();
  const words = typed.toLowerCase();
  const found = options.filter(
    (option) => !words || option.always || `${option.label} ${option.hint || ""}`.toLowerCase().includes(words)
  );
  const own = free && typed && !options.some((option) => option.value === typed);

  useEffect(() => {
    if (open) listRef.current?.querySelector('[aria-checked="true"]')?.scrollIntoView?.({ block: "center" });
  }, [open]);

  const take = (next) => {
    setOpen(false);
    onChange(next);
  };
  const onKeyDown = (event) => {
    if (event.key === "Enter" && event.target.matches("input")) {
      event.preventDefault();
      if (own && !found.length) take(typed);
      else if (typed && found.length) take(found[0].value);
      return;
    }
    if (event.key !== "ArrowDown" && event.key !== "ArrowUp") return;
    const all = [...listRef.current.querySelectorAll("button")];
    const at = all.indexOf(document.activeElement) + (event.key === "ArrowDown" ? 1 : -1);
    if (!all[at]) return;
    event.preventDefault();
    all[at].focus();
  };

  const field = (
    <button
      type="button"
      id={id}
      className="pick"
      onClick={() => {
        setQuery("");
        setOpen(true);
      }}
      disabled={disabled}
      aria-haspopup="dialog"
      aria-label={`${label}: ${shown || placeholder}`}
    >
      {tiles && chosen && <Tile name={chosen.label} />}
      <span className={shown ? "" : "muted"}>{shown || placeholder}</span>
      <ChevronDown size={18} aria-hidden="true" />
    </button>
  );

  return (
    <>
      {bare ? field : (
        <div className="field">
          <span aria-hidden="true">{label}</span>
          {field}
        </div>
      )}
      {createPortal(
        <Sheet open={open} onClose={() => setOpen(false)} title={label} kind={options.length > MANY || free ? "pick-sheet tall" : "pick-sheet"}>
          <div onKeyDown={onKeyDown}>
            {(options.length > MANY || free) && (
              <label className="search">
                <Search size={18} aria-hidden="true" />
                <input
                  type="search"
                  value={query}
                  onChange={(event) => setQuery(event.target.value)}
                  placeholder={free ? "Search, or type its exact name" : "Search"}
                  aria-label={`Search: ${label}`}
                  autoCapitalize="none"
                  spellCheck={false}
                  data-first={TOUCH ? undefined : ""}
                />
              </label>
            )}
            <div className="lines options-list" role="radiogroup" aria-label={label} ref={listRef}>
              {own && (
                <button type="button" className="line" role="radio" aria-checked={value === typed} onClick={() => take(typed)}>
                  <span>
                    <strong>Use &ldquo;{typed}&rdquo;</strong>
                    <small>Exactly as you typed it</small>
                  </span>
                </button>
              )}
              {found.map((option) => (
                <button
                  type="button"
                  className="line"
                  role="radio"
                  key={option.value}
                  aria-checked={option.value === value}
                  onClick={() => take(option.value)}
                >
                  {tiles && <Tile name={option.label} />}
                  <span>
                    <strong>{option.label}</strong>
                    {option.hint && <small>{option.hint}</small>}
                  </span>
                  <i className="tick" aria-hidden="true" />
                </button>
              ))}
            </div>
            {!found.length && !own && <Empty title="Nothing matches">Try a shorter word.</Empty>}
            {foot}
          </div>
        </Sheet>,
        document.body
      )}
    </>
  );
}
