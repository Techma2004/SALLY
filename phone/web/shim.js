// Inside the Android app there is no server to call. This sends the screens'
// calls to the app's own core instead, which answers them the same way.
const phone = window.SallyPhone;
const waiting = new Map();
const listeners = new Set();
let serial = 0;

const ask = (method, path, body) =>
  new Promise((done) => {
    serial += 1;
    waiting.set(serial, done);
    phone.ask(serial, method, path, body || "");
  });

/** Android's own file screen: "save" or "open". */
const pick = (action) =>
  new Promise((done) => {
    serial += 1;
    waiting.set(serial, done);
    phone.file(serial, action);
  });

// Called by the app.
window.sallyAnswer = (id, status, text) => {
  waiting.get(id)?.({ status, text });
  waiting.delete(id);
};
window.sallyTasks = (text) => listeners.forEach((one) => one.onmessage?.({ data: text }));
window.sallyBack = () => {
  const open = [...document.querySelectorAll("dialog[open]")].at(-1);
  open?.close();
  return Boolean(open);
};

window.fetch = async (path, { method = "GET", body, signal } = {}) => {
  const { status, text } = path.startsWith("/backup/") ? await pick(path.slice(8)) : await ask(method, path, body);
  if (signal?.aborted) throw new DOMException("Stopped", "AbortError");
  // The chat screen reads a stream of events. Here they come all at once.
  const answer = path === "/chat/stream" && status === 200
    ? JSON.parse(text).events.map((event) => `data: ${JSON.stringify(event)}\n\n`).join("")
    : text;
  return new Response(answer, { status });
};

window.EventSource = class {
  constructor() {
    listeners.add(this);
    ask("GET", "/tasks").then(({ text }) =>
      this.onmessage?.({ data: JSON.stringify({ type: "tasks", ...JSON.parse(text) }) })
    );
  }
  close() {
    listeners.delete(this);
  }
};

navigator.share = async ({ text }) => phone.share(text);
Object.defineProperty(navigator, "clipboard", {
  value: { writeText: async (text) => phone.copy(text) },
});

// The bars above and below the page take its colour.
const paint = () => {
  const root = document.documentElement;
  const colour = getComputedStyle(root).getPropertyValue("--bg").trim();
  if (colour) phone.look(colour, root.dataset.theme !== "light");
};
new MutationObserver(paint).observe(document.documentElement, {
  attributes: true, attributeFilter: ["data-theme"],
});
