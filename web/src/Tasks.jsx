import { useEffect, useState } from "react";
import { Check, CircleHelp, Clock, Square, X } from "lucide-react";

const STATES = {
  queued: "Waiting",
  running: "Working",
  stopping: "Stopping",
  done: "Done",
  failed: "Failed",
  stopped: "Stopped",
  unknown: "Not sure",
};

const ACTIVE = new Set(["queued", "running", "stopping"]);

/** The live task list. The server pushes it again after every change. */
export function useTasks(userId) {
  const [tasks, setTasks] = useState([]);

  useEffect(() => {
    // EventSource reconnects by itself when SALLY restarts.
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

function StateIcon({ state }) {
  if (state === "running" || state === "stopping") {
    return <span className="spin" aria-hidden="true" />;
  }
  const Icon = {
    queued: Clock,
    done: Check,
    failed: X,
    stopped: Square,
    unknown: CircleHelp,
  }[state];
  return <Icon size={14} aria-hidden="true" />;
}

export function TaskCard({ task, onStop, startOpen = false }) {
  const [open, setOpen] = useState(startOpen);
  const last = task.steps[task.steps.length - 1];
  const detail =
    task.error || task.result || last?.text || "Waiting for a free place";

  return (
    <article className={`task ${task.state}`} aria-live="off">
      <div className="task-top">
        <div className="task-main">
          <strong>{task.goal}</strong>
          <small>
            <span className="task-state">
              <StateIcon state={task.state} /> {STATES[task.state]}
            </span>
            <span>{task.worker_label}</span>
          </small>
        </div>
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

      <p className="task-detail">{detail}</p>

      {task.steps.length > 0 && (
        <button
          className="link"
          onClick={() => setOpen(!open)}
          aria-expanded={open}
        >
          {open ? "Hide steps" : `Show steps (${task.steps.length})`}
        </button>
      )}

      {open && (
        <ol className="task-steps">
          {task.steps.map((step) => (
            <li key={step.created_at}>
              <span>{step.text}</span>
              <time dateTime={step.created_at}>
                {new Date(step.created_at).toLocaleTimeString([], {
                  hour: "numeric",
                  minute: "2-digit",
                  second: "2-digit",
                })}
              </time>
            </li>
          ))}
        </ol>
      )}
    </article>
  );
}

export function TasksPage({ tasks, onStop, onNew }) {
  const active = tasks.filter((task) => ACTIVE.has(task.state));
  const ended = tasks.filter((task) => !ACTIVE.has(task.state));

  const group = (title, items, startOpen) =>
    items.length > 0 && (
      <section className="task-group">
        <h2>{title}</h2>
        {items.map((task) => (
          <TaskCard
            key={task.id}
            task={task}
            onStop={onStop}
            startOpen={startOpen}
          />
        ))}
      </section>
    );

  return (
    <main className="page">
      <div className="page-head">
        <h1>Tasks</h1>
        <button className="primary" onClick={onNew}>
          New task
        </button>
      </div>
      <p className="muted">
        Work that carries on while you chat. For now a practice worker does it,
        and it only counts to ten.
      </p>

      {tasks.length === 0 && (
        <p className="empty">Nothing here yet. Start one from the chat with /task.</p>
      )}
      {group("In progress", active, true)}
      {group("Ended", ended, false)}
    </main>
  );
}

export const activeCount = (tasks) =>
  tasks.filter((task) => ACTIVE.has(task.state)).length;
