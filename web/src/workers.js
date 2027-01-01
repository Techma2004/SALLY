import { PHONE } from "./phone.js";

// Who can do a job. `links` says which of them are connected: in the Android
// app that is Mika on the same phone, on a PC it's Mika and Hermes.
export const listWorkers = (links) => [
  {
    id: "mika",
    name: "Mika",
    place: PHONE ? "This phone" : "Your phone",
    ready: Boolean(links?.mika?.connected),
    about: links?.mika?.connected
      ? "Reads web pages, works with files, and uses apps once you've set that up in Mika."
      : "Will read web pages and work with files on your phone.",
  },
  {
    id: "hermes",
    name: "Hermes",
    place: "Your PC",
    ready: Boolean(links?.hermes?.connected),
    about: links?.hermes?.connected
      ? "Sorts files, runs commands and does longer work on your PC. It asks you before a risky step."
      : "Will sort files and do longer work on your PC.",
  },
];

/** Who gets a job when you don't choose: whoever is on this machine, if connected. */
export const usual = (workers) => {
  const ready = workers.filter((one) => one.ready);
  return (ready.find((one) => one.id === (PHONE ? "mika" : "hermes")) || ready[0])?.id ?? null;
};
