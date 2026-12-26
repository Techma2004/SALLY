import { useEffect, useState } from "react";
import {
  Check, CircleHelp, Clock, Hand, MessageSquare, Plus, RotateCcw, Square, X,
} from "lucide-react";
import { clock, isFresh, post, took, when } from "./lib.js";
import { BackButton, Empty, Loading, PageHead, Sheet, Split } from "./ui.jsx";
import { WORKERS } from "./workers.js";

const STATES = {
  asking: ["Needs you", Hand],
  queued: ["Waiting its turn", Clock],
  running: ["Working"],
  stopping: ["Stopping"],
  done: ["Done", Check],
  failed: ["Didn't finish", X],
  stopped: ["Stopped", Square],
  unknown: ["Not sure", CircleHelp],
};

const ACTIVE = new Set(["asking", "queued", "running", "stopping"]);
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

function State({ state }) {
  const [label, Icon] = STATES[state] || STATES.unknown;

  // The key makes the new state settle in when it changes.
  return (
    <span className="state" key={state}>
      {Icon ? (
        <Icon size={15} aria-hidden="true" />
      ) : (
        <span className="spin" aria-hidden="true" />
      )}
      {label}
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

/**
 * A worker asks before a step that can't be taken back. The server starts
 * sending `task.ask` with the permission gate; nothing asks before then.
 */
export function PermissionCard({ task, onDecide }) {
  const { ask } = task;

  return (
    <div className="permission enter" role="group" aria-label={ask.title}>
      <strong>
        <Hand size={17} aria-hidden="true" /> {ask.title}
      </strong>
      {ask.detail && <blockquote>{ask.detail}</blockquote>}
      <p>{ask.effect}</p>
      <div className="actions">
        <button className="primary" onClick={() => onDecide(task, true)}>
          Allow once
        </button>
        <button className="secondary" onClick={() => onDecide(task, false)}>
          Refuse
        </button>
      </div>
    </div>
  );
}

const latest = (task) =>
  task.error || task.result || task.steps.at(-1)?.text || "Waiting for a free place";

export function TaskCard({ task, onOpen, onStop, onDecide, current }) {
  return (
    <article
      className={current ? "job current" : "job"}
      data-state={task.state}
      data-worker={task.worker}
      aria-live="off"
    >
      <div className="job-top">
        <State state={task.state} />
        <small>{task.worker_label}</small>
      </div>
      <button
        className="job-open"
        onClick={() => onOpen(task)}
        aria-current={current ? "true" : undefined}
      >
        {task.goal}
      </button>
      <Route task={task} />
      <div className="job-foot">
        <p>{latest(task)}</p>
        {(task.state === "queued" || task.state === "running") && (
          <button
            className="secondary small"
            onClick={() => onStop(task)}
            aria-label={`Stop: ${task.goal}`}
          >
            Stop
          </button>
        )}
      </div>
      {task.state === "asking" && <PermissionCard task={task} onDecide={onDecide} />}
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
      <span>{task.goal}</span>
      <small>
        <State state={task.state} />
        <time dateTime={task.updated_at}>{when(task.updated_at)}</time>
      </small>
    </button>
  );
}

export function TaskDetail({ task, onClose, closeLabel, onStop, onDecide, onAgain, onChat }) {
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
      <State state={task.state} />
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

      {task.state === "asking" && <PermissionCard task={task} onDecide={onDecide} />}

      {(task.result || task.error) && (
        <section className={task.error ? "outcome bad" : "outcome"}>
          <h2>{task.error ? "What went wrong" : "Result"}</h2>
          <p>{task.error || task.result}</p>
        </section>
      )}

      <section>
        <h2>Steps</h2>
        <ol className="stops">
          {task.steps.map((step, index) => (
            <li key={index} className={isFresh(step.created_at) ? "fresh" : ""}>
              <span>{step.text}</span>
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
                }[task.state] || "On the next step"}
              </span>
            </li>
          )}
        </ol>
        {!active && task.steps.length === 0 && (
          <p className="muted">It ended before its first step.</p>
        )}
      </section>

      <div className="actions">
        {(task.state === "queued" || task.state === "running") && (
          <button className="secondary" onClick={() => onStop(task)}>
            <Square size={15} aria-hidden="true" /> Stop this job
          </button>
        )}
        {!active && (
          <button className="secondary" onClick={() => onAgain(task)}>
            <RotateCcw size={15} aria-hidden="true" /> Run it again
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

export function TasksPage({ tasks, item, onNew, onOpen, onClose, ...handlers }) {
  const all = tasks || [];
  const groups = [
    ["Needs you", all.filter((task) => task.state === "asking")],
    ["Under way", all.filter((task) => isActive(task) && task.state !== "asking")],
  ];
  const ended = all.filter((task) => !isActive(task));

  const list = (
    <div className="page-in enter">
      <PageHead
        title="Tasks"
        action={
          <button className="primary" onClick={onNew}>
            <Plus size={17} aria-hidden="true" /> New task
          </button>
        }
      />

      {!tasks && <Loading />}
      {tasks && all.length === 0 && (
        <Empty
          title="No jobs yet"
          action={
            <button className="secondary" onClick={onNew}>
              Start the first one
            </button>
          }
        >
          A job carries on by itself while you chat or close this page.
        </Empty>
      )}

      {groups.map(
        ([title, items]) =>
          items.length > 0 && (
            <section className="group" key={title}>
              <h2>{title}</h2>
              {items.map((task) => (
                <TaskCard
                  key={task.id}
                  task={task}
                  onOpen={onOpen}
                  current={task.id === item}
                  {...handlers}
                />
              ))}
            </section>
          )
      )}

      {ended.length > 0 && (
        <section className="group">
          <h2>Ended</h2>
          <div className="ended-list">
            {ended.map((task) => (
              <EndedRow
                key={task.id}
                task={task}
                onOpen={onOpen}
                current={task.id === item}
              />
            ))}
          </div>
        </section>
      )}
    </div>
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
export function NewTaskSheet({ open, onClose, userId, onStarted }) {
  const [text, setText] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  const goals = text.split("\n").map((line) => line.trim()).filter(Boolean);
  const tooMany = goals.length > MAX_JOBS;

  const start = async (event) => {
    event.preventDefault();
    if (busy || !goals.length || tooMany) return;
    setBusy(true);
    setError("");

    let left = goals;
    let first = null;
    try {
      for (const goal of goals) {
        const task = await post("/tasks", { goal: goal.slice(0, MAX_CHARS), user_id: userId });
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
          {WORKERS.map((worker) => (
            <label key={worker.id} data-worker={worker.id}>
              <input
                type="radio"
                name="worker"
                defaultChecked={worker.ready}
                disabled={!worker.ready}
              />
              <span>
                <strong>{worker.name}</strong>
                <small>{worker.ready ? worker.about : "Not connected yet"}</small>
              </span>
            </label>
          ))}
        </fieldset>

        {(error || tooMany) && (
          <p className="problem" role="alert">
            {error || `That's ${goals.length} jobs. Start up to ${MAX_JOBS} at a time.`}
          </p>
        )}

        <div className="actions">
          <button className="primary" disabled={busy || !goals.length || tooMany}>
            {goals.length > 1 ? `Start ${goals.length} jobs` : "Start the job"}
          </button>
        </div>
      </form>
    </Sheet>
  );
}
