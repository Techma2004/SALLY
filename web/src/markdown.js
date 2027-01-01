// Turns the Markdown that models and workers write into plain data. Nothing
// here makes HTML: Rich.jsx shows each piece as text, whatever it says.

const FENCE = /^\s*(```+|~~~+)\s*([\w+#.-]*)\s*$/;
const HEAD = /^\s{0,3}(#{1,6})\s+(.+?)\s*#*$/;
const ITEM = /^(\s*)([-*+•]|\d{1,3}[.)])\s+(.*)$/;
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/;
const ROW = /^\s*\|?.+\|.+$/;
const LINE = /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/;

const cells = (line) =>
  line.trim().replace(/^\|/, "").replace(/\|$/, "").split(/(?<!\\)\|/).map((cell) => cell.trim().replace(/\\\|/g, "|"));

/** code, heading, rule, quote, table, list or text. */
export function blocks(source) {
  const lines = source.replace(/\r\n?/g, "\n").split("\n");
  const found = [];
  let at = 0;

  const starts = (line, next) =>
    FENCE.test(line) || HEAD.test(line) || RULE.test(line) || ITEM.test(line) || /^\s*>/.test(line) ||
    (ROW.test(line) && LINE.test(next || "") && next.includes("|"));

  while (at < lines.length) {
    const line = lines[at];
    const fence = line.match(FENCE);
    if (!line.trim()) {
      at += 1;
    } else if (fence) {
      const body = [];
      at += 1;
      while (at < lines.length && !(lines[at].trim().startsWith(fence[1]) && !lines[at].trim().slice(fence[1].length))) {
        body.push(lines[at++]);
      }
      at += 1;
      found.push({ kind: "code", language: fence[2], text: body.join("\n") });
    } else if (HEAD.test(line)) {
      found.push({ kind: "heading", text: line.match(HEAD)[2] });
      at += 1;
    } else if (RULE.test(line)) {
      found.push({ kind: "rule" });
      at += 1;
    } else if (/^\s*>/.test(line)) {
      const body = [];
      while (at < lines.length && /^\s*>/.test(lines[at])) body.push(lines[at++].replace(/^\s*> ?/, ""));
      found.push({ kind: "quote", blocks: blocks(body.join("\n")) });
    } else if (ROW.test(line) && LINE.test(lines[at + 1] || "") && lines[at + 1].includes("|")) {
      const head = cells(line);
      const rows = [];
      at += 2;
      while (at < lines.length && ROW.test(lines[at])) rows.push(cells(lines[at++]));
      found.push({ kind: "table", head, rows });
    } else if (ITEM.test(line)) {
      const [list, next] = readList(lines, at);
      found.push(list);
      at = next;
    } else {
      const body = [line.trim()];
      at += 1;
      while (at < lines.length && lines[at].trim() && !starts(lines[at], lines[at + 1])) body.push(lines[at++].trim());
      found.push({ kind: "text", lines: body });
    }
  }
  return found;
}

/** One list. Lines that stand further in belong to the item above them. */
function readList(lines, from) {
  const [, space, mark] = lines[from].match(ITEM);
  const depth = space.length;
  const ordered = /\d/.test(mark);
  const list = { kind: "list", ordered, start: ordered ? parseInt(mark, 10) : 1, items: [] };
  let at = from;

  while (at < lines.length) {
    const item = lines[at].match(ITEM);
    if (!item || item[1].length > depth + 1 || item[1].length < depth || /\d/.test(item[2]) !== ordered) break;
    const body = [item[3]];
    at += 1;
    while (at < lines.length) {
      const line = lines[at];
      const next = lines[at + 1] || "";
      const deeper = line.match(/^\s*/)[0].length > depth + 1;
      if (line.trim() ? !(deeper || (!ITEM.test(line) && body.at(-1).trim() && !HEAD.test(line) && !FENCE.test(line))) : !(next.trim() && next.match(/^\s*/)[0].length > depth + 1)) break;
      body.push(line.slice(Math.min(line.match(/^\s*/)[0].length, depth + 2)));
      at += 1;
    }
    // A blank line between two items keeps them in one list.
    if (at < lines.length && !lines[at].trim() && ITEM.test(lines[at + 1] || "")) at += 1;
    list.items.push(blocks(body.join("\n")));
  }
  return [list, at];
}

const INLINE = new RegExp(
  [
    "(`+)(?<code>.+?)\\1",
    "\\[(?<label>[^\\[\\]\\n]+)\\]\\((?<to>[^()\\s]*(?:\\([^()\\s]*\\)[^()\\s]*)*)(?:\\s+\"[^\"]*\")?\\)",
    "(?<url>https?:\\/\\/[^\\s<>\"'`]+)",
    "\\*\\*(?<bold>(?:[^*]|\\*(?!\\*))+?)\\*\\*",
    "(?<![\\w_])__(?<bold2>[^_\\n]+?)__(?![\\w_])",
    "~~(?<gone>[^~\\n]+?)~~",
    "(?<![\\w*])\\*(?<soft>[^\\s*](?:[^*\\n]*[^\\s*])?)\\*(?![\\w*])",
    "(?<![\\w_])_(?<soft2>[^\\s_](?:[^_\\n]*[^\\s_])?)_(?![\\w_])",
  ].join("|"),
  "g"
);

/** Only web addresses, and never one that hides who it belongs to. */
export function webAddress(text) {
  try {
    const url = new URL(text);
    return ["https:", "http:"].includes(url.protocol) && !url.username && !url.password ? url.href : null;
  } catch {
    return null;
  }
}

/** Pieces of one line: plain text, or {kind, …} with text or pieces inside. */
export function pieces(text) {
  const found = [];
  let at = 0;

  for (const match of text.matchAll(INLINE)) {
    const { code, label, to, url, bold, bold2, gone, soft, soft2 } = match.groups;
    let end = match.index + match[0].length;
    let piece;
    if (code) piece = { kind: "code", text: code };
    else if (url) {
      // A full stop or bracket after an address belongs to the sentence.
      let clean = url.replace(/[.,;:!?*_~]+$/, "");
      if (clean.endsWith(")") && !clean.includes("(")) clean = clean.slice(0, -1);
      end = match.index + clean.length;
      if (webAddress(clean)) piece = { kind: "link", to: webAddress(clean), pieces: [clean] };
    } else if (label) {
      if (webAddress(to)) piece = { kind: "link", to: webAddress(to), pieces: pieces(label) };
    } else if (bold || bold2) piece = { kind: "bold", pieces: pieces(bold || bold2) };
    else if (gone) piece = { kind: "gone", pieces: pieces(gone) };
    else piece = { kind: "soft", pieces: pieces(soft || soft2) };

    if (!piece) continue;
    if (match.index > at) found.push(text.slice(at, match.index));
    found.push(piece);
    at = end;
  }
  if (at < text.length) found.push(text.slice(at));
  return found;
}
