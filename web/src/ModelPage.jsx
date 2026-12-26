// The online model Sally talks with. Only the Android app has this page: on a
// PC the model is a file on the PC.
import { useEffect, useState } from "react";
import { api, post } from "./lib.js";
import { Loading, Panel } from "./ui.jsx";

// The services that both Mika and Sally can use with one key. Their addresses
// come from Mika's own list, or from the service's page for this kind of use.
const SERVICES = [
  ["OpenAI", "https://api.openai.com/v1"],
  ["Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"],
  ["Anthropic", "https://api.anthropic.com/v1"],
  ["DeepSeek", "https://api.deepseek.com"],
  ["OpenRouter", "https://openrouter.ai/api/v1"],
  ["Groq", "https://api.groq.com/openai/v1"],
  ["Mistral", "https://api.mistral.ai/v1"],
  ["xAI (Grok)", "https://api.x.ai/v1"],
  ["Qwen (Alibaba)", "https://dashscope.aliyuncs.com/compatible-mode/v1"],
  ["Kimi (Moonshot)", "https://api.moonshot.cn/v1"],
  ["GLM (Zhipu)", "https://open.bigmodel.cn/api/paas/v4"],
  ["MiniMax", "https://api.minimax.cn/v1"],
  ["SiliconFlow", "https://api.siliconflow.cn/v1"],
  ["StepFun", "https://api.stepfun.com/v1"],
  ["Volcengine Ark", "https://ark.cn-beijing.volces.com/api/v3"],
  ["Tencent Hunyuan", "https://tokenhub.tencentmaas.com/v1"],
  ["Baidu Qianfan", "https://qianfan.baidubce.com/v2"],
  ["OpenCode Go", "https://opencode.ai/zen/go/v1"],
];
const OTHER = "Another service";

export function ModelPage({ model, onChange, ask }) {
  const [form, setForm] = useState(null);
  const [names, setNames] = useState(null);
  const [busy, setBusy] = useState("");
  const [word, setWord] = useState(null);

  useEffect(() => {
    if (!model || form) return;
    const known = SERVICES.find(([, address]) => address === model.address);
    setForm({
      service: known?.[0] || (model.address ? OTHER : ""),
      address: model.address || "", name: model.name || "", key: "",
    });
  }, [model]);

  if (!form) return <Loading rows={4} />;

  const put = (patch) => {
    setForm((now) => ({ ...now, ...patch }));
    setWord(null);
  };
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
  const find = (sure) =>
    run("names", () => post("/model/names", { ...form, sure }), ({ names: found }) => {
      setNames(found);
      if (!found.length) setWord({ good: true, text: "This service has no list. Type the model's name below." });
      else if (!found.includes(form.name)) put({ name: "" });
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
            onChange={(event) => {
              const service = event.target.value;
              setNames(null);
              put({ service, address: SERVICES.find(([name]) => name === service)?.[1] || "", name: "" });
            }}
          >
            <option value="" disabled>
              Choose the one your key is from
            </option>
            {SERVICES.map(([name]) => <option key={name}>{name}</option>)}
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
            onChange={(event) => put({ key: event.target.value })}
            placeholder={model.connected ? "Saved on this phone" : "Paste it here"}
            autoComplete="off"
          />
        </label>
        <p className="muted foot">
          It comes from the service&rsquo;s own website, and it isn&rsquo;t Mika&rsquo;s Access token.
          If you signed in to a service inside Mika with an account, there is no key to reuse:
          make one on the service&rsquo;s website, or choose another service.
        </p>

        <div className="actions">
          <button
            type="button"
            className="secondary"
            onClick={() => find(false)}
            disabled={Boolean(busy) || !form.address || (!form.key.trim() && !model.connected)}
          >
            {busy === "names" ? "Looking…" : "Show its models"}
          </button>
        </div>

        <label className="field">
          Model
          {names?.length ? (
            <select value={form.name} onChange={(event) => put({ name: event.target.value })}>
              <option value="" disabled>
                Choose one of {names.length}
              </option>
              {names.map((name) => <option key={name}>{name}</option>)}
            </select>
          ) : (
            <input
              value={form.name}
              onChange={(event) => put({ name: event.target.value })}
              placeholder="Its exact name"
              autoCapitalize="none"
              spellCheck={false}
            />
          )}
        </label>

        {word?.text && (
          <p className={word.good ? "worked enter" : "problem enter"} role={word.good ? "status" : "alert"}>
            {word.text}
          </p>
        )}
        <div className="actions">
          {word?.sure ? (
            <button type="button" className="secondary" onClick={() => (word.sure === "save" ? save(true) : find(true))}>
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
    </Panel>
  );
}
