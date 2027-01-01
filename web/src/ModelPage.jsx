// The online model providers that Sally may talk with. Only the Android app has
// this page: on a PC the model is a file on the PC.
import { useEffect, useState } from "react";
import { ChevronRight, Plus, RefreshCw } from "lucide-react";
import LIST from "./models.json";
import { api, nameOf, post, when } from "./lib.js";
import { BackButton, Loading, Panel, Pick, Switch, Tile } from "./ui.jsx";

const SERVICES = LIST.services;
const OTHER = "Another service";
const SERVICE_OPTIONS = [
  ...SERVICES.map(({ name, address }) => ({ value: name, label: name, hint: hostOf(address) })),
  { value: OTHER, label: OTHER, hint: "Any address that works like OpenAI's", always: true },
];
// How long the phone's core waits for one answer to a test.
const PATIENCE = 45;

// Some keys say where they are from by how they start. A plain "sk-" doesn't.
const STARTS = [
  ["sk-or-", "OpenRouter"], ["sk-ant-", "Anthropic"], ["sk-proj-", "OpenAI"], ["gsk_", "Groq"], ["AIza", "Google Gemini"],
  ["AQ.", "Google Gemini"], ["xai-", "xAI Grok"], ["nvapi-", "Nvidia"], ["hf_", "Hugging Face"],
];
// Free with a Google key, and quick enough for a phone.
const GOOD_START = "gemini-3.8-flash";
// What Google's price page gives no free use of.
const PAID = /^gemini-(4-carbon|4-neon|3\.1-pro|3-pro)/;

/** The models to show. Google's free ones come first, and the others say what they need. */
function offered(service, names) {
  const options = names.map((name) => ({ value: name, label: name }));
  if (service !== "Google Gemini") return options;
  return [
    ...options.filter((one) => !PAID.test(one.value)),
    ...options.filter((one) => PAID.test(one.value)).map((one) => ({ ...one, hint: "Needs billing turned on" })),
  ];
}

const STATES = { ready: "Works", later: "Can't answer now", refused: "Needs a fix", untested: "Not tested" };

function hostOf(address) {
  return address.replace(/^https?:\/\//, "").split("/")[0];
}
const find = (name) => SERVICES.find((service) => service.name === name);
const path = (one, action = "") => `/model/${encodeURIComponent(one.id)}${action}`;

const State = ({ of }) => (
  <small className="standing" data-standing={of.state}>
    {STATES[of.state]}
  </small>
);

/** Shows that a test is under way, for how long, and a way out. */
function Waiting({ name }) {
  const [seconds, setSeconds] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => setSeconds((now) => now + 1), 1000);
    return () => window.clearInterval(timer);
  }, []);

  return (
    <div className="trying enter">
      <span className="travel" aria-hidden="true">
        <i />
      </span>
      <p>
        <strong role="status">{seconds < 8 ? `Asking ${name}` : `Still waiting for ${name}`}</strong>
        <small aria-hidden="true">
          {seconds} s. Sally gives up after {PATIENCE} s.
        </small>
      </p>
      <button type="button" className="secondary small" onClick={() => post("/model/stop", {}).catch(() => {})}>
        Cancel
      </button>
    </div>
  );
}

/** One provider: adding it, changing it, testing it. */
function Provider({ one, first, onChange, onOpen, onBack, ask }) {
  const [form, setForm] = useState(() => ({
    service: one ? SERVICES.find((service) => service.address === one.address)?.name || OTHER : "",
    title: one?.title || "", address: one?.address || "", name: one?.name || "", key: "",
  }));
  const [names, setNames] = useState(null);
  const [busy, setBusy] = useState("");
  const [word, setWord] = useState(null);

  const own = form.service === OTHER;
  const host = hostOf(form.address);
  const title = (own ? form.title.trim() : form.service) || host;
  const from = STARTS.find(([start]) => form.key.trim().startsWith(start))?.[1];
  const dirty = !one || form.key.trim() || form.name !== one.name || form.address !== one.address || (own && form.title !== (one.title || ""));
  // The service's own list once you asked for it, and the saved one until then.
  const models = names || find(form.service)?.models || [];

  const put = (patch) => {
    setForm((now) => ({ ...now, ...patch }));
    setWord(null);
  };
  const choose = (service) => {
    if (service === form.service) return;
    setNames(null);
    put({ service, address: find(service)?.address || "", name: service === "Google Gemini" ? GOOD_START : "" });
  };
  const run = async (what, call, done) => {
    setBusy(what);
    setWord(null);
    try {
      done(await call());
    } catch (err) {
      setWord({ text: err.message, sure: err.status === 409 && what });
    } finally {
      setBusy("");
    }
  };

  const body = (sure) => ({ ...form, id: one?.id, title, sure });
  const save = (sure) =>
    run("save", () => post(one ? path(one) : "/model", body(sure), one ? "PUT" : "POST"), (next) => {
      // It's saved whether the test passed or not, so the key can leave the screen.
      setForm((now) => ({ ...now, key: "" }));
      onChange(next);
      onOpen(next.tested);
    });
  const test = () => run("save", () => api(path(one, "/test"), { method: "POST" }), onChange);
  const use = () => run("use", () => api(path(one, "/use"), { method: "POST" }), onChange);
  const getNames = (sure) =>
    run("names", () => post("/model/names", body(sure)), ({ names: found }) => {
      if (found.length) setNames(found);
      setWord({
        good: true,
        text: found.length
          ? `${host} has ${found.length} models for this key. Open Model to choose one.`
          : "This service has no list of its own. Choose a saved one, or type a name.",
      });
    });
  const remove = async () => {
    const yes = await ask({
      title: `Remove ${nameOf(one)}?`,
      text: "Sally forgets its key. Your chats stay, and so do your other providers.",
      action: "Remove it",
    });
    if (yes) run("remove", () => api(path(one), { method: "DELETE" }), (next) => {
      onBack();
      onChange(next);
    });
  };

  return (
    <Panel about={first && "Sally needs an online model to chat. Use the same model key as in Mika, or another one. The service may charge you for each answer."}>
      {!first && <BackButton onClick={onBack}>All providers</BackButton>}
      {one && (
        <header className="provider-head">
          <Tile name={nameOf(one)} />
          <div>
            <h3>{nameOf(one)}</h3>
            <p className="muted">{one.used ? "Sally uses this one" : one.host}</p>
          </div>
        </header>
      )}
      {one && !busy && (
        <div className="standing-box enter" data-standing={one.state} role="status" key={`${one.state}${one.at}`}>
          <strong>{one.state === "ready" ? `${one.name} answered` : STATES[one.state]}</strong>
          <p>
            {one.why || { ready: "Sally can chat with it.", untested: "Test it before you count on it." }[one.state]}
            {one.state !== "untested" && <small> {when(one.at)}</small>}
          </p>
        </div>
      )}

      <form
        autoComplete="off"
        onSubmit={(event) => {
          event.preventDefault();
          if (dirty) save(false);
          else test();
        }}
      >
        {!one && (
          <Pick
            label="Service"
            value={form.service}
            options={SERVICE_OPTIONS}
            onChange={choose}
            placeholder="Choose the one your key is from"
            tiles
            foot={
              <details className="fold muted">
                <summary>Where this list comes from</summary>
                <p>The services and models come from models.dev, an open list on GitHub.</p>
                <p className="licence">{LIST.licence}</p>
              </details>
            }
          />
        )}
        {own && (
          <>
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
            <label className="field">
              What to call it
              <input value={form.title} onChange={(event) => put({ title: event.target.value })} placeholder={host || "A name you'll know"} maxLength={60} />
            </label>
          </>
        )}

        <label className="field">
          Model key
          <input
            type="password"
            value={form.key}
            onChange={(event) => {
              const key = event.target.value;
              const start = STARTS.find(([start]) => key.trim().startsWith(start));
              if (start && !form.service) choose(start[1]);
              put({ key });
            }}
            placeholder={one ? `Saved${one.end ? `, ends in ${one.end}` : ""}. Paste to replace it` : "Paste it here"}
            autoComplete="off"
          />
        </label>
        {from && form.service && from !== form.service && !own && (
          <p className="problem">This key looks like one from {from}.</p>
        )}
        {!one && (
          <details className="fold muted">
            <summary>Where do I find my key?</summary>
            <p>
              In Mika it stands beside the service&rsquo;s name, where you set up her model. It
              isn&rsquo;t Mika&rsquo;s Access token. If you signed in to a service inside Mika with
              an account, there is no key to reuse: make one on the service&rsquo;s website.
            </p>
          </details>
        )}

        <Pick
          label="Model"
          value={form.name}
          options={offered(form.service, models)}
          onChange={(name) => put({ name })}
          placeholder={form.address ? "Choose a model" : "Choose the service first"}
          disabled={!form.address}
          free
        />
        {form.address && !names && (form.key.trim() || one) && (
          <button type="button" className="quiet" onClick={() => getNames(false)} disabled={Boolean(busy)}>
            <RefreshCw size={15} aria-hidden="true" /> {busy === "names" ? "Looking…" : `Get the newest list from ${host}`}
          </button>
        )}

        {word?.text && (
          <p className={word.good ? "worked enter" : "problem enter"} role={word.good ? "status" : "alert"}>
            {word.text}
          </p>
        )}
        {busy === "save" || busy === "names" ? (
          <Waiting name={title} key={busy} />
        ) : (
          <div className="actions">
            {word?.sure ? (
              <button type="button" className="primary" onClick={() => (word.sure === "save" ? save(true) : getNames(true))}>
                It is my model key
              </button>
            ) : (
              <button
                className={one && !dirty && !one.used && one.state === "ready" ? "secondary" : "primary"}
                disabled={Boolean(busy) || !form.address || !form.name || (!one && !form.key.trim())}
              >
                {dirty ? "Save and test" : "Test again"}
              </button>
            )}
            {one && !one.used && one.state !== "refused" && !dirty && (
              <button type="button" className={one.state === "ready" ? "primary" : "secondary"} onClick={use} disabled={Boolean(busy)}>
                Use this one
              </button>
            )}
            {one && (
              <button type="button" className="secondary away" onClick={remove} disabled={Boolean(busy)}>
                Remove
              </button>
            )}
          </div>
        )}
      </form>

      <p className="muted foot">
        {host ? `This key goes only to ${host}, and stays in this phone's protected storage. ` : ""}
        A key is saved even when its test fails, so you never paste it twice.
      </p>
    </Panel>
  );
}

export function ModelPage({ model, onChange, ask }) {
  const [view, setView] = useState(null);
  const [error, setError] = useState("");
  if (!model) return <Loading rows={4} />;

  const all = model.providers;
  const one = all.find((provider) => provider.id === view);
  const call = (promise) => promise.then(onChange, (err) => setError(err.message));

  if (one || view === "new" || !all.length) {
    return (
      <Provider
        key={one?.id || "new"}
        one={one}
        first={!all.length}
        onChange={onChange}
        onOpen={setView}
        onBack={() => setView(null)}
        ask={ask}
      />
    );
  }

  return (
    <Panel about="Tap a provider to chat with it. Its key is saved already, so there is nothing to retype.">
      {error && <p className="problem enter" role="alert">{error}</p>}
      <div className="lines providers" role="radiogroup" aria-label="The provider Sally uses">
        {all.map((provider) => (
          <div className="provider" key={provider.id}>
            <button
              className="line"
              role="radio"
              aria-checked={provider.used}
              onClick={() => {
                setError("");
                if (provider.used || provider.state === "refused") setView(provider.id);
                else call(api(path(provider, "/use"), { method: "POST" }));
              }}
            >
              <Tile name={nameOf(provider)} />
              <span>
                <strong>{nameOf(provider)}</strong>
                <small>{provider.name}</small>
                <State of={provider} />
              </span>
              <i className="tick" aria-hidden="true" />
            </button>
            <button className="icon" onClick={() => setView(provider.id)} aria-label={`Open ${nameOf(provider)}, ${provider.name}`}>
              <ChevronRight size={20} />
            </button>
          </div>
        ))}
        <button className="line add-line" onClick={() => setView("new")}>
          <i className="tile" aria-hidden="true">
            <Plus size={19} />
          </i>
          <span>
            <strong>Add a provider</strong>
          </span>
        </button>
      </div>

      {all.length > 1 && (
        <div className="lines">
          <Switch
            label="Switch by itself"
            about="When the chosen provider can't answer, Sally asks the next one that works. Your chat then goes to that company too. Without this, she asks you."
            on={model.switch}
            onChange={(on) => call(post("/model", { switch: on }, "PUT"))}
          />
        </div>
      )}
      <p className="muted foot">
        Your chat messages go to {model.host || "the provider you choose"}
        {model.switch ? ", or to the next one when it can't answer. " : ", and to no one else. "}
        What Mika finds stays on this phone unless you agree to send it.
      </p>
    </Panel>
  );
}
