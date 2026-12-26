# Set up Mika for Sally

[Mika](https://github.com/wangzan101/Mika) is the agent that does the work on
your phone. Sally sends it jobs and asks you first when a job is risky.

## Get Mika

1. Open [Mika's page](https://github.com/wangzan101/Mika). If you like the
   project, tap **Star**.
2. Under [Releases](https://github.com/wangzan101/Mika/releases/latest),
   download the newest file that ends in `.apk` and open it. Android asks once
   if your browser may install apps. Mika needs Android 10 or newer.
3. Open Mika and give it a model: paste a key, or sign in with an account it
   offers. The model's service may charge you. Mika itself is free.
4. Mika offers **Set up phone control**. It lets Mika use your apps, and it needs
   Android's Developer options. You can leave it for later: the web, files and
   chat work without it. Mika's
   [own guide](https://github.com/wangzan101/Mika/blob/main/docs/setup-guide.en.md)
   shows each step.

## Connect it to Sally

1. In Mika's Settings, open **Use from other AIs**, then **Other ways to
   connect**, and turn on **Connect through Wi-Fi**. It works without Wi-Fi too:
   Sally only talks to this phone.
2. On the same page, open **Command line and Skill** and copy the **Access
   token**.
3. Under **Phone control**, turn **Autonomous mode** off, so Mika asks you too.
4. In Sally, open **Workers**, tap **Connect Mika**, paste the token and
   tap **Test and connect**.

The Access token isn't the model key. The key that you gave Mika in step 3 can
also go into Sally, under **Settings, Sally's model**, so that Sally can chat.
