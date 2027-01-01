import { PHONE } from "./phone.js";

// Who can do a job. In the Android app Mika can be connected. Everywhere else
// Mika and Hermes join when their adapters exist: until then they are shown as
// not connected, and no job can be given to them.
export const listWorkers = (mika) => [
  // The app has no practice worker. Without Mika there, nobody takes a job yet.
  ...(PHONE
    ? []
    : [
        {
          id: "practice",
          name: "Practice worker",
          place: "Inside Sally",
          ready: true,
          about: "Counts to ten and changes nothing. Use it to see how a job runs.",
        },
      ]),
  {
    id: "mika",
    name: "Mika",
    place: PHONE ? "This phone" : "Your phone",
    ready: Boolean(mika?.connected),
    about: mika?.connected
      ? "Reads web pages, works with files, and uses apps once you've set that up in Mika."
      : "Will read web pages and work with files on your phone.",
  },
  {
    id: "hermes",
    name: "Hermes",
    place: "Your PC",
    ready: false,
    about: "Will sort files and do longer work on your PC.",
  },
];

/** Who gets a job when you don't choose: Mika, once it's connected. */
export const usual = (workers) => (workers.find((one) => one.id === "mika" && one.ready) || workers[0]).id;
