// Settings pages that only the Android app has.
import { useEffect, useState } from "react";
import { api } from "./lib.js";
import { Panel } from "./ui.jsx";

const size = (bytes) => `${(bytes / 1_000_000).toFixed(1)} MB`;

/** Looks for a newer Sally, downloads it, and hands it to Android to install. */
export function UpdatePage({ onError }) {
  const [now, setNow] = useState(null);
  const [checking, setChecking] = useState(false);
  const state = now?.state;

  const call = (what) => api(`/update/${what}`, { method: "POST" }).then(setNow, (err) => onError(err.message));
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

  const check = async () => {
    setChecking(true);
    await call("check");
    setChecking(false);
  };

  if (!now) return null;
  const { found, had } = now;
  const share = found ? Math.min(1, had / found.size) : 0;

  return (
    <Panel about={`You have Sally ${now.version}. An update keeps your chats, jobs, notes and Mika's connection.`}>
      {found && state !== "current" && (
        <section className="group">
          <h2>Sally {found.version} is here</h2>
          <ul className="bullets">
            {found.news.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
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
          {now.word || "Downloaded and checked. Android asks you before it installs."}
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
      <p className="muted foot">
        Sally looks only when you tap the button, and sends nothing about you or your phone.
      </p>
    </Panel>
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
