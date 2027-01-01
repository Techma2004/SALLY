import { useEffect, useState } from "react";
import {
  Ellipsis, ListChecks, MessageSquare, NotebookText, Pin,
  Plus, Settings2, SquarePen, Waypoints,
} from "lucide-react";
import { MAIN } from "./useChat.js";
import { api, when } from "./lib.js";
import { HERE, PHONE } from "./phone.js";
import { Mark } from "./ui.jsx";

const SCREENS = [
  ["chat", "Chat", MessageSquare],
  ["tasks", "Tasks", ListChecks],
  ["brain", "Brain", NotebookText],
];

/** What waits for you on a screen, in words, or "". */
const waits = (key, { asking, inbox }) =>
  key === "tasks" && asking
    ? `${asking} ${asking === 1 ? "needs" : "need"} you`
    : key === "brain" && inbox
      ? `${inbox} to accept`
      : "";

function Dot({ label }) {
  return label ? <i className="dot" role="img" aria-label={label} title={label} /> : null;
}

/** The phone's floating bar: three screens in one group, and the workers. */
export function Bar({ view, go, needs }) {
  const at = SCREENS.findIndex(([key]) => key === view);

  return (
    <nav className="bar" aria-label="Screens">
      <div className="bar-tabs">
        <span
          className={at < 0 ? "pill gone" : "pill"}
          style={{ transform: `translateX(${Math.max(0, at) * 100}%)` }}
          aria-hidden="true"
        />
        {SCREENS.map(([key, label, Icon]) => (
          <button key={key} aria-current={view === key ? "page" : undefined} onClick={() => go(key)}>
            <span className="nav-icon">
              <Icon size={21} aria-hidden="true" />
              <Dot label={waits(key, needs)} />
            </span>
            {label}
          </button>
        ))}
      </div>
      <button
        className="bar-round"
        aria-current={view === "workers" ? "page" : undefined}
        onClick={() => go("workers")}
        aria-label="Workers"
      >
        <Waypoints size={22} aria-hidden="true" />
      </button>
    </nav>
  );
}

/**
 * The side: channels as a line with branches, the chats of the open one, and
 * the settings. A drawer on a phone, always there on a laptop.
 */
export function Side({
  chat, view, go, needs, state, online, tasks, onChannel, onNewChannel, onChannelMenu,
  onOpen, onNew, onChatMenu, onSettings, fresh, hidden,
}) {
  const inChannel = chat.chats.filter((entry) => (entry.channel || MAIN) === chat.channel);
  const listed = [
    ...inChannel.filter((entry) => entry.pinned),
    ...inChannel.filter((entry) => !entry.pinned),
  ];
  // On the phone, chats can be searched by their title or anything said in them.
  const [query, setQuery] = useState("");
  const [found, setFound] = useState(null);
  useEffect(() => {
    if (!query.trim()) return setFound(null);
    let late = false;
    api(`/conversations?q=${encodeURIComponent(query)}`).then(
      (data) => late || setFound(data.conversations),
      () => late || setFound([]),
    );
    return () => (late = true);
  }, [query, chat.chats]);
  const shown = found ?? listed;
  const here = chat.channels.find((item) => item.id === chat.channel);
  const at = (event) => event.currentTarget.getBoundingClientRect();

  return (
    <aside className="side" inert={hidden ? "" : undefined} aria-label="Channels and chats">
      <div className="brand">
        <Mark />
        <strong>Sally</strong>
        <span className="presence" data-on={online ?? undefined}>
          {state}
        </span>
      </div>

      <nav className="nav" aria-label="Screens">
        {[...SCREENS, ["workers", "Workers", Waypoints]].map(([key, label, Icon]) => (
          <button key={key} aria-current={view === key ? "page" : undefined} onClick={() => go(key)}>
            <Icon size={20} aria-hidden="true" /> {label}
            <Dot label={waits(key, needs)} />
          </button>
        ))}
      </nav>

      <div className="side-scroll">
        <section>
          <h2>Channels</h2>
          <ul className="channels">
            {chat.channels.map((item) => {
              const asks = tasks.filter(
                (task) => task.state === "asking" && (task.channel || MAIN) === item.id
              ).length;
              const open = item.id === chat.channel;

              return (
                <li key={item.id} className={item.id === MAIN ? "root" : ""}>
                  <div className={open ? "row current" : "row"}>
                    <button
                      className="row-open"
                      aria-current={open ? "true" : undefined}
                      onClick={() => onChannel(item)}
                    >
                      <span>{item.name}</span>
                      {item.draft && <small className="unsent">Unsent draft</small>}
                      <Dot label={asks ? `${asks} ${asks === 1 ? "needs" : "need"} you` : ""} />
                    </button>
                    {item.id !== MAIN && (
                      <button
                        className="icon"
                        onClick={(event) => onChannelMenu(item, at(event))}
                        aria-label={`Menu for ${item.name}`}
                      >
                        <Ellipsis size={18} />
                      </button>
                    )}
                  </div>
                </li>
              );
            })}
            <li>
              <button className="row-new" onClick={onNewChannel}>
                <Plus size={17} aria-hidden="true" /> New channel
              </button>
            </li>
          </ul>
        </section>

        <section>
          <header>
            <h2>{found ? "Chats found" : `Chats in ${here?.name || "Main"}`}</h2>
            <button className="icon" onClick={onNew} aria-label="New chat" title="New chat">
              <SquarePen size={18} />
            </button>
          </header>
          {PHONE && chat.chats.length > 0 && (
            <input
              type="search"
              className="find"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="Search all chats"
              aria-label="Search all chats"
            />
          )}
          {shown.length === 0 && (
            <p className="muted">{found ? "No chat has those words." : `Nothing here yet. Your chats stay on your own ${HERE}.`}</p>
          )}
          <ul className="chats">
            {shown.map((entry) => (
              <li key={entry.id}>
                <div className={entry.id === chat.id ? "row current" : "row"}>
                  <button
                    className="row-open"
                    aria-current={entry.id === chat.id ? "true" : undefined}
                    onClick={() => onOpen(entry.id)}
                  >
                    {entry.pinned && <Pin size={14} aria-label="Pinned" />}
                    <span>{entry.title}</span>
                    <small>{when(entry.updated_at)}</small>
                  </button>
                  <button
                    className="icon"
                    onClick={(event) => onChatMenu(entry, at(event))}
                    aria-label={`Menu for ${entry.title}`}
                  >
                    <Ellipsis size={18} />
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </section>
      </div>

      <button className="side-foot" onClick={onSettings}>
        <Settings2 size={20} aria-hidden="true" /> Settings
        {fresh && <span className="chip">New</span>}
      </button>
    </aside>
  );
}
