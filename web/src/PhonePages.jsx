// Settings pages that only the Android app has.
import { useEffect, useState } from "react";
import {
  ArrowDown, ArrowUp, Bell, BookOpen, Bug, ChevronRight, Code, Download, Globe, ListChecks, MessagesSquare, Plus, RefreshCw, RotateCcw, Trash2,
} from "lucide-react";
import { api, post } from "./lib.js";
import { NOTES } from "./news.js";
import { PHONE } from "./phone.js";
import { Loading, Mark, Panel, Switch } from "./ui.jsx";

const HOME = "https://github.com/Techma2004/SALLY";
// Ways to reach the author, from phone/contact.json. An empty one doesn't show.
const CONTACT = typeof __CONTACT__ === "undefined" ? {} : __CONTACT__;
const WAYS = [
  ["github", "On GitHub", (name) => /^[\w-]+$/.test(name) && `https://github.com/${name}`],
  ["whatsapp", "On WhatsApp", (number) => /^\d{8,15}$/.test(number.replace(/[+\s-]/g, "")) && `https://wa.me/${number.replace(/\D/g, "")}`],
  ["x", "On X", (name) => /^@?\w+$/.test(name) && `https://x.com/${name.replace("@", "")}`],
  ["email", "By email", (address) => /^[\w.+-]+@[\w-]+(\.[\w-]+)+$/.test(address) && `mailto:${address}`],
].map(([key, how, link]) => [key, how, CONTACT[key]?.trim() || "", link(CONTACT[key]?.trim() || "")]).filter(([, , , link]) => link);

const size = (bytes) => `${(bytes / 1_000_000).toFixed(1)} MB`;

/** The page about updates, and ways to change it. */
function useUpdates(onError) {
  const [now, setNow] = useState(null);
  const state = now?.state;

  const call = (what) => api(`/update/${what}`, { method: "POST" }).then(setNow, (err) => onError(err.message));
  const choose = (values) => post("/update", values, "PUT").then((next) => setNow(next) ?? true, (err) => onError(err.message));
  const read = () => api("/update").then(setNow, (err) => onError(err.message));

  useEffect(() => {
    read();
    // Back from Android's own screens there may be something new to say.
    const back = () => !document.hidden && read();
    document.addEventListener("visibilitychange", back);
    return () => document.removeEventListener("visibilitychange", back);
  }, []);

  useEffect(() => {
    if (state !== "downloading") return undefined;
    const timer = window.setInterval(read, 400);
    return () => window.clearInterval(timer);
  }, [state]);

  return [now, call, choose];
}

/** What one version added and fixed, and what nobody has tried yet. */
function Note({ note, mine }) {
  return (
    <section className="note-card">
      <h3>
        Sally {note.version} {mine && <span className="chip">You have this one</span>}
      </h3>
      {[["Added", note.added], ["Fixed", note.fixed]].map(([name, lines]) => lines?.length > 0 && (
        <div key={name}>
          <h4>{name}</h4>
          <ul className="bullets">
            {lines.map((line) => <li key={line}>{line}</li>)}
          </ul>
        </div>
      ))}
      {note.untried && <p className="muted">{note.untried}</p>}
    </section>
  );
}

export function NotesPage({ health }) {
  return (
    <Panel about="What each version of Sally brought, the newest first.">
      {NOTES.map((note) => <Note key={note.version} note={note} mine={note.version === health?.version} />)}
    </Panel>
  );
}

const newer = (one, two) => {
  const [a, b] = [one, two].map((version) => version.split(".").map(Number));
  const at = a.findIndex((part, index) => part !== b[index]);
  return at >= 0 && a[at] > b[at];
};

/** Looks for a newer Sally, downloads it, and hands it to Android to install. */
export function UpdatePage({ onError, onNotes }) {
  const [now, call] = useUpdates(onError);
  const [checking, setChecking] = useState(false);
  const state = now?.state;

  const check = async () => {
    setChecking(true);
    await call("check");
    setChecking(false);
  };

  if (!now) return <Loading rows={3} />;
  const { found, had } = now;
  const share = found ? Math.min(1, had / found.size) : 0;

  return (
    <Panel about={`You have Sally ${now.version}. An update keeps your chats, jobs, notes and Mika's connection.`}>
      {found && state !== "current" && (
        <section className="group">
          <h2>Sally {found.version} is here</h2>
          {found.notes.length > 0 ? (
            found.notes.filter((note) => newer(note.version, now.version)).map((note) => <Note key={note.version} note={note} />)
          ) : (
            <ul className="bullets">
              {found.news.map((line) => <li key={line}>{line}</li>)}
            </ul>
          )}
        </section>
      )}

      {state === "downloading" && (
        <div className="download" role="progressbar" aria-label="Download" aria-valuenow={Math.round(share * 100)}>
          <span aria-hidden="true">
            <i style={{ transform: `scaleX(${share})` }} />
          </span>
          <p>
            {size(had)} of {size(found.size)}
          </p>
        </div>
      )}
      {state === "current" && <p className="worked enter" role="status">You have the newest version.</p>}
      {state === "ready" && (
        <p className="enter" role="status">
          {now.word || `Downloaded${now.from ? ` from ${now.from}` : ""} and checked. Android asks you before it installs.`}
        </p>
      )}
      {now.problem && <p className="problem enter" role="alert">{now.problem}</p>}

      <div className="actions">
        {state === "found" && (
          <button className="primary" onClick={() => call("download")}>
            Download, {size(found.size)}
          </button>
        )}
        {state === "failed" && (
          <button className="primary" onClick={() => call("download")}>
            Try again
          </button>
        )}
        {state === "ready" && (
          <button className="primary" onClick={() => call("install")}>
            Install
          </button>
        )}
        {state !== "downloading" && state !== "ready" && (
          <button className={found && state !== "current" ? "secondary" : "primary"} onClick={check} disabled={checking}>
            {checking ? "Checking…" : "Check for updates"}
          </button>
        )}
      </div>
      <button className="quiet" onClick={onNotes}>
        Release notes of every version
      </button>
      <p className="muted foot">
        {now.auto
          ? "Sally also looks once a day on Wi-Fi, because you switched auto-update on. "
          : now.tell
            ? "Sally also looks once a day and tells you when there's a newer one. You can switch that off under About Sally. "
            : "Sally looks only when you tap the button. "}
        She sends nothing about you or your phone.
      </p>
    </Panel>
  );
}

/** Where the file of an update may come from. */
export function SourcesPage({ ask, onError }) {
  const [now, call, choose] = useUpdates(onError);
  if (!now) return <Loading rows={4} />;
  const { mirrors, mirrored } = now;

  const put = (next) => choose({ mirrors: next });
  const move = (at, by) => {
    const next = [...mirrors];
    [next[at], next[at + by]] = [next[at + by], next[at]];
    put(next);
  };
  const add = async () => {
    const address = await ask({
      title: "Add a mirror", text: "Its address, to which GitHub's own is added.", action: "Add it", value: "https://", max: 200,
    });
    if (address) put([...mirrors, { address }]);
  };

  return (
    <Panel>
      <div className="lines">
        <Switch
          label="Use mirrors for downloads"
          about="When GitHub is slow, Sally tries these first."
          on={mirrored}
          onChange={(on) => choose({ mirrored: on })}
        />
      </div>
      <h3>Tried in this order, GitHub always last</h3>
      <ul className="lines">
        {mirrors.map((mirror, at) => (
          <li className={mirrored ? "source" : "source idle"} key={mirror.address}>
            <span>
              <strong>{mirror.name}</strong>
              <small>{mirror.address}</small>
            </span>
            <button className="icon" onClick={() => move(at, -1)} disabled={!at} aria-label={`Move ${mirror.name} up`}>
              <ArrowUp size={18} />
            </button>
            <button className="icon" onClick={() => move(at, 1)} disabled={at === mirrors.length - 1} aria-label={`Move ${mirror.name} down`}>
              <ArrowDown size={18} />
            </button>
            <button className="icon" onClick={() => put(mirrors.filter((one) => one !== mirror))} aria-label={`Remove ${mirror.name}`}>
              <Trash2 size={18} />
            </button>
          </li>
        ))}
        <li className="source">
          <span>
            <strong>GitHub</strong>
            <small>{now.last}</small>
          </span>
          <em className="value">Last</em>
        </li>
        <li>
          <button className="line" onClick={add}>
            <Plus size={20} aria-hidden="true" />
            <span>
              <strong>Add a mirror</strong>
            </span>
          </button>
        </li>
        <li>
          <button className="line" onClick={() => call("restore")}>
            <RotateCcw size={20} aria-hidden="true" />
            <span>
              <strong>Bring back the first list</strong>
            </span>
          </button>
        </li>
      </ul>
      <p className="muted foot">
        Mirrors are run by other people, who can see your internet address and that you download
        Sally. The list of versions always comes from GitHub. A file from a mirror is thrown away
        unless its fingerprint matches that list and it has Sally&rsquo;s own signature.
      </p>
    </Panel>
  );
}

const Row = ({ Icon, title, hint, value, onClick }) => (
  <li>
    <button className="line" onClick={onClick}>
      <Icon size={20} aria-hidden="true" />
      <span>
        <strong>{title}</strong>
        {hint && <small>{hint}</small>}
      </span>
      {value && <em className="value">{value}</em>}
      <ChevronRight size={18} aria-hidden="true" />
    </button>
  </li>
);

const STATES = { idle: "Not checked", current: "Up to date", found: "New version", downloading: "Downloading", ready: "Ready to install", failed: "Didn't work" };

export function AboutPage({ health, show, ask, onError }) {
  const [now, , choose] = useUpdates(onError);

  const feedback = async () => {
    const yes = await ask({
      title: "Write on GitHub?",
      text: "The page is public, and you need a GitHub account. Sally sends nothing with it: no chats, keys or logs. Leave private things out of what you write.",
      action: "Open the page", keep: "Not now",
    });
    if (yes) PHONE.open(`${HOME}/issues/new`);
  };

  return (
    <div className="panel about">
      <header>
        <span className="about-mark">
          <Mark size={56} />
        </span>
        <h3>Sally</h3>
        <p>She hands your jobs to other agents, and asks you before risky steps.</p>
        <p className="muted">
          Version {health?.version} <span className="chip">Beta</span>
          {health?.build && ` Build ${health.build}`}
        </p>
      </header>

      <ul className="lines">
        <Row Icon={RefreshCw} title="Check for updates" value={now && (now.found && now.state !== "current" ? `${now.found.version}, ${STATES[now.state].toLowerCase()}` : STATES[now.state])} onClick={() => show("updates")} />
        <li className="with-icon">
          <Bell size={20} aria-hidden="true" />
          <Switch
            label="Tell me about new versions"
            about="Looks once a day, and notifies you when there's a newer Sally"
            on={Boolean(now?.tell)}
            onChange={(tell) => {
              choose({ tell });
              if (tell) PHONE.notices?.();
            }}
          />
        </li>
        <li className="with-icon">
          <Download size={20} aria-hidden="true" />
          <Switch
            label="Auto-update"
            about="Downloads in the background on Wi-Fi, and always asks before installing"
            on={Boolean(now?.auto)}
            onChange={(auto) => choose({ auto })}
          />
        </li>
        <Row Icon={Globe} title="Download sources" value={now && (now.mirrored && now.mirrors.length ? `Mirrors, ${now.mirrors.length}` : "GitHub")} onClick={() => show("sources")} />
        <Row Icon={ListChecks} title="Release notes" onClick={() => show("notes")} />
      </ul>

      <ul className="lines">
        <Row Icon={Bug} title="Send feedback" hint="On GitHub, where everyone can read it" onClick={feedback} />
        {WAYS.map(([key, how, who, link]) => (
          <Row key={key} Icon={MessagesSquare} title="Contact the author" hint={`${how}, ${who}`} onClick={() => PHONE.open(link)} />
        ))}
        <Row Icon={Code} title="Source code" onClick={() => PHONE.open(HOME)} />
        <Row Icon={BookOpen} title="Guide" onClick={() => show("help")} />
      </ul>

      <details className="fold">
        <summary>Open source parts</summary>
        <p>
          React, Lucide icons, the Barlow letters, the list of model services from models.dev, emoji
          names from Emojibase, parts of Mika, jsoup for reading web pages, and the ONNX Runtime engine and
          Supertonic example code for the downloadable voice.
        </p>
        <pre className="licences">{typeof __LICENCES__ === "undefined" ? "" : __LICENCES__}</pre>
      </details>

      <footer className="muted">
        <p>
          Sally has no server of her own. Your chats go only to the model provider you set up, and to
          services you connect when she uses them.
        </p>
        <p>
          <button className="web-link" onClick={() => PHONE.open(`${HOME}/blob/main/LICENSE.md`)}>
            SALLY Private Software License
          </button>
          , all rights reserved
        </p>
        <p>Made by Edima · © 2026</p>
      </footer>
    </div>
  );
}

/** Saves everything to a file, and brings it back. */
export function BackupPage({ ask, onError }) {
  const [word, setWord] = useState("");
  const [busy, setBusy] = useState(false);

  const run = async (what, done) => {
    setBusy(true);
    setWord("");
    try {
      const answer = await api(`/backup/${what}`, { method: "POST" });
      if (!answer.cancelled) done(answer);
    } catch (err) {
      onError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const save = () => run("save", () => setWord("Saved. Keep the file somewhere safe: anyone who has it can read it."));
  const open = async () => {
    const yes = await ask({
      title: "Bring back a saved copy?",
      text: "It replaces the chats, jobs, notes and skills that are in Sally now. Jobs in the copy don't start by themselves.",
      action: "Choose the file",
    });
    // The page starts again, so every screen shows what came back.
    if (yes) run("open", () => window.location.reload());
  };

  return (
    <Panel about="Your chats, jobs, notes and skills in one file that you keep. Connections, keys and Mika's access token stay out of it.">
      {word && <p className="worked enter" role="status">{word}</p>}
      <div className="actions">
        <button className="primary" onClick={save} disabled={busy}>
          Save a copy
        </button>
        <button className="secondary" onClick={open} disabled={busy}>
          Bring back a copy
        </button>
      </div>
    </Panel>
  );
}
