import { useEffect, useState } from "react";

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
 * `move` gets the distance, and `end` gets the distance and the speed.
 */
export function useDrag(ref, { axis, start, move, end }) {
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

    el.addEventListener("pointerdown", down);
    el.addEventListener("pointermove", go);
    el.addEventListener("pointerup", up);
    el.addEventListener("pointercancel", up);
    return () => {
      el.removeEventListener("pointerdown", down);
      el.removeEventListener("pointermove", go);
      el.removeEventListener("pointerup", up);
      el.removeEventListener("pointercancel", up);
    };
  }, []);
}

function useRefTo(value) {
  const [box] = useState(() => ({ current: value }));
  box.current = value;
  return box;
}
