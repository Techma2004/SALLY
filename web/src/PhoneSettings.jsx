// Settings pages about Sally herself, that only the Android app has.
import { useEffect, useState } from "react";
import { Trash2 } from "lucide-react";
import { CAN_READ, readsAnswers, setReadsAnswers } from "./voice.js";
import { api, post } from "./lib.js";
import { PHONE } from "./phone.js";
import { Loading, Panel, Pick, Switch } from "./ui.jsx";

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

const VOICES = [
  ["phone", "Your phone's own", "Ready now, nothing to download"],
  ["supertonic", "Supertonic", "Smoother. A download that runs on your phone"],
];
const SPEAKERS = { F1: "Woman 1", F2: "Woman 2", M1: "Man 1", M2: "Man 2" };
const LICENCE = "https://huggingface.co/Supertone/supertonic-3/blob/main/LICENSE";

/** Which voice reads aloud: the phone's own, or Supertonic once it's downloaded. */
function VoiceChoice({ ask, onError }) {
  const [now, setNow] = useState(null);
  const call = (what, body, method) =>
    (body ? post(what, body, method) : api(what, method && { method })).then(setNow, (err) => onError(err.message));

  useEffect(() => {
    call("/speech");
    // Leaving the page must not leave a sample talking.
    return () => PHONE?.hush?.();
  }, []);
  useEffect(() => {
    if (now?.state !== "downloading") return undefined;
    const timer = window.setInterval(() => call("/speech"), 500);
    return () => window.clearInterval(timer);
  }, [now?.state]);

  if (!now) return null;
  if (!now.can) {
    return <p className="muted">Supertonic, the smoother voice, needs a 64-bit phone. Your phone&rsquo;s own voice reads here.</p>;
  }
  const size = `${Math.round(now.size / 1_000_000)} MB`;
  const share = Math.min(1, now.had / now.size);
  const left = `${Math.max(1, Math.round((now.size - now.had) / 1_000_000))} MB`;
  const started = now.had > 0;
  const licence = async () => {
    const yes = await ask({ title: "Open this address?", text: LICENCE, action: "Open it" });
    if (yes) PHONE.open(LICENCE);
  };

  return (
    <section className="voices">
      <fieldset className="lines picks">
        <legend>Voice that reads aloud</legend>
        {VOICES.map(([value, label, hint]) => (
          <label className="line" key={value}>
            <span>
              <strong>{label}</strong>
              <small>{hint}</small>
            </span>
            <input type="radio" name="voice" checked={now.chosen === value} onChange={() => call("/speech", { chosen: value }, "PUT")} />
          </label>
        ))}
      </fieldset>
      {now.chosen === "supertonic" && now.state !== "ready" && (
        <>
          <p className="muted">
            Supertonic runs on your phone, so the words it reads don&rsquo;t leave it. It&rsquo;s a {size} download,
            best on Wi-Fi. You can leave Sally while it downloads, and a notification shows how far it is. Until
            it&rsquo;s here, your phone&rsquo;s own voice reads. Its licence (OpenRAIL-M) forbids some uses, such
            as passing its voice off as a real person.
          </p>
          {(now.state === "downloading" || started) && (
            <div className="download" role="progressbar" aria-label="Download" aria-valuenow={Math.round(share * 100)}>
              <span aria-hidden="true">
                <i style={{ transform: `scaleX(${share})` }} />
              </span>
              <p>{Math.round(share * 100)}% of {size}</p>
            </div>
          )}
          {now.problem && <p className="problem" role="alert">{now.problem}</p>}
          <div className="actions">
            {now.state === "downloading" ? (
              <button className="secondary" onClick={() => call("/speech", undefined, "DELETE")}>Pause</button>
            ) : (
              <button className="primary" onClick={() => call("/speech/download", {}, "POST")}>
                {started ? `Continue, ${left} left` : `Download, ${size}`}
              </button>
            )}
            {now.state !== "downloading" && started && (
              <button className="quiet" onClick={() => call("/speech", undefined, "DELETE")}>Delete what&rsquo;s here</button>
            )}
            <button className="quiet" onClick={licence}>Read its licence</button>
          </div>
        </>
      )}
      {now.chosen === "supertonic" && now.state === "ready" && (
        <>
          <Pick
            label="Speaker"
            value={now.speaker}
            options={now.speakers.map((one) => ({ value: one, label: SPEAKERS[one] || one }))}
            onChange={(speaker) => call("/speech", { speaker }, "PUT")}
          />
          <div className="actions">
            <button className="secondary" onClick={() => PHONE.speak("Hello, I'm Sally. This is how I sound when I read to you.")}>
              Hear it
            </button>
            <button className="quiet" onClick={() => call("/speech", undefined, "DELETE")}>Remove it, frees {size}</button>
          </div>
        </>
      )}
    </section>
  );
}

/** Everything about Sally's voice, on a page of its own so it's easy to find. */
export function VoicePage({ ask, onError }) {
  const [aloud, setAloud] = useState(readsAnswers);
  const [habits, change] = useHabits(onError);
  return (
    <Panel about="How Sally sounds when she reads to you.">
      {CAN_READ && (
        <>
          <Switch
            label="Read answers aloud"
            about="Each one as it arrives"
            on={aloud}
            onChange={(on) => {
              setReadsAnswers(on);
              setAloud(on);
            }}
          />
          {habits && (
            <Pick
              label="Reading speed"
              value={habits.pace || "normal"}
              options={[{ value: "slow", label: "Slower" }, { value: "normal", label: "Normal" }, { value: "fast", label: "Faster" }]}
              onChange={(pace) => change({ pace })}
            />
          )}
          <VoiceChoice ask={ask} onError={onError} />
        </>
      )}
    </Panel>
  );
}

export function StylePage({ onError }) {
  const [habits, change] = useHabits(onError);
  const [manner, setManner] = useState(null);
  const [saved, setSaved] = useState(false);
  if (!habits) return <Loading rows={3} />;
  const text = manner ?? habits.manner ?? "";

  return (
    <Panel about="Sally follows this in every chat. It can't change when she asks for your permission.">
      <Pick
        label="Language of her answers"
        value={habits.language ?? ""}
        options={LANGUAGES.map((name) => ({ value: name, label: name || "The one you write in" }))}
        onChange={(language) => change({ language })}
      />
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

// Something to try for each thing Sally does herself.
const EXAMPLES = {
  read_web_page: "What does bbc.com/news say?",
  search_web: "What is the price of a bag of rice in Uyo today?",
  calculate: "What is 17% of 48,500?",
  remind_me: "Remind me to read at 7 tonight, every day.",
  list_reminders: "What are my reminders?",
  cancel_reminder: "Remove the reading reminder.",
  save_note: "Add eggs to my shopping list.",
  search_notes: "What is on my shopping list?",
  search_chats: "What did we say about my exam?",
  phone_status: "How much battery and storage is left?",
  set_alarm: "Wake me at 6:30.",
  set_timer: "Set a timer for 25 minutes.",
  add_event: "Put a study group on my calendar on Friday at 4pm.",
  write_message: "Write a text to say I'm running late.",
  write_email: "Write an email to my lecturer asking for the course outline.",
  call_number: "Call a number I give you.",
  show_map: "Show me the University of Uyo on the map.",
  open_app: "Open the camera.",
  torch: "Turn on the torch.",
};

export function AbilitiesPage({ onError }) {
  const [now, setNow] = useState(null);
  const load = () => api("/abilities").then(setNow, (err) => onError(err.message));
  useEffect(() => {
    load();
  }, []);
  if (!now) return <Loading rows={4} />;
  return (
    <Panel about="Sally does these herself, without Mika. Just ask in a chat. A photo can go with your message too: tap the picture button by the box.">
      <Switch
        label="Let Sally do things herself"
        about="Off, she only chats"
        on={now.on}
        onChange={(hands) => post("/habits", { hands }, "PUT").then(load, (err) => onError(err.message))}
      />
      <ul className="rows">
        {now.items.map((one) => (
          <li key={one.name}>
            <p>
              <strong>{one.title}</strong>
              <small>&ldquo;{EXAMPLES[one.name]}&rdquo;</small>
              <small>{one.asks ? "Waits for your button" : "Looks it up at once"}</small>
            </p>
          </li>
        ))}
      </ul>
      <p className="muted foot">Searching the web shows up once a Gemini key is saved under Models.</p>
    </Panel>
  );
}

export function RemindersPage({ onError }) {
  const [list, setList] = useState(null);
  const [text, setText] = useState("");
  const [time, setTime] = useState("");
  const [daily, setDaily] = useState(false);
  const load = (call) => call.then((data) => setList(data.reminders) ?? true, (err) => onError(err.message));
  useEffect(() => {
    load(api("/reminders"));
  }, []);
  if (!list) return <Loading rows={3} />;

  return (
    <Panel about="Sally sends a notification at the time. It may be a few minutes late when the phone sleeps. You can also say “Remind me to…” in a chat.">
      <form
        onSubmit={async (event) => {
          event.preventDefault();
          if (await load(post("/reminders", { text, time, daily }))) setText("");
        }}
      >
        <label className="field">
          Remind me to
          <input value={text} onChange={(event) => setText(event.target.value)} maxLength={300} placeholder="Read for one hour" />
        </label>
        <label className="field">
          When
          <input type="datetime-local" value={time} onChange={(event) => setTime(event.target.value)} />
        </label>
        <Switch label="Every day" about="Tap it, and the words are ready to send to Sally" on={daily} onChange={setDaily} />
        <div className="actions">
          <button className="primary" disabled={!text.trim() || !time}>
            Set reminder
          </button>
        </div>
      </form>
      {list.length > 0 && (
        <ul className="rows">
          {list.map((one) => (
            <li key={one.id}>
              <p>
                {one.text}
                <small>{one.when}{one.daily ? ", every day" : ""}</small>
              </p>
              <button className="icon" onClick={() => load(api(`/reminders/${one.id}`, { method: "DELETE" }))} aria-label={`Remove "${one.text}"`}>
                <Trash2 size={18} />
              </button>
            </li>
          ))}
        </ul>
      )}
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
  const [habits, change] = useHabits(onError);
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
      {habits && (
        <Switch
          label="Save tokens"
          about="Sends less of the chat, asks for short answers and drops emoji reactions"
          on={habits.save_tokens}
          onChange={(on) => change({ save_tokens: on })}
        />
      )}
      <p className="muted foot">
        In Mika, most tokens go on her tools and skills. Switching off the ones you don&rsquo;t use, in Mika&rsquo;s own
        settings, saves the most there.
      </p>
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
