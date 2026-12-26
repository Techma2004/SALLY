import { useEffect, useState } from "react";
import { Search, Trash2 } from "lucide-react";
import { api, when } from "./lib.js";
import { Empty, Loading, Panel } from "./ui.jsx";

const pretty = (name) =>
  name.replace(/_/g, " ").replace(/^./, (char) => char.toUpperCase());

/** Reads one address when the page opens. null means it's still on its way. */
function useData(path, onError) {
  const [data, setData] = useState(null);

  useEffect(() => {
    let current = true;
    api(path)
      .then((next) => current && setData(next))
      .catch((err) => current && onError(err.message));
    return () => {
      current = false;
    };
  }, [path]);

  return data;
}

export function MemoryPage({ ask, onError }) {
  const [query, setQuery] = useState("");
  const [memories, setMemories] = useState(null);

  useEffect(() => {
    let current = true;
    const words = query.trim();
    const timer = window.setTimeout(
      () => {
        api(
          words
            ? `/memory?q=${encodeURIComponent(words)}&limit=50`
            : "/memory/recent?limit=50"
        )
          .then((data) => current && setMemories(data.results || []))
          .catch((err) => current && onError(err.message));
      },
      memories ? 250 : 0
    );

    return () => {
      current = false;
      window.clearTimeout(timer);
    };
  }, [query]);

  const forget = async (memory) => {
    const yes = await ask({
      title: "Forget this?",
      text: `"${memory.content}" won't be used again. This can't be undone.`,
      action: "Forget it",
    });
    if (!yes) return;

    try {
      await api(`/memory/${encodeURIComponent(memory.id)}`, { method: "DELETE" });
      setMemories((now) => now.filter((item) => item.id !== memory.id));
    } catch (err) {
      onError(err.message);
    }
  };

  return (
    <Panel about="What Sally picked up from your chats.">
      <label className="search">
        <Search size={18} aria-hidden="true" />
        <input
          type="search"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          placeholder="Search memory"
          aria-label="Search memory"
        />
      </label>

      {!memories && <Loading />}
      {memories?.length === 0 &&
        (query.trim() ? (
          <Empty title="Nothing matches that">Try one word from it.</Empty>
        ) : (
          <Empty title="Nothing saved yet">
            Say "remember that…" in the chat, and it shows here.
          </Empty>
        ))}
      <ul className="rows">
        {memories?.map((memory) => (
          <li key={memory.id}>
            <div>
              <p>{memory.content}</p>
              <small>
                {pretty(memory.type)}, {when(memory.created_at)}
              </small>
            </div>
            <button
              className="icon"
              onClick={() => forget(memory)}
              aria-label={`Forget: ${memory.content}`}
            >
              <Trash2 size={17} />
            </button>
          </li>
        ))}
      </ul>
    </Panel>
  );
}

export function ToolsPage({ onError }) {
  const data = useData("/tools", onError);

  return (
    <Panel about="What Sally can do exactly, without guessing.">
      {!data && <Loading rows={5} />}
      <ul className="rows">
        {data?.tools?.map((tool) => (
          <li key={tool.name}>
            <div>
              <strong>{pretty(tool.name)}</strong>
              <p>{tool.description}</p>
              <small>
                {tool.requires_inference
                  ? "Exact result, worded by the model"
                  : "Exact result, no model needed"}
                . Safety label: {tool.safety}
              </small>
            </div>
          </li>
        ))}
      </ul>
    </Panel>
  );
}

function Meter({ label, value, percent }) {
  return (
    <div className="meter">
      <dt>{label}</dt>
      <dd>{value}</dd>
      <span aria-hidden="true">
        <i style={{ transform: `scaleX(${Math.min(100, percent || 0) / 100})` }} />
      </span>
    </div>
  );
}

export function SystemPage({ stats, health, online, onRefresh }) {
  const facts = stats && [
    ["Model", (stats.model || "None").split("/").pop()],
    ["Working memory", `${stats.context_tokens} tokens`],
    ["Memory database", `${stats.memory_db_mb} MB`],
    ["Web port", stats.web_port ?? 5678],
    ["Sally's version", health?.version ?? "Unknown"],
  ];

  return (
    <Panel
      about={online === false ? "Sally isn't answering." : "The PC that Sally runs on."}
      action={
        <button className="secondary" onClick={onRefresh}>
          Refresh
        </button>
      }
    >
      {!stats && online !== false && <Loading rows={4} />}
      {stats && (
        <>
          <dl className="meters">
            <Meter label="Processor" value={`${stats.cpu_percent}%`} percent={stats.cpu_percent} />
            <Meter
              label="RAM"
              value={`${stats.ram_used_gb} of ${stats.ram_total_gb} GB`}
              percent={stats.ram_percent}
            />
            <Meter label="Disk" value={`${stats.disk_percent}%`} percent={stats.disk_percent} />
          </dl>
          <dl className="facts">
            {facts.map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
        </>
      )}
    </Panel>
  );
}

function Examples({ items, onTry, busy }) {
  return (
    <div className="examples">
      {items.map((example) => (
        <button key={example} onClick={() => onTry(example)} disabled={busy}>
          {example}
        </button>
      ))}
    </div>
  );
}

function Commands({ commands }) {
  return (
    <section className="group">
      <h2>Commands</h2>
      <ul className="rows">
        {commands.map((command) => (
          <li key={command.name}>
            <div>
              <strong>/{command.name}</strong>
              <p>{command.hint}</p>
            </div>
            <button className="secondary small" onClick={command.run}>
              Run
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}

/** Help for the Android app, which has no model and no tools of its own. */
export function PhoneHelp({ commands }) {
  return (
    <Panel about="Sally runs on this phone and hands your jobs to Mika.">
      <section className="group">
        <h2>Jobs</h2>
        <p>
          Write /task in the chat, then one job per line, or add one on the Tasks page. That works
          without a model. With one, Sally also chats and proposes jobs herself.
        </p>
      </section>
      <section className="group">
        <h2>When Sally asks first</h2>
        <p>
          A job that only looks something up starts by itself. Sally asks before one that could
          reach a person, spend, call, delete or install something, and whenever she can&rsquo;t
          tell. Payments stay yours to finish on the phone.
        </p>
      </section>
      <section className="group">
        <h2>What leaves this phone</h2>
        <p>
          Your chat messages go to the model service you chose. What Mika finds stays here, unless
          you agree to send one result for one answer. You can delete a result on the job&rsquo;s
          page.
        </p>
      </section>
      <section className="group">
        <h2>Connections</h2>
        <p>
          Under Settings, Connections, you can add services that speak MCP. Sally may read with
          them by herself, and what she reads goes to your model. A tool that changes something
          shows you every detail and waits for your button.
        </p>
      </section>
      <section className="group">
        <h2>Skills and plugins</h2>
        <p>
          A skill tells Sally how you want one kind of work done. She sees its name and
          description, and reads the rest when she needs it. A plugin brings skills and
          connections together. Neither can allow a job for you.
        </p>
      </section>
      <section className="group">
        <h2>Replies and reactions</h2>
        <p>
          Swipe one of Sally&rsquo;s messages to the right, or one of yours to the left, to reply to it.
          Hold a message to react to it, copy it or reply. Sally sees your reaction with your next message, and can
          react to yours. A reaction never allows a job: that takes its own button.
        </p>
      </section>
      <section className="group">
        <h2>If the connection drops</h2>
        <p>
          Sally asks Mika about the same job and never sends it twice. Until she knows, the job
          says &ldquo;Not sure&rdquo;.
        </p>
      </section>
      <Commands commands={commands} />
    </Panel>
  );
}

export function HelpPage({ onError, onTry, busy, commands }) {
  const data = useData("/help", onError);
  const list = (items) => (
    <ul className="rows">
      {items.map((item) => (
        <li key={item.name}>
          <div>
            <strong>{item.title || pretty(item.name)}</strong>
            <p>{item.description}</p>
            <Examples items={item.examples} onTry={onTry} busy={busy} />
          </div>
        </li>
      ))}
    </ul>
  );

  return (
    <Panel about="Write to Sally the way you'd write to a person. Tap an example to try it.">
      {!data && <Loading rows={5} />}
      {data && (
        <>
          <section className="group">
            <h2>Jobs</h2>
            <p>
              Write /task in the chat, then one job per line. Each job runs by itself, and its
              card shows every step.
            </p>
          </section>
          {data.memory && (
            <section className="group">
              <h2>Memory</h2>
              <p>{data.memory.description}</p>
              <ul className="bullets">
                {data.memory.say.map((phrase) => (
                  <li key={phrase}>{phrase}</li>
                ))}
              </ul>
              <Examples items={data.memory.examples} onTry={onTry} busy={busy} />
            </section>
          )}
          <section className="group">
            <h2>Exact answers</h2>
            {list(data.tools)}
          </section>
          <section className="group">
            <h2>Longer thinking</h2>
            {list(data.agents)}
          </section>
          <Commands commands={commands} />
          <section className="group">
            <h2>Tips</h2>
            <ul className="bullets">
              {data.tips.map((tip) => (
                <li key={tip}>{tip}</li>
              ))}
            </ul>
          </section>
        </>
      )}
    </Panel>
  );
}
