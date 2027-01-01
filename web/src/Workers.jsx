import { Cable, Laptop, Plus, Smartphone } from "lucide-react";
import { isActive } from "./Tasks.jsx";
import { Page } from "./ui.jsx";
import { when } from "./lib.js";

const ICONS = { mika: Smartphone, hermes: Laptop };

/** `canConnect`: the workers that can be connected from here. */
export function WorkersPage({ workers, tasks, onNew, onOpen, onConnect, canConnect }) {
  return (
    <Page title="Workers" about="Who does the jobs. Sally hands them out and keeps the record.">
      {workers.map((worker) => {
        const Icon = ICONS[worker.id];
        const mine = (tasks || []).filter((task) => task.worker === worker.id);
        const busy = mine.filter(isActive);
        const last = mine.find((task) => !isActive(task));

        return (
          <article
            className={worker.ready ? "worker" : "worker away"}
            data-worker={worker.id}
            key={worker.id}
          >
            <span className="worker-icon">
              <Icon size={22} aria-hidden="true" />
            </span>
            <div>
              <h2>{worker.name}</h2>
              <p className="worker-place">
                {worker.place}
                <span>{worker.ready ? "Ready" : "Not connected yet"}</span>
              </p>
              <p>{worker.about}</p>

              {worker.ready ? (
                <>
                  {busy.map((task) => (
                    <button className="worker-job" key={task.id} onClick={() => onOpen(task)}>
                      <span className="spin" aria-hidden="true" /> {task.goal}
                    </button>
                  ))}
                  {!busy.length && last && (
                    <button className="worker-job" onClick={() => onOpen(last)}>
                      Last job, {when(last.updated_at)}: {last.goal}
                    </button>
                  )}
                  <div className="actions">
                    <button className="secondary" onClick={() => onNew(worker.id)}>
                      <Plus size={16} aria-hidden="true" /> Give it a job
                    </button>
                    {canConnect.includes(worker.id) && (
                      <button className="secondary" onClick={() => onConnect(worker.id)}>
                        <Cable size={16} aria-hidden="true" /> Connection
                      </button>
                    )}
                  </div>
                </>
              ) : canConnect.includes(worker.id) ? (
                <button className="primary" onClick={() => onConnect(worker.id)}>
                  <Cable size={16} aria-hidden="true" /> Connect {worker.name}
                </button>
              ) : (
                <p className="muted">
                  Once it's connected, you'll start its jobs, follow them and stop them here.
                </p>
              )}
            </div>
          </article>
        );
      })}
    </Page>
  );
}
