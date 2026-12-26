import { useEffect, useLayoutEffect, useRef, useState } from "react";
import {
  Check, Copy, Ellipsis, Link2, RefreshCw, Reply as ReplyIcon, Share2, ThumbsDown, ThumbsUp,
} from "lucide-react";
import { clock, copy, share } from "./lib.js";
import { flyFrom } from "./motion.js";
import { PHONE } from "./phone.js";
import { TaskCard } from "./Tasks.jsx";
import { Sheet } from "./ui.jsx";

const REACTIONS = [
  ["❤️", "Love"],
  ["👍", "Good"],
  ["👎", "Bad"],
  ["😂", "Funny"],
  ["‼️", "Important"],
  ["❓", "Question"],
];
const HOLD_MS = 420;

/** Only a message Sally has saved can be answered or reacted to. */
const saved = (item) => typeof item.id === "number";

// "tool → calculator (0.95): reason" -> a short, human label.
// Plain conversation gets no label at all.
function routeLabel(route) {
  if (!route) return "";

  const [kind, rest = ""] = route.split(" → ");
  const target = rest.split(/ \(|: /)[0];

  if (kind === "chat" || kind === "self") return "";
  if (kind === "memory") return target === "save" ? "Saved to memory" : "From memory";
  if (kind === "tool") return `Used ${target.replace(/_/g, " ")}`;
  if (kind === "agent") return `${target.charAt(0).toUpperCase()}${target.slice(1)} agent`;
  if (kind === "task" || kind === "handover") return "";

  return `${kind}: ${target}`;
}

function formatElapsed(ms) {
  if (ms == null) return "";
  return ms < 1000 ? `${Math.round(ms)} ms` : `${(ms / 1000).toFixed(1)} s`;
}

/* ---------- what a message says ---------- */

function CodeBlock({ code }) {
  const [copied, setCopied] = useState(false);

  const newline = code.indexOf("\n");
  const first = newline >= 0 ? code.slice(0, newline).trim() : "";
  const hasLanguage = newline >= 0 && /^[\w+#.-]{1,20}$/.test(first);
  const body = (hasLanguage ? code.slice(newline + 1) : code).replace(/\n$/, "");

  const onCopy = async () => {
    try {
      await navigator.clipboard.writeText(body);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1400);
    } catch {
      // Clipboard can be unavailable on insecure origins.
    }
  };

  return (
    <div className="code-block">
      <div className="code-block-bar">
        <span>{hasLanguage ? first : "code"}</span>
        <button type="button" onClick={onCopy} aria-label="Copy code">
          {copied ? <Check size={13} /> : <Copy size={13} />}
          {copied ? "Copied" : "Copy"}
        </button>
      </div>
      <pre>
        <code>{body}</code>
      </pre>
    </div>
  );
}

/** While an answer arrives each word is its own piece, so it can fade in. */
const words = (text) =>
  text.split(/(\s+)/).map((word, at) =>
    word.trim() ? (
      <span className="word" key={at}>
        {word}
      </span>
    ) : (
      word
    )
  );

function InlineText({ text, streaming }) {
  return text
    .split(/(`[^`\n]+`|\*\*[^*\n]+\*\*)/g)
    .map((piece, index) => {
      if (piece.length > 2 && piece.startsWith("`") && piece.endsWith("`")) {
        return (
          <code className="inline-code" key={index}>
            {piece.slice(1, -1)}
          </code>
        );
      }

      if (piece.length > 4 && piece.startsWith("**") && piece.endsWith("**")) {
        return <strong key={index}>{piece.slice(2, -2)}</strong>;
      }

      return streaming ? <span key={index}>{words(piece)}</span> : piece;
    });
}

// Tiny, dependency-free renderer: fenced code, `inline code`, **bold**.
// Everything is rendered as React text nodes, never as raw HTML.
function MessageContent({ text, streaming }) {
  const parts = text.split("```");

  return (
    <>
      {parts.map((part, index) =>
        index % 2 === 1 ? (
          <CodeBlock code={part} key={index} />
        ) : (
          <InlineText text={part} streaming={streaming} key={index} />
        )
      )}
      {streaming && <span className="stream-cursor" aria-hidden="true" />}
    </>
  );
}

const plain = (text) => text.replace(/```\w*\n?|[`*]/g, "").replace(/\s+/g, " ").trim();

/** The message being answered: a short line that ends in a stop. */
export function Quote({ item, onOpen, children }) {
  return (
    <span className="quote">
      <button type="button" onClick={onOpen} disabled={!item}>
        <strong>{item ? (item.role === "user" ? "You" : "Sally") : "Earlier message"}</strong>
        <span>{item ? plain(item.content).slice(0, 160) : "It isn't in this chat any more."}</span>
      </button>
      {children}
    </span>
  );
}

/* ---------- where an answer came from ---------- */

function TraceDetails({ trace }) {
  const steps = (trace.phases || [])
    .map((phase) => `${phase.name} ${Math.round(phase.ms)} ms`)
    .join(" → ");

  return (
    <div className="trace">
      <dl>
        <div>
          <dt>Route</dt>
          <dd>
            {trace.route?.type}: {trace.route?.target}
            <small>{trace.route?.reason}</small>
          </dd>
        </div>
        <div>
          <dt>Timeline</dt>
          <dd>
            {steps || "Not recorded"} <small>{Math.round(trace.total_ms)} ms total</small>
          </dd>
        </div>
        <div>
          <dt>Model</dt>
          <dd>
            {trace.model_calls} call{trace.model_calls === 1 ? "" : "s"}
            {trace.narrated ? ", wording by the model, facts checked" : ""}
          </dd>
        </div>
        {(trace.notes || []).length > 0 && (
          <div>
            <dt>Notes</dt>
            <dd>{trace.notes.join(". ")}</dd>
          </div>
        )}
      </dl>
      {trace.event && (
        <>
          <p className="trace-label">What happened (the JSON the model was given)</p>
          <pre>{JSON.stringify(trace.event, null, 2)}</pre>
        </>
      )}
    </div>
  );
}

function sourceOf(item) {
  const [kind] = (item.route || "").split(" → ");
  const label = routeLabel(item.route);

  if (kind === "tool") return `${label}. The answer comes from that tool, not from the model's guess.`;
  if (kind === "memory") return "This comes from what Sally saved about you.";
  if (kind === "task") return "Sally's job list answered this.";
  if (kind === "handover") return "Sally wrote this from a fixed rule. There is no AI model in this app.";
  if (kind === "agent") return `${label}. The model wrote this, so check anything important.`;
  if (kind) return "The model on your PC wrote this from what it learned. It has no web sources, so check anything important.";
  return "Sally only keeps the source of an answer until you close the page, so she can't say where this older one came from.";
}

export function SourcesSheet({ item, onClose }) {
  const [last, setLast] = useState(item);
  if (item && item !== last) setLast(item);
  const shown = item || last;

  return (
    <Sheet open={Boolean(item)} onClose={onClose} title="Sources">
      {shown && (
        <>
          <p>{sourceOf(shown)}</p>
          {shown.elapsed_ms != null && (
            <p className="muted">It took {formatElapsed(shown.elapsed_ms)}.</p>
          )}
          {shown.trace && <TraceDetails trace={shown.trace} />}
        </>
      )}
    </Sheet>
  );
}

/* ---------- pressing and holding ---------- */

function useHold(onHold) {
  const timer = useRef(0);
  const from = useRef(null);
  const drop = () => window.clearTimeout(timer.current);

  useEffect(() => drop, []);

  return {
    onPointerDown: (event) => {
      if (event.pointerType === "mouse" || event.target.closest("button, a, pre, .job")) return;
      const el = event.currentTarget;
      from.current = { x: event.clientX, y: event.clientY };
      drop();
      timer.current = window.setTimeout(() => {
        navigator.vibrate?.(12);
        onHold(el);
      }, HOLD_MS);
    },
    onPointerMove: (event) => {
      if (!from.current) return;
      if (Math.hypot(event.clientX - from.current.x, event.clientY - from.current.y) > 10) drop();
    },
    onPointerUp: drop,
    onPointerCancel: drop,
    onContextMenu: (event) => {
      if (event.nativeEvent.pointerType === "touch") event.preventDefault();
    },
  };
}

/**
 * The message, lifted out of a blurred page: reactions above, what you can do
 * below, and its words free to select.
 */
export function LiftedMessage({ lifted, onClose, onReact, onReply, onSources, say }) {
  const ref = useRef(null);
  const bodyRef = useRef(null);
  const pressed = useRef(false);
  const [last, setLast] = useState(lifted);
  if (lifted && lifted !== last) setLast(lifted);
  const item = (lifted || last)?.item;

  useLayoutEffect(() => {
    const el = ref.current;
    if (!lifted) {
      if (el.open) el.close();
      return;
    }
    // The finger that held the message is still down. Its release is no tap.
    pressed.current = false;
    if (!el.open) el.showModal();
    bodyRef.current.scrollTop = 0;
    flyFrom(bodyRef.current, lifted.from);
  }, [lifted]);

  const does = (run) => () => {
    onClose();
    run(item);
  };
  const actions = item && [
    saved(item) && ["Reply", ReplyIcon, onReply],
    ["Copy", Copy, () => copy(item.content, say)],
    ["Share", Share2, () => share(item.content, say)],
    item.role !== "user" && ["Sources", Link2, onSources],
  ].filter(Boolean);

  return (
    <dialog
      ref={ref}
      className={item?.role === "user" ? "lift mine" : "lift"}
      aria-label="Message"
      onClose={onClose}
      onPointerDown={() => {
        pressed.current = true;
      }}
      onClick={(event) => {
        const outside = event.target === ref.current || event.target.matches(".lift-in");
        if (pressed.current && outside) onClose();
      }}
    >
      {item && (
        <div className="lift-in">
          {saved(item) && (
            <div className="reactions" role="group" aria-label="React">
              {REACTIONS.map(([mark, name], at) => (
                <button
                  key={mark}
                  style={{ "--at": at }}
                  aria-label={name}
                  aria-pressed={item.reaction === mark}
                  onClick={does(() => onReact(item, mark))}
                >
                  {mark}
                </button>
              ))}
            </div>
          )}
          <div className="lifted" ref={bodyRef}>
            <MessageContent text={item.content} />
          </div>
          <ul className="menu-list lift-menu">
            {actions.map(([label, Icon, run]) => (
              <li key={label}>
                <button onClick={does(run)}>
                  <Icon size={19} aria-hidden="true" /> <span>{label}</span>
                </button>
              </li>
            ))}
          </ul>
        </div>
      )}
    </dialog>
  );
}

/* ---------- one message ---------- */

export function Message({
  item, quoted, newest, lit, onLift, onReact, onAgain, onJump, onSources, tasks, jobs, say,
}) {
  const ref = useRef(null);
  const [copied, setCopied] = useState(false);
  const mine = item.role === "user";
  const lift = (el = ref.current) => onLift({ item, from: el.getBoundingClientRect() });
  const hold = useHold(lift);

  // A sent message flies up from the box you wrote it in.
  useLayoutEffect(() => {
    if (item.from) flyFrom(ref.current, item.from);
  }, []);

  const reaction = item.reaction && (
    <button
      className="reaction"
      key={item.reaction}
      onClick={() => onReact(item, item.reaction)}
      aria-label={`Take off your ${item.reaction}`}
    >
      {item.reaction}
    </button>
  );
  const more = !item.streaming && (
    <button className="quiet more" onClick={() => lift()} aria-label="More for this message">
      <Ellipsis size={17} />
    </button>
  );

  if (mine) {
    return (
      <div className="said-row" data-message={item.id}>
        {more}
        <div className={`said${item.from ? "" : item.fresh ? " fresh" : ""}${lit ? " lit" : ""}`} ref={ref} {...hold}>
          {item.reply_to != null && <Quote item={quoted} onOpen={() => onJump(item.reply_to)} />}
          <MessageContent text={item.content} />
          {reaction}
        </div>
      </div>
    );
  }

  const started = tasks
    .filter((task) => task.message_id != null && task.message_id === item.id)
    .reverse();
  const label = routeLabel(item.route);
  const button = (name, Icon, run, extra) => (
    <button className="quiet" onClick={run} aria-label={name} title={name} {...extra}>
      <Icon size={17} aria-hidden="true" />
    </button>
  );
  const onCopy = async () => {
    await copy(item.content, say);
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1400);
  };

  return (
    <div
      className={`reply${item.fresh ? " fresh" : ""}${newest ? " newest" : ""}`}
      data-message={item.id}
    >
      <div className={lit ? "text lit" : "text"} ref={ref} {...hold}>
        <MessageContent text={item.content} streaming={item.streaming} />
        {reaction}
      </div>

      {started.map((task) => (
        <TaskCard key={task.id} task={task} current={task.id === jobs.item} {...jobs} />
      ))}

      {item.route === "handover" && !item.streaming && !started.length && (
        <div className="actions">
          <button className="secondary" onClick={() => jobs.onHand(item)}>
            {jobs.mika ? "Give it to Mika" : "Connect Mika"}
          </button>
        </div>
      )}

      {!item.streaming && (
        <div className="meta">
          <div className="tools">
            {button(copied ? "Copied" : "Copy", copied ? Check : Copy, onCopy)}
            {button("Share", Share2, () => share(item.content, say))}
            {saved(item) && (
              <>
                {button("Good answer", ThumbsUp, () => onReact(item, "👍"), {
                  "aria-pressed": item.reaction === "👍",
                })}
                {button("Bad answer", ThumbsDown, () => onReact(item, "👎"), {
                  "aria-pressed": item.reaction === "👎",
                })}
              </>
            )}
            {onAgain && !started.length && button("Try again", RefreshCw, () => onAgain(item))}
            {more}
          </div>
          {label && (
            <button className="quiet" onClick={() => onSources(item)}>
              {label}
            </button>
          )}
          {item.stopped && <span>Stopped</span>}
          <time dateTime={item.created_at}>{clock(item.created_at)}</time>
        </div>
      )}
    </div>
  );
}
