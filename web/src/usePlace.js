import { useEffect, useState } from "react";

// Left to right, as on the bar, so a screen comes in from its own side.
const VIEWS = ["chat", "tasks", "brain", "workers"];

function fromAddress() {
  const view = window.location.hash.slice(1);
  return { view: VIEWS.includes(view) ? view : "chat", item: null, drawer: false };
}

const kept = () => window.history.state?.place;

/**
 * Where the reader is: a screen, maybe one thing open on it (a job, a note),
 * and whether the drawer is out. Kept in the browser's history, so a phone's
 * Back button closes a job or the drawer instead of leaving Sally.
 */
export function usePlace() {
  const [place, setPlace] = useState(fromAddress);

  useEffect(() => {
    const onBack = (event) => {
      const next = event.state?.place || fromAddress();
      // Coming back from the drawer isn't a move: the screen never left.
      setPlace((now) => ({ ...next, move: now.drawer ? now.move : "back" }));
    };
    window.addEventListener("popstate", onBack);
    return () => window.removeEventListener("popstate", onBack);
  }, []);

  const put = (next, swap, move) => {
    try {
      window.history[swap ? "replaceState" : "pushState"]({ place: next }, "", `#${next.view}`);
    } catch {
      // The page still works without history.
    }
    setPlace({ ...next, move });
  };

  const closeDrawer = () => {
    if (!place.drawer) return;
    if (kept()?.drawer) window.history.back();
    else setPlace({ ...place, drawer: false });
  };

  const go = (view, item = null) => {
    if (place.view === view && place.item === item) return closeDrawer();

    // From one open thing to the next replaces it: Back then goes to the list.
    const swap = place.drawer || Boolean(place.view === view && place.item && item);
    const way = VIEWS.indexOf(view) - VIEWS.indexOf(place.view);
    put(
      { view, item, drawer: false },
      swap,
      item ? "in" : way > 0 ? "right" : way < 0 ? "left" : ""
    );
  };

  const close = () => {
    if (!place.item) return;
    if (kept()?.item) window.history.back();
    else go(place.view);
  };

  const openDrawer = () => {
    if (!place.drawer) put({ view: place.view, item: place.item, drawer: true }, false, place.move);
  };

  return { ...place, go, close, openDrawer, closeDrawer };
}
