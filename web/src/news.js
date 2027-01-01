import { useEffect, useState } from "react";
import { api } from "./lib.js";
import { PHONE } from "./phone.js";

const SEEN = "sally-seen-version";
export const NOTES = typeof __NOTES__ === "undefined" ? [] : __NOTES__;

/**
 * What Settings highlights: a newer Sally that's waiting, and what the one you
 * have brought, until you've looked. [again] changes when it's time to re-read.
 */
export function useNews(version, again) {
  const [waiting, setWaiting] = useState(null);
  const [seen, setSeen] = useState(() => localStorage.getItem(SEEN) || "");

  useEffect(() => {
    if (!PHONE) return undefined;
    const read = () =>
      api("/update").then((now) => setWaiting(now.found && now.state !== "current" ? now.found : null), () => {});
    read();
    // The app has just looked for itself.
    window.sallyNews = read;
    return () => delete window.sallyNews;
  }, [again]);

  const note = PHONE && version && seen !== version ? NOTES.find((one) => one.version === version) : null;
  const got = () => {
    localStorage.setItem(SEEN, version);
    setSeen(version);
  };

  return { waiting, note, got, any: Boolean(waiting || note) };
}
