import { useEffect, useState } from "react";
import { api, post } from "./lib.js";
import { Loading, Page } from "./ui.jsx";

function SettingField({ field, models, value, onChange }) {
  const id = `setting-${field.key}`;

  if (field.kind === "bool") {
    return (
      <label className="setting-row toggle" htmlFor={id}>
        <span>
          <strong>{field.label}</strong>
          {field.help && <small>{field.help}</small>}
        </span>
        <input
          id={id}
          type="checkbox"
          checked={value === "true"}
          onChange={(event) => onChange(event.target.checked ? "true" : "false")}
        />
      </label>
    );
  }

  let control;

  if (field.kind === "model") {
    const listed = models.some((model) => model.path === value);

    control = (
      <select id={id} value={value} onChange={(event) => onChange(event.target.value)}>
        {!listed && <option value={value}>{value} (not in models folder)</option>}
        {models.map((model) => (
          <option key={model.path} value={model.path}>
            {model.name}, {model.size_gb} GB
          </option>
        ))}
      </select>
    );
  } else if (field.kind === "secret") {
    control = (
      <span className="secret">
        <input
          id={id}
          type="password"
          autoComplete="new-password"
          value={value ?? ""}
          placeholder={field.configured ? "Saved. Type to replace it" : "Not set"}
          onChange={(event) => onChange(event.target.value)}
        />
        {field.configured && (
          <button type="button" className="secondary small" onClick={() => onChange("")}>
            Remove
          </button>
        )}
      </span>
    );
  } else if (field.kind === "int" || field.kind === "float") {
    control = (
      <input
        id={id}
        type="number"
        min={field.min}
        max={field.max}
        step={field.step}
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    );
  } else {
    control = (
      <input
        id={id}
        type="text"
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    );
  }

  return (
    <div className="setting-row">
      <label htmlFor={id}>
        <strong>{field.label}</strong>
        {field.pending && <em className="pending">Waits for a restart</em>}
        {field.help && <small>{field.help}</small>}
      </label>
      {control}
    </div>
  );
}

export function SettingsPage({ ask, onError }) {
  const [data, setData] = useState(null);
  const [draft, setDraft] = useState({});
  const [note, setNote] = useState("");
  const [saving, setSaving] = useState(false);
  const [restarting, setRestarting] = useState(false);

  useEffect(() => {
    api("/settings")
      .then(setData)
      .catch((err) => onError(err.message));
  }, []);

  const changes = Object.keys(draft).length;

  const save = async () => {
    if (saving || !changes) return;
    setSaving(true);
    setNote("");

    try {
      const next = await post("/settings", { values: draft }, "PUT");
      setData(next);
      setDraft({});
      setNote(next.restart_required ? "Saved. Restart Sally to use the changes." : "Saved.");
    } catch (err) {
      onError(err.message);
    } finally {
      setSaving(false);
    }
  };

  const restart = async () => {
    const yes = await ask({
      title: "Restart Sally now?",
      text: "This page reloads by itself when she's back. Unfinished practice jobs carry on.",
      action: "Restart",
      keep: "Not now",
    });
    if (!yes) return;

    setRestarting(true);
    try {
      await api("/settings/restart", { method: "POST" });
    } catch (err) {
      setRestarting(false);
      onError(err.message);
      return;
    }

    let down = false;
    const poll = window.setInterval(async () => {
      try {
        await api("/health");
        if (down) {
          window.clearInterval(poll);
          window.location.reload();
        }
      } catch {
        down = true;
      }
    }, 1500);
  };

  return (
    <Page
      title="Settings"
      about="Kept in the .env file on your PC. Changes work after a restart."
    >
      {!data && <Loading rows={6} />}
      {data && (
        <>
          {(data.restart_required || note) && (
            <div className="banner enter" role="status">
              <span>{note || "Some saved settings are waiting for a restart."}</span>
              {data.restart_required && (
                <button className="primary" onClick={restart} disabled={restarting}>
                  {restarting ? "Restarting…" : "Restart now"}
                </button>
              )}
            </div>
          )}

          {data.groups.map((group) => (
            <section className="group" key={group.name}>
              <h2>{group.name}</h2>
              <div className="settings">
                {group.fields.map((field) => (
                  <SettingField
                    key={field.key}
                    field={field}
                    models={data.models}
                    value={draft[field.key] ?? field.value}
                    onChange={(next) =>
                      setDraft((current) => ({ ...current, [field.key]: next }))
                    }
                  />
                ))}
              </div>
            </section>
          ))}

          <p className="muted foot">
            For safety, these can't be changed here: {data.locked.join(", ")}. Edit the .env
            file by hand to change who can reach Sally.
          </p>

          {changes > 0 && (
            <div className="savebar enter">
              <span>{changes === 1 ? "1 change" : `${changes} changes`}</span>
              <button className="secondary" onClick={() => setDraft({})}>
                Discard
              </button>
              <button className="primary" onClick={save} disabled={saving}>
                {saving ? "Saving…" : "Save"}
              </button>
            </div>
          )}
        </>
      )}
    </Page>
  );
}
