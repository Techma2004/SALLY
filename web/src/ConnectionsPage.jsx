// Services that Sally's model can use through MCP. Only the Android app has
// this page for now.
import { useContext, useEffect, useState } from "react";
import { ChevronLeft, ChevronRight, KeyRound, LogIn, Plus } from "lucide-react";
import { api, post } from "./lib.js";
import { PHONE } from "./phone.js";
import { Loading, Panel, Shell } from "./ui.jsx";

// A short start, with the address each maker gives in its own documentation.
const KNOWN = [
  { name: "Microsoft Learn", address: "https://learn.microsoft.com/api/mcp", about: "Search Microsoft's documentation", how: "open" },
  { name: "Context7", address: "https://mcp.context7.com/mcp", about: "Documentation of programming libraries", how: "open" },
  { name: "DeepWiki", address: "https://mcp.deepwiki.com/mcp", about: "Questions about public GitHub projects", how: "open" },
  { name: "Todoist", address: "https://ai.todoist.net/mcp", about: "Your tasks and projects", how: "account" },
  { name: "Notion", address: "https://mcp.notion.com/mcp", about: "Your pages and databases", how: "account" },
  { name: "Linear", address: "https://mcp.linear.app/mcp", about: "Issues and projects of your team", how: "account" },
  { name: "GitHub", address: "https://api.githubcopilot.com/mcp/", about: "Repositories, issues and pull requests", how: "key" },
];
const HOW = { open: "No sign-in", account: "You sign in on its own page", key: "Needs an access token from its settings" };
const NEW = { name: "", address: "", key: "" };

const stateOf = (server) => {
  if (!server.on) return "Off";
  if (server.state === "signing-in") return "Waiting for you in the browser";
  if (server.state === "sign-in") return "Needs you to sign in";
  if (server.state === "ready") return `${server.tools.filter((tool) => tool.on).length} tools on`;
  return "Not working";
};

function Switch({ label, about, on, onChange }) {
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

function Server({ server, busy, word, onBack, change, signIn, test, remove }) {
  return (
    <>
      <button className="quiet" onClick={onBack}>
        <ChevronLeft size={18} aria-hidden="true" /> All connections
      </button>
      <h3 className="server-name">{server.name}</h3>
      <p className="muted">{server.address}</p>
      {server.trouble && <p className="problem">{server.trouble}</p>}
      {word && <p className={word.good ? "worked enter" : "problem enter"} role="status">{word.text}</p>}
      {server.state === "signing-in" && <p role="status">Finish the sign-in in your browser, then come back here.</p>}

      <div className="actions">
        {server.state !== "ready" && server.how !== "key" && (
          <button className="primary" onClick={() => signIn(server)} disabled={busy}>
            <LogIn size={16} aria-hidden="true" /> {server.state === "signing-in" ? "Open the page again" : "Sign in"}
          </button>
        )}
        <button className="secondary" onClick={() => test(server)} disabled={busy}>
          {busy ? "Trying…" : "Test"}
        </button>
        <button className="secondary" onClick={() => remove(server)} disabled={busy}>
          Remove
        </button>
      </div>

      <Switch label="Use it in chats" on={server.on} onChange={(on) => change(server, { on })} />
      {server.tools.length > 0 && <h3 className="server-name">Its tools</h3>}
      {server.tools.map((tool) => (
        <Switch
          key={tool.name}
          label={tool.title}
          about={`${tool.reads ? "Only reads, so it runs by itself." : "Asks you each time."} ${tool.about.slice(0, 160)}`}
          on={tool.on}
          onChange={(on) => change(server, { tool: { name: tool.name, on } })}
        />
      ))}
    </>
  );
}

export function ConnectionsPage({ model, ask, onError }) {
  const { openLink } = useContext(Shell);
  const [servers, setServers] = useState(null);
  const [openId, setOpenId] = useState(null);
  const [form, setForm] = useState(null);
  const [busy, setBusy] = useState("");
  const [word, setWord] = useState(null);

  const read = () => api("/connections").then((next) => setServers(next.servers), (err) => onError(err.message));
  const waits = servers?.some((server) => server.state === "signing-in");

  useEffect(() => {
    read();
    const back = () => !document.hidden && read();
    document.addEventListener("visibilitychange", back);
    return () => document.removeEventListener("visibilitychange", back);
  }, []);
  useEffect(() => {
    if (!waits) return undefined;
    const timer = window.setInterval(read, 1500);
    return () => window.clearInterval(timer);
  }, [waits]);

  if (!servers) return <Loading rows={4} />;

  const run = async (what, call) => {
    setBusy(what);
    setWord(null);
    try {
      return await call();
    } catch (err) {
      setWord({ text: err.message });
      return null;
    } finally {
      setBusy("");
      read();
    }
  };
  const path = (server) => `/connections/${encodeURIComponent(server.id)}`;

  const signIn = (server) =>
    run("sign-in", async () => {
      const { open, host } = await api(`${path(server)}/sign-in`, { method: "POST" });
      const yes = await ask({
        title: `Sign in at ${host}?`,
        text: `Your browser opens ${server.name}'s own page. Check there what Sally may do. Your password never comes to Sally.`,
        action: "Open the page",
      });
      if (yes) (PHONE ? PHONE.open(open) : openLink(open));
    });
  const add = async (values) => {
    const added = await run(values.address, () => post("/connections", values));
    if (!added) return;
    setForm(null);
    setOpenId(added.id);
    if (added.state === "sign-in") await signIn(added);
  };
  const test = (server) =>
    run("test", async () => {
      const next = await api(`${path(server)}/test`, { method: "POST" });
      setWord({ good: true, text: `${next.name} answers, with ${next.tools.length} tools.` });
    });
  const change = (server, values) => run("change", () => post(path(server), values, "PATCH"));
  const remove = async (server) => {
    const yes = await ask({
      title: `Remove ${server.name}?`,
      text: "Sally forgets its key and its tools. To take the key back for good, also remove Sally in that service's own settings.",
      action: "Remove it",
    });
    if (!yes) return;
    setOpenId(null);
    run("remove", () => api(path(server), { method: "DELETE" }));
  };

  const shown = servers.find((server) => server.id === openId);
  if (shown) {
    return (
      <Panel>
        <Server
          server={shown}
          busy={Boolean(busy) && busy !== "change"}
          word={word}
          onBack={() => {
            setOpenId(null);
            setWord(null);
          }}
          change={change}
          signIn={signIn}
          test={test}
          remove={remove}
        />
      </Panel>
    );
  }

  const left = KNOWN.filter((known) => !servers.some((server) => server.address === known.address));
  return (
    <Panel about="Connect services, and Sally can use their tools in a chat. Reading runs by itself. Anything that changes something asks you first.">
      {!model?.connected && <p className="problem">Sally needs a model before she can use these. Add one under Sally&rsquo;s model.</p>}
      {word && <p className={word.good ? "worked enter" : "problem enter"} role="alert">{word.text}</p>}

      {servers.length > 0 && (
        <ul className="lines">
          {servers.map((server) => (
            <li key={server.id}>
              <button className="line" onClick={() => setOpenId(server.id)}>
                <span>
                  <strong>{server.name}</strong>
                  <small>{stateOf(server)}</small>
                </span>
                <ChevronRight size={18} aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}

      {form ? (
        <form
          autoComplete="off"
          onSubmit={(event) => {
            event.preventDefault();
            add(form);
          }}
        >
          <h3 className="server-name">{form.known ? form.name : "Another MCP server"}</h3>
          {!form.known && (
            <>
              <label className="field">
                Name
                <input value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} placeholder="What you call it" />
              </label>
              <label className="field">
                Address
                <input
                  value={form.address}
                  onChange={(event) => setForm({ ...form, address: event.target.value })}
                  placeholder="https://…/mcp"
                  inputMode="url"
                  autoCapitalize="none"
                  spellCheck={false}
                />
              </label>
            </>
          )}
          <label className="field">
            {form.known ? "Access token" : "Access token, only if it gives you one"}
            <input
              type="password"
              value={form.key}
              onChange={(event) => setForm({ ...form, key: event.target.value })}
              placeholder="Paste it here"
              autoComplete="off"
            />
          </label>
          <p className="muted foot">
            Connect only services you trust: they see what Sally asks them. Without a token, Sally
            offers to sign in when the service wants that.
          </p>
          <div className="actions">
            <button className="primary" disabled={Boolean(busy) || !form.address.trim() || (form.known && !form.key.trim())}>
              {busy ? "Connecting…" : "Connect"}
            </button>
            <button type="button" className="secondary" onClick={() => setForm(null)}>
              Not now
            </button>
          </div>
        </form>
      ) : (
        <>
          <h3 className="server-name">Add a service</h3>
          <ul className="lines">
            {left.map((known) => (
              <li key={known.name}>
                <button
                  className="line"
                  disabled={Boolean(busy)}
                  onClick={() => (known.how === "key" ? setForm({ ...NEW, ...known, known: true }) : add({ ...NEW, name: known.name, address: known.address }))}
                >
                  {known.how === "key" ? <KeyRound size={20} aria-hidden="true" /> : <Plus size={20} aria-hidden="true" />}
                  <span>
                    <strong>{busy === known.address ? `Connecting ${known.name}…` : known.name}</strong>
                    <small>
                      {known.about}. {HOW[known.how]}.
                    </small>
                  </span>
                </button>
              </li>
            ))}
            <li>
              <button className="line" onClick={() => setForm(NEW)}>
                <Plus size={20} aria-hidden="true" />
                <span>
                  <strong>Another MCP server</strong>
                  <small>By its https address. Ones that run as a program need Sally on your PC.</small>
                </span>
              </button>
            </li>
          </ul>
        </>
      )}

      <p className="muted foot">
        What a tool reads goes to your model{model?.connected ? ` at ${model.host}` : ""}, so it can answer
        you. Some services only let in apps they&rsquo;ve approved: Sally tells you when that happens.
      </p>
    </Panel>
  );
}
