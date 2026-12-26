# Releasing Sally for Android

Phones look for updates in one release on this repository, called `phone-app`.
Anyone can download from it without signing in. Android only puts an update
over the app when both were signed with the same key.

## Once: the signing key (only the owner of the repository can do this)

1. On your own computer, in a new folder, run this in a terminal (Git Bash on
   Windows). It's the same as `make-key.sh` in this folder.

   ```sh
   MSYS_NO_PATHCONV=1 openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -sha256 -days 18250 -subj "/CN=Sally" -keyout sally-signing.pem -out cert.pem && cat cert.pem >> sally-signing.pem && rm cert.pem
   ```

   It makes one short file, about 15 lines: the private key and its certificate.

2. Keep two copies of `sally-signing.pem` before you go on: one as a file in
   your password manager, and one on a USB stick that you put away. If both are
   lost, no phone can ever update Sally again without removing her first.
3. On GitHub, open **Settings**, **Environments**, **New environment**, and call
   it `phone-release`.
4. Tick **Required reviewers**, add yourself, and press **Save protection rules**.
5. Under **Deployment branches and tags**, choose **Selected branches and tags**
   and add a **Tag** rule: `phone-v*`.
6. Under **Environment secrets**, add `SALLY_SIGNING_KEY`. Open
   `sally-signing.pem` in a text editor and paste all of it as the value.
7. Copy something else, so the key leaves your clipboard, and delete the file
   from the folder.

### With only an Android phone

Install [Termux](https://f-droid.org/packages/com.termux/) from F-Droid, run
`pkg install openssl-tool`, then the same command as in step 1.
`cat sally-signing.pem` shows the key. Hold a finger on it to select and copy
everything, from the first `-----BEGIN` line to the last `-----END` line. Do
steps 2 to 6 in the phone's browser, with **Desktop site** on. When the secret
is saved and you have your two copies, run `rm sally-signing.pem`.

Never send the key in a chat or a mail, and never add it to the repository.

## Before the first version

Push the tag `phone-app` on the commit of that version. The release with all the
app files belongs to it, and it stays where it is afterwards.

## For each version

1. Raise the number in `phone/version.txt`, and write what's new in
   `phone/whats-new.txt`, one line each.
2. Push, and wait until the "Phone app" tests pass.
3. Push a tag with that number, such as `phone-v0.4.0`.
4. The owner approves it under **Actions**, "Phone release".

Saved data has steps of its own. When a version changes how something is
stored, add a step at the end of `STEPS` in `Upkeep.kt` and never change an old
one.
