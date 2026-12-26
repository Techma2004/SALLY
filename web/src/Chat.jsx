import { useEffect, useRef, useState } from "react";
import {
  ArrowDown, ArrowUp, Check, Copy, ListPlus, PanelLeft, Square, SquarePen,
} from "lucide-react";
import { TOUCH, clock } from "./lib.js";
import { TaskCard, TaskDetail, isActive } from "./Tasks.jsx";
import { Loading, Mark, Split } from "./ui.jsx";

const STARTERS = [
  "What time is it?",
  "How is my machine doing?",
  "What do you know about me?",
];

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

  return `${kind}: ${target}`;
}

function formatElapsed(ms) {
  if (ms == null) return "";
  return ms < 1000 ? `${Math.round(ms)} ms` : `${(ms / 1000).toFixed(1)} s`;
}

function CodeBlock({ code }) {
  const [copied, setCopied] = useState(false);

  const newline = code.indexOf("\n");
  const first = newline >= 0 ? code.slice(0, newline).trim() : "";
  const hasLanguage = newline >= 0 && /^[\w+#.-]{1,20}$/.test(first);
  const body = (hasLanguage ? code.slice(newline + 1) : code).replace(/\n$/, "");

  const copy = async () => {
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
        <button type="button" onClick={copy} aria-label="Copy code">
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

function InlineText({ text }) {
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

      return piece;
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
          <InlineText text={part} key={index} />
        )
      )}
      {streaming && <span className="stream-cursor" aria-hidden="true" />}
    </>
  );
}

/** A dot that travels along the line until the first word arrives. */
function Thinking() {
  const [seconds, setSeconds] = useState(0);

  useEffect(() => {
    const timer = window.setInterval(() => setSeconds((v) => v + 1), 1000);
    return () => window.clearInterval(timer);
  }, []);

  return (
    <div className="thinking" role="status">
      <span className="travel" aria-hidden="true">
        <i />
      </span>
      {seconds >= 3 ? `Thinking, ${seconds} s` : "Thinking"}
    </div>
  );
}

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
            {steps || "—"} <small>{Math.round(trace.total_ms)} ms total</small>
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

function Reply({ item, tasks, jobs, onError }) {
  const [open, setOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  const mine = tasks
    .filter((task) => task.message_id != null && task.message_id === (item.message_id ?? item.id))
    .reverse();

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(item.content);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1400);
    } catch {
      onError("Copying isn't available here.");
    }
  };

  const label = routeLabel(item.route);

  return (
    <div className={item.fresh ? "reply fresh" : "reply"}>
      <div className="text">
        <MessageContent text={item.content} streaming={item.streaming} />
      </div>

      {mine.map((task) => (
        <TaskCard key={task.id} task={task} current={task.id === jobs.item} {...jobs} />
      ))}

      {!item.streaming && (
        <div className="meta">
          <button className="quiet" onClick={copy} aria-label={copied ? "Copied" : "Copy"}>
            {copied ? <Check size={15} /> : <Copy size={15} />}
          </button>
          {item.trace && (
            <button className="quiet" onClick={() => setOpen(!open)} aria-expanded={open}>
              {open ? "Hide details" : "Details"}
            </button>
          )}
          {label && <span>{label}</span>}
          {item.stopped && <span>Stopped</span>}
          <time dateTime={item.created_at}>
            {clock(item.created_at)}
            {item.elapsed_ms != null && open && `, took ${formatElapsed(item.elapsed_ms)}`}
          </time>
        </div>
      )}
      {open && item.trace && <TraceDetails trace={item.trace} />}
    </div>
  );
}

function Welcome({ tasks, jobs, onSend, onNewTask, onHelp }) {
  const live = tasks.filter(isActive).slice(0, 3);

  return (
    <div className="welcome enter">
      <Mark size={60} />
      <h1>What should we get done?</h1>

      {live.length > 0 && (
        <section className="group">
          <h2>Under way</h2>
          {live.map((task) => (
            <TaskCard key={task.id} task={task} {...jobs} />
          ))}
        </section>
      )}

      <ul className="starters">
        <li>
          <button onClick={onNewTask}>
            <ListPlus size={18} aria-hidden="true" /> Start a job that runs by itself
          </button>
        </li>
        {STARTERS.map((prompt) => (
          <li key={prompt}>
            <button onClick={() => onSend(prompt)}>{prompt}</button>
          </li>
        ))}
      </ul>
      <button className="quiet" onClick={onHelp}>
        See everything Sally can do
      </button>
    </div>
  );
}

function Composer({ chat, commands, onNewTask, onError }) {
  const { message, setMessage, busy, send, stop, inputRef } = chat;
  const [index, setIndex] = useState(0);
  const [dismissed, setDismissed] = useState(false);
  const menuRef = useRef(null);

  // Grow with the text.
  useEffect(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${Math.min(el.scrollHeight, 160)}px`;
  }, [message]);

  const query = /^\/[a-z]*$/i.test(message) ? message.slice(1).toLowerCase() : null;
  const items =
    query === null ? [] : commands.filter((command) => command.name.startsWith(query));
  const open = items.length > 0 && !dismissed;
  const active = Math.min(index, Math.max(0, items.length - 1));

  useEffect(() => {
    menuRef.current?.children[active]?.scrollIntoView?.({ block: "nearest" });
  }, [active, open]);

  const run = (command) => {
    setMessage("");
    setIndex(0);
    command.run();
  };

  const onKeyDown = (event) => {
    if (open) {
      if (event.key === "ArrowDown" || event.key === "ArrowUp") {
        event.preventDefault();
        const step = event.key === "ArrowDown" ? 1 : -1;
        setIndex((active + step + items.length) % items.length);
        return;
      }
      if (event.key === "Enter" || event.key === "Tab") {
        event.preventDefault();
        run(items[active]);
        return;
      }
      if (event.key === "Escape") {
        event.preventDefault();
        setDismissed(true);
        return;
      }
    }

    if (event.key !== "Enter" || event.shiftKey) return;

    if (query !== null && items.length === 0) {
      event.preventDefault();
      onError(`There's no command "/${query}". Type / to see them all.`);
      return;
    }

    if (!TOUCH && !event.nativeEvent.isComposing) {
      event.preventDefault();
      send();
    }
  };

  return (
    <div className="dock">
      {open && (
        <ul className="slash enter" role="listbox" aria-label="Commands" ref={menuRef}>
          {items.map((command, at) => (
            <li key={command.name} role="option" aria-selected={at === active}>
              <button
                className={at === active ? "on" : ""}
                tabIndex={-1}
                onMouseDown={(event) => {
                  event.preventDefault();
                  run(command);
                }}
              >
                <strong>/{command.name}</strong>
                <span>{command.hint}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="composer">
        <button className="icon" onClick={onNewTask} aria-label="New task" title="New task">
          <ListPlus size={21} />
        </button>
        <textarea
          ref={inputRef}
          value={message}
          onChange={(event) => {
            setMessage(event.target.value);
            setIndex(0);
            setDismissed(false);
          }}
          onKeyDown={onKeyDown}
          placeholder={busy ? "Sally is replying" : "Message Sally"}
          rows={1}
          aria-label="Message Sally"
        />
        {busy ? (
          <button className="send stop" onClick={stop} aria-label="Stop generating" title="Stop">
            <Square size={14} fill="currentColor" />
          </button>
        ) : (
          <button
            className="send"
            onClick={() => send()}
            disabled={!message.trim()}
            aria-label="Send message"
            title="Send"
          >
            <ArrowUp size={20} />
          </button>
        )}
      </div>
      <p className="hint">Enter sends, Shift + Enter starts a new line, / shows commands</p>
    </div>
  );
}

export function ChatPage({
  chat, tasks, jobs, onClose, commands, onNewTask, onHistory, onHelp, onError,
}) {
  const scrollRef = useRef(null);
  const [atEnd, setAtEnd] = useState(true);
  const { messages, busy, loading, stickRef } = chat;

  const toEnd = (smooth) => {
    const el = scrollRef.current;
    if (!el) return;
    if (smooth) el.scrollTo?.({ top: el.scrollHeight, behavior: "smooth" });
    else el.scrollTop = el.scrollHeight;
  };

  // Stay with the newest message unless the reader scrolled up.
  useEffect(() => {
    if (stickRef.current) toEnd();
  }, [messages, busy, tasks]);

  const onScroll = () => {
    const el = scrollRef.current;
    const near = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
    stickRef.current = near;
    setAtEnd(near);
  };

  const waiting = busy && !messages.some((item) => item.streaming);
  const blank = messages.length === 0 && !busy;

  const list = (
    <div className="chat">
      <header className="chat-bar">
        <button className="icon narrow" onClick={onHistory} aria-label="Your chats">
          <PanelLeft size={21} />
        </button>
        <h2>{blank ? "" : chat.title}</h2>
        <button className="icon narrow" onClick={chat.startNew} aria-label="New chat">
          <SquarePen size={20} />
        </button>
      </header>

      <div className="scroller" ref={scrollRef} onScroll={onScroll}>
        {loading ? (
          <div className="column">
            <Loading rows={4} />
          </div>
        ) : blank ? (
          <Welcome
            tasks={tasks}
            jobs={jobs}
            onSend={chat.send}
            onNewTask={onNewTask}
            onHelp={onHelp}
          />
        ) : (
          <div className="column" role="log" aria-live="polite" aria-label="Conversation">
            {messages.map((item) =>
              item.role === "user" ? (
                <div className={item.fresh ? "said fresh" : "said"} key={item.key ?? item.id}>
                  <MessageContent text={item.content} />
                </div>
              ) : (
                <Reply
                  key={item.key ?? item.id}
                  item={item}
                  tasks={tasks}
                  jobs={jobs}
                  onError={onError}
                />
              )
            )}
            {waiting && <Thinking />}
          </div>
        )}
      </div>

      {!atEnd && !blank && (
        <button className="to-end" onClick={() => toEnd(true)} aria-label="Go to the newest message">
          <ArrowDown size={19} />
        </button>
      )}

      <Composer chat={chat} commands={commands} onNewTask={onNewTask} onError={onError} />
    </div>
  );

  return (
    <Split
      open={Boolean(jobs.item)}
      label="Job"
      list={list}
      detail={
        jobs.item && (
          <TaskDetail
            task={tasks.find((task) => task.id === jobs.item)}
            onClose={onClose}
            closeLabel="Back to the chat"
            {...jobs}
            onChat={null}
          />
        )
      }
    />
  );
}
