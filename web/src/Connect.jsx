import { useContext, useEffect, useState } from "react";
import { ExternalLink } from "lucide-react";
import { api, post } from "./lib.js";
import { PHONE } from "./phone.js";
import { Sheet, Shell } from "./ui.jsx";

const NEW = { address: "", key: "" };
const MIKA = "https://github.com/wangzan101/Mika";

/** For someone who doesn't have Mika yet. phone/MIKA.md says the same in the repo. */
function Guide() {
  const { openLink } = useContext(Shell);

  return (
    <details className="fold guide">
      <summary>No Mika on this phone yet? Set it up first</summary>
      <ol className="how">
        <li>
          Open Mika&rsquo;s page on GitHub. If you like the project, tap <b>Star</b> there.
          <button className="secondary" type="button" onClick={() => openLink(MIKA)}>
            <ExternalLink size={16} aria-hidden="true" /> Mika on GitHub
          </button>
        </li>
        <li>
          Under <b>Releases</b>, download the newest file that ends in <b>.apk</b> and open it.
          Android asks once if your browser may install apps. Mika needs Android 10 or newer.
        </li>
        <li>
          Open Mika and give her a model: paste a key, or sign in with an account she offers. The
          model&rsquo;s service may charge you. Mika herself is free.
        </li>
        <li>
          Mika then offers <b>Set up phone control</b>. It lets her use your apps, and it needs
          Android&rsquo;s Developer options. You can leave it for later: the web, files and chat
          work without it.
        </li>
        <li>Allow her to read your notifications or files only when a job needs it.</li>
        <li>Come back here and connect her with the steps below.</li>
      </ol>
    </details>
  );
}

/** Connects Mika, tests the connection, and can take it away again. */
export function MikaSheet({ open, onClose, mika, onChange, ask, say }) {
  const [form, setForm] = useState(NEW);
  const [busy, setBusy] = useState(false);
  const [word, setWord] = useState(null);
  const connected = Boolean(mika?.connected);

  useEffect(() => {
    if (!open) return;
    setForm({ address: `127.0.0.1:${mika?.port || 8765}`, key: "" });
    setWord(null);
  }, [open]);

  const run = async (call, done) => {
    if (busy) return;
    setBusy(true);
    setWord(null);
    try {
      const next = await call();
      onChange(next);
      setWord({ good: true, text: done(next) });
      return true;
    } catch (err) {
      setWord({ text: err.message });
      return false;
    } finally {
      setBusy(false);
    }
  };

  const connect = async (event) => {
    event.preventDefault();
    const worked = await run(
      () => post("/mika", form, "PUT"),
      (next) => `Connected to Mika ${next.version}. The token is saved on this phone.`
    );
    // The key has left the screen for good once it's saved.
    if (worked) setForm((now) => ({ ...now, key: "" }));
  };
  const test = () =>
    run(() => api("/mika/test", { method: "POST" }), (next) => `Mika ${next.version} answers.`);
  const disconnect = async () => {
    const yes = await ask({
      title: "Disconnect Mika?",
      text: "Sally forgets the token. Your jobs and results stay. In Mika, remove Sally under Connected AIs too.",
      action: "Disconnect",
    });
    if (yes && (await run(() => api("/mika", { method: "DELETE" }), () => ""))) {
      say("Mika is disconnected");
      onClose();
    }
  };
  const openMika = () => {
    if (!PHONE.openMika()) setWord({ text: "Mika isn't installed on this phone. The first line above says how to get it." });
  };

  return (
    <Sheet open={open} onClose={onClose} title={connected ? "Mika's connection" : "Connect Mika"}>
      {!connected && <Guide />}
      <ol className="how">
        <li>
          In Mika&rsquo;s Settings, open <b>Use from other AIs</b>, then{" "}
          <b>Other ways to connect</b>. Turn on <b>Connect through Wi-Fi</b>. It works without
          Wi-Fi too: Sally only talks to this phone.
        </li>
        <li>
          On the same page, open <b>Command line and Skill</b> and copy the <b>Access token</b>.
        </li>
        <li>
          Back in Settings, open <b>Phone control</b> and turn <b>Autonomous mode</b> off, so Mika
          asks you too.
        </li>
      </ol>
      <button className="secondary" type="button" onClick={openMika}>
        <ExternalLink size={16} aria-hidden="true" /> Open Mika
      </button>

      <form onSubmit={connect} autoComplete="off">
        <label className="field">
          Address on this phone
          <input
            value={form.address}
            onChange={(event) => setForm({ ...form, address: event.target.value })}
            inputMode="url"
            autoCapitalize="none"
            spellCheck={false}
          />
        </label>
        <label className="field">
          {connected ? "New access token, only to replace the saved one" : "Access token"}
          <input
            type="password"
            value={form.key}
            onChange={(event) => setForm({ ...form, key: event.target.value })}
            placeholder={connected ? "Saved on this phone" : "Paste it here"}
            autoComplete="off"
          />
        </label>

        {word?.text && (
          <p className={word.good ? "worked enter" : "problem enter"} role={word.good ? "status" : "alert"}>
            {word.text}
          </p>
        )}

        <div className="actions">
          {(!connected || form.key) && (
            <button className="primary" disabled={busy || !form.key.trim()}>
              {busy ? "Testing…" : "Test and connect"}
            </button>
          )}
          {connected && !form.key && (
            <button className="primary" type="button" onClick={test} disabled={busy}>
              {busy ? "Testing…" : "Test connection"}
            </button>
          )}
          {connected && (
            <button className="secondary" type="button" onClick={disconnect} disabled={busy}>
              Disconnect
            </button>
          )}
        </div>
      </form>
    </Sheet>
  );
}
