import { useEffect, useState } from "react";
import { Plus, Trash2 } from "lucide-react";
import { blanks, fill, removePrompt, savePrompt, usePrompts } from "./saved.js";
import { Empty, Sheet } from "./ui.jsx";

/** Your saved prompts. One tap puts it in the box; nothing is sent by itself. */
export function SavedSheet({ open, onClose, onUse, say }) {
  const prompts = usePrompts();
  const [writing, setWriting] = useState(null);
  const [filling, setFilling] = useState(null);
  const [values, setValues] = useState({});

  useEffect(() => {
    if (open) return;
    setWriting(null);
    setFilling(null);
  }, [open]);

  const use = (text) => {
    onClose();
    onUse(text);
  };
  const pick = (prompt) => {
    if (!blanks(prompt.text).length) return use(prompt.text);
    setValues({});
    setFilling(prompt);
  };

  return (
    <Sheet open={open} onClose={onClose} title={filling ? "Fill in the blanks" : "Saved prompts"} done="Done">
      {filling ? (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            use(fill(filling.text, values));
          }}
        >
          <p className="muted">{filling.text}</p>
          {blanks(filling.text).map((name) => (
            <label className="field" key={name}>
              {name}
              <input
                value={values[name] ?? ""}
                onChange={(event) => setValues((before) => ({ ...before, [name]: event.target.value }))}
              />
            </label>
          ))}
          <div className="actions">
            <button className="primary">Put it in the box</button>
            <button type="button" className="secondary" onClick={() => setFilling(null)}>
              Back
            </button>
          </div>
        </form>
      ) : (
        <>
          {prompts.length === 0 && writing === null && (
            <Empty title="Nothing saved yet">
              Hold one of your messages and choose Save as prompt, or write one here.
            </Empty>
          )}
          {prompts.length > 0 && (
            <ul className="prompts">
              {prompts.map((prompt) => (
                <li key={prompt.id}>
                  <button className="use" onClick={() => pick(prompt)}>
                    {prompt.text}
                  </button>
                  <button
                    className="icon"
                    onClick={() => removePrompt(prompt.id)}
                    aria-label={`Delete: ${prompt.text.slice(0, 40)}`}
                  >
                    <Trash2 size={18} />
                  </button>
                </li>
              ))}
            </ul>
          )}
          {writing === null ? (
            <div className="actions">
              <button className="secondary" onClick={() => setWriting("")}>
                <Plus size={18} aria-hidden="true" /> New prompt
              </button>
            </div>
          ) : (
            <form
              onSubmit={(event) => {
                event.preventDefault();
                say(savePrompt(writing));
                setWriting(null);
              }}
            >
              <label className="field">
                Your prompt
                <textarea
                  autoFocus
                  rows={3}
                  maxLength={2000}
                  value={writing}
                  onChange={(event) => setWriting(event.target.value)}
                  placeholder="Write it. Put {topic} where something changes."
                />
              </label>
              <div className="actions">
                <button className="primary" disabled={!writing.trim()}>
                  Save
                </button>
              </div>
            </form>
          )}
        </>
      )}
    </Sheet>
  );
}
