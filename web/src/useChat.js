import { useEffect, useRef, useState } from "react";
import { OFFLINE, TOUCH, api, post, readEvents, whyNot } from "./lib.js";

export const MAIN = "main";
const CHANNEL_KEY = "sally-channel";
const DRAFT_MS = 500;

/** The channels, the chats in them, and everything about the open one. */
export function useChat({ userId, onError, onJobs }) {
  const [channels, setChannels] = useState([{ id: MAIN, name: "Main", draft: null }]);
  const [channel, setChannel] = useState(MAIN);
  const [chats, setChats] = useState([]);
  const [id, setId] = useState(null);
  // Goes up when another chat opens, so its messages arrive as one screen.
  const [turn, setTurn] = useState(0);
  const [messages, setMessages] = useState([]);
  const [message, setMessage] = useState("");
  const [replyTo, setReplyTo] = useState(null);
  // A photo waiting to go with what you write, by the name the phone gave it.
  const [photo, setPhoto] = useState(null);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(false);
  // Which other providers could answer what just failed.
  const [offer, setOffer] = useState(null);
  const stickRef = useRef(true);
  const inputRef = useRef(null);
  const abortRef = useRef(null);
  const draftRef = useRef(null);
  const channelRef = useRef(MAIN);
  const turnRef = useRef(0);
  const sendRef = useRef(null);

  const owner = `user_id=${encodeURIComponent(userId)}`;
  const chatPath = (chatId) => `/conversations/${encodeURIComponent(chatId)}`;
  const patch = (path, body) => post(path, { ...body, user_id: userId }, "PATCH");

  /* ---------- drafts ---------- */

  const flushDraft = () => {
    const draft = draftRef.current;
    if (!draft) return;
    window.clearTimeout(draft.timer);
    draftRef.current = null;
    // keepalive: the save still goes out when the page is being closed.
    fetch(`/channels/${encodeURIComponent(draft.channel)}/draft`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: draft.text, reply_to: draft.reply_to, user_id: userId }),
      keepalive: true,
    }).catch(() => {});
  };

  const write = (text, quoted = replyTo) => {
    const draft = text.trim() ? { text, reply_to: quoted } : null;
    setMessage(text);
    setReplyTo(quoted);
    setChannels((now) => now.map((item) => (item.id === channel ? { ...item, draft } : item)));
    window.clearTimeout(draftRef.current?.timer);
    draftRef.current = {
      channel, text, reply_to: quoted, timer: window.setTimeout(flushDraft, DRAFT_MS),
    };
  };

  useEffect(() => {
    const leave = () => document.hidden && flushDraft();
    window.addEventListener("pagehide", flushDraft);
    document.addEventListener("visibilitychange", leave);
    return () => {
      window.removeEventListener("pagehide", flushDraft);
      document.removeEventListener("visibilitychange", leave);
    };
  }, []);

  /* ---------- channels ---------- */

  const refresh = async () => {
    const data = await api(`/conversations?${owner}`);
    const next = data.conversations || [];
    setChats(next);
    return next;
  };

  /** Makes a channel the open one and brings back what you hadn't sent there. */
  const enter = (channelId, list = channels, again = false) => {
    if (channelId === channelRef.current && !again) return;
    flushDraft();
    channelRef.current = channelId;
    const draft = list.find((item) => item.id === channelId)?.draft;
    setChannel(channelId);
    setMessage(draft?.text || "");
    setReplyTo(draft?.reply_to ?? null);
    localStorage.setItem(CHANNEL_KEY, channelId);
  };

  /** Puts a chat on the screen, or an empty one. */
  const show = (chatId, next) => {
    stickRef.current = true;
    setPhoto(null);
    turnRef.current += 1;
    setTurn(turnRef.current);
    setId(chatId);
    setMessages(next);
  };

  const blank = () => {
    abortRef.current?.abort();
    show(null, []);
  };

  const open = async (chatId, list = channels) => {
    setLoading(true);
    try {
      const data = await api(`${chatPath(chatId)}?${owner}`);
      enter(data.conversation.channel || MAIN, list);
      show(data.conversation.id, data.messages || []);
    } finally {
      setLoading(false);
    }
  };

  /** The channel's newest chat, or an empty one. */
  const openChannel = (channelId, list = chats) => {
    enter(channelId);
    const newest = list.find((chat) => (chat.channel || MAIN) === channelId);
    if (newest) return open(newest.id);
    blank();
    return Promise.resolve();
  };

  const load = async () => {
    const [{ channels: found }, list] = await Promise.all([api(`/channels?${owner}`), refresh()]);
    setChannels(found);
    const last = localStorage.getItem(CHANNEL_KEY);
    const start = found.some((item) => item.id === last) ? last : MAIN;
    enter(start, found, true);
    const newest = list.find((chat) => (chat.channel || MAIN) === start);
    if (newest) await open(newest.id, found);
  };

  const addChannel = async (name) => {
    const made = await post("/channels", { name, user_id: userId });
    const list = [...channels, made];
    setChannels(list);
    enter(made.id, list);
    blank();
  };

  const renameChannel = async (item, name) => {
    await patch(`/channels/${encodeURIComponent(item.id)}`, { name });
    setChannels((now) => now.map((one) => (one.id === item.id ? { ...one, name } : one)));
  };

  const removeChannel = async (item) => {
    if (draftRef.current?.channel === item.id) {
      window.clearTimeout(draftRef.current.timer);
      draftRef.current = null;
    }
    await api(`/channels/${encodeURIComponent(item.id)}?${owner}`, { method: "DELETE" });
    const list = channels.filter((one) => one.id !== item.id);
    setChannels(list);
    if (item.id === channelRef.current) enter(MAIN, list);
    await refresh();
  };

  /* ---------- chats ---------- */

  const change = async (chatId, body) => {
    const next = await patch(chatPath(chatId), body);
    if (chatId === id) enter(next.channel);
    await refresh();
  };

  const remove = async (chatId) => {
    await api(`${chatPath(chatId)}?${owner}`, { method: "DELETE" });
    if (chatId === id) blank();
    await refresh();
  };

  const react = (item, reaction) => {
    const next = item.reaction === reaction ? null : reaction;
    const put = (value) =>
      setMessages((now) =>
        now.map((one) => (one.id === item.id ? { ...one, reaction: value } : one))
      );
    put(next);
    patch(`/messages/${item.id}`, { reaction: next }).catch((err) => {
      put(item.reaction);
      onError(err.message);
    });
  };

  /* ---------- sending ---------- */

  /**
   * Sends what's written, or `text`. With `retry`, asks the same question
   * again: the old answer comes back if no new one arrives.
   */
  const send = async (text = message, { retry, from, share } = {}) => {
    // A photo goes with what's in the box, not with a button's ready-made words.
    const picture = !retry && text === message ? photo : null;
    const content = text.trim() || (picture ? "What is in this photo?" : "");
    if (!content || busy) return;

    const controller = new AbortController();
    abortRef.current = controller;

    const stamp = Date.now();
    const quoted = messages.some((item) => item.id === replyTo) ? replyTo : null;
    const userKey = `said-${stamp}`;
    const replyKey = `reply-${stamp}`;
    const asked = turnRef.current;
    let accepted = false;

    // Ids change when a message is saved. Keys don't, so it stays in place.
    const edit = (key, next) =>
      setMessages((now) =>
        now.map((item) => (item.key === key ? { ...item, ...next(item) } : item))
      );
    const drop = (key) => setMessages((now) => now.filter((item) => item.key !== key));
    const giveBack = () =>
      setMessages((now) => [...now.filter((item) => item.key !== replyKey), retry]);

    stickRef.current = true;
    if (retry) {
      setMessages((now) => now.filter((item) => item.id !== retry.id));
    } else {
      setMessages((now) => [
        ...now,
        {
          id: userKey, key: userKey, role: "user", content, reply_to: quoted,
          created_at: new Date().toISOString(), fresh: true, from, image: picture,
        },
      ]);
      if (text === message) {
        write("", null);
        setPhoto(null);
      }
      flushDraft();
    }
    setBusy(true);
    setOffer(null);
    onError("");

    try {
      const response = await fetch("/chat/stream", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          message: content,
          user_id: userId,
          source: "web",
          conversation_id: id,
          channel,
          reply_to: retry ? null : quoted,
          retry_of: retry?.id ?? null,
          share,
          image: picture,
        }),
        signal: controller.signal,
      }).catch((err) => {
        if (err.name === "AbortError") throw err;
        throw new Error(OFFLINE);
      });

      if (!response.ok) {
        throw await whyNot(response, "Sally could not process the request.");
      }

      await readEvents(response, (event) => {
        if (event.type === "start") {
          accepted = true;
          setId(event.conversation_id);
          edit(userKey, () => ({ id: event.user_message_id ?? userKey }));
          setMessages((now) => [
            ...now,
            {
              id: replyKey, key: replyKey, role: "assistant", content: "",
              created_at: new Date().toISOString(), streaming: true, fresh: true,
              route: event.route,
            },
          ]);
        } else if (event.type === "using") {
          setMessages((now) => {
            const has = now.some((item) => item.key === replyKey);
            const next = { using: event.text, content: "" };
            if (has) return now.map((item) => (item.key === replyKey ? { ...item, ...next } : item));
            return now;
          });
        } else if (event.type === "token") {
          edit(replyKey, (item) => ({ content: item.content + event.text, using: null }));
        } else if (event.type === "done") {
          if (!event.answer) throw new Error(event.error || "Sally returned an empty answer.");
          edit(replyKey, () => ({
            id: event.message_id ?? replyKey,
            content: event.answer,
            streaming: false,
            agent_name: event.agent_name,
            route: event.route,
            elapsed_ms: event.elapsed_ms,
            used: event.used,
            using: null,
            trace: event.trace,
          }));
          if (event.reaction) {
            const id = event.user_message_id;
            setMessages((now) => now.map((item) => (item.id === id ? { ...item, sally_reaction: event.reaction } : item)));
          }
          if (event.route === "task") onJobs(event.message_id);
        } else if (event.type === "error") {
          throw new Error(event.detail);
        }
      });
    } catch (err) {
      const stopped = err.name === "AbortError";
      if (!stopped) {
        onError(err.message);
        // A result that you shared was for one provider only, so it isn't sent along.
        if (err.others) setOffer({ others: err.others, again: () => sendRef.current(content, { retry }) });
      }

      if (turnRef.current !== asked) return;
      if (retry) giveBack();
      else if (stopped) edit(replyKey, () => ({ streaming: false, stopped: true }));
      else {
        setMessages((now) => now.filter((item) => item.key !== replyKey || item.content));
        edit(replyKey, () => ({ streaming: false }));
        if (!accepted) {
          drop(userKey);
          write(text.trim(), quoted);
          setPhoto(picture);
        }
      }
    } finally {
      abortRef.current = null;
      setBusy(false);
      // On a phone this would open the keyboard over the answer.
      if (!TOUCH) inputRef.current?.focus();
      refresh().catch(() => {});
    }
  };

  // The newest one, for a button that is pressed later.
  sendRef.current = send;

  const tryAgain = (answer) => {
    const question = messages[messages.indexOf(answer) - 1];
    if (question?.role === "user") send(question.content, { retry: answer });
  };

  const current = chats.find((chat) => chat.id === id);

  return {
    id, turn, current, title: current?.title || "", chats, channels, channel, messages,
    message, write, replyTo, photo, setPhoto, busy, loading, offer, setOffer, stickRef, inputRef,
    load, refresh, open, openChannel, blank, change, remove, react, send, tryAgain,
    addChannel, renameChannel, removeChannel,
    stop: () => abortRef.current?.abort(),
  };
}
