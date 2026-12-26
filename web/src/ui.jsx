import { useEffect, useRef, useState } from "react";
import { ArrowLeft, X } from "lucide-react";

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
 * closes on Escape and gives focus back.
 */
export function Sheet({ open, onClose, title, kind = "", hideTitle, children }) {
  const ref = useRef(null);

  useEffect(() => {
    const el = ref.current;
    if (open && !el.open) {
      el.showModal();
      el.querySelector("textarea, [data-first]")?.focus();
    }
    if (!open && el.open) el.close();
  }, [open]);

  return (
    <dialog
      ref={ref}
      className={`sheet ${kind}`}
      aria-label={title}
      onClose={onClose}
      onClick={(event) => event.target === ref.current && onClose()}
    >
      <div className="sheet-body">
        <header className={hideTitle ? "sheet-head bare" : "sheet-head"}>
          {!hideTitle && <h2>{title}</h2>}
          <button className="icon" onClick={onClose} aria-label="Close">
            <X size={20} />
          </button>
        </header>
        {children}
      </div>
    </dialog>
  );
}

/** ask({title, text, action}) answers true or false. */
export function useConfirm() {
  const [question, setQuestion] = useState(null);
  const [open, setOpen] = useState(false);

  const ask = (next) =>
    new Promise((resolve) => {
      setQuestion({ ...next, resolve });
      setOpen(true);
    });
  const settle = (answer) => {
    setOpen(false);
    question?.resolve(answer);
  };

  const dialog = (
    <Sheet open={open} onClose={() => settle(false)} title={question?.title || ""} kind="ask">
      <p className="muted">{question?.text}</p>
      <div className="actions">
        <button className="primary danger" onClick={() => settle(true)}>
          {question?.action}
        </button>
        <button className="secondary" onClick={() => settle(false)}>
          {question?.keep || "Keep it"}
        </button>
      </div>
    </Sheet>
  );

  return [ask, dialog];
}

/** One screen: a title, an optional action, and what is on it. */
export function Page({ title, about, action, children }) {
  return (
    <main className="page">
      <div className="page-in enter">
        <PageHead title={title} about={about} action={action} />
        {children}
      </div>
    </main>
  );
}

export function PageHead({ title, about, action }) {
  return (
    <header className="page-head">
      <div>
        <h1>{title}</h1>
        {about && <p className="muted">{about}</p>}
      </div>
      {action}
    </header>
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
