// Small helpers shared by every screen.
import { PHONE } from "./phone.js";

export const USER_KEY = "sally-web-user-id";

// A phone keyboard has no Shift + Enter. There Enter starts a new line, so
// "/task" can take one job per line, and the round button sends.
export const TOUCH = globalThis.matchMedia?.("(pointer: coarse)").matches ?? false;

/** True when there is room for a job beside the chat. Same width as in chat.css. */
export const isWide = () =>
  globalThis.matchMedia?.("(min-width: 1120px)").matches ?? false;

// randomUUID only exists on https and localhost; getRandomValues works
// everywhere, including a PC opened from another device on the network.
function randomId() {
  if (globalThis.crypto.randomUUID) return globalThis.crypto.randomUUID();

  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");

  return `web-${hex}`;
}

export function getUserId() {
  let id = localStorage.getItem(USER_KEY);

  if (!id) {
    id = randomId();
    localStorage.setItem(USER_KEY, id);
  }

  return id;
}

export const OFFLINE = PHONE
  ? "Something went wrong in the app. Close it and open it again."
  : "Can't reach Sally. Is she running on your PC?";

/** What an answer that isn't good says, with its status and whatever came along. */
export async function whyNot(response, otherwise) {
  let more = {};
  try {
    more = await response.json();
  } catch {
    // Non-JSON error body.
  }
  return Object.assign(new Error(more.detail || otherwise), { status: response.status, others: more.others });
}

export async function api(path, options) {
  let response;

  try {
    response = await fetch(path, options);
  } catch (err) {
    if (err.name === "AbortError") throw err;
    throw new Error(OFFLINE);
  }

  if (!response.ok) {
    throw await whyNot(response, `Request failed (${response.status}).`);
  }

  return response.json();
}

export const post = (path, body, method = "POST") =>
  api(path, {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });

// Reads a text/event-stream response and calls onEvent for each data: line.
export async function readEvents(response, onEvent) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;

    buffer += decoder.decode(value, { stream: true });

    let boundary;
    while ((boundary = buffer.indexOf("\n\n")) !== -1) {
      const block = buffer.slice(0, boundary);
      buffer = buffer.slice(boundary + 2);

      const line = block.split("\n").find((entry) => entry.startsWith("data: "));
      if (line) onEvent(JSON.parse(line.slice(6)));
    }
  }
}

/** What to call a model provider. */
export const nameOf = (provider) => provider.title || provider.host;

/* ---------- words for times ---------- */

const CLOCK = { hour: "numeric", minute: "2-digit" };

export const clock = (value, seconds = false) =>
  value
    ? new Date(value).toLocaleTimeString([], seconds ? { ...CLOCK, second: "2-digit" } : CLOCK)
    : "";

/** "2:14 PM" today, "Yesterday", or "12 Dec". */
export function when(value) {
  if (!value) return "";

  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);

  const midnight = new Date().setHours(0, 0, 0, 0);
  if (date >= midnight) return clock(date);
  if (date >= midnight - 86_400_000) return "Yesterday";
  return date.toLocaleDateString([], { day: "numeric", month: "short" });
}

export function took(from, to) {
  const seconds = Math.max(0, Math.round((new Date(to) - new Date(from)) / 1000));
  if (seconds < 60) return `${seconds} s`;
  if (seconds < 3600) return `${Math.floor(seconds / 60)} min ${seconds % 60} s`;
  return `${Math.floor(seconds / 3600)} h ${Math.floor((seconds % 3600) / 60)} min`;
}

/** Something that happened just now may move. History never does. */
export const isFresh = (value) => Math.abs(Date.now() - new Date(value)) < 2500;

/** Hands text to the phone's share panel, or copies it where there is none. */
export async function share(text, say) {
  if (navigator.share) {
    try {
      await navigator.share({ text });
      return;
    } catch (err) {
      if (err.name === "AbortError") return;
    }
  }
  await copy(text, say, "Copied, ready to paste anywhere");
}

export async function copy(text, say, done = "Copied") {
  try {
    await navigator.clipboard.writeText(text);
    say(done);
  } catch {
    say("Copying isn't available here");
  }
}
