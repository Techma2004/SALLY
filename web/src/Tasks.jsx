import { useEffect, useLayoutEffect, useRef, useState } from "react";
import {
  ArrowUp, ChevronDown, Hand, ListFilter, ListPlus, MessageSquare, RotateCcw, Search, Square, Trash2,
} from "lucide-react";
import { Files } from "./Files.jsx";
import { clock, isFresh, post, took, when } from "./lib.js";
import { PHONE } from "./phone.js";
import { Rich } from "./Rich.jsx";
import { stepWords } from "./steps.js";
import { BackButton, Empty, Loading, Menu, Sheet, Split, Top } from "./ui.jsx";
import { usual } from "./workers.js";

const STATES = {
  asking: "Needs you",
  queued: "Waiting its turn",
  running: "Working",
  stopping: "Stopping",
  done: "Done",
  failed: "Didn't finish",
  stopped: "Stopped",
  unknown: "Not sure",
};

// What stands in the middle of the ring once a job has ended or asks.
const SIGNS = {
  asking: "M12 8.2v4.6M12 15.7v.1",
  done: "M8.6 12.3l2.3 2.3 4.6-5",
  failed: "M9.6 9.6l4.8 4.8M14.4 9.6l-4.8 4.8",
  stopped: "M10 10h4v4h-4z",
  unknown: "M12 8.2v4.6M12 15.7v.1",
};

const RING = 2 * Math.PI * 9.5;
const FOLDED_KEY = "sally-folded";
const ACTIVE = new Set(["asking", "queued", "running", "stopping", "unknown"]);
const MAX_JOBS = 5;
const MAX_CHARS = 500;

export const isActive = (task) => ACTIVE.has(task.state);
export const activeCount = (tasks) => tasks.filter(isActive).length;

/** The live job list, or null until the first answer. */
export function useTasks(userId) {
  const [tasks, setTasks] = useState(null);

  useEffect(() => {
    // EventSource reconnects by itself when Sally restarts.
    const source = new EventSource(
      `/tasks/stream?user_id=${encodeURIComponent(userId)}`
    );
    source.onmessage = (event) => {
      const data = JSON.parse(event.data);
      if (data.type === "tasks") setTasks(data.tasks);
    };
    return () => source.close();
  }, [userId]);

  return tasks;
}

/** How much of a job is done, from 0 to 1. Without a total it only gets closer. */
function part({ state, steps, total }) {
  if (state === "done") return 1;
  return total ? Math.min(1, steps.length / total) : 1 - 1 / (1 + steps.length * 0.35);
}

/** A ring that fills as steps finish. */
function Ring({ task, size = 26 }) {
  return (
    <svg className="ring" width={size} height={size} viewBox="0 0 24 24" aria-hidden="true">
      <circle className="ring-all" cx="12" cy="12" r="9.5" />
      <circle
        className="ring-done"
        cx="12"
        cy="12"
        r="9.5"
        transform="rotate(-90 12 12)"
        style={{ strokeDasharray: RING, strokeDashoffset: RING * (1 - part(task)) }}
      />
      {SIGNS[task.state] ? (
        <path className="ring-sign" key={task.state} d={SIGNS[task.state]} />
      ) : (
        <circle className="ring-dot" cx="12" cy="12" r="2.6" />
      )}
    </svg>
  );
}

function State({ task }) {
  const { state, steps, total } = task;
  const count = steps.length;
  const counted = count === 1 ? "1 step" : `${count} steps`;
  const far = !["running", "stopping", "asking"].includes(state)
    ? ""
    : total
      ? `${count} of ${total} steps`
      : count
        ? counted
        : "";

  // The key makes the new state settle in when it changes.
  return (
    <span className="state" key={state}>
      {STATES[state] || STATES.unknown}
      {far && <small>{far}</small>}
    </span>
  );
}

/** The job as a line: one stop for each finished step, and an open one ahead. */
function Route({ task }) {
  const from = Math.max(0, task.steps.length - 11);

  return (
    <div className="route" aria-hidden="true">
      <i />
      {task.steps.slice(from).map((step, index) => (
        <i key={from + index} className={isFresh(step.created_at) ? "fresh" : ""} />
      ))}
      {isActive(task) && <i className="next" />}
    </div>
  );
}

/** A worker's own question, answered with a button or in your words. */
function Question({ task, onAnswer }) {
  const { ask } = task;
  const [text, setText] = useState("");

  const send = (event) => {
    event.preventDefault();
    if (text.trim()) onAnswer(task, text.trim());
  };

  return (
    <form onSubmit={send}>
      {ask.options?.length > 0 && (
        <div className="options">
          {ask.options.map((option) => (
            <button type="button" className="secondary" key={option} onClick={() => onAnswer(task, option)}>
              {option}
            </button>
          ))}
        </div>
      )}
      <label className="field">
        Your answer
        <input value={text} maxLength={2000} onChange={(event) => setText(event.target.value)} enterKeyHint="send" />
      </label>
      <div className="actions">
        <button className="primary" disabled={!text.trim()}>
          Answer
        </button>
      </div>
    </form>
  );
}

/**
 * Something a job waits for. "start" asks before a job that can't be taken
 * back, and "approve" before one step of it. "question" passes on what the
 * worker asks, and "phone" is a step only you can do over there, so it has no
 * button that says yes.
 */
export function PermissionCard({ task, onDecide, onAnswer }) {
  const { ask } = task;
  const kind = ask.kind || "start";

  return (
    <div className="permission enter" role="group" aria-label={ask.title}>
      <strong>
        <Hand size={17} aria-hidden="true" /> {ask.title}
      </strong>
      {(ask.quote || ask.detail) && <blockquote>{ask.quote || ask.detail}</blockquote>}
      {ask.effect && <p>{ask.effect}</p>}
      {kind === "question" && <Question key={ask.id} task={task} onAnswer={onAnswer} />}
      {kind === "phone" && PHONE && (
        <div className="actions">
          <button className="primary" onClick={() => PHONE.openMika()}>
            Open Mika
          </button>
        </div>
      )}
      {(kind === "start" || kind === "approve") && (
        <div className="actions">
          <button className="primary" onClick={() => onDecide(task, true)}>
            Allow once
          </button>
          <button className="secondary" onClick={() => onDecide(task, false)}>
            Refuse
          </button>
        </div>
      )}
    </div>
  );
}

/** What Mika does between two steps, as far as she tells. */
const WAITS = { starting: "Mika is getting ready", thinking: "Mika is thinking" };

/** An answer as one plain line, for a card. The job's page shows all of it. */
const short = (text) => text && text.replace(/```\w*|[`*]|^#+ /gm, "").replace(/\s+/g, " ").trim().slice(0, 300);

/** How long it has been, counted on the screen. */
function Since({ from }) {
  const [, turn] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => turn((n) => n + 1), 1000);
    return () => window.clearInterval(timer);
  }, []);
  return <time>{took(from, new Date())}</time>;
}

/** Plain words first. A tap shows the worker's own name for the step. */
function Step({ text }) {
  const [open, setOpen] = useState(false);
  const { words, raw } = stepWords(text);

  if (!raw) return <span>{words}</span>;
  return (
    <button type="button" className="step" onClick={() => setOpen(!open)} aria-expanded={open}>
      {words}
      {open && <code>{raw}</code>}
    </button>
  );
}

/** A job that hasn't started is refused, not stopped. */
const canStop = ({ state, ask }) =>
  ["queued", "running", "unknown"].includes(state) ||
  (state === "asking" && ask && ask.kind !== "start");

const latest = (task) =>
  short(task.error || task.result) ||
  (task.state === "running" && task.waiting && WAITS[task.waiting]) ||
  (task.steps.length > 0 && stepWords(task.steps.at(-1).text).words) ||
  { asking: "Waiting for your answer", queued: "Waiting for a free place" }[task.state] ||
  (isActive(task) ? "Getting started" : "");

/** The start of a result, as it was written. The job's page shows all of it. */
function Start({ text, onOpen }) {
  const ref = useRef(null);
  const [more, setMore] = useState(false);

  useLayoutEffect(() => {
    const look = () => setMore(ref.current.scrollHeight > ref.current.clientHeight + 4);
    look();
    window.addEventListener("resize", look);
    return () => window.removeEventListener("resize", look);
  }, [text]);

  return (
    <div className="job-result">
      <div className={more ? "job-start more" : "job-start"} ref={ref}>
        <Rich text={text} />
      </div>
      {more && (
        <button className="secondary small" onClick={onOpen}>
          Show all
        </button>
      )}
    </div>
  );
}

export function TaskCard({ task, full, onOpen, onStop, onDecide, onAnswer, onCheck, current }) {
  const whole = full && task.state === "done" && task.result;
  const line = whole ? "" : latest(task);

  return (
    <article
      className={current ? "job current" : "job"}
      data-state={task.state}
      data-worker={task.worker}
      aria-live="off"
    >
      <Ring task={task} />
      <div className="job-main">
        <button
          className="job-open"
          onClick={() => onOpen(task)}
          aria-current={current ? "true" : undefined}
        >
          {task.goal}
        </button>
        <p className="job-state">
          <State task={task} />
          <small>{task.worker_label}</small>
        </p>
        <Route task={task} />
        {(line || task.state === "unknown" || canStop(task)) && <div className="job-foot">
          {line && <p>{line}</p>}
          {task.state === "unknown" && (
            <button className="secondary small" onClick={onCheck}>
              Check again
            </button>
          )}
          {canStop(task) && (
            <button
              className="secondary small"
              onClick={() => onStop(task)}
              aria-label={`Stop: ${task.goal}`}
            >
              Stop
            </button>
          )}
        </div>}
      </div>
      {whole && <Start text={task.result} onOpen={() => onOpen(task)} />}
      {full && <Files task={task} />}
      {task.state === "asking" && (
        <div className="branch">
          <PermissionCard task={task} onDecide={onDecide} onAnswer={onAnswer} />
        </div>
      )}
    </article>
  );
}

function EndedRow({ task, onOpen, current }) {
  return (
    <button
      className={current ? "ended current" : "ended"}
      data-state={task.state}
      data-worker={task.worker}
      onClick={() => onOpen(task)}
      aria-current={current ? "true" : undefined}
    >
      <Ring task={task} size={24} />
      <span className="ended-goal">{task.goal}</span>
      <time dateTime={task.updated_at}>{when(task.updated_at)}</time>
      <State task={task} />
    </button>
  );
}

export function TaskDetail({
  task, onClose, closeLabel, onStop, onDecide, onAnswer, onCheck, onAgain, onChat, onForget,
}) {
  if (!task) {
    return (
      <div className="detail">
        <BackButton onClick={onClose}>{closeLabel}</BackButton>
        <Empty title="This job isn't in the list any more" />
      </div>
    );
  }

  const active = isActive(task);

  return (
    <article
      className="detail enter-side"
      key={task.id}
      data-state={task.state}
      data-worker={task.worker}
    >
      <BackButton onClick={onClose}>{closeLabel}</BackButton>
      <p className="detail-state">
        <Ring task={task} size={30} /> <State task={task} />
      </p>
      <h1>{task.goal}</h1>

      <dl className="job-facts">
        <div>
          <dt>Worker</dt>
          <dd>{task.worker_label}</dd>
        </div>
        <div>
          <dt>Started</dt>
          <dd>{when(task.created_at)}</dd>
        </div>
        <div>
          <dt>{active ? "So far" : "Took"}</dt>
          <dd>{took(task.created_at, task.updated_at)}</dd>
        </div>
      </dl>

      {task.state === "asking" && (
        <PermissionCard task={task} onDecide={onDecide} onAnswer={onAnswer} />
      )}

      {(task.result || task.error) && (
        <section className={task.error ? "outcome bad" : "outcome"}>
          <h2>{task.error ? "What went wrong" : "Result"}</h2>
          <Rich text={task.error || task.result} />
        </section>
      )}
      <Files task={task} />

      <section>
        <h2>Steps</h2>
        <ol className="stops">
          {task.steps.map((step, index) => (
            <li key={index} className={isFresh(step.created_at) ? "fresh" : ""}>
              <Step text={step.text} />
              <time dateTime={step.created_at}>{clock(step.created_at, true)}</time>
            </li>
          ))}
          {active && (
            <li className="next">
              <span>
                {{
                  asking: "Waiting for your answer",
                  queued: "Starts when a place is free",
                  stopping: "Stopping",
                  unknown: "No answer from the worker yet",
                }[task.state] ||
                  WAITS[task.waiting] ||
                  "On the next step"}
              </span>
              {task.state === "running" && task.waiting && <Since from={task.waiting_since} />}
            </li>
          )}
        </ol>
        {!active && task.steps.length === 0 && (
          <p className="muted">No steps are kept for it.</p>
        )}
      </section>

      <div className="actions">
        {task.state === "unknown" && (
          <button className="primary" onClick={onCheck}>
            <RotateCcw size={15} aria-hidden="true" /> Check again
          </button>
        )}
        {canStop(task) && (
          <button className="secondary" onClick={() => onStop(task)}>
            <Square size={15} aria-hidden="true" /> Stop this job
          </button>
        )}
        {!active && (
          <button className="secondary" onClick={() => onAgain(task)} hidden={task.worker === "tools"}>
            <RotateCcw size={15} aria-hidden="true" /> Run it again
          </button>
        )}
        {PHONE && !active && (task.result || task.error || task.steps.length > 0) && (
          <button className="secondary" onClick={() => onForget(task)}>
            <Trash2 size={15} aria-hidden="true" /> Delete the result
          </button>
        )}
        {onChat && task.conversation_id && (
          <button className="secondary" onClick={() => onChat(task)}>
            <MessageSquare size={15} aria-hidden="true" /> Open its chat
          </button>
        )}
      </div>
    </article>
  );
}

const FILTERS = [
  ["all", "All tasks", () => true],
  ["asking", "Needs you", (task) => task.state === "asking"],
  ["active", "Under way", (task) => isActive(task) && task.state !== "asking"],
  ["ended", "Ended", (task) => !isActive(task)],
];

/** A group that folds away when you tap its name. */
function Group({ id, title, count, folded, onFold, children }) {
  return (
    <section className={folded ? "group folded" : "group"}>
      <h2>
        <button onClick={() => onFold(id)} aria-expanded={!folded}>
          {title} <small>{count}</small>
          <ChevronDown size={18} aria-hidden="true" />
        </button>
      </h2>
      <div className="fold" inert={folded ? "" : undefined}>
        <div>{children}</div>
      </div>
    </section>
  );
}

function QuickAdd({ place, onAdd }) {
  const [goal, setGoal] = useState("");
  const [busy, setBusy] = useState(false);

  const add = async (event) => {
    event.preventDefault();
    if (busy || !goal.trim()) return;
    setBusy(true);
    if (await onAdd(goal.trim())) setGoal("");
    setBusy(false);
  };

  return (
    <form className="quick" onSubmit={add}>
      <input
        value={goal}
        maxLength={MAX_CHARS}
        onChange={(event) => setGoal(event.target.value)}
        placeholder={`Add a task to ${place}`}
        aria-label={`Add a task to ${place}`}
        enterKeyHint="send"
      />
      <button className="send" disabled={busy || !goal.trim()} aria-label="Start this task">
        <ArrowUp size={20} />
      </button>
    </form>
  );
}

export function TasksPage({
  tasks, item, channels, channel, onNew, onAdd, onOpen, onClose, ...handlers
}) {
  const [shown, setShown] = useState("");
  const [filter, setFilter] = useState("all");
  const [query, setQuery] = useState("");
  const [menu, setMenu] = useState(null);
  const [folded, setFolded] = useState(() => {
    try {
      return JSON.parse(localStorage.getItem(FOLDED_KEY)) || [];
    } catch {
      return [];
    }
  });

  const all = tasks || [];
  const picked = channels.find((one) => one.id === shown);
  // With every channel showing, a new task goes where the chat is.
  const target = picked || channels.find((one) => one.id === channel) || channels[0];
  const [, filterName, wanted] = FILTERS.find(([key]) => key === filter);
  const search = query.trim().toLowerCase();
  const found = all.filter(
    (task) =>
      (!picked || (task.channel || "main") === picked.id) &&
      wanted(task) &&
      (!search || task.goal.toLowerCase().includes(search))
  );
  const groups = FILTERS.slice(1)
    .map(([id, title, belongs]) => [id, title, found.filter(belongs)])
    .filter(([, , items]) => items.length);

  const fold = (id) => {
    const next = folded.includes(id) ? folded.filter((one) => one !== id) : [...folded, id];
    setFolded(next);
    localStorage.setItem(FOLDED_KEY, JSON.stringify(next));
  };
  const at = (event) => event.currentTarget.getBoundingClientRect();
  const pickChannel = (event) =>
    setMenu({
      at: at(event),
      title: "Show tasks from",
      items: [{ id: "", name: "All channels" }, ...channels].map((one) => ({
        label: one.name,
        on: one.id === shown,
        run: () => setShown(one.id),
      })),
    });
  const pickFilter = (event) =>
    setMenu({
      at: at(event),
      title: "Show",
      items: FILTERS.map(([key, label]) => ({
        label,
        on: key === filter,
        run: () => setFilter(key),
      })),
    });

  const list = (
    <>
      <Top
        title="Tasks"
        sub={
          <>
            {picked?.name || "All channels"} <ChevronDown size={14} aria-hidden="true" />
          </>
        }
        onTitle={pickChannel}
        label={`Tasks from ${picked?.name || "all channels"}. Change channel`}
      >
        <button className="icon" onClick={onNew} aria-label="New task" title="New task">
          <ListPlus size={21} />
        </button>
      </Top>
      <div className="page-in">
        <div className="finder">
          <label className="search">
            <Search size={18} aria-hidden="true" />
            <input
              type="search"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="Search tasks"
              aria-label="Search tasks"
            />
          </label>
          <button
            className={filter === "all" ? "icon filter" : "icon filter on"}
            onClick={pickFilter}
            aria-label={`Filter: ${filterName}`}
            title={`Filter: ${filterName}`}
          >
            <ListFilter size={20} />
          </button>
        </div>

        {!tasks && <Loading />}
        {tasks && all.length === 0 && (
          <Empty title="No jobs yet">
            A job carries on by itself while you chat or close this page. Write the first one
            below.
          </Empty>
        )}
        {all.length > 0 && found.length === 0 && (
          <Empty
            title="No task matches"
            action={
              <button
                className="secondary"
                onClick={() => {
                  setShown("");
                  setFilter("all");
                  setQuery("");
                }}
              >
                Show all tasks
              </button>
            }
          />
        )}

        {groups.map(([id, title, items]) => (
          <Group
            key={id}
            id={id}
            title={title}
            count={items.length}
            folded={folded.includes(id) && !search}
            onFold={fold}
          >
            {items.map((task) =>
              id === "ended" ? (
                <EndedRow key={task.id} task={task} onOpen={onOpen} current={task.id === item} />
              ) : (
                <TaskCard
                  key={task.id}
                  task={task}
                  onOpen={onOpen}
                  current={task.id === item}
                  {...handlers}
                />
              )
            )}
          </Group>
        ))}
      </div>
      <QuickAdd place={target.name} onAdd={(goal) => onAdd(goal, target.id)} />
      <Menu {...(menu || { at: null, items: [] })} onClose={() => setMenu(null)} />
    </>
  );

  return (
    <Split
      open={Boolean(item)}
      label="Job"
      list={list}
      detail={
        item ? (
          tasks && (
            <TaskDetail
              task={all.find((task) => task.id === item)}
              onClose={onClose}
              closeLabel="All tasks"
              {...handlers}
            />
          )
        ) : (
          <Empty title="Choose a job">Its steps and result show here.</Empty>
        )
      }
    />
  );
}

/** Start jobs without the chat: one per line, and who should do them. */
export function NewTaskSheet({ open, onClose, userId, channel, workers, asked, onConnect, onStarted }) {
  const [chosen, setChosen] = useState("");
  const [text, setText] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (open) setChosen(asked || "");
  }, [open]);

  const goals = text.split("\n").map((line) => line.trim()).filter(Boolean);
  const tooMany = goals.length > MAX_JOBS;
  const worker = workers.find((one) => one.id === chosen && one.ready)?.id || usual(workers);

  const start = async (event) => {
    event.preventDefault();
    if (busy || !worker || !goals.length || tooMany) return;
    setBusy(true);
    setError("");

    let left = goals;
    let first = null;
    try {
      for (const goal of goals) {
        const task = await post("/tasks", {
          goal: goal.slice(0, MAX_CHARS),
          user_id: userId,
          worker,
          channel: channel.id,
        });
        first ||= task;
        left = left.slice(1);
      }
      setText("");
      onStarted(first);
    } catch (err) {
      // Keep only what hasn't started, so trying again can't start one twice.
      setText(left.join("\n"));
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Sheet open={open} onClose={onClose} title="New task">
      <form onSubmit={start}>
        <label className="field">
          What should be done?
          <textarea
            rows={4}
            value={text}
            onChange={(event) => setText(event.target.value)}
            placeholder="One job per line"
          />
        </label>

        <fieldset className="choices">
          <legend>Who should do it?</legend>
          {workers.map((one) => (
            <label key={one.id} data-worker={one.id}>
              <input
                type="radio"
                name="worker"
                checked={one.id === worker}
                onChange={() => setChosen(one.id)}
                disabled={!one.ready}
              />
              <span>
                <strong>{one.name}</strong>
                <small>{one.ready ? one.about : "Not connected yet"}</small>
              </span>
            </label>
          ))}
        </fieldset>

        <p className="muted foot">It goes to the {channel.name} channel.</p>

        {(error || tooMany) && (
          <p className="problem" role="alert">
            {error || `That's ${goals.length} jobs. Start up to ${MAX_JOBS} at a time.`}
          </p>
        )}

        <div className="actions">
          {worker ? (
            <button className="primary" disabled={busy || !goals.length || tooMany}>
              {goals.length > 1 ? `Start ${goals.length} jobs` : "Start the job"}
            </button>
          ) : (
            <button className="primary" type="button" onClick={onConnect}>
              {PHONE ? "Connect Mika" : "Connect a worker first"}
            </button>
          )}
        </div>
      </form>
    </Sheet>
  );
}
