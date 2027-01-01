// Mika names some steps after its own tools. These say the same in plain words.
const NAMES = {
  Preparing: "Got ready",
  run_command: "Ran a command", run_bundled_script: "Ran a script", root_run_command: "Ran a command as root",
  phone_system_command: "Ran a phone command", phone_data_read: "Read data on your phone",
  phone_data_write: "Changed data on your phone", list_device_files: "Listed files on your phone",
  search_device_files: "Searched the files on your phone", copy_device_file: "Copied a file from your phone",
  copy_media_to_workspace: "Copied photos or videos", list_files: "Listed its own files",
  search_files: "Searched its own files", read_file: "Read a file", write_file: "Wrote a file",
  edit_file: "Edited a file", share_file: "Handed over a file", view_image: "Looked at a picture",
  web_search: "Searched the web", web_fetch: "Read a web page", web_navigate: "Opened a web page",
  web_read_page: "Read a web page", web_interact: "Used a web page", web_wait_for: "Waited for a web page",
  web_tabs: "Changed browser tab", web_downloads: "Checked the downloads", web_upload: "Uploaded a file",
  web_evaluate_js: "Read a web page with a script", web_script: "Ran a script on a web page",
  web_capture: "Watched what a page loads", phone_launch_app: "Opened an app", phone_list_apps: "Listed your apps",
  phone_open_link: "Opened a link", phone_run: "Used an app", phone_query: "Looked for something on the screen",
  phone_find: "Looked for something on the screen", phone_extract: "Read the screen", phone_collect: "Read the screen",
  phone_dialog: "Checked a pop-up", phone_event: "Waited for something on the phone", phone_wait: "Waited",
  phone_gesture: "Tapped or swiped", phone_set_alarm: "Set an alarm", phone_set_timer: "Set a timer",
  phone_show_alarms: "Opened your alarms", phone_add_calendar_event: "Added a calendar event",
  phone_calendar_bulk_insert: "Added calendar events", phone_share_text: "Shared a text",
  sms_send: "Sent a text message", ask_user: "Asked you something", hand_to_user: "Handed the phone to you",
  request_confirmation: "Asked you to confirm", do_each: "Did several steps", wait: "Waited",
  job_status: "Checked on a longer job", job_output: "Read a longer job's output", job_stop: "Stopped a longer job",
  memory_search: "Looked in its memory", memory_save: "Saved to its memory", memory_edit: "Changed its memory",
  knowledge_search: "Looked up how to do it", knowledge_read: "Read how to do it",
  skill_search: "Looked for a skill", skill_read: "Read a skill", image_generate: "Made a picture",
  end_not_done: "Explained why it couldn't finish",
};

/** What to show for a step, and Mika's own name for it when that differs. */
export function stepWords(text) {
  if (NAMES[text]) return { words: NAMES[text], raw: text };
  // An unknown tool: its name in words, and never a made-up meaning.
  if (/^[a-z][a-z0-9]*(_[a-z0-9]+)+$/.test(text)) return { words: `Used "${text.replace(/_/g, " ")}"`, raw: text };
  return { words: text, raw: null };
}
