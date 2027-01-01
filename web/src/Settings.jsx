import { useEffect, useState } from "react";
import {
  ArrowLeft, Bell, BookOpen, Brain, Cable, BarChart3, ChevronRight, CircleHelp, Download, FileDown, Gauge, Info,
  MessageCircleHeart, Palette, Search, ShieldCheck, SlidersHorizontal, Smartphone, Sparkles, Volume2, Wand2, Wrench,
} from "lucide-react";
import { api, nameOf, post } from "./lib.js";
import { ACCENTS, LOOKS, useAccent } from "./look.js";
import { ConnectionsPage } from "./ConnectionsPage.jsx";
import { ModelPage } from "./ModelPage.jsx";
import { HelpPage, MemoryPage, PhoneHelp, SystemPage, ToolsPage } from "./Pages.jsx";
import { PHONE } from "./phone.js";
import { AboutPage, BackupPage, NotesPage, SourcesPage, UpdatePage } from "./PhonePages.jsx";
import { AbilitiesPage, AskingPage, RememberPage, RemindersPage, StylePage, UsagePage, VoicePage, short } from "./PhoneSettings.jsx";
import { SkillsPage } from "./SkillsPage.jsx";
import { Empty, Loading, Panel, Pick, Sheet } from "./ui.jsx";

const HELP = ["help", "Help", CircleHelp, "Examples, commands and tips"];
const PHONE_GROUPS = [
  ["Her model", [
    ["model", "Models", Sparkles, "The providers, keys and models she chats with"],
    ["usage", "Token use", BarChart3, "What her answers cost, by day and model"],
  ]],
  ["Her manner", [
    ["style", "Style and language", MessageCircleHeart, "Persona, tone and the language of her answers"],
    ["voice", "Voice", Volume2, "Reading aloud, and Supertonic or your phone's own voice"],
    ["remember", "Memory", Brain, "What she knows about you in every chat"],
  ]],
  ["What she can use", [
    ["abilities", "What Sally can do", Wand2, "Search, reminders, alarms and more, done by her"],
    ["reminders", "Reminders", Bell, "What she'll remind you of, and when"],
    ["mika", "Mika", Smartphone, "The agent on this phone"],
    ["connections", "Connections", Cable, "Services and MCP servers"],
    ["skills", "Skills and plugins", BookOpen, "How you want things done"],
    ["asking", "Asking first", ShieldCheck, "Permissions: what waits for your button"],
  ]],
  ["This app", [
    ["look", "Look and motion", Palette, "Light or dark, colour, animations"],
    ["updates", "App updates", Download, "Get a newer Sally and keep your data"],
    ["backup", "Backup", FileDown, "Save your chats and jobs to a file, or bring them back"],
    HELP,
  ]],
  ["", [["about", "About Sally", Info, "Version, release notes, source and licences"]]],
];
// Pages that open from About, and lead back there.
const UNDER_ABOUT = [
  ["sources", "Download sources", Download, "GitHub, or mirrors when it's slow"],
  ["notes", "Release notes", BookOpen, "What each version brought"],
];
const PHONE_PAGES = [...PHONE_GROUPS.flatMap(([, pages]) => pages), ...UNDER_ABOUT];
// A line of "What's new" that says "under Voice" gets a button that opens Voice.
const placeOf = (line) => PHONE_PAGES.find(([, name]) => line.includes(`under ${name}`));
const PC_PAGES = [
  ["memory", "Memory", Brain, "What Sally remembers about you"],
  ["tools", "Tools", Wrench, "What she can do exactly"],
  ["system", "System", Gauge, "Model, processor, RAM and disk"],
  HELP,
];
const PAGES = PHONE ? PHONE_PAGES : PC_PAGES;

const MOTIONS = [
  ["auto", "Follow the device", "Still when your phone saves battery or asks for less motion"],
  ["full", "Full", "Always move"],
  ["off", "Off", "Never move"],
];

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
      <Pick
        bare
        id={id}
        label={field.label}
        value={value}
        onChange={onChange}
        options={[
          ...(listed ? [] : [{ value, label: value, hint: "Not in the models folder" }]),
          ...models.map((model) => ({ value: model.path, label: model.name, hint: `${model.size_gb} GB` })),
        ]}
      />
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

/** Reads the settings when the sheet first opens, and keeps your changes. */
function useSettings({ open, ask, onError }) {
  const [data, setData] = useState(null);
  const [draft, setDraft] = useState({});
  const [note, setNote] = useState("");
  const [saving, setSaving] = useState(false);
  const [restarting, setRestarting] = useState(false);

  useEffect(() => {
    if (!open || data || PHONE) return;
    api("/settings")
      .then(setData)
      .catch((err) => onError(err.message));
  }, [open]);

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
      text: "This page reloads by itself when she's back. Mika and Hermes go on with their jobs.",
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

  return { data, draft, setDraft, note, saving, restarting, changes, save, restart };
}

function Row({ Icon, title, hint, value, onClick }) {
  return (
    <li>
      <button className="line" onClick={onClick}>
        {Icon && <Icon size={20} aria-hidden="true" />}
        <span>
          <strong>{title}</strong>
          {hint && <small>{hint}</small>}
        </span>
        {value && <em className="value">{value}</em>}
        <ChevronRight size={18} aria-hidden="true" />
      </button>
    </li>
  );
}

/**
 * Settings, and the pages you need less often, in one sheet. `panel` is "" for
 * the list, a page's name, or "group:" and the name of a settings group.
 */
export function SettingsSheet({
  open, panel, setPanel, onClose, look, setLook, motion, setMotion, notice, ask, onError,
  stats, health, online, onRefresh, onTry, busy, commands, mika, onMika, model, onModel, news,
}) {
  const settings = useSettings({ open, ask, onError });
  const { data, draft, setDraft, note, saving, restarting, changes } = settings;
  const [query, setQuery] = useState("");
  const [deep, setDeep] = useState(false);
  const [accent, setAccent] = useAccent();

  const groups = data?.groups || [];
  const group = panel.startsWith("group:")
    ? groups.find((one) => one.name === panel.slice(6))
    : null;
  const page = PAGES.find(([key]) => key === panel);
  const title = group?.name || page?.[1] || "Settings";

  // The values beside the rows, read again each time you come back to the list.
  const [sums, setSums] = useState(null);
  useEffect(() => {
    if (open && PHONE && !panel) api("/settings").then(setSums, () => {});
  }, [open, panel]);

  // The pages that led here. The arrow goes back through them.
  const [trail, setTrail] = useState([]);
  useEffect(() => {
    if (!open || !panel) setTrail([]);
  }, [open, panel]);

  const show = (next) => {
    if (next === "mika") return onMika();
    setDeep(true);
    if (panel) setTrail((now) => [...now, panel]);
    setPanel(next);
  };
  const back = () => {
    setDeep(true);
    setTrail((now) => now.slice(0, -1));
    setPanel(trail.at(-1) || "");
  };

  const search = query.trim().toLowerCase();
  const has = (...texts) => texts.join(" ").toLowerCase().includes(search);
  const results = search
    ? [
        ...PAGES.filter(([, name, , hint]) => has(name, hint)).map(([key, name, Icon, hint]) => ({
          key, Icon, title: name, hint, to: key,
        })),
        ...groups.flatMap((one) =>
          one.fields
            .filter((field) => has(field.label, field.help || "", one.name))
            .map((field) => ({
              key: field.key, Icon: SlidersHorizontal, title: field.label, hint: one.name,
              to: `group:${one.name}`,
            }))
        ),
      ]
    : [];

  const looks = (
    <>
      <fieldset className="looks">
        <legend>Look</legend>
        {LOOKS.map(([key, label]) => (
          <label key={key}>
            <input
              type="radio"
              name="look"
              checked={look === key}
              onChange={() => setLook(key)}
            />
            <i data-look={key} aria-hidden="true">
              <b />
              <b />
            </i>
            <span>{label}</span>
          </label>
        ))}
      </fieldset>

      <fieldset className="accents">
        <legend>Colour</legend>
        {ACCENTS.map(([key, label]) => (
          <label key={label}>
            <input type="radio" name="accent" checked={accent === key} onChange={() => setAccent(key)} />
            <i data-swatch={key || "blue"} aria-hidden="true" />
            <span>{label}</span>
          </label>
        ))}
      </fieldset>

      <fieldset className="lines picks">
        <legend>Motion</legend>
        {MOTIONS.map(([key, label, hint]) => (
          <label className="line" key={key}>
            <span>
              <strong>{label}</strong>
              <small>{hint}</small>
            </span>
            <input
              type="radio"
              name="motion"
              checked={motion === key}
              onChange={() => setMotion(key)}
            />
          </label>
        ))}
      </fieldset>
    </>
  );

  const values = {
    model: model?.connected ? nameOf(model) : "Not set",
    mika: mika?.connected ? "Connected" : "Not connected",
    look: LOOKS.find(([key]) => key === look)?.[1],
    about: health?.version,
    ...(news?.waiting && { updates: "New version" }),
    ...(sums && {
      usage: sums.tokens ? `${short(sums.tokens)} this week` : "None yet",
      style: sums.style,
      voice: sums.voice,
      remember: sums.facts ? `${sums.facts} ${sums.facts === 1 ? "thing" : "things"}` : "Empty",
      connections: sums.connections ? `${sums.connections} connected` : "None",
      skills: sums.skills ? `${sums.skills} ${sums.skills === 1 ? "skill" : "skills"}` : "None",
      asking: sums.always_ask ? "Every time" : "Risky steps",
    }),
  };

  const highlights = (news?.waiting?.notes?.[0]?.added || news?.waiting?.news || []).slice(0, 3);

  const phoneHome = (
    <>
      {news?.waiting && (
        <section className="news">
          <h3>Sally {news.waiting.version} is here</h3>
          <ul className="bullets">
            {highlights.map((line) => <li key={line}>{line}</li>)}
          </ul>
          <div className="actions">
            <button className="primary small" onClick={() => show("updates")}>See what&rsquo;s new</button>
          </div>
        </section>
      )}
      {news?.note && !news.waiting && (
        <section className="news">
          <h3>New in Sally {news.note.version}</h3>
          <ul className="bullets">
            {news.note.added?.slice(0, 3).map((line) => {
              const place = placeOf(line);
              return (
                <li key={line}>
                  {line}
                  {place && (
                    <button className="secondary small" onClick={() => show(place[0])}>Open {place[1]}</button>
                  )}
                </li>
              );
            })}
          </ul>
          <div className="actions">
            <button className="primary small" onClick={() => { news.got(); show("notes"); }}>See everything</button>
            <button className="secondary small" onClick={news.got}>Got it</button>
          </div>
        </section>
      )}
      {PHONE_GROUPS.map(([name, pages]) => (
        <section key={name || "about"}>
          {name && <h3>{name}</h3>}
          <ul className="lines">
            {pages.map(([key, title, Icon]) => (
              <Row key={key} Icon={Icon} title={title} value={values[key]} onClick={() => show(key)} />
            ))}
          </ul>
        </section>
      ))}
      <p className="muted foot">
        Your chats, jobs and notes are kept on this phone only. Removing the app removes them too,
        so save a copy first.
      </p>
    </>
  );

  const home = (
    <div className="panel">
      <label className="search">
        <Search size={18} aria-hidden="true" />
        <input
          type="search"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          placeholder="Search settings"
          aria-label="Search settings"
        />
      </label>

      {search ? (
        <>
          {results.length === 0 && <Empty title="No setting matches">Try one plain word.</Empty>}
          <ul className="lines">
            {results.map((one) => (
              <Row key={one.key} {...one} onClick={() => show(one.to)} />
            ))}
          </ul>
        </>
      ) : PHONE ? phoneHome : (
        <>
          {looks}

          <h3>Sally</h3>
          <ul className="lines">
            {PAGES.map(([key, name, Icon, hint]) => (
              <Row
                key={key}
                Icon={Icon}
                title={name}
                hint={hint}
                onClick={() => show(key)}
              />
            ))}
          </ul>

          <h3>On your PC</h3>
          {!data && <Loading rows={3} />}
          <ul className="lines">
            {groups.map((one) => (
              <Row
                key={one.name}
                title={one.name}
                hint={one.fields.map((field) => field.label).join(", ")}
                onClick={() => show(`group:${one.name}`)}
              />
            ))}
          </ul>
          {data && (
            <p className="muted foot">
              These are kept in the .env file on your PC. For safety, some can&rsquo;t be changed
              here: {data.locked.join(", ")}. Edit the file by hand to change who can reach Sally.
            </p>
          )}
        </>
      )}
    </div>
  );

  return (
    <Sheet
      open={open}
      onClose={() => {
        setDeep(false);
        setQuery("");
        onClose();
      }}
      title={title}
      kind="settings-sheet"
      done="Done"
      head={
        <div className="sheet-title" key={panel}>
          {panel && (
            <button className="icon" onClick={back} aria-label={trail.length ? "Back" : "All settings"}>
              <ArrowLeft size={20} />
            </button>
          )}
          <h2>{title}</h2>
        </div>
      }
    >
      {notice}
      {(data?.restart_required || note) && (
        <div className="banner enter" role="status">
          <span>{note || "Some saved settings are waiting for a restart."}</span>
          {data.restart_required && (
            <button className="primary small" onClick={settings.restart} disabled={restarting}>
              {restarting ? "Restarting…" : "Restart now"}
            </button>
          )}
        </div>
      )}

      <div className={deep ? (panel ? "deeper" : "shallower") : ""} key={panel}>
        {!panel && home}
        {panel === "memory" && <MemoryPage ask={ask} onError={onError} />}
        {panel === "tools" && <ToolsPage onError={onError} />}
        {panel === "system" && (
          <SystemPage stats={stats} health={health} online={online} onRefresh={onRefresh} />
        )}
        {panel === "model" && <ModelPage model={model} onChange={onModel} ask={ask} />}
        {panel === "usage" && <UsagePage onError={onError} />}
        {panel === "style" && <StylePage onError={onError} />}
        {panel === "voice" && <VoicePage ask={ask} onError={onError} />}
        {panel === "abilities" && <AbilitiesPage onError={onError} />}
        {panel === "reminders" && <RemindersPage onError={onError} />}
        {panel === "remember" && <RememberPage onError={onError} />}
        {panel === "asking" && <AskingPage onError={onError} />}
        {panel === "look" && <div className="panel">{looks}</div>}
        {panel === "about" && <AboutPage health={health} show={show} ask={ask} onError={onError} />}
        {panel === "sources" && <SourcesPage ask={ask} onError={onError} />}
        {panel === "notes" && <NotesPage health={health} />}
        {panel === "connections" && <ConnectionsPage model={model} ask={ask} onError={onError} />}
        {panel === "skills" && <SkillsPage model={model} ask={ask} onError={onError} />}
        {panel === "updates" && <UpdatePage onError={onError} onNotes={() => show("notes")} />}
        {panel === "backup" && <BackupPage ask={ask} onError={onError} />}
        {panel === "help" && PHONE && <PhoneHelp commands={commands} />}
        {panel === "help" && !PHONE && (
          <HelpPage onError={onError} onTry={onTry} busy={busy} commands={commands} />
        )}
        {group && (
          <Panel about="Changes work after a restart.">
            <div className="lines">
              {group.fields.map((field) => (
                <SettingField
                  key={field.key}
                  field={field}
                  models={data.models}
                  value={draft[field.key] ?? field.value}
                  onChange={(next) => setDraft((now) => ({ ...now, [field.key]: next }))}
                />
              ))}
            </div>
          </Panel>
        )}
      </div>

      {changes > 0 && (
        <div className="savebar enter">
          <span>{changes === 1 ? "1 change" : `${changes} changes`}</span>
          <button className="secondary" onClick={() => setDraft({})}>
            Discard
          </button>
          <button className="primary" onClick={settings.save} disabled={saving}>
            {saving ? "Saving…" : "Save"}
          </button>
        </div>
      )}
    </Sheet>
  );
}
