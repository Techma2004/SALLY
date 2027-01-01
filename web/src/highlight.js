// A light colouring of code: comments, text in quotes, numbers and key words.
// It only sorts the letters into pieces. Rich.jsx shows every piece as text.

const WORDS = new Set(
  ("and as assert async await break case catch class const continue def default del do elif else enum except export extends " +
    "False false final finally fn for from fun func function if impl import in interface is lambda let loop match mod mut new " +
    "nil None not null object of or package pass private pub public raise return self static struct super switch this throw " +
    "trait True true try type typeof use val var void when where while with yield int float double char bool string").split(" ")
);
const HASH = ["py", "python", "sh", "bash", "shell", "zsh", "yaml", "yml", "toml", "ruby", "rb", "r", "dockerfile", "makefile"];
const SLASH = [
  "c", "cpp", "c++", "cs", "csharp", "java", "js", "jsx", "javascript", "ts", "tsx", "typescript", "kt", "kotlin", "rust", "rs",
  "go", "swift", "dart", "php", "json", "scala",
];

const TEXT = /"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`/.source;
const NUMBER = /\b\d[\d_]*(?:\.\d+)?\b/.source;
const NAME = /[A-Za-z_]\w*/.source;
const sorter = (comment) => new RegExp(`(${comment})|(${TEXT})|(${NUMBER})|(${NAME})`, "g");
const HASHED = sorter(/#[^\n]*/.source);
const SLASHED = sorter(/\/\/[^\n]*|\/\*[\s\S]*?(?:\*\/|$)/.source);
const KINDS = ["comment", "text", "number", "word"];

/** Plain strings and [kind, string] pairs, or null for a language it doesn't know. */
export function colour(code, language = "") {
  const name = language.toLowerCase();
  const pattern = HASH.includes(name) ? HASHED : SLASH.includes(name) ? SLASHED : null;
  if (!pattern || code.length > 20_000) return null;

  const found = [];
  let at = 0;
  for (const match of code.matchAll(pattern)) {
    const kind = KINDS[match.slice(1).findIndex((part) => part !== undefined)];
    if (kind === "word" && !WORDS.has(match[0])) continue;
    if (match.index > at) found.push(code.slice(at, match.index));
    found.push([kind, match[0]]);
    at = match.index + match[0].length;
  }
  if (at < code.length) found.push(code.slice(at));
  return found;
}
