// Who can do a job. Mika and Hermes join when their adapters exist: until then
// they are shown as not connected, and no job can be given to them.
export const WORKERS = [
  {
    id: "practice",
    name: "Practice worker",
    place: "Inside Sally",
    ready: true,
    about: "Counts to ten and changes nothing. Use it to see how a job runs.",
  },
  {
    id: "mika",
    name: "Mika",
    place: "Your phone",
    ready: false,
    about: "Will read web pages and work with files on your phone.",
  },
  {
    id: "hermes",
    name: "Hermes",
    place: "Your PC",
    ready: false,
    about: "Will sort files and do longer work on your PC.",
  },
];
