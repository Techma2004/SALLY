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

## The first version, from a browser

GitHub's website makes a tag together with a release, so this needs no computer.
Sign in with an account that can write to this repository.

1. Open [the page people will download from](https://github.com/Techma2004/SALLY/releases/new?tag=phone-app&target=feat%2Fphone-app&title=Sally+for+Android&body=Sally+is+an+assistant+for+Android+10+and+newer.+She+chats+with+an+online+model+that+you+choose%2C+hands+jobs+to+%5BMika%5D%28https%3A%2F%2Fgithub.com%2Fwangzan101%2FMika%29+on+the+same+phone%2C+and+asks+you+before+risky+steps.+This+is+an+early+version.%0A%0ATo+install+her%2C+open+the+newest+%60sally-%E2%80%A6.apk%60+below+on+your+phone.+Android+first+asks+you+to+allow+installs+from+your+browser.+If+you+have+a+test+build%2C+save+a+backup+and+remove+it+first.%0A%0ALater+versions+arrive+in+the+app%2C+under+Settings%2C+App+updates.+%60update.json%60+is+the+list+it+reads+there.%0A%0ASally%27s+own+code+is+under+the+%5BSALLY+Private+Software+License%5D%28https%3A%2F%2Fgithub.com%2FTechma2004%2FSALLY%2Fblob%2Fmain%2FLICENSE.md%29.+The+licences+of+the+open+source+parts+are+in+the+app%2C+under+Settings%2C+About+Sally.&prerelease=1). Everything is filled in. Press
   **Publish release**.
2. Open [the page that starts the build](https://github.com/Techma2004/SALLY/releases/new?tag=phone-v0.4.0&target=feat%2Fphone-app&title=Sally+0.4.0+is+being+prepared&body=This+page+disappears+when+the+new+version+is+ready.+Please+use+%22Sally+for+Android%22+instead.&prerelease=1) and press **Publish release** there
   too. It removes itself when the build is done.
3. Open **Actions**, "Phone release". After the build, the owner presses
   **Review deployments**, ticks `phone-release`, and presses **Approve and deploy**.

If the tag isn't there yet, GitHub may show **Create new tag** beside it. Leave
the target on `feat/phone-app`.

## Ways to reach the author

`phone/contact.json` holds what **Contact the author** shows in the app. All of
it is public. To change it on a phone:

1. Open [the file on GitHub](https://github.com/Techma2004/SALLY/edit/feat/phone-app/phone/contact.json), signed in.
2. Write between the empty quotes: a WhatsApp number with its country code and
   no plus sign, an X name, or an email address. Leave out what you don't want to show.
3. Press **Commit changes**. The next version of the app has it.

## For each version

1. Raise the number in `phone/version.txt`, and write what's new in
   `phone/release/notes.json`, as a new entry on top: what was added, what was
   fixed, and what nobody has tried on a real phone. The release page, the app's
   update page and its release notes all come from there.
2. Push, and wait until the "Phone app" tests pass.
3. Push a tag with that number, or make it in a browser: open
   [the page that starts 0.5.0](https://github.com/Techma2004/SALLY/releases/new?tag=phone-v0.5.0&target=feat%2Fphone-app&title=Sally+0.5.0+is+being+prepared&body=This+page+disappears+when+the+new+version+is+ready.+Please+use+%22Sally+for+Android%22+instead.&prerelease=1)
   and press **Publish release**. It removes itself when the build is done.
4. The owner approves it under **Actions**, "Phone release".

Saved data has steps of its own. When a version changes how something is
stored, add a step at the end of `STEPS` in `Upkeep.kt` and never change an old
one.
