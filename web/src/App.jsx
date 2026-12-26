import { useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowUp,
  Check,
  Copy,
  History,
  Moon,
  Plus,
  Search,
  Square,
  Sun,
  Trash2,
  X,
} from "lucide-react";
import { BrainPage } from "./Brain.jsx";
import { TaskCard, TasksPage, activeCount, useTasks } from "./Tasks.jsx";
import "./App.css";

const USER_KEY = "sally-web-user-id";
const CLEANUP_KEY = "sally-legacy-cache-cleaned-v1";
const REFRESH_MS = 30000;

// A phone keyboard has no Shift + Enter. There Enter starts a new line, so
// "/task" can take one job per line, and the round button sends.
const TOUCH = globalThis.matchMedia?.("(pointer: coarse)").matches ?? false;

const STARTERS = [
  "What time is it?",
  "How is my machine doing?",
  "What do you know about me?",
];

function getUserId() {
  let id = localStorage.getItem(USER_KEY);

  if (!id) {
    id =
      globalThis.crypto?.randomUUID?.() ||
      `web-${Date.now()}-${Math.random().toString(36).slice(2)}`;
    localStorage.setItem(USER_KEY, id);
  }

  return id;
}

function formatTime(value) {
  if (!value) return "";

  return new Date(value).toLocaleTimeString([], {
    hour: "2-digit",
    minute: "2-digit",
  });
}

function formatDate(value) {
  if (!value) return "";

  return new Date(value).toLocaleString([], {
    dateStyle: "medium",
    timeStyle: "short",
  });
}

function shortModel(path) {
  if (!path) return "Unknown model";
  return path.split("/").pop();
}

function formatRuntime(value) {
  if (value == null) return "—";
  return String(value);
}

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

  return `${kind} · ${target}`;
}

function formatElapsed(ms) {
  if (ms == null) return "";
  return ms < 1000 ? `${Math.round(ms)} ms` : `${(ms / 1000).toFixed(1)} s`;
}

async function api(path, options) {
  let response;

  try {
    response = await fetch(path, options);
  } catch (err) {
    if (err.name === "AbortError") throw err;
    throw new Error("Can't reach SALLY. Is the server running?");
  }

  if (!response.ok) {
    let detail = "";

    try {
      detail = (await response.json()).detail;
    } catch {
      // Non-JSON error body.
    }

    throw new Error(detail || `Request failed (${response.status}).`);
  }

  return response.json();
}

// Reads a text/event-stream response and calls onEvent for each data: line.
async function readEvents(response, onEvent) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;

    buffer += decoder.decode(value, { stream: true });

    let boundary;
    while ((boundary = buffer.indexOf("\n\n")) !== -1) {
      const block = buffer.slice(0, boundary);
      buffer = buffer.slice(boundary + 2);

      const line = block.split("\n").find((entry) => entry.startsWith("data: "));
      if (line) onEvent(JSON.parse(line.slice(6)));
    }
  }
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

function Thinking() {
  const [seconds, setSeconds] = useState(0);

  useEffect(() => {
    const timer = window.setInterval(() => setSeconds((v) => v + 1), 1000);
    return () => window.clearInterval(timer);
  }, []);

  return (
    <div className="turn assistant">
      <div className="who">S</div>
      <div className="thinking" role="status">
        <i /><i /><i />
        <span>{seconds >= 3 ? `Thinking · ${seconds}s` : "Thinking"}</span>
      </div>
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
            {trace.route?.type} · {trace.route?.target}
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
            {trace.narrated ? " · wording by the model, facts checked" : ""}
          </dd>
        </div>
        {(trace.notes || []).length > 0 && (
          <div>
            <dt>Notes</dt>
            <dd>{trace.notes.join(" · ")}</dd>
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

function SettingField({ field, models, value, onChange }) {
  const id = `setting-${field.key}`;

  if (field.kind === "bool") {
    return (
      <label className="setting-row toggle" htmlFor={id}>
        <span>
          <strong>{field.label}</strong>
          {field.help && <small>{field.help}</small>}
        </span>
        <input
          id={id}
          type="checkbox"
          checked={value === "true"}
          onChange={(event) => onChange(event.target.checked ? "true" : "false")}
        />
      </label>
    );
  }

  let control;

  if (field.kind === "model") {
    const listed = models.some((model) => model.path === value);

    control = (
      <select id={id} value={value} onChange={(event) => onChange(event.target.value)}>
        {!listed && <option value={value}>{value} (not in models folder)</option>}
        {models.map((model) => (
          <option key={model.path} value={model.path}>
            {model.name} · {model.size_gb} GB
          </option>
        ))}
      </select>
    );
  } else if (field.kind === "secret") {
    control = (
      <span className="secret">
        <input
          id={id}
          type="password"
          autoComplete="new-password"
          value={value ?? ""}
          placeholder={field.configured ? "Configured · type to replace" : "Not set"}
          onChange={(event) => onChange(event.target.value)}
        />
        {field.configured && (
          <button type="button" className="ghost" onClick={() => onChange("")} title="Remove saved value">
            Remove
          </button>
        )}
      </span>
    );
  } else if (field.kind === "int" || field.kind === "float") {
    control = (
      <input
        id={id}
        type="number"
        min={field.min}
        max={field.max}
        step={field.step}
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    );
  } else {
    control = (
      <input
        id={id}
        type="text"
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    );
  }

  return (
    <div className="setting-row">
      <label htmlFor={id}>
        <strong>{field.label}</strong>
        {field.pending && <em className="pending">restart to apply</em>}
        {field.help && <small>{field.help}</small>}
      </label>
      {control}
    </div>
  );
}

function App() {
  const userId = useMemo(getUserId, []);
  const tasks = useTasks(userId);

  const scrollRef = useRef(null);
  const stickRef = useRef(true);
  const textareaRef = useRef(null);
  const abortRef = useRef(null);

  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [view, setView] = useState("chat");
  const [conversationId, setConversationId] = useState(null);
  const [conversationTitle, setConversationTitle] = useState("New Conversation");
  const [conversations, setConversations] = useState([]);
  const [messages, setMessages] = useState([]);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [online, setOnline] = useState(null);
  const [health, setHealth] = useState(null);
  const [stats, setStats] = useState(null);
  const [tools, setTools] = useState([]);
  const [memories, setMemories] = useState([]);
  const [memoryQuery, setMemoryQuery] = useState("");
  const [copiedId, setCopiedId] = useState(null);
  const [openDetails, setOpenDetails] = useState(null);
  const [helpData, setHelpData] = useState(null);
  const [settingsData, setSettingsData] = useState(null);
  const [draft, setDraft] = useState({});
  const [settingsNote, setSettingsNote] = useState("");
  const [savingSettings, setSavingSettings] = useState(false);
  const [restarting, setRestarting] = useState(false);
  const [menuIndex, setMenuIndex] = useState(0);
  const [menuDismissed, setMenuDismissed] = useState(false);
  const [theme, setTheme] = useState(
    () => localStorage.getItem("sally-theme") || "light"
  );

  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    localStorage.setItem("sally-theme", theme);
    document
      .querySelector('meta[name="theme-color"]')
      ?.setAttribute("content", theme === "dark" ? "#262521" : "#faf8f3");
  }, [theme]);

  const loadHealth = async () => {
    setHealth(await api("/health"));
  };

  const loadSystem = async () => {
    setStats(await api("/system/stats"));
  };

  const loadTools = async () => {
    const data = await api("/tools");
    setTools(data.tools || []);
  };

  const loadConversations = async () => {
    const data = await api(
      `/conversations?user_id=${encodeURIComponent(userId)}`
    );
    const next = data.conversations || [];
    setConversations(next);
    return next;
  };

  const loadConversation = async (id) => {
    const data = await api(
      `/conversations/${encodeURIComponent(id)}?user_id=${encodeURIComponent(
        userId
      )}`
    );

    stickRef.current = true;
    setConversationId(data.conversation.id);
    setConversationTitle(data.conversation.title);
    setMessages(data.messages || []);
    setView("chat");
    setSidebarOpen(false);
    setError("");
  };

  const loadMemories = async () => {
    const query = memoryQuery.trim();
    const data = await api(
      query
        ? `/memory?q=${encodeURIComponent(query)}&limit=50`
        : "/memory/recent?limit=50"
    );
    setMemories(data.results || []);
  };

  const refreshStatus = () =>
    Promise.all([loadHealth(), loadSystem()])
      .then(() => setOnline(true))
      .catch((err) => {
        setOnline(false);
        throw err;
      });

  const loadEverything = async () => {
    try {
      await Promise.all([
        refreshStatus(),
        loadTools(),
        loadConversations(),
        view === "memory" ? loadMemories() : Promise.resolve(),
      ]);
      setError("");
    } catch (err) {
      setError(err.message);
    }
  };

  const newConversation = () => {
    abortRef.current?.abort();
    stickRef.current = true;
    setConversationId(null);
    setConversationTitle("New Conversation");
    setMessages([]);
    setMessage("");
    setError("");
    setView("chat");
    setSidebarOpen(false);
    textareaRef.current?.focus();
  };

  const openConversation = (id) => {
    if (busy) return;
    loadConversation(id).catch((err) => setError(err.message));
  };

  const deleteConversation = async (conversation) => {
    if (busy) return;

    const confirmed = window.confirm(
      `Delete "${conversation.title}"? This can't be undone.`
    );
    if (!confirmed) return;

    try {
      await api(
        `/conversations/${encodeURIComponent(
          conversation.id
        )}?user_id=${encodeURIComponent(userId)}`,
        { method: "DELETE" }
      );

      if (conversation.id === conversationId) newConversation();
      await loadConversations();
    } catch (err) {
      setError(err.message);
    }
  };

  const forgetMemory = async (memory) => {
    const confirmed = window.confirm(
      "Forget this memory? SALLY will no longer use it."
    );
    if (!confirmed) return;

    try {
      await api(`/memory/${encodeURIComponent(memory.id)}`, {
        method: "DELETE",
      });
      setMemories((current) => current.filter((item) => item.id !== memory.id));
    } catch (err) {
      setError(err.message);
    }
  };

  // One-time cleanup of the old service worker / caches (no forced reload).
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

  // Initial load, then poll status only while the tab is visible.
  useEffect(() => {
    let cancelled = false;

    (async () => {
      try {
        const [nextConversations] = await Promise.all([
          loadConversations(),
          refreshStatus(),
          loadTools(),
        ]);

        if (!cancelled && nextConversations[0]) {
          await loadConversation(nextConversations[0].id);
        }
      } catch (err) {
        if (!cancelled) setError(err.message);
      }
    })();

    const poll = () => {
      if (document.hidden) return;
      refreshStatus().catch(() => {});
    };

    const timer = window.setInterval(poll, REFRESH_MS);
    document.addEventListener("visibilitychange", poll);

    return () => {
      cancelled = true;
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", poll);
    };
  }, []);

  // Stay pinned to the newest message unless the reader scrolled up.
  useEffect(() => {
    const el = scrollRef.current;
    if (el && stickRef.current) el.scrollTop = el.scrollHeight;
  }, [messages, busy, view]);

  const handleScroll = () => {
    const el = scrollRef.current;
    if (!el) return;
    stickRef.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
  };

  // Auto-grow the composer.
  useEffect(() => {
    const el = textareaRef.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${Math.min(el.scrollHeight, 155)}px`;
  }, [message, view]);

  // Escape closes the mobile sidebar.
  useEffect(() => {
    const onKey = (event) => {
      if (event.key === "Escape") setSidebarOpen(false);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  useEffect(() => {
    if (view === "tools") loadTools().catch((err) => setError(err.message));
    if (view === "system") refreshStatus().catch((err) => setError(err.message));
  }, [view]);

  // Help page content comes from the backend, so it always matches the tools.
  useEffect(() => {
    if (view !== "help" || helpData) return;

    api("/help")
      .then(setHelpData)
      .catch((err) => setError(err.message));
  }, [view, helpData]);

  const loadSettings = async () => {
    const data = await api("/settings");
    setSettingsData(data);
    return data;
  };

  useEffect(() => {
    if (view !== "settings") return;

    loadSettings().catch((err) => setError(err.message));
  }, [view]);

  const changeSetting = (key, value) =>
    setDraft((current) => ({ ...current, [key]: value }));

  const saveSettings = async () => {
    if (savingSettings || Object.keys(draft).length === 0) return;

    setSavingSettings(true);
    setSettingsNote("");

    try {
      const data = await api("/settings", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ values: draft }),
      });

      setSettingsData(data);
      setDraft({});
      setError("");
      setSettingsNote(
        data.restart_required
          ? "Saved. Restart SALLY to apply the changes."
          : "Saved."
      );
    } catch (err) {
      setError(err.message);
    } finally {
      setSavingSettings(false);
    }
  };

  const restartSally = async () => {
    if (!window.confirm("Restart SALLY now? The page will reload when she is back.")) {
      return;
    }

    setRestarting(true);

    try {
      await api("/settings/restart", { method: "POST" });
    } catch (err) {
      setRestarting(false);
      setError(err.message);
      return;
    }

    let down = false;

    const poll = window.setInterval(async () => {
      try {
        await api("/health");
        if (down) {
          window.clearInterval(poll);
          window.location.reload();
        }
      } catch {
        down = true;
      }
    }, 1500);
  };

  // Memory view: load on open and (debounced) while typing a search.
  useEffect(() => {
    if (view !== "memory") return undefined;

    const timer = window.setTimeout(() => {
      loadMemories().catch((err) => setError(err.message));
    }, 250);

    return () => window.clearTimeout(timer);
  }, [view, memoryQuery]);

  const stopGenerating = () => abortRef.current?.abort();

  const stopTask = (task) =>
    api(
      `/tasks/${encodeURIComponent(task.id)}/stop?user_id=${encodeURIComponent(
        userId
      )}`,
      { method: "POST" }
    ).catch((err) => setError(err.message));

  const writeTask = () => {
    setView("chat");
    setMessage("/task ");
    window.setTimeout(() => textareaRef.current?.focus(), 0);
  };

  const sendMessage = async (prefilled) => {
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
    };
    const replyId = `reply-${stamp}`;
    let accepted = false;
    let activeId = conversationId;

    const patchReply = (patch) =>
      setMessages((current) =>
        current.map((item) =>
          item.id === replyId ? { ...item, ...patch } : item
        )
      );

    stickRef.current = true;
    setMessages((current) => [...current, userItem]);
    setMessage("");
    setBusy(true);
    setError("");

    try {
      const response = await fetch("/chat/stream", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          message: text,
          user_id: userId,
          source: "web",
          conversation_id: conversationId,
        }),
        signal: controller.signal,
      }).catch((err) => {
        if (err.name === "AbortError") throw err;
        throw new Error("Can't reach SALLY. Is the server running?");
      });

      if (!response.ok) {
        let detail = "";
        try {
          detail = (await response.json()).detail;
        } catch {
          // Non-JSON error body.
        }
        throw new Error(detail || "SALLY could not process the request.");
      }

      await readEvents(response, (event) => {
        if (event.type === "start") {
          accepted = true;
          activeId = event.conversation_id;
          setConversationId(event.conversation_id);
          setMessages((current) => [
            ...current,
            {
              id: replyId,
              role: "assistant",
              content: "",
              created_at: new Date().toISOString(),
              streaming: true,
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
            setMessages((current) =>
              current.filter((item) => item.id !== replyId)
            );
            setError(event.error || "SALLY returned an empty response.");
          } else {
            patchReply({
              id: `assistant-${event.task_id}`,
              message_id: event.message_id,
              content: event.answer,
              streaming: false,
              agent_name: event.agent_name,
              route: event.route,
              elapsed_ms: event.elapsed_ms,
              trace: event.trace,
            });
          }
        } else if (event.type === "error") {
          throw new Error(event.detail);
        }
      });
    } catch (err) {
      if (err.name === "AbortError") {
        patchReply({ streaming: false, stopped: true });
      } else {
        setError(err.message);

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
      if (!TOUCH) textareaRef.current?.focus();

      loadConversations()
        .then((list) => {
          const match = list.find((item) => item.id === activeId);
          if (match) setConversationTitle(match.title);
        })
        .catch(() => {});
    }
  };

  const copyMessage = async (item) => {
    try {
      await navigator.clipboard.writeText(item.content);
      setCopiedId(item.id);
      window.setTimeout(
        () => setCopiedId((current) => (current === item.id ? null : current)),
        1400
      );
    } catch {
      setError("Clipboard access is unavailable.");
    }
  };

  const tabs = [
    ["chat", "Chat"],
    ["tasks", "Tasks"],
    ["brain", "Brain"],
    ["memory", "Memory"],
    ["tools", "Tools"],
    ["system", "System"],
    ["settings", "Settings"],
    ["help", "Help"],
  ];

  const commands = [
    { name: "help", hint: "What SALLY can do and how to ask", run: () => setView("help") },
    { name: "task", hint: "Start work in the background, one job per line", run: writeTask },
    { name: "brain", hint: "Open the notes your agents share", run: () => setView("brain") },
    { name: "new", hint: "Start a new conversation", run: newConversation },
    { name: "history", hint: "Open conversation history", run: () => setSidebarOpen(true) },
    { name: "memory", hint: "See and manage what SALLY remembers", run: () => setView("memory") },
    { name: "tools", hint: "List the tools SALLY can use", run: () => setView("tools") },
    { name: "system", hint: "Model and machine details", run: () => setView("system") },
    { name: "settings", hint: "Change the model and other settings", run: () => setView("settings") },
    {
      name: "theme",
      hint: "Switch between light and dark",
      run: () => setTheme((current) => (current === "dark" ? "light" : "dark")),
    },
  ];

  const slashQuery =
    view === "chat" && /^\/[a-z]*$/i.test(message)
      ? message.slice(1).toLowerCase()
      : null;
  const menuItems =
    slashQuery === null
      ? []
      : commands.filter((command) => command.name.startsWith(slashQuery));
  const menuOpen = menuItems.length > 0 && !menuDismissed;
  const activeIndex = Math.min(menuIndex, Math.max(0, menuItems.length - 1));

  const runCommand = (command) => {
    setMessage("");
    setMenuIndex(0);
    command.run();
  };

  const toggleDetails = (id) =>
    setOpenDetails((current) => (current === id ? null : id));

  const tryExample = (example) => {
    setView("chat");
    sendMessage(example);
  };

  const prettyName = (name) =>
    name.replace(/_/g, " ").replace(/^./, (char) => char.toUpperCase());

  const stateLabel =
    online === false ? "Offline" : health?.status === "ok" ? "Ready" : "Connecting";
  const dotClass = `dot ${online === false ? "off" : online ? "on" : ""}`;
  const awaitingFirstToken = busy && !messages.some((item) => item.streaming);

  return (
    <div className="shell">
      <header className="bar">
        <button
          className="ghost"
          onClick={() => setSidebarOpen(true)}
          aria-label="Conversation history"
          title="History"
        >
          <History size={18} />
        </button>

        <div className="brand">
          <strong>SALLY</strong>
          <span className="state" title={stateLabel}>
            <span className={dotClass} />
            <em>{stateLabel}</em>
          </span>
        </div>

        <nav className="tabs" aria-label="Sections">
          {tabs.map(([key, label]) => (
            <button
              key={key}
              className={view === key ? "tab on" : "tab"}
              aria-current={view === key ? "page" : undefined}
              onClick={() => setView(key)}
            >
              {label}
              {key === "tasks" && activeCount(tasks) > 0 && (
                <span className="count" aria-label={`${activeCount(tasks)} in progress`}>
                  {activeCount(tasks)}
                </span>
              )}
            </button>
          ))}
        </nav>

        <div className="bar-actions">
          <button
            className="ghost"
            onClick={() => setTheme(theme === "dark" ? "light" : "dark")}
            aria-label="Toggle dark mode"
            title="Toggle theme"
          >
            {theme === "dark" ? <Sun size={18} /> : <Moon size={18} />}
          </button>
          <button
            className="ghost"
            onClick={newConversation}
            aria-label="New conversation"
            title="New conversation"
          >
            <Plus size={19} />
          </button>
        </div>
      </header>

      {sidebarOpen && (
        <div className="scrim" onClick={() => setSidebarOpen(false)} />
      )}

      <aside
        className={sidebarOpen ? "drawer open" : "drawer"}
        aria-hidden={!sidebarOpen}
      >
        <div className="drawer-head">
          <strong>Conversations</strong>
          <button
            className="ghost"
            onClick={() => setSidebarOpen(false)}
            aria-label="Close history"
          >
            <X size={18} />
          </button>
        </div>

        <button className="primary wide" onClick={newConversation}>
          <Plus size={16} /> New conversation
        </button>

        <ul className="history">
          {conversations.length === 0 && (
            <li className="muted pad">Nothing saved yet.</li>
          )}
          {conversations.map((conversation) => (
            <li key={conversation.id}>
              <button
                className={
                  conversation.id === conversationId ? "row current" : "row"
                }
                onClick={() => openConversation(conversation.id)}
                tabIndex={sidebarOpen ? 0 : -1}
              >
                <span>{conversation.title}</span>
                <small>{formatDate(conversation.updated_at)}</small>
              </button>
              <button
                className="ghost del"
                onClick={() => deleteConversation(conversation)}
                aria-label={`Delete ${conversation.title}`}
                tabIndex={sidebarOpen ? 0 : -1}
              >
                <Trash2 size={15} />
              </button>
            </li>
          ))}
        </ul>

        <p className="muted foot">
          Stored locally on this machine · {userId.slice(0, 8)}…
        </p>
      </aside>

      {error && (
        <div className="notice" role="alert">
          <span>{error}</span>
          <button className="ghost" onClick={() => setError("")} aria-label="Dismiss">
            <X size={15} />
          </button>
        </div>
      )}

      {view === "brain" && <BrainPage api={api} onError={setError} />}

      {view === "tasks" && (
        <TasksPage tasks={tasks} onStop={stopTask} onNew={writeTask} />
      )}

      {view === "chat" && (
        <main className="chat">
          <div className="scroller" ref={scrollRef} onScroll={handleScroll}>
            <div className="column" role="log" aria-live="polite" aria-label="Conversation">
              {messages.length === 0 && !busy ? (
                <div className="hello">
                  <h1>Good to see you.</h1>
                  <p>
                    Just talk to me. I'll work out when you're chatting, asking
                    for something exact, or telling me something to remember.
                  </p>
                  <div className="starters">
                    {STARTERS.map((prompt) => (
                      <button key={prompt} onClick={() => sendMessage(prompt)}>
                        {prompt}
                      </button>
                    ))}
                  </div>
                  <button className="linkish" onClick={() => setView("help")}>
                    See everything SALLY can do →
                  </button>
                </div>
              ) : (
                <>
                  {conversationId && (
                    <h2 className="title">{conversationTitle}</h2>
                  )}

                  {messages.map((item) =>
                    item.role === "user" ? (
                      <div className="turn user" key={item.id}>
                        <div className="pill">
                          <MessageContent text={item.content} />
                        </div>
                      </div>
                    ) : (
                      <div className="turn assistant" key={item.id}>
                        <div className="who">S</div>
                        <div className="body">
                          <div className="text">
                            <MessageContent
                              text={item.content}
                              streaming={item.streaming}
                            />
                          </div>

                          {tasks
                            .filter(
                              (task) =>
                                task.message_id != null &&
                                task.message_id === (item.message_id ?? item.id)
                            )
                            .reverse()
                            .map((task) => (
                              <TaskCard key={task.id} task={task} onStop={stopTask} />
                            ))}

                          {openDetails === item.id && item.trace && (
                            <TraceDetails trace={item.trace} />
                          )}

                          {!item.streaming && (
                            <div className="meta">
                              <span>{formatTime(item.created_at)}</span>
                              {routeLabel(item.route) && (
                                <span className="tag">{routeLabel(item.route)}</span>
                              )}
                              {item.elapsed_ms != null && (
                                <span>{formatElapsed(item.elapsed_ms)}</span>
                              )}
                              {item.stopped && <span>Stopped</span>}
                              {item.trace && (
                                <button
                                  className="link"
                                  onClick={() => toggleDetails(item.id)}
                                  aria-expanded={openDetails === item.id}
                                >
                                  {openDetails === item.id ? "Hide details" : "Details"}
                                </button>
                              )}
                              <button
                                className="link"
                                onClick={() => copyMessage(item)}
                              >
                                {copiedId === item.id ? (
                                  <>
                                    <Check size={13} /> Copied
                                  </>
                                ) : (
                                  <>
                                    <Copy size={13} /> Copy
                                  </>
                                )}
                              </button>
                            </div>
                          )}
                        </div>
                      </div>
                    )
                  )}

                  {awaitingFirstToken && <Thinking />}
                </>
              )}
            </div>
          </div>

          <div className="dock">
            {menuOpen && (
              <ul className="slash" role="listbox" aria-label="Commands">
                {menuItems.map((command, index) => (
                  <li
                    key={command.name}
                    role="option"
                    aria-selected={index === activeIndex}
                  >
                    <button
                      className={index === activeIndex ? "on" : ""}
                      onMouseDown={(event) => {
                        event.preventDefault();
                        runCommand(command);
                      }}
                    >
                      <code>/{command.name}</code>
                      <span>{command.hint}</span>
                    </button>
                  </li>
                ))}
              </ul>
            )}
            <div className="composer">
              <textarea
                ref={textareaRef}
                value={message}
                onChange={(event) => {
                  setMessage(event.target.value);
                  setMenuIndex(0);
                  setMenuDismissed(false);
                }}
                onKeyDown={(event) => {
                  if (menuOpen) {
                    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
                      event.preventDefault();
                      const step = event.key === "ArrowDown" ? 1 : -1;
                      setMenuIndex(
                        (activeIndex + step + menuItems.length) % menuItems.length
                      );
                      return;
                    }

                    if (event.key === "Enter" || event.key === "Tab") {
                      event.preventDefault();
                      runCommand(menuItems[activeIndex]);
                      return;
                    }

                    if (event.key === "Escape") {
                      event.preventDefault();
                      setMenuDismissed(true);
                      return;
                    }
                  }

                  if (
                    event.key === "Enter" &&
                    !event.shiftKey &&
                    slashQuery !== null &&
                    menuItems.length === 0
                  ) {
                    event.preventDefault();
                    setError(
                      `Unknown command "/${slashQuery}". Type / to see the commands.`
                    );
                    return;
                  }

                  if (
                    event.key === "Enter" &&
                    !TOUCH &&
                    !event.shiftKey &&
                    !event.nativeEvent.isComposing
                  ) {
                    event.preventDefault();
                    sendMessage();
                  }
                }}
                placeholder={busy ? "SALLY is replying…" : "Message SALLY"}
                rows={1}
                aria-label="Message SALLY"
              />
              {busy ? (
                <button
                  className="send stop"
                  onClick={stopGenerating}
                  aria-label="Stop generating"
                  title="Stop"
                >
                  <Square size={14} fill="currentColor" />
                </button>
              ) : (
                <button
                  className="send"
                  onClick={() => sendMessage()}
                  disabled={!message.trim()}
                  aria-label="Send message"
                >
                  <ArrowUp size={18} />
                </button>
              )}
            </div>
            <p className="hint">
              Enter to send · Shift + Enter for a new line · Type / for commands
            </p>
          </div>
        </main>
      )}

      {view === "memory" && (
        <main className="page">
          <h1>Memory</h1>
          <p className="muted">What SALLY has saved. Forget anything you don't want kept.</p>

          <form
            className="search"
            onSubmit={(event) => {
              event.preventDefault();
              loadMemories().catch((err) => setError(err.message));
            }}
          >
            <Search size={16} />
            <input
              value={memoryQuery}
              onChange={(event) => setMemoryQuery(event.target.value)}
              placeholder="Search memory"
              aria-label="Search memory"
            />
            {memoryQuery && (
              <button
                type="button"
                className="ghost"
                onClick={() => setMemoryQuery("")}
                aria-label="Clear search"
              >
                <X size={14} />
              </button>
            )}
          </form>

          {memories.length === 0 ? (
            <p className="empty">
              {memoryQuery.trim()
                ? "No matching memories."
                : "No memories yet. Saved facts and preferences will appear here."}
            </p>
          ) : (
            <ul className="list">
              {memories.map((memory) => (
                <li key={memory.id}>
                  <div>
                    <p>{memory.content}</p>
                    <small>
                      <span className="chip">{memory.type}</span>
                      {formatDate(memory.created_at)} · importance{" "}
                      {Math.round(memory.importance * 100)}%
                    </small>
                  </div>
                  <button
                    className="ghost danger"
                    onClick={() => forgetMemory(memory)}
                    aria-label="Forget this memory"
                    title="Forget"
                  >
                    <Trash2 size={15} />
                  </button>
                </li>
              ))}
            </ul>
          )}
        </main>
      )}

      {view === "tools" && (
        <main className="page">
          <h1>Tools</h1>
          <p className="muted">What SALLY can do on its own, right now.</p>

          {tools.length === 0 ? (
            <p className="empty">No tools reported.</p>
          ) : (
            <ul className="list">
              {tools.map((tool) => (
                <li key={tool.name}>
                  <div>
                    <p>
                      <strong>{tool.name}</strong>
                      <span className="chip">{tool.safety}</span>
                    </p>
                    <small>{tool.description}</small>
                    <small>
                      {tool.requires_inference
                        ? "Verified result, explained by the model"
                        : "Deterministic"}
                    </small>
                  </div>
                </li>
              ))}
            </ul>
          )}
        </main>
      )}

      {view === "system" && (
        <main className="page">
          <h1>System</h1>
          <p className="muted">
            {shortModel(stats?.model)} · SALLY v{health?.version ?? "—"}
          </p>

          <dl className="facts">
            {[
              ["CPU", stats ? `${stats.cpu_percent}%` : "—"],
              ["RAM", stats ? `${stats.ram_used_gb} / ${stats.ram_total_gb} GB` : "—"],
              ["Disk", stats ? `${stats.disk_percent}% used` : "—"],
              ["Memory database", stats ? `${stats.memory_db_mb} MB` : "—"],
              ["Context window", stats ? `${stats.context_tokens} tokens` : "—"],
              ["Web port", stats?.web_port ?? 5678],
              ["Gateway", stateLabel],
            ].map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{formatRuntime(value)}</dd>
              </div>
            ))}
          </dl>

          <button
            className="secondary"
            onClick={loadEverything}
          >
            Refresh
          </button>
        </main>
      )}


      {view === "settings" && (
        <main className="page">
          <h1>Settings</h1>
          <p className="muted">
            Saved to your <code className="inline-code">.env</code> file. Changes apply after a restart.
          </p>

          {!settingsData ? (
            <p className="empty">Loading…</p>
          ) : (
            <>
              {(settingsData.restart_required || settingsNote) && (
                <div className="restart-banner" role="status">
                  <span>{settingsNote || "Some saved settings are waiting for a restart."}</span>
                  {settingsData.restart_required && (
                    <button className="primary" onClick={restartSally} disabled={restarting}>
                      {restarting ? "Restarting…" : "Restart now"}
                    </button>
                  )}
                </div>
              )}

              {settingsData.groups.map((group) => (
                <section className="help" key={group.name}>
                  <h2>{group.name}</h2>
                  <div className="settings-group">
                    {group.fields.map((field) => (
                      <SettingField
                        key={field.key}
                        field={field}
                        models={settingsData.models}
                        value={draft[field.key] ?? field.value}
                        onChange={(next) => changeSetting(field.key, next)}
                      />
                    ))}
                  </div>
                </section>
              ))}

              <p className="muted locked-note">
                Not editable here, for safety: {settingsData.locked.join(", ")}. Edit{" "}
                <code className="inline-code">.env</code> by hand to change who can reach SALLY.
              </p>

              <div className="savebar">
                <span className="muted">
                  {Object.keys(draft).length
                    ? `${Object.keys(draft).length} unsaved change${Object.keys(draft).length === 1 ? "" : "s"}`
                    : "No changes"}
                </span>
                <button
                  className="secondary"
                  onClick={() => setDraft({})}
                  disabled={Object.keys(draft).length === 0}
                >
                  Discard
                </button>
                <button
                  className="primary"
                  onClick={saveSettings}
                  disabled={Object.keys(draft).length === 0 || savingSettings}
                >
                  {savingSettings ? "Saving…" : "Save"}
                </button>
              </div>
            </>
          )}
        </main>
      )}

      {view === "help" && (
        <main className="page">
          <h1>How to use SALLY</h1>
          <p className="muted">Click any example to try it right away.</p>

          {!helpData ? (
            <p className="empty">Loading…</p>
          ) : (
            <>
              <section className="help">
                <h2>Just talk</h2>
                <p>
                  No commands needed. Write the way you would to a person and
                  SALLY works out whether you're chatting, asking for something
                  exact, or telling her something to remember. Free
                  conversation runs on a small local model, so double-check
                  facts that matter.
                </p>
              </section>

              {helpData.memory && (
                <section className="help">
                  <h2>
                    Memory <small>she remembers what you tell her</small>
                  </h2>
                  <p>{helpData.memory.description}</p>
                  <p className="say-label">Say it your way, for example:</p>
                  <ul className="say">
                    {helpData.memory.say.map((phrase) => (
                      <li key={phrase}>{phrase}</li>
                    ))}
                  </ul>
                  <div className="examples">
                    {helpData.memory.examples.map((example) => (
                      <button
                        key={example}
                        className="example"
                        onClick={() => tryExample(example)}
                        disabled={busy}
                      >
                        {example}
                      </button>
                    ))}
                  </div>
                </section>
              )}

              <section className="help">
                <h2>
                  Tools <small>instant, exact answers</small>
                </h2>
                <ul className="list">
                  {helpData.tools.map((tool) => (
                    <li key={tool.name}>
                      <div>
                        <p>
                          <strong>{prettyName(tool.name)}</strong>
                        </p>
                        <small>{tool.description}</small>
                        <div className="examples">
                          {tool.examples.map((example) => (
                            <button
                              key={example}
                              className="example"
                              onClick={() => tryExample(example)}
                              disabled={busy}
                            >
                              {example}
                            </button>
                          ))}
                        </div>
                      </div>
                    </li>
                  ))}
                </ul>
              </section>

              <section className="help">
                <h2>
                  Agents <small>several steps, so slower</small>
                </h2>
                <ul className="list">
                  {helpData.agents.map((agent) => (
                    <li key={agent.name}>
                      <div>
                        <p>
                          <strong>{agent.title}</strong>
                        </p>
                        <small>{agent.description}</small>
                        <div className="examples">
                          {agent.examples.map((example) => (
                            <button
                              key={example}
                              className="example"
                              onClick={() => tryExample(example)}
                              disabled={busy}
                            >
                              {example}
                            </button>
                          ))}
                        </div>
                      </div>
                    </li>
                  ))}
                </ul>
              </section>

              <section className="help">
                <h2>
                  Commands <small>type / in the message box</small>
                </h2>
                <ul className="list">
                  {commands.map((command) => (
                    <li key={command.name}>
                      <div>
                        <p>
                          <code className="inline-code">/{command.name}</code>
                        </p>
                        <small>{command.hint}</small>
                      </div>
                      <button
                        className="secondary"
                        onClick={() => {
                          setView("chat");
                          command.run();
                        }}
                      >
                        Run
                      </button>
                    </li>
                  ))}
                </ul>
              </section>

              <section className="help">
                <h2>Tips</h2>
                <ul className="tips">
                  {helpData.tips.map((tip) => (
                    <li key={tip}>{tip}</li>
                  ))}
                </ul>
              </section>
            </>
          )}
        </main>
      )}
    </div>
  );
}

export default App;
