import { useEffect, useState } from "react";
import { api, post } from "./lib.js";
import { Sheet } from "./ui.jsx";

// Connecting Mika or Hermes to Sally on a PC. In the Android app Connect.jsx
// does this for Mika on the same phone.

const HOW = {
  mika: {
    title: "Mika",
    address: "Your phone's address",
    example: "192.168.1.20:8765",
    key: "Access token",
    steps: (
      <>
        <li>Put your phone and this PC on the same Wi-Fi.</li>
        <li>
          In Mika&rsquo;s Settings, open <b>Use from other AIs</b>, then <b>Other ways to connect</b>.
          Turn on <b>Connect through Wi-Fi</b>. Mika then shows your phone&rsquo;s address.
        </li>
        <li>
          On the same page, open <b>Command line and Skill</b> and copy the <b>Access token</b>.
        </li>
        <li>
          Back in Settings, open <b>Phone control</b> and turn <b>Autonomous mode</b> off, so Mika
          asks you too.
        </li>
      </>
    ),
    care: "Use your own Wi-Fi or your phone's hotspot. On a shared one, like at school, others could read the token.",
  },
  hermes: {
    title: "Hermes",
    address: "Hermes's address",
    example: "127.0.0.1:8642",
    key: "API key",
    steps: (
      <>
        <li>
          Make up a long password for Hermes, at least 16 letters and numbers. In the
          file <code>~/.hermes/.env</code>, add the line <code>API_SERVER_KEY=</code> with that
          password right after it.
        </li>
        <li>
          In a terminal, run <code>hermes gateway</code> and leave it open. If it was already
          running, restart it.
        </li>
        <li>Paste the same password below.</li>
      </>
    ),
    care: "The key stays on this PC. Keep Hermes's own approvals on, so it asks before a risky step.",
  },
};

const path = (name) => `/workers/${encodeURIComponent(name)}`;

/** Connects one worker, tests the connection, and can take it away again. */
export function WorkerSheet({ name, onClose, links, onChange, ask, say }) {
  // The last name stays while the sheet closes.
  const [shown, setShown] = useState("hermes");
  const [address, setAddress] = useState("");
  const [key, setKey] = useState("");
  const [busy, setBusy] = useState(false);
  const [word, setWord] = useState(null);
  const how = HOW[shown];
  const connected = Boolean(links?.[shown]?.connected);

  useEffect(() => {
    if (!name) return;
    setShown(name);
    setAddress(links?.[name]?.address || (name === "hermes" ? HOW.hermes.example : ""));
    setKey("");
    setWord(null);
  }, [name]);

  const run = async (call, done) => {
    if (busy) return false;
    setBusy(true);
    setWord(null);
    try {
      const next = await call();
      onChange(next.workers);
      setWord({ good: true, text: done });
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
      () => post(path(shown), { address, key }, "PUT"),
      `${how.title} is connected. You can give it a job now.`
    );
    // The key has left the screen for good once it's saved.
    if (worked) setKey("");
  };
  const disconnect = async () => {
    const yes = await ask({
      title: `Disconnect ${how.title}?`,
      text: "Sally forgets the address and the key. Your jobs and results stay.",
      action: "Disconnect",
    });
    if (yes && (await run(() => api(path(shown), { method: "DELETE" }), ""))) {
      say(`${how.title} is disconnected`);
      onClose();
    }
  };

  return (
    <Sheet
      open={Boolean(name)}
      onClose={onClose}
      title={connected ? `${how.title}'s connection` : `Connect ${how.title}`}
    >
      <p className="muted">
        <span className="chip">Beta</span> This is new and hasn&rsquo;t been tried with the real {how.title} yet.
      </p>
      <ol className="how">{how.steps}</ol>
      <p className="muted">{how.care}</p>

      <form onSubmit={connect} autoComplete="off">
        <label className="field">
          {how.address}
          <input
            value={address}
            onChange={(event) => setAddress(event.target.value)}
            placeholder={how.example}
            autoCapitalize="none"
            spellCheck={false}
          />
        </label>
        <label className="field">
          {connected ? `New ${how.key}, only to replace the saved one` : how.key}
          <input
            type="password"
            value={key}
            onChange={(event) => setKey(event.target.value)}
            placeholder={connected ? "Saved on this PC" : "Paste it here"}
            autoComplete="off"
          />
        </label>

        {word?.text && (
          <p className={word.good ? "worked enter" : "problem enter"} role={word.good ? "status" : "alert"}>
            {word.text}
          </p>
        )}

        <div className="actions">
          {!connected || key ? (
            <button className="primary" disabled={busy || !key.trim() || !address.trim()}>
              {busy ? "Testing…" : "Test and connect"}
            </button>
          ) : (
            <button
              className="primary"
              type="button"
              disabled={busy}
              onClick={() => run(() => api(`${path(shown)}/test`, { method: "POST" }), `${how.title} answers.`)}
            >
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
