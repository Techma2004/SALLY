// What you often ask, kept on this device. A word in {braces} is a blank that
// is filled in each time.
import { useSyncExternalStore } from "react";

const KEY = "sally-prompts";
const MOST = 50;
const BLANK = /\{([^{}\n]{1,40})\}/g;

const read = () => {
  try {
    const kept = JSON.parse(localStorage.getItem(KEY));
    return Array.isArray(kept) ? kept.filter((one) => typeof one?.text === "string") : [];
  } catch {
    return [];
  }
};

let list = null;
const listeners = new Set();
const now = () => (list ??= read());
const put = (next) => {
  list = next;
  localStorage.setItem(KEY, JSON.stringify(next));
  listeners.forEach((one) => one());
};
const subscribe = (one) => {
  listeners.add(one);
  return () => listeners.delete(one);
};

export const usePrompts = () => useSyncExternalStore(subscribe, now);

/** What came of it, in words for the person. */
export function savePrompt(text) {
  const wanted = text.trim().slice(0, 2000);
  if (!wanted) return "Write something first";
  if (now().some((one) => one.text === wanted)) return "That one is already saved";
  if (now().length >= MOST) return `You can keep ${MOST}. Delete one first`;
  put([{ id: `${Date.now()}-${now().length}`, text: wanted }, ...now()]);
  return "Saved under Saved prompts";
}

export const removePrompt = (id) => put(now().filter((one) => one.id !== id));

/** The names of the blanks, each once. */
export const blanks = (text) => [
  ...new Set(Array.from(text.matchAll(BLANK), (found) => found[1].trim()).filter(Boolean)),
];

export const fill = (text, values) =>
  text.replace(BLANK, (whole, name) => values[name.trim()]?.trim() || whole);
