import { useEffect, useRef, useState } from "react";
import {
  ArrowDown, ArrowUp, Bookmark, Bot, CalendarCheck, ChevronDown, ChevronUp, EllipsisVertical, GraduationCap, Headphones,
  ImagePlus, Lightbulb, ListPlus, Mic, PenLine, Plus, Square, SquarePen, X,
} from "lucide-react";
import { TOUCH, api, nameOf } from "./lib.js";
import { LiftedMessage, Message, Quote, SourcesSheet } from "./Message.jsx";
import { moves, useSwipeReply } from "./motion.js";
import { PHONE } from "./phone.js";
import { EmojiSheet } from "./EmojiSheet.jsx";
import { TaskCard, TaskDetail, isActive } from "./Tasks.jsx";
import { Loading, Mark, Split, Top } from "./ui.jsx";
import { savePrompt } from "./saved.js";
import { CAN_HEAR, CAN_READ, after, listen, readsAnswers, useReadNew, useVoiceChat } from "./voice.js";

// In the app each one is a job that only looks something up, so it works without a model.
const STARTERS = PHONE
  ? [
      "/task Find the three biggest news stories today",
      "/task Search the web for the newest stable Debian version",
      "/task List the files in my Downloads folder",
    ]
  : ["What time is it?", "How is my machine doing?", "What do you know about me?"];

// With a model, a tap starts the sentence and you finish it.
const IDEAS = [
  [GraduationCap, "Teach me", "step by step", "Teach me step by step: "],
  [Lightbulb, "Quiz me", "and check my answers", "Quiz me, one question at a time, on "],
  [PenLine, "Help me write", "a message or a post", "Help me write "],
  [CalendarCheck, "Plan", "my day or a project", "Help me plan "],
];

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

const VOICE_SAYS = {
  listening: "Listening",
  waiting: "Sally is thinking",
  speaking: "Sally is speaking",
};

function VoiceBar({ voice }) {
  return (
    <div className="talking enter">
      <i aria-hidden="true" />
      <span role="status">{VOICE_SAYS[voice.phase]}</span>
      {voice.phase === "speaking" && (
        <button className="secondary small" onClick={voice.skip}>
          Skip
        </button>
      )}
      <button className="secondary small" onClick={voice.end}>
        End voice chat
      </button>
    </div>
  );
}

function Welcome({ tasks, jobs, onSend, onIdea, onNewTask, onPrompts, onHelp }) {
  const live = tasks.filter(isActive).slice(0, 3);

  return (
    <div className="welcome enter">
      <Mark size={60} />
      <h1>What should we get done?</h1>
      {jobs.model?.connected && (
        <p className="muted">
          You&rsquo;re talking with {jobs.model.name}, from {nameOf(jobs.model)}. Mika&rsquo;s results stay on this phone.
        </p>
      )}

      {live.length > 0 && (
        <section className="group">
          <h2>Under way</h2>
          {live.map((task) => (
            <TaskCard key={task.id} task={task} {...jobs} />
          ))}
        </section>
      )}

      {PHONE && jobs.model?.connected && (
        <ul className="ideas">
          {IDEAS.map(([Icon, title, about, start], at) => (
            <li key={title} style={{ "--at": at }}>
              <button onClick={() => onIdea(start)}>
                <Icon size={20} aria-hidden="true" />
                <strong>{title}</strong>
                <small>{about}</small>
              </button>
            </li>
          ))}
        </ul>
      )}
      {PHONE && jobs.model && !jobs.model.connected && (
        <button className="setup" onClick={jobs.onModel}>
          <Bot size={22} aria-hidden="true" />
          <span>
            <strong>Add a model to start chatting</strong>
            <small>Gemini, OpenAI, Groq and more</small>
          </span>
        </button>
      )}

      <ul className="starters">
        <li>
          <button onClick={onNewTask}>
            <ListPlus size={18} aria-hidden="true" /> Start a job that runs by itself
          </button>
        </li>
        <li>
          <button onClick={onPrompts}>
            <Bookmark size={18} aria-hidden="true" /> Saved prompts
          </button>
        </li>
        {!jobs.model?.connected && STARTERS.map((prompt) => (
          <li key={prompt}>
            <button onClick={() => onSend(prompt)}>{prompt.replace("/task ", "")}</button>
          </li>
        ))}
      </ul>
      <button className="quiet" onClick={onHelp}>
        See everything Sally can do
      </button>
    </div>
  );
}

function Composer({ chat, place, commands, onNewTask, onError, jobs, onEnd, above }) {
  const { message, write, replyTo, photo, setPhoto, messages, busy, send, stop, inputRef } = chat;
  const attach = () =>
    api("/attach/photo")
      .then(({ name }) => name && setPhoto(name))
      .catch((err) => onError(err.message));
  const [index, setIndex] = useState(0);
  const [dismissed, setDismissed] = useState(false);
  const [tall, setTall] = useState(false);
  const menuRef = useRef(null);
  const boxRef = useRef(null);
  const quoted = messages.find((item) => item.id === replyTo);

  // Grow with the text. Once it's more than a line the buttons move below it.
  useEffect(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = "auto";
    if (!message) setTall(false);
    else if (el.scrollHeight > 56) setTall(true);
    el.style.height = `${Math.min(el.scrollHeight, 200)}px`;
  }, [message, tall]);

  const query = /^\/[a-z]*$/i.test(message) ? message.slice(1).toLowerCase() : null;
  const items =
    query === null ? [] : commands.filter((command) => command.name.startsWith(query));
  const open = items.length > 0 && !dismissed;
  const active = Math.min(index, Math.max(0, items.length - 1));

  useEffect(() => {
    menuRef.current?.children[active]?.scrollIntoView?.({ block: "nearest" });
  }, [active, open]);

  const run = (command) => {
    write("");
    setIndex(0);
    command.run();
  };
  const submit = () => send(message, { from: boxRef.current.getBoundingClientRect() });
  const hear = () =>
    listen()
      .then((words) => words && write(after(message, words)))
      .catch((err) => onError(err.message));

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

    if (event.key === "Escape" && quoted) {
      write(message, null);
      return;
    }
    if (event.key !== "Enter" || event.shiftKey) return;

    if (query !== null && items.length === 0) {
      event.preventDefault();
      onError(`There's no command "/${query}". Type / to see them all.`);
      return;
    }

    if (!TOUCH && !event.nativeEvent.isComposing) {
      event.preventDefault();
      submit();
    }
  };

  return (
    <div className="dock">
      {above}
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
      <div className={tall ? "composer tall" : "composer"} ref={boxRef}>
        {quoted && (
          <div className="answering" key={quoted.id}>
            <Quote item={quoted} onOpen={() => inputRef.current?.focus()}>
              <button
                type="button"
                className="icon"
                onClick={() => write(message, null)}
                aria-label="Don't reply to this message"
              >
                <X size={18} />
              </button>
            </Quote>
          </div>
        )}
        {photo && (
          <div className="attached">
            <img src={`attach/${photo}`} alt="The photo that goes with your message" />
            <button type="button" className="icon" onClick={() => setPhoto(null)} aria-label="Remove the photo">
              <X size={18} />
            </button>
          </div>
        )}
        <textarea
          ref={inputRef}
          value={message}
          onChange={(event) => {
            write(event.target.value);
            setIndex(0);
            setDismissed(false);
          }}
          onKeyDown={onKeyDown}
          placeholder={busy ? "Sally is replying" : place ? `Message Sally in ${place}` : "Message Sally"}
          rows={1}
          aria-label="Message Sally"
        />
        {PHONE && (
          <button className="icon photo" onClick={attach} aria-label="Add a photo" title="Add a photo">
            <ImagePlus size={21} />
          </button>
        )}
        <button className="icon add" onClick={onNewTask} aria-label="New task" title="New task">
          <Plus size={22} />
        </button>
        {jobs.model?.connected && jobs.onSwitch && (tall || !message) && (
          <button
            className="answers"
            onClick={(event) => jobs.onSwitch(event.currentTarget.getBoundingClientRect())}
            aria-haspopup="dialog"
            aria-label={`${nameOf(jobs.model)} answers. Change it`}
          >
            <span>{nameOf(jobs.model)}</span>
            <ChevronDown size={15} aria-hidden="true" />
          </button>
        )}
        {busy ? (
          <button className="send stop" onClick={stop} aria-label="Stop generating" title="Stop">
            <Square size={14} fill="currentColor" />
          </button>
        ) : onEnd && !message.trim() && !photo ? (
          // It has a place of its own, so it never covers what you read.
          <button className="send down" onClick={onEnd} aria-label="Go to the newest message" title="Newest message">
            <ArrowDown size={20} />
          </button>
        ) : CAN_HEAR && !message.trim() && !photo ? (
          <button className="send" onClick={hear} aria-label="Speak to Sally" title="Speak">
            <Mic size={20} />
          </button>
        ) : (
          <button
            className="send"
            onClick={submit}
            disabled={!message.trim() && !photo}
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

/* ---------- find in chat ---------- */

/** Every place the words appear, as ranges over the text on the page. */
function lookFor(root, query) {
  const wanted = query.trim().toLowerCase();
  if (!root || !wanted) return [];

  const found = [];
  const walk = document.createTreeWalker(root, 4 /* text */);
  while (walk.nextNode()) {
    const node = walk.currentNode;
    if (node.parentElement.closest("button, time")) continue;
    const text = node.data.toLowerCase();
    for (let at = text.indexOf(wanted); at >= 0; at = text.indexOf(wanted, at + wanted.length)) {
      const range = document.createRange();
      range.setStart(node, at);
      range.setEnd(node, at + wanted.length);
      found.push(range);
    }
  }
  return found;
}

function FindBar({ root, messages, onClose }) {
  const [query, setQuery] = useState("");
  const [found, setFound] = useState([]);
  const [at, setAt] = useState(0);

  useEffect(() => {
    const next = lookFor(root.current, query);
    setFound(next);
    setAt(Math.max(0, next.length - 1));
  }, [query, messages]);

  // The browser paints the ranges itself, so the messages stay as they are.
  useEffect(() => {
    if (!globalThis.CSS?.highlights || !globalThis.Highlight) return undefined;
    CSS.highlights.set("found", new Highlight(...found));
    CSS.highlights.set("found-here", new Highlight(...found.slice(at, at + 1)));
    return () => {
      CSS.highlights.delete("found");
      CSS.highlights.delete("found-here");
    };
  }, [found, at]);

  useEffect(() => {
    found[at]?.startContainer.parentElement?.scrollIntoView?.({
      block: "center",
      behavior: moves() ? "smooth" : "auto",
    });
  }, [found, at]);

  const step = (by) => found.length && setAt((at + by + found.length) % found.length);

  return (
    <div className="find enter" role="search">
      <input
        autoFocus
        type="search"
        value={query}
        onChange={(event) => setQuery(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === "Enter") step(event.shiftKey ? 1 : -1);
          if (event.key === "Escape") onClose();
        }}
        placeholder="Find in this chat"
        aria-label="Find in this chat"
      />
      <span className="find-count" role="status">
        {query.trim() && (found.length ? `${at + 1} of ${found.length}` : "Nothing")}
      </span>
      <button className="icon" onClick={() => step(-1)} disabled={found.length < 2} aria-label="Earlier match">
        <ChevronUp size={20} />
      </button>
      <button className="icon" onClick={() => step(1)} disabled={found.length < 2} aria-label="Later match">
        <ChevronDown size={20} />
      </button>
      <button className="icon" onClick={onClose} aria-label="Stop finding">
        <X size={20} />
      </button>
    </div>
  );
}

/* ---------- the screen ---------- */

const MOST_DRAWN = 50;

export function ChatPage({
  chat, tasks, jobs, onClose, commands, onNew, onNewTask, onPrompts, onHelp, onMenu, onTitle, finding,
  onStopFinding, onError, say,
}) {
  const scrollRef = useRef(null);
  const logRef = useRef(null);
  const topRef = useRef(0);
  const handRef = useRef(0);
  const [all, setAll] = useState(null);
  const [atEnd, setAtEnd] = useState(true);
  const [lifted, setLifted] = useState(null);
  const [sources, setSources] = useState(null);
  const [marking, setMarking] = useState(null);
  const [lit, setLit] = useState(null);
  const { messages, busy, loading, stickRef } = chat;
  const voice = useVoiceChat(chat, onError);
  // In a voice chat the answers are read already.
  useReadNew(chat, !voice.phase && readsAnswers());

  const place = chat.channels.find((item) => item.id === chat.channel);
  const asking = tasks.filter((task) => task.state === "asking");
  const named = chat.channels.length > 1 ? place?.name : "";

  const toEnd = (smooth) => {
    const el = scrollRef.current;
    if (!el) return;
    if (smooth && moves()) el.scrollTo?.({ top: el.scrollHeight, behavior: "smooth" });
    else el.scrollTop = el.scrollHeight;
  };

  // Stay with the newest message unless the reader scrolled up.
  useEffect(() => {
    if (stickRef.current) toEnd();
  }, [messages, busy, tasks, chat.replyTo]);

  useEffect(() => {
    if (lit == null) return undefined;
    const timer = window.setTimeout(() => setLit(null), 1700);
    return () => window.clearTimeout(timer);
  }, [lit]);

  // A job card that grows, or the keyboard, moves the end without a scroll.
  useEffect(() => {
    if (!window.ResizeObserver || !scrollRef.current) return undefined;
    const watch = new ResizeObserver(() => stickRef.current && toEnd());
    watch.observe(scrollRef.current);
    if (logRef.current) watch.observe(logRef.current);
    return () => watch.disconnect();
  }, [chat.turn, messages.length === 0]);

  const touched = () => {
    handRef.current = Date.now();
  };
  const onScroll = () => {
    const el = scrollRef.current;
    const near = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
    // Only the reader's own move up counts. The page also moves when a card
    // grows, or when the first screen makes way for the chat.
    const byHand = Date.now() - handRef.current < 1500;
    if (near) stickRef.current = true;
    else if (byHand && el.scrollTop < topRef.current - 2) stickRef.current = false;
    topRef.current = el.scrollTop;
    setAtEnd(near || stickRef.current);
  };

  const jump = (id) => {
    const el = logRef.current?.querySelector(`[data-message="${id}"]`);
    if (!el) {
      // It's among the earlier ones, so draw those first.
      if (messages.length > shown.length && byId.has(id)) {
        setAll(chat.id);
        window.setTimeout(() => logRef.current?.querySelector(`[data-message="${id}"]`)?.scrollIntoView?.({ block: "center" }), 80);
        setLit(id);
      }
      return;
    }
    stickRef.current = false;
    el.scrollIntoView?.({ block: "center", behavior: moves() ? "smooth" : "auto" });
    setLit(id);
  };

  const reply = (item) => {
    chat.write(chat.message, item.id);
    window.setTimeout(() => chat.inputRef.current?.focus(), 60);
  };

  useSwipeReply(logRef, (id) => {
    const item = messages.find((one) => one.id === id);
    if (item) reply(item);
  }, `${chat.turn}${messages.length === 0}${loading}`);

  const edit = (item) => {
    chat.write(after(chat.message, item.content));
    window.setTimeout(() => chat.inputRef.current?.focus(), 60);
  };

  const waiting = busy && !messages.some((item) => item.streaming);
  const blank = messages.length === 0 && !busy;
  const newest = messages.at(-1);
  const byId = new Map(messages.map((item) => [item.id, item]));
  // A long chat draws only its end at first, which opens and types much faster.
  const shown = finding || all === chat.id || messages.length <= MOST_DRAWN + 10 ? messages : messages.slice(-MOST_DRAWN);

  const list = (
    <div className="chat">
      <div
        className="scroller"
        ref={scrollRef}
        onScroll={onScroll}
        onWheel={touched}
        onTouchMove={touched}
        onPointerDown={touched}
        onKeyDown={touched}
      >
        {finding ? (
          <FindBar root={logRef} messages={messages} onClose={onStopFinding} />
        ) : (
          <Top
            plain
            title={blank ? "New chat" : chat.title || "New chat"}
            sub={
              asking.length
                ? `${asking.length} ${asking.length === 1 ? "needs" : "need"} you`
                : named
            }
            alert={asking.length > 0}
            onTitle={() => onTitle(asking)}
          >
            {CAN_HEAR && CAN_READ && (
              <button className="icon" onClick={voice.start} disabled={busy || Boolean(voice.phase)} aria-label="Voice chat" title="Voice chat">
                <Headphones size={20} />
              </button>
            )}
            <button className="icon" onClick={onNew} aria-label="New chat" title="New chat">
              <SquarePen size={20} />
            </button>
            {chat.id && (
              <button className="icon" onClick={onMenu} aria-label="Chat menu" aria-haspopup="dialog">
                <EllipsisVertical size={20} />
              </button>
            )}
          </Top>
        )}

        {loading ? (
          <div className="column">
            <Loading rows={4} />
          </div>
        ) : blank ? (
          <Welcome
            tasks={tasks}
            jobs={jobs}
            onSend={chat.send}
            onIdea={(start) => {
              chat.write(start);
              window.setTimeout(() => {
                const box = chat.inputRef.current;
                box?.focus();
                box?.setSelectionRange(start.length, start.length);
              }, 60);
            }}
            onNewTask={onNewTask}
            onPrompts={onPrompts}
            onHelp={onHelp}
          />
        ) : (
          <div
            className="column opened"
            key={chat.turn}
            ref={logRef}
            role="log"
            aria-live="polite"
            aria-label="Conversation"
          >
            {messages.length > shown.length && (
              <button className="quiet earlier" onClick={() => setAll(chat.id)}>
                Show {messages.length - shown.length} earlier messages
              </button>
            )}
            {shown.map((item) => (
              <Message
                key={item.key ?? item.id}
                item={item}
                quoted={byId.get(item.reply_to)}
                newest={item === newest}
                lit={lit === item.id}
                tasks={tasks}
                jobs={jobs}
                say={say}
                onLift={setLifted}
                onReact={chat.react}
                onJump={jump}
                onSources={setSources}
                onFollow={busy ? null : chat.send}
                // A job's message would start its jobs a second time.
                onAgain={
                  item === newest && !busy && typeof item.id === "number" &&
                  !/^\s*\/tasks?\b/i.test(messages.at(-2)?.content || "")
                    ? chat.tryAgain
                    : null
                }
              />
            ))}
            {waiting && <Thinking />}
          </div>
        )}
      </div>

      <Composer
        chat={chat}
        place={named && chat.channel !== "main" ? named : ""}
        commands={commands}
        onNewTask={onNewTask}
        onError={onError}
        jobs={jobs}
        onEnd={!atEnd && !blank && (() => toEnd(true))}
        above={voice.phase && <VoiceBar voice={voice} />}
      />

      <LiftedMessage
        lifted={lifted}
        onClose={() => setLifted(null)}
        onReact={chat.react}
        onMore={setMarking}
        onReply={reply}
        onEdit={edit}
        onSave={(item) => say(savePrompt(item.content))}
        onSources={setSources}
        say={say}
      />
      <EmojiSheet item={marking} onClose={() => setMarking(null)} onReact={chat.react} />
      <SourcesSheet item={sources} onClose={() => setSources(null)} />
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
