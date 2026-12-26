// The online model Sally talks with. Only the Android app has this page: on a
// PC the model is a file on the PC.
import { useEffect, useState } from "react";
import LIST from "./models.json";
import { api, post } from "./lib.js";
import { Loading, Panel } from "./ui.jsx";

const SERVICES = LIST.services;
const OTHER = "Another service";
const FEW = 6;

// Some keys say where they are from by how they start. A plain "sk-" doesn't.
const STARTS = [
  ["sk-or-", "OpenRouter"], ["sk-ant-", "Anthropic"], ["sk-proj-", "OpenAI"], ["gsk_", "Groq"], ["AIza", "Google Gemini"],
  ["xai-", "xAI Grok"], ["nvapi-", "Nvidia"], ["hf_", "Hugging Face"],
];
const find = (name) => SERVICES.find((service) => service.name === name);

export function ModelPage({ model, onChange, ask }) {
  const [form, setForm] = useState(null);
  const [names, setNames] = useState(null);
  const [busy, setBusy] = useState("");
  const [word, setWord] = useState(null);

  useEffect(() => {
    if (!model || form) return;
    const known = SERVICES.find((service) => service.address === model.address);
    setForm({
      service: known?.name || (model.address ? OTHER : ""),
      address: model.address || "", name: model.name || "", key: "",
    });
  }, [model]);

  if (!form) return <Loading rows={4} />;

  const put = (patch) => {
    setForm((now) => ({ ...now, ...patch }));
    setWord(null);
  };
  const choose = (service) => {
    setNames(null);
    put({ service, address: find(service)?.address || "", name: "" });
  };
  // The service's own list once you asked for it, and the saved one until then.
  const all = names || find(form.service)?.models || [];
  const typed = form.name.trim().toLowerCase();
  const matches = all.includes(form.name.trim()) ? [] : all.filter((name) => name.toLowerCase().includes(typed));
  const host = form.address.replace(/^https?:\/\//, "").split("/")[0];

  const run = async (what, call, done) => {
    setBusy(what);
    setWord(null);
    try {
      done(await call());
    } catch (err) {
      setWord({ text: err.message, sure: err.message.startsWith("That looks like Mika's") && what });
    } finally {
      setBusy("");
    }
  };
  const getNames = (sure) =>
    run("names", () => post("/model/names", { ...form, sure }), ({ names: found }) => {
      if (found.length) setNames(found);
      setWord({
        good: true,
        text: found.length ? `${host} has ${found.length} models for this key.` : "This service has no list of its own. Choose a saved one, or type a name.",
      });
    });
  const save = (sure) =>
    run("save", () => post("/model", { ...form, sure }, "PUT"), (next) => {
      onChange(next);
      setForm((now) => ({ ...now, key: "" }));
      setWord({ good: true, text: `${next.name} answered. Sally can chat now, and your key is saved on this phone.` });
    });
  const remove = async () => {
    const yes = await ask({
      title: "Remove Sally's model?",
      text: "Sally forgets the key and stops chatting. Your chats stay, and jobs for Mika still work.",
      action: "Remove it",
    });
    if (yes) run("remove", () => api("/model", { method: "DELETE" }), (next) => {
      onChange(next);
      setNames(null);
      setForm({ service: "", address: "", name: "", key: "" });
    });
  };

  return (
    <Panel about="Sally needs an online model to chat. Use the same model key as in Mika, or another one. The service may charge you for each answer.">
      <form
        autoComplete="off"
        onSubmit={(event) => {
          event.preventDefault();
          save(false);
        }}
      >
        <label className="field">
          Service
          <select
            value={form.service}
            onChange={(event) => choose(event.target.value)}
          >
            <option value="" disabled>
              Choose the one your key is from
            </option>
            {SERVICES.map(({ name }) => <option key={name}>{name}</option>)}
            <option>{OTHER}</option>
          </select>
        </label>
        {form.service === OTHER && (
          <label className="field">
            Address
            <input
              value={form.address}
              onChange={(event) => put({ address: event.target.value })}
              placeholder="https://…/v1"
              inputMode="url"
              autoCapitalize="none"
              spellCheck={false}
            />
          </label>
        )}

        <label className="field">
          Model key
          <input
            type="password"
            value={form.key}
            onChange={(event) => {
              const key = event.target.value;
              const from = STARTS.find(([start]) => key.trim().startsWith(start));
              if (from && !form.service) choose(from[1]);
              put({ key });
            }}
            placeholder={model.connected ? "Saved on this phone" : "Paste it here"}
            autoComplete="off"
          />
        </label>
        <p className="muted foot">
          In Mika it stands beside the service&rsquo;s name, where you set up her model. It
          isn&rsquo;t Mika&rsquo;s Access token.
          If you signed in to a service inside Mika with an account, there is no key to reuse:
          make one on the service&rsquo;s website, or choose another service.
        </p>

        <label className="field">
          Model
          <input
            value={form.name}
            onChange={(event) => put({ name: event.target.value })}
            placeholder={all.length ? "Choose below, or type to search" : "Its exact name"}
            autoCapitalize="none"
            spellCheck={false}
          />
        </label>
        {matches.length > 0 && (
          <ul className="rows model-names">
            {matches.slice(0, FEW).map((name) => (
              <li key={name}>
                <button type="button" className="row" onClick={() => put({ name })}>
                  {name}
                </button>
              </li>
            ))}
          </ul>
        )}
        {matches.length > FEW && <p className="muted">{matches.length - FEW} more. Type part of a name to find one.</p>}
        {form.address && !names && (
          <button
            type="button"
            className="quiet"
            onClick={() => getNames(false)}
            disabled={Boolean(busy) || (!form.key.trim() && !model.connected)}
          >
            {busy === "names" ? "Looking…" : `Get the newest list from ${host}`}
          </button>
        )}

        {word?.text && (
          <p className={word.good ? "worked enter" : "problem enter"} role={word.good ? "status" : "alert"}>
            {word.text}
          </p>
        )}
        <div className="actions">
          {word?.sure ? (
            <button type="button" className="secondary" onClick={() => (word.sure === "save" ? save(true) : getNames(true))}>
              It is my model key
            </button>
          ) : (
            <button className="primary" disabled={Boolean(busy) || !form.address || !form.name}>
              {busy === "save" ? "Trying it…" : "Test and save"}
            </button>
          )}
          {model.connected && (
            <button type="button" className="secondary" onClick={remove} disabled={Boolean(busy)}>
              Remove
            </button>
          )}
        </div>
      </form>

      <p className="muted foot">
        {host ? `Your chat messages go to ${host}, and to no one else. ` : "Your chat messages go to the service you choose. "}
        What Mika finds stays on this phone unless you agree to send it.
      </p>
      <details className="muted foot">
        <summary>Where the saved list comes from</summary>
        <p>The services and models come from models.dev, an open list on GitHub.</p>
        <p className="licence">{LIST.licence}</p>
      </details>
    </Panel>
  );
}
