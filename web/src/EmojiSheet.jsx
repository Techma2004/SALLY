// Every emoji, to put on a message. The list is in the app, so it works offline.
import { useState } from "react";
import { Search } from "lucide-react";
import LIST from "./emoji.json";
import { Sheet } from "./ui.jsx";

const KEEP = "sally-emojis";
const MOST_FOUND = 96;
const MOST_RECENT = 24;

const recent = () => {
  try {
    return JSON.parse(localStorage.getItem(KEEP)) || [];
  } catch {
    return [];
  }
};

function found(words) {
  const parts = words.toLowerCase().split(/\s+/);
  const all = LIST.groups.flatMap((group) => group.emojis);
  const fits = all.filter(([, text]) => parts.every((part) => text.includes(part)));
  // Names that start with it come first.
  return [...fits.filter(([, text]) => text.startsWith(parts[0])), ...fits.filter(([, text]) => !text.startsWith(parts[0]))]
    .slice(0, MOST_FOUND);
}

export function EmojiSheet({ item, onClose, onReact }) {
  const [words, setWords] = useState("");
  const [group, setGroup] = useState(0);
  // Nothing is drawn before the first time it opens.
  const [drawn, setDrawn] = useState(false);
  if (item && !drawn) setDrawn(true);
  const last = drawn ? recent() : [];
  const list = !drawn ? [] : words.trim() ? found(words.trim()) : LIST.groups[group].emojis;

  const close = () => {
    setWords("");
    onClose();
  };
  const choose = (emoji) => {
    try {
      localStorage.setItem(KEEP, JSON.stringify([emoji, ...last.filter((one) => one !== emoji)].slice(0, MOST_RECENT)));
    } catch {
      // Without storage there are no recent ones.
    }
    close();
    onReact(item, emoji);
  };
  const button = (emoji, name) => (
    <button key={emoji} aria-label={name} aria-pressed={item?.reaction === emoji} onClick={() => choose(emoji)}>
      {emoji}
    </button>
  );

  return (
    <Sheet open={Boolean(item)} onClose={close} title="React with">
      <label className="search">
        <Search size={18} aria-hidden="true" />
        <input
          value={words}
          onChange={(event) => setWords(event.target.value)}
          placeholder="Search emojis"
          aria-label="Search emojis"
        />
      </label>
      {!words.trim() && (
        <>
          {last.length > 0 && (
            <section>
              <h3 className="emoji-head">Used lately</h3>
              <div className="emojis">{last.map((emoji) => button(emoji, emoji))}</div>
            </section>
          )}
          <div className="emoji-groups" role="group" aria-label="Kinds of emoji">
            {LIST.groups.map(({ name, emojis }, at) => (
              <button key={name} aria-label={name} aria-pressed={at === group} onClick={() => setGroup(at)}>
                {emojis[0][0]}
              </button>
            ))}
          </div>
          <h3 className="emoji-head">{LIST.groups[group].name}</h3>
        </>
      )}
      <div className="emojis">{list.map(([emoji, text]) => button(emoji, text.split(" ").slice(0, 4).join(" ")))}</div>
      {drawn && !list.length && <p className="muted">No emoji has that name.</p>}
    </Sheet>
  );
}
