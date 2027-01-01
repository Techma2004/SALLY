import { createContext, memo, useContext, useState } from "react";
import { Check, Copy } from "lucide-react";
import { colour } from "./highlight.js";
import { blocks, pieces } from "./markdown.js";
import { Shell } from "./ui.jsx";

const Streaming = createContext(false);

/** While an answer arrives each word is its own piece, so it can fade in. */
function Words({ text }) {
  if (!useContext(Streaming)) return text;
  return text.split(/(\s+)/).map((word, at) =>
    word.trim() ? <span className="word" key={at}>{word}</span> : word
  );
}

const TAGS = { bold: "strong", soft: "em", gone: "del" };

function Pieces({ list }) {
  const { openLink } = useContext(Shell);

  return list.map((piece, at) => {
    if (typeof piece === "string") return <Words text={piece} key={at} />;
    if (piece.kind === "code") return <code className="inline-code" key={at}>{piece.text}</code>;
    if (piece.kind === "link") {
      return (
        <button type="button" className="web-link" key={at} onClick={() => openLink(piece.to)}>
          <Pieces list={piece.pieces} />
        </button>
      );
    }
    const Tag = TAGS[piece.kind];
    return <Tag key={at}><Pieces list={piece.pieces} /></Tag>;
  });
}

const Line = ({ text }) => <Pieces list={pieces(text)} />;

function CodeBlock({ text, language }) {
  const [copied, setCopied] = useState(false);
  const coloured = useContext(Streaming) ? null : colour(text, language);

  const onCopy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1400);
    } catch {
      // Clipboard can be unavailable on insecure origins.
    }
  };

  return (
    <div className="code-block">
      <div className="code-block-bar">
        <span>{language || "code"}</span>
        <button type="button" onClick={onCopy} aria-label="Copy code">
          {copied ? <Check size={13} /> : <Copy size={13} />}
          {copied ? "Copied" : "Copy"}
        </button>
      </div>
      <pre>
        <code>
          {coloured
            ? coloured.map((piece, at) =>
                typeof piece === "string" ? piece : <span className={`hl-${piece[0]}`} key={at}>{piece[1]}</span>
              )
            : text}
        </code>
      </pre>
    </div>
  );
}

function Block({ block }) {
  switch (block.kind) {
    case "code":
      return <CodeBlock {...block} />;
    case "heading":
      return <p className="rich-head" role="heading" aria-level={3}><Line text={block.text} /></p>;
    case "rule":
      return <hr />;
    case "quote":
      return <blockquote><Blocks list={block.blocks} /></blockquote>;
    case "table":
      return (
        <div className="rich-table" tabIndex={0} role="region" aria-label="Table">
          <table>
            <thead>
              <tr>{block.head.map((cell, at) => <th key={at}><Line text={cell} /></th>)}</tr>
            </thead>
            <tbody>
              {block.rows.map((row, at) => (
                <tr key={at}>{row.map((cell, index) => <td key={index}><Line text={cell} /></td>)}</tr>
              ))}
            </tbody>
          </table>
        </div>
      );
    case "list": {
      const Tag = block.ordered ? "ol" : "ul";
      return (
        <Tag start={block.ordered ? block.start : undefined}>
          {block.items.map((item, at) => <li key={at}><Blocks list={item} /></li>)}
        </Tag>
      );
    }
    default:
      return (
        <p>
          {block.lines.map((line, at) => (
            <span key={at}>{at > 0 && <br />}<Line text={line} /></span>
          ))}
        </p>
      );
  }
}

const Blocks = ({ list }) => list.map((block, at) => <Block block={block} key={at} />);

/**
 * Markdown from a model or a worker, shown as text and never as HTML. It is
 * only read again when it changes, so a long chat stays quick.
 */
export const Rich = memo(function Rich({ text, streaming = false }) {
  return (
    <Streaming.Provider value={streaming}>
      <div className="rich">
        <Blocks list={blocks(text)} />
        {streaming && <span className="stream-cursor" aria-hidden="true" />}
      </div>
    </Streaming.Provider>
  );
});
