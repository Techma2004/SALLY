import { useEffect, useState } from "react";

const VIEWS = new Set([
  "chat", "tasks", "workers", "brain", "memory", "tools", "system", "settings", "help",
]);

function fromAddress() {
  const view = window.location.hash.slice(1);
  return { view: VIEWS.has(view) ? view : "chat", item: null };
}

/**
 * Where the reader is: a screen, and maybe one thing open on it (a job, a
 * note). Kept in the browser's history, so a phone's Back button closes a job
 * instead of leaving Sally.
 */
export function usePlace() {
  const [place, setPlace] = useState(fromAddress);

  useEffect(() => {
    const onBack = (event) =>
      setPlace({ ...(event.state?.place || fromAddress()), move: "back" });
    window.addEventListener("popstate", onBack);
    return () => window.removeEventListener("popstate", onBack);
  }, []);

  const go = (view, item = null) => {
    const next = { view, item };
    if (place.view === view && place.item === item) return;

    // From one open thing to the next replaces it: Back then goes to the list.
    const swap = place.view === view && place.item && item;
    try {
      window.history[swap ? "replaceState" : "pushState"]({ place: next }, "", `#${view}`);
    } catch {
      // The page still works without history.
    }
    setPlace({ ...next, move: item ? "in" : "" });
  };

  const close = () => {
    if (!place.item) return;
    if (window.history.state?.place?.item) window.history.back();
    else go(place.view);
  };

  return { ...place, go, close };
}
