import { useEffect, useMemo, useRef, useState } from "react";
import {
  Brain, CircleHelp, Ellipsis, Gauge, ListChecks, MessageSquare, NotebookText, Plus,
  Settings2, Trash2, Waypoints, Wrench, X,
} from "lucide-react";
import { BrainPage } from "./Brain.jsx";
import { ChatPage } from "./Chat.jsx";
import { HelpPage, MemoryPage, SystemPage, ToolsPage } from "./Pages.jsx";
import { SettingsPage } from "./Settings.jsx";
import { NewTaskSheet, TasksPage, activeCount, useTasks } from "./Tasks.jsx";
import { WorkersPage } from "./Workers.jsx";
import { OFFLINE, TOUCH, api, getUserId, isWide, post, readEvents, when } from "./lib.js";
import { Mark, Sheet, useConfirm } from "./ui.jsx";
import { usePlace } from "./usePlace.js";
import "./styles/base.css";
import "./styles/shell.css";
import "./styles/chat.css";
import "./styles/tasks.css";
import "./styles/pages.css";

const CLEANUP_KEY = "sally-legacy-cache-cleaned-v1";
const THEME_KEY = "sally-theme";
const REFRESH_MS = 30000;

const MAIN = [
  ["chat", "Chat", MessageSquare],
  ["tasks", "Tasks", ListChecks],
  ["workers", "Workers", Waypoints],
  ["brain", "Brain", NotebookText],
];
const MORE = [
  ["memory", "Memory", Brain],
  ["tools", "Tools", Wrench],
  ["system", "System", Gauge],
  ["settings", "Settings", Settings2],
  ["help", "Help", CircleHelp],
];

/** "light", "dark", or "auto" to follow the device. */
function useTheme() {
  const [theme, setTheme] = useState(() => localStorage.getItem(THEME_KEY) || "auto");

  useEffect(() => {
    const device = window.matchMedia?.("(prefers-color-scheme: dark)");
    const apply = () => {
      const dark = theme === "dark" || (theme === "auto" && device?.matches);
      document.documentElement.dataset.theme = dark ? "dark" : "light";
      document
        .querySelector('meta[name="theme-color"]')
        ?.setAttribute("content", dark ? "#161827" : "#f7f7fa");
    };

    localStorage.setItem(THEME_KEY, theme);
    apply();
    device?.addEventListener?.("change", apply);
    return () => device?.removeEventListener?.("change", apply);
  }, [theme]);

  return [theme, setTheme];
}

/** One-time cleanup of the old service worker and caches (no forced reload). */
function useOldCacheCleanup() {
  useEffect(() => {
    if (localStorage.getItem(CLEANUP_KEY) === "1") return;

    (async () => {
      try {
        if ("serviceWorker" in navigator) {
          const registrations = await navigator.serviceWorker.getRegistrations();
          await Promise.all(registrations.map((entry) => entry.unregister()));
        }

        if ("caches" in window) {
          const names = await window.caches.keys();
          await Promise.all(names.map((name) => window.caches.delete(name)));
        }
      } catch {
        // Best effort only.
      }

      localStorage.setItem(CLEANUP_KEY, "1");
    })();
  }, []);
}

/** Everything the chat needs to remember while you look at other screens. */
function useChat({ userId, onError, onJobs }) {
  const [id, setId] = useState(null);
  const [title, setTitle] = useState("");
  const [chats, setChats] = useState([]);
  const [messages, setMessages] = useState([]);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(false);
  const stickRef = useRef(true);
  const inputRef = useRef(null);
  const abortRef = useRef(null);

  const owner = `user_id=${encodeURIComponent(userId)}`;

  const refresh = async () => {
    const data = await api(`/conversations?${owner}`);
    const next = data.conversations || [];
    setChats(next);
    return next;
  };

  const open = async (chatId) => {
    setLoading(true);
    try {
      const data = await api(`/conversations/${encodeURIComponent(chatId)}?${owner}`);
      stickRef.current = true;
      setId(data.conversation.id);
      setTitle(data.conversation.title);
      setMessages(data.messages || []);
    } finally {
      setLoading(false);
    }
  };

  const clear = () => {
    abortRef.current?.abort();
    stickRef.current = true;
    setId(null);
    setTitle("");
    setMessages([]);
    setMessage("");
  };

  const remove = async (chatId) => {
    await api(`/conversations/${encodeURIComponent(chatId)}?${owner}`, { method: "DELETE" });
    if (chatId === id) clear();
    await refresh();
  };

  const send = async (prefilled) => {
    const text = (prefilled ?? message).trim();
    if (!text || busy) return;

    const controller = new AbortController();
    abortRef.current = controller;

    const stamp = Date.now();
    const userItem = {
      id: `local-${stamp}`,
      role: "user",
      content: text,
      created_at: new Date().toISOString(),
      fresh: true,
    };
    const replyId = `reply-${stamp}`;
    let accepted = false;
    let activeId = id;

    const patchReply = (patch) =>
      setMessages((current) =>
        current.map((item) => (item.id === replyId ? { ...item, ...patch } : item))
      );

    stickRef.current = true;
    setMessages((current) => [...current, userItem]);
    setMessage("");
    setBusy(true);
    onError("");

    try {
      const response = await fetch("/chat/stream", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          message: text,
          user_id: userId,
          source: "web",
          conversation_id: id,
        }),
        signal: controller.signal,
      }).catch((err) => {
        if (err.name === "AbortError") throw err;
        throw new Error(OFFLINE);
      });

      if (!response.ok) {
        let detail = "";
        try {
          detail = (await response.json()).detail;
        } catch {
          // Non-JSON error body.
        }
        throw new Error(detail || "Sally could not process the request.");
      }

      await readEvents(response, (event) => {
        if (event.type === "start") {
          accepted = true;
          activeId = event.conversation_id;
          setId(event.conversation_id);
          setMessages((current) => [
            ...current,
            {
              id: replyId,
              // The id changes when the answer is saved. The key doesn't, so
              // the message stays in place instead of arriving twice.
              key: replyId,
              role: "assistant",
              content: "",
              created_at: new Date().toISOString(),
              streaming: true,
              fresh: true,
              route: event.route,
            },
          ]);
        } else if (event.type === "token") {
          setMessages((current) =>
            current.map((item) =>
              item.id === replyId
                ? { ...item, content: item.content + event.text }
                : item
            )
          );
        } else if (event.type === "done") {
          if (!event.answer) {
            setMessages((current) => current.filter((item) => item.id !== replyId));
            onError(event.error || "Sally returned an empty answer.");
          } else {
            patchReply({
              id: `assistant-${event.task_id}-${stamp}`,
              message_id: event.message_id,
              content: event.answer,
              streaming: false,
              agent_name: event.agent_name,
              route: event.route,
              elapsed_ms: event.elapsed_ms,
              trace: event.trace,
            });
            if (event.route === "task") onJobs(event.message_id);
          }
        } else if (event.type === "error") {
          throw new Error(event.detail);
        }
      });
    } catch (err) {
      if (err.name === "AbortError") {
        patchReply({ streaming: false, stopped: true });
      } else {
        onError(err.message);

        setMessages((current) =>
          current.filter(
            (item) =>
              !(item.id === replyId && !item.content) &&
              !(item.id === userItem.id && !accepted)
          )
        );

        patchReply({ streaming: false });

        if (!accepted) setMessage(text);
      }
    } finally {
      abortRef.current = null;
      setBusy(false);
      // On a phone this would open the keyboard over the answer.
      if (!TOUCH) inputRef.current?.focus();

      refresh()
        .then((list) => {
          const match = list.find((item) => item.id === activeId);
          if (match) setTitle(match.title);
        })
        .catch(() => {});
    }
  };

  return {
    id, title, chats, messages, message, setMessage, busy, loading, stickRef, inputRef,
    refresh, open, clear, remove, send, stop: () => abortRef.current?.abort(),
  };
}

function ChatList({ chat, onOpen, onDelete }) {
  if (chat.chats.length === 0) {
    return <p className="muted">Your chats are kept here, on your own PC.</p>;
  }

  return (
    <ul className="chat-list">
      {chat.chats.map((entry) => (
        <li key={entry.id}>
          <button
            className={entry.id === chat.id ? "current" : ""}
            aria-current={entry.id === chat.id ? "true" : undefined}
            onClick={() => onOpen(entry.id)}
          >
            <span>{entry.title}</span>
            <small>{when(entry.updated_at)}</small>
          </button>
          <button className="icon" onClick={() => onDelete(entry)} aria-label={`Delete ${entry.title}`}>
            <Trash2 size={16} />
          </button>
        </li>
      ))}
    </ul>
  );
}

function Nav({ view, go, active, onMore, moreOpen }) {
  const inMore = MORE.some(([key]) => key === view);

  return (
    <nav className="nav" aria-label="Screens">
      {MAIN.map(([key, label, Icon]) => (
        <button
          key={key}
          aria-current={view === key ? "page" : undefined}
          onClick={() => go(key)}
        >
          <span className="nav-icon">
            <Icon size={21} aria-hidden="true" />
            {key === "tasks" && active > 0 && (
              <span className="count" key={active} aria-label={`${active} under way`}>
                {active}
              </span>
            )}
          </span>
          {label}
        </button>
      ))}
      <button
        aria-current={inMore ? "page" : undefined}
        aria-haspopup="dialog"
        aria-expanded={moreOpen}
        onClick={onMore}
      >
        <span className="nav-icon">
          <Ellipsis size={21} aria-hidden="true" />
        </span>
        More
      </button>
    </nav>
  );
}

function App() {
  const userId = useMemo(getUserId, []);
  const tasks = useTasks(userId);
  const { view, item, go, close, move } = usePlace();
  const [theme, setTheme] = useTheme();
  const [ask, confirmDialog] = useConfirm();
  const [sheet, setSheet] = useState("");
  const [error, setError] = useState("");
  const [online, setOnline] = useState(null);
  const [health, setHealth] = useState(null);
  const [stats, setStats] = useState(null);
  const [startedBy, setStartedBy] = useState(null);

  const chat = useChat({ userId, onError: setError, onJobs: setStartedBy });
  useOldCacheCleanup();

  const fail = (err) => setError(err.message);
  const closeSheet = () => setSheet("");

  const refreshStatus = () =>
    Promise.all([api("/health"), api("/system/stats")])
      .then(([nextHealth, nextStats]) => {
        setHealth(nextHealth);
        setStats(nextStats);
        setOnline(true);
      })
      .catch((err) => {
        setOnline(false);
        throw err;
      });

  // First load, then look again only while the tab is visible.
  useEffect(() => {
    let cancelled = false;

    refreshStatus().catch(() => {});
    chat
      .refresh()
      .then((list) => !cancelled && list[0] && chat.open(list[0].id))
      .catch((err) => !cancelled && err.message !== OFFLINE && fail(err));

    const poll = () => {
      if (!document.hidden) refreshStatus().catch(() => {});
    };
    const timer = window.setInterval(poll, REFRESH_MS);
    document.addEventListener("visibilitychange", poll);

    return () => {
      cancelled = true;
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", poll);
    };
  }, []);

  // A job started in the chat opens beside it, where there is room.
  useEffect(() => {
    if (startedBy == null) return;
    const mine = (tasks || []).filter((task) => task.message_id === startedBy);
    if (!mine.length) return;
    setStartedBy(null);
    if (view === "chat" && isWide()) go("chat", mine.at(-1).id);
  }, [tasks, startedBy]);

  const tryAgain = () => {
    setError("");
    refreshStatus()
      .then(chat.refresh)
      .catch(() => {});
  };

  const startNew = () => {
    chat.clear();
    setError("");
    closeSheet();
    go("chat");
    if (!TOUCH) window.setTimeout(() => chat.inputRef.current?.focus(), 0);
  };

  const openChat = (id) => {
    if (chat.busy) return;
    closeSheet();
    go("chat");
    if (id !== chat.id) chat.open(id).catch(fail);
  };

  const deleteChat = async (entry) => {
    if (chat.busy) return;
    const yes = await ask({
      title: "Delete this chat?",
      text: `"${entry.title}" goes for good. Its jobs stay in Tasks.`,
      action: "Delete it",
    });
    if (yes) chat.remove(entry.id).catch(fail);
  };

  const newTask = () => setSheet("task");
  const jobs = {
    onStop: (task) =>
      api(
        `/tasks/${encodeURIComponent(task.id)}/stop?user_id=${encodeURIComponent(userId)}`,
        { method: "POST" }
      ).catch(fail),
    onDecide: (task, allow) =>
      post(`/tasks/${encodeURIComponent(task.id)}/decide`, { allow, user_id: userId }).catch(fail),
    onAgain: (task) =>
      post("/tasks", { goal: task.goal, user_id: userId, worker: task.worker })
        .then((next) => go("tasks", next.id))
        .catch(fail),
    onChat: (task) => openChat(task.conversation_id),
  };

  const commands = [
    { name: "help", hint: "What Sally can do and how to ask", run: () => go("help") },
    { name: "task", hint: "Start work in the background", run: newTask },
    { name: "tasks", hint: "See every job", run: () => go("tasks") },
    { name: "workers", hint: "See who does the jobs", run: () => go("workers") },
    { name: "brain", hint: "Open the notes your agents share", run: () => go("brain") },
    { name: "new", hint: "Start a new chat", run: startNew },
    { name: "history", hint: "Open your chats", run: () => setSheet("chats") },
    { name: "memory", hint: "See what Sally remembers", run: () => go("memory") },
    { name: "tools", hint: "See the exact tools", run: () => go("tools") },
    { name: "system", hint: "Model and machine details", run: () => go("system") },
    { name: "settings", hint: "Change the model and more", run: () => go("settings") },
    {
      name: "theme",
      hint: "Switch between light and dark",
      run: () => setTheme(document.documentElement.dataset.theme === "dark" ? "light" : "dark"),
    },
  ];

  const tryExample = (example) => {
    go("chat");
    chat.send(example);
  };

  const state = online === false ? "Not answering" : online ? "Ready" : "Connecting";
  const chatList = <ChatList chat={chat} onOpen={openChat} onDelete={deleteChat} />;

  return (
    <div className="shell" data-move={move || undefined}>
      <aside className="side">
        <div className="brand">
          <Mark />
          <strong>Sally</strong>
          <span className="presence" data-on={online ?? undefined}>
            {state}
          </span>
        </div>
        <Nav
          view={view}
          go={go}
          active={activeCount(tasks || [])}
          onMore={() => setSheet("more")}
          moreOpen={sheet === "more"}
        />
        <div className="side-chats">
          <header>
            <h2>Chats</h2>
            <button className="icon" onClick={startNew} aria-label="New chat" title="New chat">
              <Plus size={19} />
            </button>
          </header>
          {chatList}
        </div>
      </aside>

      <div className="stage">
        {online === false && (
          <div className="notice enter" role="alert">
            <span>Sally isn't answering. Start her on your PC, then try again.</span>
            <button className="secondary small" onClick={tryAgain}>
              Try again
            </button>
          </div>
        )}
        {error && !(online === false && error === OFFLINE) && (
          <div className="notice bad enter" role="alert">
            <span>{error}</span>
            <button className="icon" onClick={() => setError("")} aria-label="Dismiss">
              <X size={18} />
            </button>
          </div>
        )}

        {view === "chat" && (
          <ChatPage
            chat={{ ...chat, startNew }}
            tasks={tasks || []}
            jobs={{ ...jobs, item, onOpen: (task) => go("chat", task.id) }}
            onClose={close}
            commands={commands}
            onNewTask={newTask}
            onHistory={() => setSheet("chats")}
            onHelp={() => go("help")}
            onError={setError}
          />
        )}
        {view === "tasks" && (
          <TasksPage
            tasks={tasks}
            item={item}
            onNew={newTask}
            onOpen={(task) => go("tasks", task.id)}
            onClose={close}
            {...jobs}
          />
        )}
        {view === "workers" && (
          <WorkersPage tasks={tasks} onNew={newTask} onOpen={(task) => go("tasks", task.id)} />
        )}
        {view === "brain" && (
          <BrainPage item={item} go={go} onClose={close} onError={setError} />
        )}
        {view === "memory" && <MemoryPage ask={ask} onError={setError} />}
        {view === "tools" && <ToolsPage onError={setError} />}
        {view === "system" && (
          <SystemPage stats={stats} health={health} online={online} onRefresh={tryAgain} />
        )}
        {view === "settings" && <SettingsPage ask={ask} onError={setError} />}
        {view === "help" && (
          <HelpPage onError={setError} onTry={tryExample} busy={chat.busy} commands={commands} />
        )}
      </div>

      <Sheet open={sheet === "chats"} onClose={closeSheet} title="Chats" kind="left">
        <button className="primary wide" onClick={startNew}>
          <Plus size={17} aria-hidden="true" /> New chat
        </button>
        {chatList}
      </Sheet>

      <Sheet open={sheet === "more"} onClose={closeSheet} title="More" kind="more">
        <ul className="more-list">
          {MORE.map(([key, label, Icon]) => (
            <li key={key}>
              <button
                aria-current={view === key ? "page" : undefined}
                onClick={() => {
                  closeSheet();
                  go(key);
                }}
              >
                <Icon size={20} aria-hidden="true" /> {label}
              </button>
            </li>
          ))}
        </ul>
        <fieldset className="look">
          <legend>Look</legend>
          {[["auto", "Same as device"], ["light", "Light"], ["dark", "Dark"]].map(([key, label]) => (
            <label key={key}>
              <input
                type="radio"
                name="look"
                checked={theme === key}
                onChange={() => setTheme(key)}
              />
              <span>{label}</span>
            </label>
          ))}
        </fieldset>
      </Sheet>

      <NewTaskSheet
        open={sheet === "task"}
        onClose={closeSheet}
        userId={userId}
        onStarted={(task) => {
          closeSheet();
          go("tasks", isWide() ? task.id : null);
        }}
      />
      {confirmDialog}
    </div>
  );
}

export default App;
