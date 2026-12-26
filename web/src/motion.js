import { useEffect, useState } from "react";
import { PHONE } from "./phone.js";

const KEY = "sally-motion";
const less = () => window.matchMedia?.("(prefers-reduced-motion: reduce)");

/** Whether things should move right now. */
export const moves = () => document.documentElement.dataset.motion !== "off";

/** "auto" follows the device, "full" always moves, "off" never does. */
export function useMotion() {
  const [motion, setMotion] = useState(() => localStorage.getItem(KEY) || "auto");

  useEffect(() => {
    const device = less();
    const apply = () => {
      const still = motion === "off" || (motion === "auto" && device?.matches);
      document.documentElement.dataset.motion = still ? "off" : "full";
    };

    localStorage.setItem(KEY, motion);
    apply();
    device?.addEventListener?.("change", apply);
    return () => device?.removeEventListener?.("change", apply);
  }, [motion]);

  return [motion, setMotion];
}

/** A light touch back, where the device can. */
export const buzz = () => (PHONE?.buzz ? PHONE.buzz() : navigator.vibrate?.(10));

/** Slides an element from where something was to where it is now. */
export function flyFrom(el, from) {
  if (!el?.animate || !from || !moves()) return;

  const to = el.getBoundingClientRect();
  el.animate(
    [
      { transform: `translate(${from.left - to.left}px, ${from.top - to.top}px)` },
      { transform: "none" },
    ],
    { duration: 300, easing: "cubic-bezier(0.2, 0.9, 0.25, 1)" }
  );
}

/**
 * Follow a finger along one axis. `start` says whether a drag may begin here,
 * `move` gets the distance, and `end` gets the distance and the speed. `key`
 * changes when the element does.
 */
export function useDrag(ref, { axis, start, move, end }, key) {
  const live = useRefTo({ start, move, end });

  useEffect(() => {
    const el = ref.current;
    if (!el) return undefined;
    let from = null;
    let dragging = false;

    const along = (event) => (axis === "x" ? event.clientX - from.x : event.clientY - from.y);
    const across = (event) => (axis === "x" ? event.clientY - from.y : event.clientX - from.x);

    const down = (event) => {
      if (event.pointerType === "mouse" && axis === "x") return;
      from = { x: event.clientX, y: event.clientY, at: event.timeStamp, last: 0, speed: 0 };
      dragging = false;
    };
    const go = (event) => {
      if (!from) return;
      const distance = along(event);

      if (!dragging) {
        if (Math.abs(across(event)) > 14) from = null;
        else if (Math.abs(distance) > 12) {
          if (!live.current.start(distance, event)) {
            from = null;
            return;
          }
          dragging = true;
          el.setPointerCapture?.(event.pointerId);
        }
        if (!dragging) return;
      }

      const time = Math.max(1, event.timeStamp - from.at);
      from.speed = (distance - from.last) / time;
      from.last = distance;
      from.at = event.timeStamp;
      live.current.move(distance);
    };
    const up = () => {
      if (dragging) live.current.end(from.last, from.speed);
      from = null;
      dragging = false;
    };
    // The browser or Android took the finger over, so nothing was decided.
    const lost = () => {
      if (dragging) live.current.end(0, 0);
      from = null;
      dragging = false;
    };

    el.addEventListener("pointerdown", down);
    el.addEventListener("pointermove", go);
    el.addEventListener("pointerup", up);
    el.addEventListener("pointercancel", lost);
    return () => {
      el.removeEventListener("pointerdown", down);
      el.removeEventListener("pointermove", go);
      el.removeEventListener("pointerup", up);
      el.removeEventListener("pointercancel", lost);
    };
  }, [key]);
}

const EDGE = 24;
const CATCH = 48;
const MOST = 72;

/** Something under the finger that scrolls sideways by itself, like a table or code. */
const slides = (el, root) => {
  for (let at = el; at && at !== root; at = at.parentElement) {
    if (at.matches("pre, input, textarea") || (at.scrollWidth > at.clientWidth + 1 && /auto|scroll/.test(getComputedStyle(at).overflowX))) return true;
  }
  return false;
};

/**
 * Swipe a message to answer it: Sally's to the right, your own to the left. The
 * message follows the finger, and `reply` gets its id when you let go far enough.
 */
export function useSwipeReply(ref, reply, key) {
  const live = useRefTo(null);

  useDrag(ref, {
    axis: "x",
    start: (distance, event) => {
      const bubble = event.target.closest(".said, .text");
      const row = bubble?.closest("[data-message]");
      const mine = bubble?.matches(".said");
      // Android's own Back starts at the edges.
      const from = event.clientX - distance;
      if (!row || !/^\d+$/.test(row.dataset.message) || distance > 0 === mine) return false;
      if (from < EDGE || from > window.innerWidth - EDGE || slides(event.target, bubble.parentElement)) return false;

      const box = row.getBoundingClientRect();
      row.style.setProperty("--y", `${Math.min(box.height, Math.max(0, event.clientY - box.top))}px`);
      row.classList.add("swiping");
      bubble.style.transition = "none";
      live.current = { row, bubble, way: mine ? -1 : 1, caught: false };
      return true;
    },
    move: (distance) => {
      const { row, bubble, way, caught } = live.current;
      const pull = Math.max(0, distance * way - 12);
      // It gets heavier the further you pull.
      const at = MOST * (1 - Math.exp(-pull / MOST));
      const now = at >= CATCH;
      bubble.style.transform = `translateX(${at * way}px)`;
      row.style.setProperty("--pull", Math.min(1, at / CATCH));
      if (now !== caught) {
        row.classList.toggle("caught", now);
        if (now) buzz();
        live.current.caught = now;
      }
    },
    end: (distance) => {
      const { row, bubble, caught } = live.current;
      live.current = null;
      bubble.style.transition = "transform var(--calm) var(--out)";
      bubble.style.transform = "";
      row.style.setProperty("--pull", 0);
      window.setTimeout(() => {
        bubble.style.transition = "";
        row.classList.remove("swiping", "caught");
      }, 240);
      if (caught && distance) reply(Number(row.dataset.message));
    },
  }, key);
}

function useRefTo(value) {
  const [box] = useState(() => ({ current: value }));
  box.current = value;
  return box;
}
