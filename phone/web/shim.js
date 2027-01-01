// Inside the Android app there is no server to call. This sends the screens'
// calls to the app's own core instead, which answers them the same way.
const phone = window.SallyPhone;
const waiting = new Map();
const listeners = new Set();
const streams = new Map();
let serial = 0;

const ask = (method, path, body) =>
  new Promise((done) => {
    serial += 1;
    waiting.set(serial, done);
    phone.ask(serial, method, path, body || "");
  });

/** Android's own file screen: "save", "open", "skill" or "photo". */
const pick = (action) =>
  new Promise((done) => {
    serial += 1;
    waiting.set(serial, done);
    phone.file(serial, action);
  });

/** Android's voice typing. What it hears comes back as the answer. */
const hear = () =>
  new Promise((done) => {
    serial += 1;
    waiting.set(serial, done);
    phone.listen(serial);
  });

/** One message to Sally. Her answer arrives in pieces, as the stream the chat reads. */
const talk = (body, signal) =>
  new Promise((done, fail) => {
    serial += 1;
    const id = serial;
    const encoder = new TextEncoder();
    let stream;
    const over = () => {
      waiting.delete(id);
      streams.delete(id);
    };
    const open = () => {
      const readable = new ReadableStream({ start: (controller) => (stream = controller) });
      done(new Response(readable, { status: 200 }));
    };
    streams.set(id, (text) => {
      if (!stream) open();
      stream.enqueue(encoder.encode(`data: ${text}\n\n`));
    });
    waiting.set(id, ({ status, text }) => {
      over();
      if (stream && status === 200) stream.close();
      else if (stream) {
        const { detail, others } = JSON.parse(text);
        stream.error(Object.assign(new Error(detail), { others }));
      }
      else done(new Response(text, { status }));
    });
    signal?.addEventListener("abort", () => {
      if (!waiting.has(id)) return;
      over();
      phone.stop(id);
      const stopped = new DOMException("Stopped", "AbortError");
      stream ? stream.error(stopped) : fail(stopped);
    });
    phone.talk(id, body);
  });

// Called by the app.
window.sallyEvent = (id, text) => streams.get(id)?.(text);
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
  if (path === "/chat/stream") return talk(body, signal);
  const { status, text } = path.startsWith("/backup/") ? await pick(path.slice(8)) : path === "/skills/file" ? await pick("skill") : path === "/attach/photo" ? await pick("photo") : path === "/voice/listen" ? await hear() : await ask(method, path, body);
  if (signal?.aborted) throw new DOMException("Stopped", "AbortError");
  return new Response(text, { status });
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

phone.buzz ||= () => {};
navigator.vibrate = () => phone.buzz();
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
