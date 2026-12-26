// Settings pages about Sally herself, that only the Android app has.
import { useEffect, useState } from "react";
import { Trash2 } from "lucide-react";
import { api, post } from "./lib.js";
import { PHONE } from "./phone.js";
import { Loading, Panel, Switch } from "./ui.jsx";

const HOME = "https://github.com/Techma2004/SALLY";
const LANGUAGES = ["", "English", "French", "Spanish", "Portuguese", "Arabic", "Swahili", "Hausa", "Yoruba", "Igbo", "German", "Hindi", "Chinese"];
const MANNERS = [
  ["Short", "Answer in one or two sentences unless I ask for more."],
  ["Teacher", "Explain step by step with one small example, then check that I understood."],
  ["Playful", "Be light and friendly, with a joke now and then."],
];
const SPANS = [[1, "Today"], [7, "7 days"], [30, "30 days"], [90, "90 days"]];

export const short = (count) =>
  count < 1_000 ? String(count) : count < 999_500 ? `${(count / 1_000).toFixed(count < 9_950 ? 1 : 0)}K` : `${(count / 1_000_000).toFixed(1)}M`;
const dayName = (day) => new Date(`${day}T12:00`).toLocaleDateString(undefined, { day: "numeric", month: "short" });

/** Reads your wishes, and saves each change. */
function useHabits(onError) {
  const [habits, setHabits] = useState(null);
  useEffect(() => {
    api("/habits").then(setHabits, (err) => onError(err.message));
  }, []);
  const send = (call) => call.then((next) => setHabits(next) ?? true, (err) => onError(err.message));
  return [habits, (values) => send(post("/habits", values, "PUT")), send];
}

export function StylePage({ onError }) {
  const [habits, change] = useHabits(onError);
  const [manner, setManner] = useState(null);
  const [saved, setSaved] = useState(false);
  if (!habits) return <Loading rows={3} />;
  const text = manner ?? habits.manner ?? "";

  return (
    <Panel about="Sally follows this in every chat. It can't change when she asks for your permission.">
      <label className="field">
        Language of her answers
        <select value={habits.language ?? ""} onChange={(event) => change({ language: event.target.value })}>
          {LANGUAGES.map((name) => (
            <option key={name} value={name}>
              {name || "The one you write in"}
            </option>
          ))}
        </select>
      </label>
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          if (await change({ manner: text })) setSaved(true);
        }}
      >
        <label className="field">
          How should she be?
          <textarea
            rows={5}
            maxLength={1500}
            value={text}
            onChange={(event) => {
              setManner(event.target.value);
              setSaved(false);
            }}
            placeholder="Warm and direct, unless you say otherwise"
          />
        </label>
        <div className="examples" aria-label="Ideas">
          {MANNERS.map(([name, words]) => (
            <button
              type="button"
              key={name}
              onClick={() => {
                setManner(words);
                setSaved(false);
              }}
            >
              {name}
            </button>
          ))}
        </div>
        <div className="actions">
          <button className="primary" disabled={text === (habits.manner ?? "")}>
            {saved ? "Saved" : "Save"}
          </button>
        </div>
      </form>
    </Panel>
  );
}

export function RememberPage({ onError }) {
  const [habits, , send] = useHabits(onError);
  const [text, setText] = useState("");
  if (!habits) return <Loading rows={3} />;

  return (
    <Panel about="Sally knows these in every chat, and they go to your model with each message. You can also say “Remember that …” in a chat.">
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          if (await send(post("/habits/facts", { text }))) setText("");
        }}
      >
        <label className="field">
          Something she should know
          <input value={text} onChange={(event) => setText(event.target.value)} maxLength={300} placeholder="I study in the evening" />
        </label>
        <div className="actions">
          <button className="primary" disabled={!text.trim()}>
            Remember it
          </button>
        </div>
      </form>
      {habits.facts.length > 0 && (
        <ul className="rows">
          {habits.facts.map((fact) => (
            <li key={fact.id}>
              <p>{fact.text}</p>
              <button className="icon" onClick={() => send(api(`/habits/facts/${fact.id}`, { method: "DELETE" }))} aria-label={`Forget "${fact.text}"`}>
                <Trash2 size={18} />
              </button>
            </li>
          ))}
        </ul>
      )}
    </Panel>
  );
}

export function AskingPage({ onError }) {
  const [habits, change] = useHabits(onError);
  if (!habits) return <Loading rows={3} />;
  return (
    <Panel about="Plain rules decide this, not the model. Nothing that Mika, a service or a skill writes can change them.">
      <Switch
        label="Ask before everything"
        about="Also before jobs and tools that only look something up"
        on={habits.always_ask}
        onChange={(on) => change({ always_ask: on })}
      />
      <section className="group">
        <h2>Always waits for your button</h2>
        <ul className="bullets">
          <li>Paying, buying or booking</li>
          <li>Calling or writing to someone, posting or sharing</li>
          <li>Deleting, installing or changing something</li>
          <li>Anything Sally isn&rsquo;t sure about</li>
          <li>Sending something that Mika found to your model</li>
        </ul>
      </section>
      <section className="group">
        <h2>{habits.always_ask ? "Would run by itself without that switch" : "Runs by itself"}</h2>
        <ul className="bullets">
          <li>A job that only looks something up, when you wrote it</li>
          <li>A connected tool that only reads</li>
        </ul>
      </section>
      <p className="muted foot">Mika has permissions of its own on this phone. You change those in Mika.</p>
    </Panel>
  );
}

/** One bar for each day, the newest on the right. */
function Days({ days, since, span }) {
  const start = new Date(`${since}T12:00`);
  const all = Array.from({ length: span }, (_, at) => {
    const day = new Date(start);
    day.setDate(start.getDate() + at);
    const key = `${day.getFullYear()}-${String(day.getMonth() + 1).padStart(2, "0")}-${String(day.getDate()).padStart(2, "0")}`;
    const row = days.find((one) => one.day === key);
    return [key, row ? row.sent + row.got : 0];
  });
  const most = Math.max(...all.map(([, count]) => count));
  return (
    <figure className="days">
      <figcaption>
        <strong>By day</strong>
        <span>Highest: {short(most)}</span>
      </figcaption>
      <div role="img" aria-label={all.filter(([, count]) => count).map(([day, count]) => `${dayName(day)}: ${short(count)}`).join(", ")}>
        {all.map(([day, count]) => (
          <i key={day} style={{ height: count ? `${Math.max(3, (count / most) * 100)}%` : 0 }} />
        ))}
      </div>
      <p>
        <span>{dayName(all[0][0])}</span>
        <span>Today</span>
      </p>
    </figure>
  );
}

const Count = ({ name, children }) => (
  <div>
    <dt>{name}</dt>
    <dd>{children}</dd>
  </div>
);

function Totals({ total }) {
  return (
    <>
      <p className="big-count">
        <strong>{short(total.sent + total.got)}</strong> tokens
      </p>
      <dl className="facts">
        <Count name="Sent to the model">{short(total.sent)}</Count>
        <Count name="Written by the model">{short(total.got)}</Count>
        {total.cached > 0 && <Count name="Of what was sent, reused">{short(total.cached)}</Count>}
        <Count name="Requests">{total.calls}</Count>
      </dl>
      {total.guessed > 0 && (
        <p className="muted foot">
          The service didn&rsquo;t give a count for {total.guessed} of these, so Sally estimated {total.guessed === 1 ? "it" : "them"} from the length.
        </p>
      )}
    </>
  );
}

export function UsagePage({ onError }) {
  const [span, setSpan] = useState(7);
  const [data, setData] = useState(null);
  useEffect(() => {
    api(`/usage?days=${span}`).then((next) => setData({ ...next, span }), (err) => onError(err.message));
  }, [span]);
  if (!data) return <Loading rows={4} />;

  const services = Map.groupBy
    ? [...Map.groupBy(data.models, (row) => row.host)]
    : [...new Set(data.models.map((row) => row.host))].map((host) => [host, data.models.filter((row) => row.host === host)]);
  const all = data.total.sent + data.total.got;

  return (
    <Panel about="Tokens are what model services count and charge for. This is what Sally used. Mika counts her own.">
      <div className="spans" role="group" aria-label="How far back">
        {SPANS.map(([days, name]) => (
          <button key={days} aria-pressed={span === days} onClick={() => setSpan(days)}>
            {name}
          </button>
        ))}
      </div>
      {all === 0 ? (
        <p>Nothing yet. Each answer in a chat is counted here from now on.</p>
      ) : (
        <>
          <Totals total={data.total} />
          {data.span > 1 && <Days days={data.days} since={data.since} span={data.span} />}
          {services.map(([host, rows]) => (
            <section className="group" key={host}>
              <h2>{host}</h2>
              {rows.map((row) => (
                <div className="share" key={row.model}>
                  <span>{row.model}</span>
                  <strong>{short(row.sent + row.got)}</strong>
                  <i style={{ transform: `scaleX(${(row.sent + row.got) / all})` }} />
                </div>
              ))}
            </section>
          ))}
        </>
      )}
      <p className="muted foot">Your service&rsquo;s own page shows what it really charges.</p>
    </Panel>
  );
}

const PARTS = [
  ["chat", "This chat"], ["rules", "Sally's rules, your style, memory and skills"], ["tools", "Tools she may use"], ["results", "What tools and skills returned"],
];

/** What one chat has cost, and what goes along with each message. */
export function ChatUsage({ id, onError }) {
  const [data, setData] = useState(null);
  useEffect(() => {
    setData(null);
    api(`/usage/${encodeURIComponent(id)}`).then(setData, (err) => onError(err.message));
  }, [id]);
  if (!data) return <Loading rows={4} />;
  if (!data.total.calls) return <p className="panel">No model has answered in this chat since Sally started counting.</p>;

  const { last } = data;
  const letters = PARTS.reduce((sum, [key]) => sum + (last.parts[key] || 0), 0) || 1;
  return (
    <div className="panel">
      <Totals total={data.total} />
      <section className="group">
        <h2>The last request, {short(last.sent)} tokens</h2>
        <p className="muted">{last.model} at {last.host}. The shares are estimates.</p>
        {PARTS.filter(([key]) => last.parts[key]).map(([key, name]) => (
          <div className="share" key={key}>
            <span>{name}</span>
            <strong>{Math.max(1, Math.round((last.parts[key] / letters) * 100))}%</strong>
            <i style={{ transform: `scaleX(${last.parts[key] / letters})` }} />
          </div>
        ))}
      </section>
      <p className="muted foot">Sally sends the last 12 messages, not the whole chat. A new chat starts small again.</p>
    </div>
  );
}

export function AboutPage({ health }) {
  return (
    <Panel about="Your own assistant, who hands jobs to other agents and asks you before risky steps.">
      <dl className="facts">
        <Count name="Version">{health?.version}</Count>
        <Count name="Kept on">This phone only</Count>
      </dl>
      <div className="actions">
        <button className="secondary" onClick={() => PHONE.open(HOME)}>
          Sally on GitHub
        </button>
      </div>
      <section className="group">
        <h2>Made with</h2>
        <p>
          React and Lucide icons, the Barlow Semi Condensed letters, the list of model services from
          models.dev, and emoji names from Emojibase.
        </p>
        <details className="inside">
          <summary>Their licences</summary>
          <pre className="licences">{typeof __LICENCES__ === "undefined" ? "" : __LICENCES__}</pre>
        </details>
      </section>
      <section className="group">
        <h2>Not in Sally yet</h2>
        <p>Pictures, video, voice and attachments. Mika can do some of these on this phone.</p>
      </section>
    </Panel>
  );
}
