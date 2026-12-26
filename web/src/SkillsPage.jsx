// Skills and plugins. Only the Android app has this page for now.
import { useEffect, useState } from "react";
import { ChevronLeft, ChevronRight, FileText, Link, Package, PenLine, Search } from "lucide-react";
import { api, post } from "./lib.js";
import { Rich } from "./Rich.jsx";
import { Loading, Panel, Switch } from "./ui.jsx";

const PLACES = [
  ["Skills by Anthropic", "https://github.com/anthropics/skills", "Example skills. Some have a licence that keeps them out of other apps."],
  ["Plugins by Anthropic and partners", "https://github.com/anthropics/claude-plugins-official", "Made for Claude Code. Sally uses the skills and online connections in them."],
];
const NEW = { name: "", about: "", text: "" };
const list = (words) => words.join(", ");

/** One fact about what you're about to install. */
const Fact = ({ name, children }) => (
  <p className="fact">
    <strong>{name}</strong>
    <span>{children}</span>
  </p>
);

/** A skill's text, which you can open before you install it. */
function Inside({ skill }) {
  return (
    <details className="inside">
      <summary>{skill.name}</summary>
      <p className="muted">{skill.about}</p>
      <Rich text={skill.text} />
    </details>
  );
}

/** Everything that a skill or plugin holds, before any of it goes in. */
function Preview({ kind, thing, update, busy, onInstall, onBack }) {
  const skills = kind === "plugin" ? thing.skills : [thing];
  const programs = skills.some((skill) => skill.left.length > 0);
  const wants = skills.map((skill) => skill.tools).filter(Boolean);
  return (
    <Panel>
      <button className="quiet" onClick={onBack}>
        <ChevronLeft size={18} aria-hidden="true" /> Back
      </button>
      <h3 className="server-name">{thing.name}</h3>
      <p>{thing.about}</p>

      <Fact name="From">{thing.source}</Fact>
      <Fact name="Licence">{thing.licence}</Fact>
      {kind === "plugin" && <Fact name="Skills">{thing.skills.length ? list(thing.skills.map((skill) => skill.name)) : "None"}</Fact>}
      {kind === "skill" && thing.files.length > 0 && <Fact name="Files">{list(thing.files)}</Fact>}
      {thing.servers?.length > 0 && (
        <Fact name="Connects to">{list(thing.servers.map((server) => `${server.name} at ${server.address}`))}</Fact>
      )}
      {wants.length > 0 && <Fact name="Tools it names">{list(wants)}. Sally&rsquo;s own rules still decide what runs.</Fact>}
      {kind === "plugin" && thing.left.length > 0 && <Fact name="Left out here">{list(thing.left)}</Fact>}
      {kind === "skill" && thing.left.length > 0 && <Fact name="Left out here">{list(thing.left)}</Fact>}

      {programs && (
        <p className="muted">
          Parts of it run as programs, which needs Sally on your PC. On this phone she only follows
          the written instructions, so it may not do everything it says.
        </p>
      )}
      {skills.length > 0 && <h3 className="server-name">Read it first</h3>}
      {skills.map((skill) => (
        <Inside key={skill.name} skill={skill} />
      ))}

      {thing.closed && <p className="problem">Its licence doesn&rsquo;t allow a copy in other apps, so Sally can&rsquo;t install it.</p>}
      {thing.empty && <p className="problem">There is nothing in it that works on a phone.</p>}
      {!thing.closed && !thing.empty && (
        <>
          <p className="muted foot">
            Install only what you trust: its words steer Sally while she does that kind of work. It
            stays at this version until you say yes to a newer one.
          </p>
          <div className="actions">
            <button className="primary" onClick={onInstall} disabled={busy}>
              {busy ? "Installing…" : update ? "Install the newer version" : "Install"}
            </button>
          </div>
        </>
      )}
    </Panel>
  );
}

export function SkillsPage({ model, ask, onError }) {
  const [data, setData] = useState(null);
  const [view, setView] = useState(null);
  const [link, setLink] = useState("");
  const [find, setFind] = useState("");
  const [busy, setBusy] = useState("");
  const [word, setWord] = useState(null);

  const read = () => api("/skills").then(setData, (err) => onError(err.message));
  useEffect(() => {
    read();
  }, []);

  if (!data) return <Loading rows={4} />;

  const go = (next) => {
    setView(next);
    setWord(null);
    setFind("");
  };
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

  const show = (found, from, back) => {
    if (found.choices) go({ page: "choices", choices: found.choices });
    else go({ page: "preview", kind: found.plugin ? "plugin" : "skill", thing: found.plugin ?? found.skill, link: from, ...back });
  };
  const look = async (address, back) => {
    const found = await run(address, () => post("/skills/look", { link: address }));
    if (found) show(found, address, back);
  };
  const install = async () => {
    const { thing, link: from } = view;
    const done = await run("install", () => post("/skills/install", { link: from, mark: thing.mark }));
    if (!done) return;
    go(null);
    setLink("");
    setWord({ good: true, text: [`${done.name} is installed.`, ...(done.words ?? [])].join(" ") });
  };
  const newer = async (kind, thing) => {
    const found = await run("newer", () => api(`/${kind}s/${thing.id}/newer`, { method: "POST" }));
    if (found?.same) setWord({ good: true, text: "You have the newest version." });
    else if (found) show(found, thing.source, { update: true, back: view });
  };
  const remove = async (kind, thing) => {
    const yes = await ask({
      title: `Remove ${thing.name}?`,
      text: kind === "plugin" ? "Its skills and the connections it added go too." : "Sally forgets this skill.",
      action: "Remove it",
    });
    if (yes && (await run("remove", () => api(`/${kind}s/${thing.id}`, { method: "DELETE" })))) go(null);
  };
  const save = async (event) => {
    event.preventDefault();
    const { id, draft } = view;
    if (await run("save", () => post(id ? `/skills/${id}` : "/skills", draft, id ? "PUT" : "POST"))) go(null);
  };
  const file = async () => {
    const done = await run("file", () => api("/skills/file", { method: "POST" }));
    if (done && !done.cancelled) setWord({ good: true, text: `${done.name} is added.` });
  };
  const switchTo = (skill, on) => run("switch", () => post(`/skills/${skill.id}`, { on }, "PATCH"));

  const note = word && <p className={word.good ? "worked enter" : "problem enter"} role="status">{word.text}</p>;

  if (view?.page === "preview") {
    return (
      <>
        {note}
        <Preview {...view} busy={busy === "install"} onInstall={install} onBack={() => go(view.back ?? null)} />
      </>
    );
  }

  if (view?.page === "choices") {
    const shown = view.choices.filter((choice) => choice.name.toLowerCase().includes(find.trim().toLowerCase()));
    return (
      <Panel>
        <button className="quiet" onClick={() => go(null)}>
          <ChevronLeft size={18} aria-hidden="true" /> Skills and plugins
        </button>
        {note}
        {view.choices.length > 8 && (
          <label className="field">
            Find one of the {view.choices.length}
            <input type="search" value={find} onChange={(event) => setFind(event.target.value)} placeholder="Name" />
          </label>
        )}
        <ul className="lines">
          {shown.map((choice) => (
            <li key={choice.link}>
              <button className="line" disabled={Boolean(busy)} onClick={() => look(choice.link, { back: view })}>
                <span>
                  <strong>{busy === choice.link ? `Opening ${choice.name}…` : choice.name}</strong>
                  <small>{choice.kind !== "plugin" ? "Skill" : choice.thin ? "Plugin, probably only for a computer" : "Plugin"}</small>
                </span>
                <ChevronRight size={18} aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
        {!shown.length && <p className="muted">None with that name.</p>}
      </Panel>
    );
  }

  if (view?.page === "write") {
    const { draft } = view;
    const set = (key) => (event) => setView({ ...view, draft: { ...draft, [key]: event.target.value } });
    return (
      <Panel>
        <button className="quiet" onClick={() => go(null)}>
          <ChevronLeft size={18} aria-hidden="true" /> Skills and plugins
        </button>
        {note}
        <form onSubmit={save} autoComplete="off">
          <label className="field">
            Name
            <input value={draft.name} onChange={set("name")} placeholder="birthday-cards" autoCapitalize="none" />
          </label>
          <label className="field">
            When should Sally use it?
            <input value={draft.about} onChange={set("about")} placeholder="When I ask for a birthday message" />
          </label>
          <label className="field">
            What should she do?
            <textarea rows={10} value={draft.text} onChange={set("text")} placeholder="Write it as you'd tell a friend. You can also paste a whole SKILL.md." />
          </label>
          {view.linked && <p className="muted foot">Installing a newer version later replaces what you change here.</p>}
          <div className="actions">
            <button className="primary" disabled={Boolean(busy) || !draft.text.trim()}>
              {busy ? "Saving…" : "Save"}
            </button>
          </div>
        </form>
      </Panel>
    );
  }

  const kind = view?.page;
  const thing = kind && data[`${kind}s`].find((one) => one.id === view.id);
  if (thing) {
    const its = kind === "plugin" ? data.skills.filter((skill) => skill.plugin === thing.id) : [];
    return (
      <Panel>
        <button className="quiet" onClick={() => go(null)}>
          <ChevronLeft size={18} aria-hidden="true" /> Skills and plugins
        </button>
        <h3 className="server-name">{thing.name}</h3>
        <p>{thing.about}</p>
        {note}
        {thing.source && <Fact name="From">{thing.source}</Fact>}
        <Fact name="Licence">{thing.licence}</Fact>
        {thing.left?.length > 0 && <Fact name="Left out here">{list(thing.left)}</Fact>}
        <div className="actions">
          {thing.source && !thing.plugin && (
            <button className="secondary" onClick={() => newer(kind, thing)} disabled={Boolean(busy)}>
              {busy === "newer" ? "Looking…" : "Look for a newer version"}
            </button>
          )}
          {kind === "skill" && (
            <button
              className="secondary"
              onClick={() => go({ page: "write", id: thing.id, linked: Boolean(thing.source), draft: { name: thing.name, about: thing.about, text: thing.text } })}
            >
              Edit
            </button>
          )}
          {!thing.plugin && (
            <button className="secondary" onClick={() => remove(kind, thing)} disabled={Boolean(busy)}>
              Remove
            </button>
          )}
        </div>
        {kind === "skill" && <Switch label="Use it in chats" on={thing.on} onChange={(on) => switchTo(thing, on)} />}
        {its.map((skill) => (
          <Switch key={skill.id} label={skill.name} about={skill.about.slice(0, 160)} on={skill.on} onChange={(on) => switchTo(skill, on)} />
        ))}
        {kind === "skill" && <Inside skill={thing} />}
      </Panel>
    );
  }

  return (
    <Panel about="A skill tells Sally how you want one kind of work done. A plugin brings skills and connections together.">
      {!model?.connected && <p className="problem">Sally needs a model before she can use these. Add one under Sally&rsquo;s model.</p>}
      {note}
      {data.plugins.length + data.skills.length > 0 && (
        <ul className="lines">
          {data.plugins.map((plugin) => (
            <li key={plugin.id}>
              <button className="line" onClick={() => go({ page: "plugin", id: plugin.id })}>
                <Package size={20} aria-hidden="true" />
                <span>
                  <strong>{plugin.name}</strong>
                  <small>Plugin</small>
                </span>
                <ChevronRight size={18} aria-hidden="true" />
              </button>
            </li>
          ))}
          {data.skills.map((skill) => (
            <li key={skill.id}>
              <button className="line" onClick={() => go({ page: "skill", id: skill.id })}>
                <span>
                  <strong>{skill.name}</strong>
                  <small>{skill.on ? skill.about.slice(0, 90) : "Off"}</small>
                </span>
                <ChevronRight size={18} aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}

      <h3 className="server-name">Add one</h3>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          look(link);
        }}
      >
        <label className="field">
          From a link
          <input value={link} onChange={(event) => setLink(event.target.value)} placeholder="https://github.com/…" inputMode="url" autoCapitalize="none" spellCheck={false} />
        </label>
        <div className="actions">
          <button className="primary" disabled={Boolean(busy) || !link.trim()}>
            <Search size={16} aria-hidden="true" /> {busy && busy === link ? "Looking…" : "See what's inside"}
          </button>
        </div>
      </form>
      <ul className="lines">
        <li>
          <button className="line" onClick={() => go({ page: "write", draft: NEW })}>
            <PenLine size={20} aria-hidden="true" />
            <span>
              <strong>Write a skill</strong>
              <small>In your own words</small>
            </span>
          </button>
        </li>
        <li>
          <button className="line" onClick={file} disabled={Boolean(busy)}>
            <FileText size={20} aria-hidden="true" />
            <span>
              <strong>Choose a file</strong>
              <small>A SKILL.md on this phone</small>
            </span>
          </button>
        </li>
        {PLACES.map(([name, address, about]) => (
          <li key={address}>
            <button className="line" onClick={() => look(address)} disabled={Boolean(busy)}>
              <Link size={20} aria-hidden="true" />
              <span>
                <strong>{busy === address ? "Looking…" : name}</strong>
                <small>{about}</small>
              </span>
            </button>
          </li>
        ))}
      </ul>
      <p className="muted foot">A skill or plugin can&rsquo;t allow a job or a tool for you. Risky steps still wait for your button.</p>
    </Panel>
  );
}
