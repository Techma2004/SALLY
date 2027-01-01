// Speaking to Sally, and hearing her answers. Android does both, so these only
// show inside the app.
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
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

/* ---------- reading new answers by itself ---------- */

const AUTO = "sally-read-answers";
export const readsAnswers = () => localStorage.getItem(AUTO) === "yes";
export const setReadsAnswers = (on) =>
  on ? localStorage.setItem(AUTO, "yes") : localStorage.removeItem(AUTO);

/** The finished answer that wasn't there before the question went. */
const fresh = (messages, before) => {
  const last = messages.at(-1);
  const done = last?.role === "assistant" && !last.streaming && !last.stopped && last.content;
  return done && !before.has(last.id) ? last : null;
};

/** Reads each answer as it finishes, when `on`. */
export function useReadNew(chat, on) {
  const known = useRef(null);
  const was = useRef(false);

  useEffect(() => {
    if (chat.busy) {
      was.current = true;
      return;
    }
    const answer = was.current && known.current && fresh(chat.messages, known.current);
    if (answer && on && CAN_READ) readAloud(answer);
    was.current = false;
    known.current = new Set(chat.messages.map((item) => item.id));
  }, [chat.busy, chat.messages]);
}

/* ---------- voice chat ---------- */

const hush = () => {
  if (reading === null) return;
  put(null);
  PHONE.hush();
};

/**
 * You speak, Sally answers out loud, then she listens again, until you say
 * nothing or end it. `phase` is "", "listening", "waiting" or "speaking".
 */
export function useVoiceChat(chat, onError) {
  const [phase, setPhase] = useState("");
  const heard = useReading();
  // The newest chat: what was passed in when listening began is out of date by now.
  const latest = useRef(chat);
  latest.current = chat;
  const on = useRef(false);
  // Goes up on every start and end, so that late words are dropped.
  const round = useRef(0);
  const before = useRef(new Set());

  const end = () => {
    if (!on.current) return;
    on.current = false;
    round.current += 1;
    setPhase("");
    PHONE?.awake?.(false);
    hush();
  };

  const hear = () => {
    const mine = round.current;
    setPhase("listening");
    listen().then(
      (words) => {
        if (mine !== round.current) return;
        if (!words) return end();
        before.current = new Set(latest.current.messages.map((item) => item.id));
        setPhase("waiting");
        latest.current.send(words);
      },
      (err) => {
        if (mine !== round.current) return;
        end();
        onError(err.message);
      }
    );
  };

  const start = () => {
    if (on.current || latest.current.busy) return;
    on.current = true;
    round.current += 1;
    hush();
    PHONE?.awake?.(true);
    hear();
  };

  useEffect(() => {
    if (phase !== "waiting" || chat.busy) return;
    const answer = fresh(chat.messages, before.current);
    if (!answer) return end();
    readAloud(answer);
    setPhase("speaking");
  }, [phase, chat.busy, chat.messages]);

  useEffect(() => {
    if (phase !== "speaking" || heard !== null) return undefined;
    // Leaving the app also cuts her off, and that mustn't open the microphone.
    const timer = window.setTimeout(() => (document.hidden ? end() : hear()), 400);
    return () => window.clearTimeout(timer);
  }, [phase, heard]);

  useEffect(() => {
    // Android's voice box may cover the page, so listening carries on.
    if (phase !== "waiting" && phase !== "speaking") return undefined;
    const left = () => document.hidden && end();
    document.addEventListener("visibilitychange", left);
    return () => document.removeEventListener("visibilitychange", left);
  }, [phase]);

  // Another chat, or another screen, ends it.
  useEffect(() => end, [chat.turn]);

  return { phase, start, end, skip: hush };
}
