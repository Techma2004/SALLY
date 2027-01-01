import { useState } from "react";
import { FileText, Share2, SquareArrowOutUpRight } from "lucide-react";
import { post } from "./lib.js";
import { PHONE } from "./phone.js";

const size = (bytes) =>
  bytes < 1_000_000 ? `${Math.max(1, Math.round(bytes / 1000))} KB` : `${(bytes / 1_000_000).toFixed(1)} MB`;

// The largest file that Sally copies. Larger ones stay with Mika.
const MOST = 100_000_000;

/** The files a job made. Pictures, video and sound play here, and any file opens in its own app. */
export function Files({ task }) {
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState("");
  if (!task.files?.length) return null;

  const again = async () => {
    setBusy(true);
    setProblem("");
    await post(`/tasks/${task.id}/fetch`, {}).catch((err) => setProblem(err.message));
    setBusy(false);
  };

  return (
    <div className="made">
      <ul>
        {task.files.map((file) => {
          const source = `media/${task.id}/${file.number}`;
          const show = (how) => PHONE?.show?.(task.id, file.number, how);
          return (
            <li key={file.number}>
              {file.here && file.kind === "picture" && (
                <button className="made-picture" onClick={() => show("open")} aria-label={`Open ${file.name}`}>
                  <img src={source} alt={file.name} />
                </button>
              )}
              {file.here && file.kind === "video" && (
                <video src={source} controls playsInline preload="metadata" aria-label={file.name} />
              )}
              {file.here && file.kind === "sound" && (
                <audio src={source} controls preload="metadata" aria-label={file.name} />
              )}
              <div className="made-row">
                <FileText size={18} aria-hidden="true" />
                <span>
                  <strong>{file.name}</strong>
                  <small>
                    {size(file.size)}
                    {!file.here && ", in your phone's Downloads"}
                  </small>
                </span>
                {file.here && (
                  <>
                    <button className="icon" onClick={() => show("open")} aria-label={`Open ${file.name} in an app`}>
                      <SquareArrowOutUpRight size={18} />
                    </button>
                    <button className="icon" onClick={() => show("share")} aria-label={`Share ${file.name}`}>
                      <Share2 size={18} />
                    </button>
                  </>
                )}
              </div>
            </li>
          );
        })}
      </ul>
      {task.files.some((file) => !file.here && file.size <= MOST) && (
        <button className="secondary small" onClick={again} disabled={busy}>
          {busy ? "Getting them…" : "Show them here"}
        </button>
      )}
      {problem && <p className="problem" role="alert">{problem}</p>}
    </div>
  );
}
