import { useEffect, useMemo, useState } from "react";
import { BarChart3, SlidersHorizontal, FolderInput, Pencil, Pin, PinOff, Search, Share2, Trash2, X } from "lucide-react";
import { BrainPage } from "./Brain.jsx";
import { ChatPage } from "./Chat.jsx";
import { MikaSheet } from "./Connect.jsx";
import { WorkerSheet } from "./ConnectWorker.jsx";
import { Bar, Side } from "./Drawer.jsx";
import { useNews } from "./news.js";
import { SettingsSheet } from "./Settings.jsx";
import { SavedSheet } from "./Saved.jsx";
import { NewTaskSheet, TasksPage, useTasks } from "./Tasks.jsx";
import { WorkersPage } from "./Workers.jsx";
import { OFFLINE, TOUCH, api, getUserId, isWide, nameOf, post, share } from "./lib.js";
import { LOOKS, useKeyboard, useLook, useMedia } from "./look.js";
import { useDrag, useMotion } from "./motion.js";
import { PHONE } from "./phone.js";
import { ChatUsage } from "./PhoneSettings.jsx";
import { Menu, Sheet, Shell, Toast, useAsk } from "./ui.jsx";
import { useChat } from "./useChat.js";
import { usePlace } from "./usePlace.js";
import { after, listen } from "./voice.js";
import { listWorkers, usual } from "./workers.js";
import "./styles/base.css";
import "./styles/shell.css";
import "./styles/chat.css";
import "./styles/tasks.css";
import "./styles/pages.css";

const CLEANUP_KEY = "sally-legacy-cache-cleaned-v1";
const REFRESH_MS = 30000;
const NO_MENU = { at: null, items: [] };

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

/** The page and the drawer behind it, which follows your finger. */
function useDrawer({ frameRef, open, onOpen, onClose, phone }) {
  const width = () => frameRef.current.previousElementSibling.offsetWidth;

  useDrag(frameRef, {
    axis: "x",
    start: (distance, event) =>
      phone && (open ? distance < 0 : distance > 0) &&
      // A swipe that starts on a message answers it instead.
      !event.target.closest(open ? "input" : "pre, .rich-table, input, textarea, .said, .text"),
    move: (distance) => {
      const at = Math.min(width(), Math.max(0, (open ? width() : 0) + distance));
      frameRef.current.style.transition = "none";
      frameRef.current.style.transform = `translateX(${at}px)`;
    },
    end: (distance, speed) => {
      frameRef.current.style.transition = "";
      frameRef.current.style.transform = "";
      if (!open && (distance > width() / 3 || speed > 0.4)) onOpen();
      if (open && (distance < -width() / 3 || speed < -0.4)) onClose();
    },
  });
}

/** A screen comes in from its own side of the bar, once. */
function View({ move, children }) {
  const [way] = useState(move);
  return <div className={`view ${way || ""}`}>{children}</div>;
}

function App() {
  const userId = useMemo(getUserId, []);
  const tasks = useTasks(userId);
  const place = usePlace();
  const { view, item, go, close, move, drawer, openDrawer, closeDrawer } = place;
  const [look, setLook] = useLook();
  const [motion, setMotion] = useMotion();
  const [ask, askDialog] = useAsk();
  const [taskSheet, setTaskSheet] = useState(false);
  const [savedSheet, setSavedSheet] = useState(false);
  const [mikaSheet, setMikaSheet] = useState(false);
  const [mika, setMika] = useState(null);
  // On a PC: who is connected, and whose sheet is open.
  const [links, setLinks] = useState(null);
  const [linking, setLinking] = useState(null);
  const [forWorker, setForWorker] = useState(null);
  const [model, setModel] = useState(null);
  const [settings, setSettings] = useState({ open: false, panel: "" });
  const [menu, setMenu] = useState(NO_MENU);
  const [counting, setCounting] = useState(null);
  const [finding, setFinding] = useState(false);
  const [word, setWord] = useState(null);
  const [error, setError] = useState("");
  const [online, setOnline] = useState(null);
  const [health, setHealth] = useState(null);
  const [stats, setStats] = useState(null);
  const [inbox, setInbox] = useState(0);
  const [startedBy, setStartedBy] = useState(null);
  const phone = !useMedia("(min-width: 900px)");
  const [frame] = useState(() => ({ current: null }));
  // What another app, or a shortcut, brought along, and whether it can go in yet.
  const [incoming, setIncoming] = useState(null);
  const [ready, setReady] = useState(false);

  const chat = useChat({ userId, onError: setError, onJobs: setStartedBy });
  useOldCacheCleanup();
  useKeyboard();
  useDrawer({ frameRef: frame, open: drawer, onOpen: openDrawer, onClose: closeDrawer, phone });

  const fail = (err) => setError(err.message);
  const say = (text) => setWord({ text });
  const workers = listWorkers(PHONE ? { mika } : links);
  // An address in an answer opens only after you've seen all of it.
  const openLink = async (address) => {
    const yes = await ask({ title: "Open this address?", text: address, action: "Open it" });
    if (yes) (PHONE ? PHONE.open(address) : window.open(address, "_blank", "noopener,noreferrer"));
  };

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
  const lookInbox = () =>
    api("/brain")
      .then((data) => setInbox(data.inbox.length))
      .catch(() => {});

  // First load, then look again only while the tab is visible.
  useEffect(() => {
    let cancelled = false;

    refreshStatus().catch(() => {});
    lookInbox();
    if (PHONE) {
      api("/mika").then(setMika, fail);
      api("/model").then(setModel, fail);
    } else {
      // Offline has its own line on the screen.
      api("/workers").then(setLinks, (err) => err.message !== OFFLINE && fail(err));
    }
    chat
      .load()
      .catch((err) => !cancelled && err.message !== OFFLINE && fail(err))
      .finally(() => !cancelled && setReady(true));

    const poll = () => {
      if (document.hidden) return;
      refreshStatus().catch(() => {});
      lookInbox();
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

  useEffect(() => setFinding(false), [chat.turn, view]);

  const reconnect = () => {
    setError("");
    if (!PHONE) api("/workers").then(setLinks, () => {});
    refreshStatus()
      .then(chat.chats.length ? chat.refresh : chat.load)
      .catch(() => {});
  };

  /* ---------- chats and channels ---------- */

  // An answer belongs to the chat that's open, so it stays until it's there.
  const free = () => {
    if (chat.busy) say("Sally is still answering here. Wait, or stop her first.");
    return !chat.busy;
  };

  const startNew = () => {
    chat.blank();
    setError("");
    go("chat");
    if (!TOUCH) window.setTimeout(() => chat.inputRef.current?.focus(), 0);
  };
  const showChats = () => (phone ? openDrawer() : say("Your channels and chats are on the left"));
  const openChat = (id) => {
    if (id !== chat.id && !free()) return;
    go("chat");
    if (id !== chat.id) chat.open(id).catch(fail);
  };
  const openChannel = (channel) => {
    if (channel.id !== chat.channel) {
      if (!free()) return;
      chat.openChannel(channel.id).catch(fail);
    }
    // On a phone the drawer stays: the channel's chats are right below.
    if (!phone) go("chat");
  };
  const newChannel = async () => {
    if (!free()) return;
    const name = await ask({
      title: "New channel",
      text: "A channel keeps the chats and jobs of one subject together.",
      action: "Make it",
      value: "",
      max: 40,
    });
    if (!name) return;
    chat.addChannel(name).then(() => go("chat"), fail);
  };

  const channelMenu = (channel, at) =>
    setMenu({
      at,
      title: channel.name,
      items: [
        {
          label: "Rename",
          Icon: Pencil,
          run: async () => {
            const name = await ask({
              title: "Rename this channel", action: "Rename", value: channel.name, max: 40,
            });
            if (name) chat.renameChannel(channel, name).catch(fail);
          },
        },
        {
          label: "Delete",
          Icon: Trash2,
          danger: true,
          run: async () => {
            if (channel.id === chat.channel && !free()) return;
            const yes = await ask({
              title: "Delete this channel?",
              text: `Its chats and jobs move to Main. Only "${channel.name}" and its unsent draft go.`,
              action: "Delete it",
            });
            if (yes) chat.removeChannel(channel).catch(fail);
          },
        },
      ],
    });

  const transcript = (messages) =>
    messages
      .map((message) => `${message.role === "user" ? "You" : "Sally"}: ${message.content}`)
      .join("\n\n");
  const shareChat = async (entry) => {
    try {
      const messages =
        entry.id === chat.id
          ? chat.messages
          : (await api(`/conversations/${encodeURIComponent(entry.id)}?user_id=${encodeURIComponent(userId)}`))
              .messages;
      await share(transcript(messages), say);
    } catch (err) {
      fail(err);
    }
  };

  const chatMenu = (entry, at, open) => {
    const others = chat.channels.length > 1;

    setMenu({
      at,
      title: entry.title,
      items: [
        {
          label: entry.pinned ? "Unpin" : "Pin",
          Icon: entry.pinned ? PinOff : Pin,
          run: () =>
            chat
              .change(entry.id, { pinned: !entry.pinned })
              .then(() => say(entry.pinned ? "Unpinned" : "Pinned to the top"), fail),
        },
        { label: "Share", Icon: Share2, run: () => shareChat(entry) },
        {
          label: "Rename",
          Icon: Pencil,
          run: async () => {
            const title = await ask({
              title: "Rename this chat", action: "Rename", value: entry.title, max: 120,
            });
            if (title) chat.change(entry.id, { title }).catch(fail);
          },
        },
        PHONE && { label: "Token use", Icon: BarChart3, run: () => setCounting(entry) },
        open && { label: "Find in chat", Icon: Search, run: () => setFinding(true) },
        others && {
          label: "Move to a channel",
          Icon: FolderInput,
          run: () =>
            setMenu({
              at,
              title: "Move it to",
              items: chat.channels.map((channel) => ({
                label: channel.name,
                on: channel.id === entry.channel,
                run: () =>
                  chat
                    .change(entry.id, { channel: channel.id })
                    .then(() => say(`Moved to ${channel.name}`), fail),
              })),
            }),
        },
        {
          label: "Delete",
          Icon: Trash2,
          danger: true,
          run: async () => {
            if (entry.id === chat.id && !free()) return;
            const yes = await ask({
              title: "Delete this chat?",
              text: `"${entry.title}" goes for good. Its jobs stay in Tasks.`,
              action: "Delete it",
            });
            if (yes) chat.remove(entry.id).catch(fail);
          },
        },
      ],
    });
  };

  /* ---------- from other apps ---------- */

  // Shared text, "Ask Sally" on chosen words, and the icon's shortcuts. The words
  // only go into the box. Nothing is sent until you press send.
  useEffect(() => {
    if (!PHONE?.taken) return;
    const take = () => {
      const brought = PHONE.taken();
      if (brought) setIncoming(JSON.parse(brought));
    };
    window.sallyShared = take;
    take();
    return () => delete window.sallyShared;
  }, []);

  useEffect(() => {
    if (!ready || !incoming) return;
    setIncoming(null);
    const { text, action, image } = incoming;
    // The notification about a new version.
    if (action === "updates") return openSettings("updates");
    // A new chat starts only when Sally is free to leave this one.
    if (action && !chat.busy) {
      chat.blank();
      setError("");
    }
    go("chat");
    if (text) chat.write(after(action ? "" : chat.message, text));
    if (image) chat.setPhoto(image);
    if (action === "speak") {
      listen()
        .then((words) => words && chat.write(after(text || chat.message, words)))
        .catch(fail);
    } else {
      window.setTimeout(() => chat.inputRef.current?.focus(), 80);
    }
  }, [ready, incoming]);

  /* ---------- jobs ---------- */

  const connect = (name) => (PHONE ? setMikaSheet(true) : setLinking(name));
  const newTask = (worker) => {
    setForWorker(typeof worker === "string" ? worker : null);
    setTaskSheet(true);
  };
  const jobs = {
    onStop: (task) =>
      api(
        `/tasks/${encodeURIComponent(task.id)}/stop?user_id=${encodeURIComponent(userId)}`,
        { method: "POST" }
      ).catch(fail),
    onDecide: (task, allow) =>
      post(`/tasks/${encodeURIComponent(task.id)}/decide`, {
        allow, ask_id: task.ask.id, user_id: userId,
      }).catch(fail),
    onAnswer: (task, text) =>
      post(`/tasks/${encodeURIComponent(task.id)}/answer`, {
        text, ask_id: task.ask.id, user_id: userId,
      }).catch(fail),
    onCheck: () => api("/tasks/check", { method: "POST" }).catch(fail),
    // A message the app can't answer itself, handed over as a job.
    onHand: (answer) => {
      const question = chat.messages[chat.messages.indexOf(answer) - 1];
      if (!mika?.connected) setMikaSheet(true);
      else if (question)
        post("/tasks", {
          goal: question.content.replace(/^\s*\/tasks?\b\s*/i, ""), worker: "mika", channel: chat.channel,
          conversation_id: chat.id, message_id: answer.id,
        }).catch(fail);
    },
    // Your yes to send one result to the model, for one answer.
    onShare: (answer, ids) => {
      const question = chat.messages[chat.messages.indexOf(answer) - 1];
      if (question?.role === "user") chat.send(question.content, { retry: answer, share: ids });
    },
    onForget: async (task) => {
      const yes = await ask({
        title: "Delete this result?",
        text: "Its steps and result go from this phone's Sally. The job stays in the list. Mika keeps her own copy in her app.",
        action: "Delete it",
      });
      if (yes) api(`/tasks/${encodeURIComponent(task.id)}/forget`, { method: "POST" }).catch(fail);
    },
    onModel: () => openSettings("model"),
    // One tap from the chat: which provider answers from now on.
    onSwitch: (at) =>
      setMenu({
        at,
        title: "Who answers in your chats",
        items: [
          ...model.providers.map((one) => ({
            label: nameOf(one),
            hint: one.state === "refused" ? "Needs a fix" : one.state === "later" ? `${one.name}, couldn't answer last time` : one.name,
            on: one.used,
            run: () => (one.state === "refused" ? openSettings("model") : useProvider(one).then((done) => done && say(`${nameOf(one)} answers now`))),
          })),
          { label: "Providers and keys", Icon: SlidersHorizontal, run: () => openSettings("model") },
        ],
      }),
    mika: Boolean(mika?.connected),
    model,
    onAgain: (task) =>
      post("/tasks", {
        goal: task.goal, user_id: userId, worker: task.worker, channel: task.channel,
      })
        .then((next) => go("tasks", next.id))
        .catch(fail),
    onChat: (task) => openChat(task.conversation_id),
  };
  const addTask = async (goal, channel) => {
    if (!usual(workers)) {
      say("Connect a worker first");
      go("workers");
      return false;
    }
    return post("/tasks", { goal, user_id: userId, worker: usual(workers), channel }).then(
      () => true,
      (err) => {
        fail(err);
        return false;
      }
    );
  };

  const useProvider = (one) =>
    api(`/model/${encodeURIComponent(one.id)}/use`, { method: "POST" }).then((next) => {
      setModel(next);
      return true;
    }, fail);
  // What went wrong is kept with the provider, so read it again.
  useEffect(() => {
    if (chat.offer) api("/model").then(setModel, () => {});
  }, [chat.offer]);

  /* ---------- settings ---------- */

  const news = useNews(health?.version, `${settings.open} ${settings.panel}`);

  const openSettings = (panel = "") => setSettings({ open: true, panel });
  const closeSettings = () => setSettings((now) => ({ ...now, open: false }));

  const commands = [
    { name: "help", hint: "What Sally can do and how to ask", run: () => openSettings("help") },
    { name: "task", hint: "Start work in the background", run: newTask },
    { name: "saved", hint: "Your saved prompts", run: () => setSavedSheet(true) },
    { name: "tasks", hint: "See every job", run: () => go("tasks") },
    { name: "workers", hint: "See who does the jobs", run: () => go("workers") },
    { name: "brain", hint: "Open the notes your agents share", run: () => go("brain") },
    { name: "new", hint: "Start a new chat", run: startNew },
    { name: "find", hint: "Find words in this chat", run: () => setFinding(true) },
    { name: "history", hint: "Open your channels and chats", run: showChats },
    { name: "memory", hint: "See what Sally remembers", run: () => openSettings("memory") },
    { name: "tools", hint: "See the exact tools", run: () => openSettings("tools") },
    { name: "system", hint: "Model and machine details", run: () => openSettings("system") },
    { name: "settings", hint: "Change the look, the model and more", run: () => openSettings() },
    {
      name: "theme",
      hint: "Switch between light, dark and blue-green",
      run: () => {
        const shown = LOOKS.slice(1).map(([key]) => key);
        const now = shown.indexOf(document.documentElement.dataset.theme);
        setLook(shown[(now + 1) % shown.length]);
      },
    },
  ].filter(({ name }) => !PHONE || !["memory", "tools", "system"].includes(name));
  // From the help page a command has to leave the sheet first.
  const fromHelp = commands.map((command) => ({
    ...command,
    run: () => {
      closeSettings();
      command.run();
    },
  }));

  const asking = (tasks || []).filter((task) => task.state === "asking");
  const needs = { asking: asking.length, inbox };
  const out = phone && drawer;

  const notices = (
    <>
      {online === false && (
        <div className="notice enter" role="alert">
          <span>
            {PHONE ? OFFLINE : "Sally isn't answering. Start her on your PC, then try again."}
          </span>
          <button className="secondary small" onClick={reconnect}>
            Try again
          </button>
        </div>
      )}
      {error && !(online === false && error === OFFLINE) && (
        <div className="notice bad enter" role="alert">
          <span>{error}</span>
          <button
            className="icon"
            onClick={() => {
              setError("");
              chat.setOffer(null);
            }}
            aria-label="Dismiss"
          >
            <X size={18} />
          </button>
          {chat.offer && (
            <div className="offer">
              {chat.offer.others.map((one) => (
                <button className="secondary small" key={one.id} onClick={async () => (await useProvider(one)) && chat.offer.again()}>
                  Ask {nameOf(one)}
                </button>
              ))}
              <button className="secondary small" onClick={() => openSettings("model")}>
                Open Models
              </button>
            </div>
          )}
        </div>
      )}
    </>
  );

  return (
    <Shell.Provider value={{ openDrawer, say, openLink }}>
      <div className={out ? "shell out" : "shell"} data-move={move || undefined}>
        <Side
          chat={chat}
          view={view}
          go={go}
          needs={needs}
          online={online}
          state={online === false ? "Not answering" : online ? "Ready" : "Connecting"}
          tasks={tasks || []}
          onChannel={openChannel}
          onNewChannel={newChannel}
          onChannelMenu={channelMenu}
          onOpen={openChat}
          onNew={startNew}
          onChatMenu={(entry, at) => chatMenu(entry, at, false)}
          onSettings={() => openSettings()}
          fresh={news.any}
          hidden={phone && !drawer}
        />

        <div
          className="frame"
          ref={(el) => {
            frame.current = el;
          }}
        >
          <div className="stage" inert={out ? "" : undefined}>
            {notices}
            <View key={view} move={move}>
              {view === "chat" && (
                <ChatPage
                  chat={chat}
                  tasks={tasks || []}
                  jobs={{ ...jobs, item, onOpen: (task) => go("chat", task.id) }}
                  onClose={close}
                  commands={commands}
                  onNew={startNew}
                  onNewTask={newTask}
                  onPrompts={() => setSavedSheet(true)}
                  onHelp={() => openSettings("help")}
                  onTitle={(asks) =>
                    asks.length === 1 ? go("tasks", asks[0].id) : asks.length ? go("tasks") : showChats()
                  }
                  onMenu={(event) =>
                    chat.current &&
                    chatMenu(chat.current, event.currentTarget.getBoundingClientRect(), true)
                  }
                  finding={finding}
                  onStopFinding={() => setFinding(false)}
                  onError={setError}
                  say={say}
                />
              )}
              {view === "tasks" && (
                <TasksPage
                  tasks={tasks}
                  item={item}
                  channels={chat.channels}
                  channel={chat.channel}
                  onNew={newTask}
                  onAdd={addTask}
                  onOpen={(task) => go("tasks", task.id)}
                  onClose={close}
                  {...jobs}
                />
              )}
              {view === "workers" && (
                <WorkersPage
                  workers={workers}
                  tasks={tasks}
                  onNew={newTask}
                  onOpen={(task) => go("tasks", task.id)}
                  onConnect={connect}
                  canConnect={PHONE ? ["mika"] : ["mika", "hermes"]}
                />
              )}
              {view === "brain" && (
                <BrainPage item={item} go={go} onClose={close} onError={setError} onInbox={setInbox} />
              )}
            </View>
            <Bar view={view} go={go} needs={needs} />
          </div>
          {phone && (
            <button className="shade" onClick={closeDrawer} tabIndex={out ? 0 : -1} aria-label="Close the drawer" />
          )}
        </div>

        {PHONE && (
          <Sheet open={Boolean(counting)} onClose={() => setCounting(null)} title="Token use of this chat" done="Done">
            {counting && <ChatUsage id={counting.id} onError={setError} />}
          </Sheet>
        )}
        <SettingsSheet
          {...settings}
          setPanel={(panel) => setSettings({ open: true, panel })}
          onClose={closeSettings}
          look={look}
          setLook={setLook}
          motion={motion}
          setMotion={setMotion}
          notice={settings.open && notices}
          ask={ask}
          onError={setError}
          stats={stats}
          health={health}
          news={news}
          online={online}
          onRefresh={reconnect}
          mika={mika}
          model={model}
          onModel={setModel}
          onMika={() => {
            closeSettings();
            setMikaSheet(true);
          }}
          busy={chat.busy}
          commands={fromHelp}
          onTry={(example) => {
            closeSettings();
            go("chat");
            chat.send(example);
          }}
        />
        <SavedSheet
          open={savedSheet}
          onClose={() => setSavedSheet(false)}
          say={say}
          onUse={(text) => {
            go("chat");
            chat.write(after(chat.message, text));
            window.setTimeout(() => chat.inputRef.current?.focus(), 80);
          }}
        />
        <NewTaskSheet
          open={taskSheet}
          onClose={() => setTaskSheet(false)}
          userId={userId}
          workers={workers}
          asked={forWorker}
          onConnect={() => {
            setTaskSheet(false);
            if (PHONE) setMikaSheet(true);
            else go("workers");
          }}
          channel={chat.channels.find((one) => one.id === chat.channel) || chat.channels[0]}
          onStarted={(task) => {
            setTaskSheet(false);
            go("tasks", isWide() ? task.id : null);
          }}
        />
        {PHONE && (
          <MikaSheet
            open={mikaSheet}
            onClose={() => setMikaSheet(false)}
            mika={mika}
            onChange={setMika}
            ask={ask}
            say={say}
          />
        )}
        {!PHONE && (
          <WorkerSheet
            name={linking}
            onClose={() => setLinking(null)}
            links={links}
            onChange={setLinks}
            ask={ask}
            say={say}
          />
        )}
        <Menu {...menu} onClose={() => setMenu(NO_MENU)} />
        {askDialog}
        <Toast word={word} />
      </div>
    </Shell.Provider>
  );
}

export default App;
