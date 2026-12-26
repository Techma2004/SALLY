// Set only inside the Android app: the way to its own core, which runs on the
// phone and answers the same calls as Sally's server on a PC.
export const PHONE = globalThis.SallyPhone ?? null;

/** Where Sally runs, for the words on the screen. */
export const HERE = PHONE ? "phone" : "PC";
