import { useEffect, useState } from "react";

const KEY = "sally-theme";

export const LOOKS = [
  ["auto", "Same as device"],
  ["light", "Light"],
  ["dark", "Dark"],
  ["teal", "Blue-green"],
];

/** "light", "dark", "teal" (a softer dark), or "auto" to follow the device. */
export function useLook() {
  const [look, setLook] = useState(() => localStorage.getItem(KEY) || "auto");

  useEffect(() => {
    const device = window.matchMedia?.("(prefers-color-scheme: dark)");
    const apply = () => {
      const shown = look === "auto" ? (device?.matches ? "dark" : "light") : look;
      const root = document.documentElement;
      root.dataset.theme = shown;
      document
        .querySelector('meta[name="theme-color"]')
        ?.setAttribute("content", getComputedStyle(root).getPropertyValue("--bg").trim());
    };

    localStorage.setItem(KEY, look);
    apply();
    device?.addEventListener?.("change", apply);
    return () => device?.removeEventListener?.("change", apply);
  }, [look]);

  return [look, setLook];
}

export const ACCENTS = [
  ["", "Blue"],
  ["green", "Green"],
  ["violet", "Violet"],
  ["orange", "Orange"],
  ["pink", "Pink"],
];
const ACCENT_KEY = "sally-accent";

/** The colour of buttons and highlights, on top of any look. */
export function useAccent() {
  const [accent, setAccent] = useState(() => localStorage.getItem(ACCENT_KEY) || "");

  useEffect(() => {
    localStorage.setItem(ACCENT_KEY, accent);
    if (accent) document.documentElement.dataset.accent = accent;
    else delete document.documentElement.dataset.accent;
  }, [accent]);

  return [accent, setAccent];
}

/** True while the condition holds, for the few things CSS can't do alone. */
export function useMedia(query) {
  const [on, setOn] = useState(() => window.matchMedia?.(query).matches ?? false);

  useEffect(() => {
    const media = window.matchMedia?.(query);
    const change = () => setOn(media.matches);
    media?.addEventListener?.("change", change);
    return () => media?.removeEventListener?.("change", change);
  }, [query]);

  return on;
}

/** Marks the page while a phone's keyboard is up, so the bar can step aside. */
export function useKeyboard() {
  useEffect(() => {
    if (!window.matchMedia?.("(pointer: coarse)").matches) return undefined;
    let width = window.innerWidth;
    let full = window.innerHeight;

    const look = () => {
      if (window.innerWidth !== width) {
        width = window.innerWidth;
        full = window.innerHeight;
      }
      full = Math.max(full, window.innerHeight);
      document.documentElement.toggleAttribute("data-keyboard", window.innerHeight < full - 160);
    };
    window.addEventListener("resize", look);
    return () => window.removeEventListener("resize", look);
  }, []);
}
