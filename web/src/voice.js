// Speaking to Sally, and hearing her answers. Android does both, so these only
// show inside the app.
import { useSyncExternalStore } from "react";
import { api } from "./lib.js";
import { PHONE } from "./phone.js";

export const CAN_HEAR = Boolean(PHONE?.listen);
export const CAN_READ = Boolean(PHONE?.speak);

let reading = null;
const listeners = new Set();
const put = (id) => {
  reading = id;
  listeners.forEach((one) => one());
};
const subscribe = (one) => {
  listeners.add(one);
  return () => listeners.delete(one);
};

// Called by the app when she has finished, or was cut short.
globalThis.sallySpoke = () => put(null);

/** The message being read aloud, if any. */
export const useReading = () => useSyncExternalStore(subscribe, () => reading);

/** What's worth saying out loud: the words, without code or marks. */
export const spoken = (text) =>
  text
    .replace(/```[\s\S]*?(```|$)/g, " Code, on the screen. ")
    .replace(/\[([^\]]+)\]\([^)]*\)/g, "$1")
    .replace(/https?:\/\/\S+/g, "a link")
    .replace(/[*_`#>|]+/g, " ")
    .replace(/[ \t]+/g, " ")
    .trim();

/** Reads a message, or stops reading it. */
export function readAloud(item) {
  if (reading === item.id) {
    put(null);
    PHONE.hush();
    return;
  }
  put(item.id);
  PHONE.speak(spoken(item.content));
}

/** Opens Android's voice typing and gives back what it heard. */
export const listen = () => api("/voice/listen").then(({ text }) => text || "");

/** Puts new words after what's already written. */
export const after = (written, more) => (written.trim() ? `${written.trimEnd()} ${more}` : more);
