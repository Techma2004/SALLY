package app.sally.station

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import app.sally.core.Media
import app.sally.core.Phone
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Shows Sally's own screens, from files inside the app. Nothing comes from the web. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var frame: FrameLayout
    private val app get() = application as SallyApp
    private val calls = Executors.newFixedThreadPool(4)
    private val showing = AtomicBoolean()
    @Volatile private var shown = ""
    private val talks = ConcurrentHashMap<Int, AtomicBoolean>()

    /** Text or a shortcut that opened Sally, until the page takes it. */
    @Volatile private var brought: String? = null

    @Volatile var visible = false
        private set

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        frame = FrameLayout(this)
        setContentView(frame)
        makeRoomForBars()
        open()
        app.screen = this
        // After a restart by Android, what came with the first start is old news.
        if (state == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /* ---------- from other apps ---------- */

    private fun receive(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        // From the notification about a new version.
        if (intent.getStringExtra(PAGE) == "updates") {
            brought = JSONObject().put("action", "updates").toString()
            run("window.sallyShared?.()")
            return
        }
        if (intent.action == "$packageName.ASK") {
            brought = JSONObject().put("action", "new").put("text", intent.getStringExtra("words")?.take(MAX_SHARED)).toString()
            run("window.sallyShared?.()")
            return
        }
        // A photo shared from another app starts a chat with it attached.
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            @Suppress("DEPRECATION")
            val from = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
            // Only what another app hands over, never a file of Sally's own.
            if (from.scheme != "content" || from.authority?.startsWith(packageName) == true) return
            calls.execute {
                val name = runCatching { keepPhoto(from) }.getOrNull()
                    ?: return@execute runOnUiThread { Toast.makeText(this, "Sally couldn't read that picture.", Toast.LENGTH_LONG).show() }
                brought = JSONObject().put("action", "new").put("image", name).toString()
                run("window.sallyShared?.()")
            }
            return
        }
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            else -> null
        }?.toString()?.trim()?.take(MAX_SHARED)?.ifEmpty { null }
        val action = when (intent.action) {
            "$packageName.NEW_CHAT" -> "new"
            "$packageName.SPEAK" -> "speak"
            // Words from another app start a chat of their own.
            else -> if (text != null) "new" else null
        } ?: return
        brought = JSONObject().put("text", text).put("action", action).toString()
        run("window.sallyShared?.()")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open() {
        web = WebView(this)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        web.webViewClient = Pages()
        web.addJavascriptInterface(Bridge(), "SallyPhone")
        frame.addView(web, FrameLayout.LayoutParams(-1, -1))
        web.loadUrl("$HOME/index.html")
    }

    override fun onStart() {
        super.onStart()
        visible = true
        app.clearNews()
        app.phone.jobs.lookNow()
        app.wake()
        // At most once a day, and only when it's wanted. Settings then says what's new.
        thread(name = "look for updates") {
            runCatching { app.updates.look() }
            run("window.sallyNews?.()")
        }
    }

    override fun onStop() {
        // Reading aloud carries on. A voice chat ends itself, and with it the reading.
        visible = false
        super.onStop()
    }

    override fun onDestroy() {
        if (app.screen === this) app.screen = null
        calls.shutdown()
        supertonic.close()
        voice?.shutdown()
        readingOver()
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("The plain way back, for every Android version Sally supports")
    override fun onBackPressed() {
        web.evaluateJavascript("window.sallyBack?.() ?? false") { closed ->
            when {
                closed == "true" -> Unit
                web.canGoBack() -> web.goBack()
                else -> moveTaskToBack(true)
            }
        }
    }

    /* ---------- speaking to Sally, and hearing her ---------- */

    private var heard = 0

    private fun listenFor(id: Int) {
        // The microphone mustn't hear Sally herself.
        hushNow()
        heard = id
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        runCatching { startActivityForResult(intent, VOICE) }
            .onFailure { answer(id, 400, """{"detail":"This phone has no voice typing. Turn on Google's voice input, then try again."}""") }
    }

    private var voice: TextToSpeech? = null
    private var voiceReady = false
    private var toRead: String? = null

    /** The downloaded voice, once you've chosen it. */
    private val supertonic by lazy { Speaking(app.voice) }

    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            // A call, or another app that takes over the sound, stops the reading.
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) runOnUiThread { hushNow() }
            }
            .build()
    }

    private fun readingStarts() {
        getSystemService(AudioManager::class.java).requestAudioFocus(focus)
        app.set(Work.READING, true)
    }

    private fun readingOver() {
        app.set(Work.READING, false)
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(focus)
    }

    private fun spoke() = runOnUiThread {
        readingOver()
        run("window.sallySpoke?.()")
    }

    /** The Stop button on the notification. */
    fun stopReading() = runOnUiThread { hushNow() }

    private fun readOut(text: String) {
        // Nothing to say, so nothing will say it has finished.
        if (text.isBlank()) {
            spoke()
            return
        }
        readingStarts()
        val speaker = app.phone.speaker() ?: return readWithPhone(text)
        toRead = null
        voice?.stop()
        supertonic.say(
            text, speaker, app.phone.pace(),
            done = { spoke() },
            failed = {
                runOnUiThread {
                    Toast.makeText(this, "Supertonic couldn't speak, so your phone's voice reads it.", Toast.LENGTH_LONG).show()
                    readWithPhone(text)
                }
            },
        )
    }

    private fun readWithPhone(text: String) {
        supertonic.stop()
        toRead = text
        if (voiceReady) return sayNow()
        if (voice != null) return // It's still starting, and reads the newest words then.
        voice = TextToSpeech(this) { status ->
            runOnUiThread {
                if (status == TextToSpeech.SUCCESS) {
                    voiceReady = true
                    voice?.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(id: String?) = Unit
                            override fun onDone(id: String?) { if (id == LAST) spoke() }
                            @Deprecated("The form every Android version calls")
                            override fun onError(id: String?) { spoke() }
                        },
                    )
                    sayNow()
                } else {
                    voice = null
                    toRead = null
                    Toast.makeText(this, "This phone has no voice for reading aloud.", Toast.LENGTH_LONG).show()
                    spoke()
                }
            }
        }
    }

    private fun sayNow() {
        val engine = voice ?: return
        val text = toRead ?: return
        toRead = null
        engine.stop()
        engine.setSpeechRate(app.phone.pace())
        // A long answer goes in pieces, because the phone's voice takes only so much at once.
        val parts = text.chunked(TextToSpeech.getMaxSpeechInputLength() - 1)
        parts.forEachIndexed { at, part ->
            engine.speak(part, TextToSpeech.QUEUE_ADD, null, if (at == parts.lastIndex) LAST else "part$at")
        }
    }

    private fun hushNow() {
        supertonic.stop()
        toRead = null
        voice?.stop()
        readingOver()
        if (::web.isInitialized) run("window.sallySpoke?.()")
    }

    /* ---------- a copy of everything, in a file you choose ---------- */

    private var asked = 0

    private fun pickFile(id: Int, action: String) {
        if (action == "photo") {
            asked = id
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            runCatching { startActivityForResult(intent, PHOTO) }
                .onFailure { answer(id, 400, """{"detail":"This phone has no app for choosing pictures."}""") }
            return
        }
        val save = action == "save"
        asked = id
        val intent = Intent(if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (save) "application/json" else "*/*")
        if (save) intent.putExtra(Intent.EXTRA_TITLE, "sally-${LocalDate.now()}.json")
        runCatching { startActivityForResult(intent, if (save) SAVE else if (action == "skill") SKILL else OPEN) }
            .onFailure { answer(id, 400, """{"detail":"This phone has no app for choosing files."}""") }
    }

    @Deprecated("Enough for one file, without another library")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request == VOICE) {
            // Nothing heard, or you closed it: no words, and no fuss.
            val words = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            return answer(heard, 200, JSONObject().put("text", words).toString())
        }
        val file = data?.data
        val id = asked
        if (result != RESULT_OK || file == null) return answer(id, 200, """{"cancelled":true}""")
        calls.execute {
            try {
                if (request == PHOTO) {
                    answer(id, 200, JSONObject().put("name", keepPhoto(file)).toString())
                } else if (request == SAVE) {
                    val copy = app.phone.saveCopy().toByteArray()
                    contentResolver.openOutputStream(file, "wt")!!.use { it.write(copy) }
                    answer(id, 200, "{}")
                } else {
                    val text = contentResolver.openInputStream(file)!!.use { it.readUpTo(MAX_COPY) }
                    val done = if (request == SKILL) app.phone.addSkill(text) else app.phone.bringBack(text)
                    answer(id, done.status, done.body.toString())
                    app.wake()
                }
            } catch (error: Exception) {
                answer(id, 400, """{"detail":"That file couldn't be ${if (request == SAVE) "saved" else "read"}."}""")
            } catch (error: OutOfMemoryError) {
                answer(id, 400, """{"detail":"That picture is too big for this phone."}""")
            }
        }
    }

    /** Keeps a small copy, which is all a model needs and costs less to send. */
    private fun keepPhoto(from: Uri): String {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, from)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MOST_SIDE) {
                decoder.setTargetSize(maxOf(1, info.size.width * MOST_SIDE / longest), maxOf(1, info.size.height * MOST_SIDE / longest))
            }
            // A copy that can be compressed, not one that lives on the graphics chip.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val name = "${UUID.randomUUID()}.jpg"
        app.photos.mkdirs()
        app.photos.resolve(name).outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        picture.recycle()
        return name
    }

    private fun InputStream.readUpTo(limit: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) return out.toString("UTF-8")
            out.write(buffer, 0, count)
            if (out.size() > limit) throw IOException("too big")
        }
    }

    /* ---------- files that jobs made ---------- */

    private fun showFile(job: String, number: Int, how: String) {
        val (_, name) = runCatching { app.phone.jobs.file(job, number) }.getOrNull()
            ?: return Toast.makeText(this, "Sally doesn't have that file any more.", Toast.LENGTH_LONG).show()
        // An app file can install things, so Sally leaves it where you can judge it yourself.
        if (name.endsWith(".apk", ignoreCase = true)) {
            return Toast.makeText(this, "Sally doesn't open app files. Look in your Downloads.", Toast.LENGTH_LONG).show()
        }
        val uri = JobFiles.address(job, number)
        val type = JobFiles.type(name)
        val intent = if (how == "share") {
            Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        } else {
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser passes the permission on only for what's in the clip.
        intent.clipData = ClipData.newRawUri(name, uri)
        runCatching { startActivity(if (how == "share") Intent.createChooser(intent, null) else intent) }
            .onFailure { Toast.makeText(this, "No app on this phone opens this kind of file.", Toast.LENGTH_LONG).show() }
    }

    private fun answer(id: Int, status: Int, text: String) =
        run("window.sallyAnswer($id, $status, ${JSONObject.quote(text)})")

    /** Sends the job list to the page. Many changes in a row go as one. */
    fun showTasks() {
        if (!showing.compareAndSet(false, true)) return
        frame.postDelayed({
            showing.set(false)
            if (!isDestroyed && !calls.isShutdown) calls.execute {
                val tasks = app.phone.handle("GET", "/tasks", null).body.put("type", "tasks").toString()
                // Drawing the same list again would only cost time.
                if (tasks == shown) return@execute
                shown = tasks
                run("window.sallyTasks?.(${JSONObject.quote(tasks)})")
            }
        }, 80)
    }

    private fun run(script: String) = runOnUiThread { if (!isDestroyed) web.evaluateJavascript(script, null) }

    /** Asked once, when the first job starts, because only then does it make sense. */
    fun askForNotices(again: Boolean = false) {
        if (Build.VERSION.SDK_INT < 33 || !visible) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val kept = getPreferences(MODE_PRIVATE)
        if (!again && kept.getBoolean("asked", false)) return
        kept.edit().putBoolean("asked", true).apply()
        runOnUiThread { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
    }

    private fun makeRoomForBars() {
        if (Build.VERSION.SDK_INT < 30) return // There Android makes the room itself.
        window.setDecorFitsSystemWindows(false)
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun paint(colour: Int, dark: Boolean) {
        frame.setBackgroundColor(colour)
        if (Build.VERSION.SDK_INT >= 30) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else both, both)
        } else {
            window.statusBarColor = colour
            window.navigationBarColor = colour
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (dark) 0
            else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** What the page can ask of the app. Only the files inside the app can reach it. */
    private inner class Bridge {
        @JavascriptInterface
        fun ask(id: Int, method: String, path: String, body: String) {
            if (calls.isShutdown) return
            calls.execute {
                val (status, text) = try {
                    val answer = app.phone.handle(method, path, body)
                    answer.status to answer.body.toString()
                } catch (error: Exception) {
                    500 to """{"detail":"Something went wrong in the app."}"""
                }
                answer(id, status, text)
                if (method != "GET") app.wake()
            }
        }

        /** One message to Sally. Each piece of her answer goes to the page as it comes. */
        @JavascriptInterface
        fun talk(id: Int, body: String) {
            val stop = AtomicBoolean()
            talks[id] = stop
            // The answer carries on if you leave Sally or the screen turns off.
            app.hold(Work.ANSWER)
            // Its own thread: an answer can take a while, and the rest goes on.
            Thread({
                // Words often come faster than the screen can draw, so a few go together.
                val words = StringBuilder()
                var sent = 0L
                fun show(event: JSONObject) = run("window.sallyEvent($id, ${JSONObject.quote(event.toString())})")
                fun flush() {
                    if (words.isEmpty()) return
                    show(JSONObject().put("type", "token").put("text", words.toString()))
                    words.clear()
                    sent = System.nanoTime()
                }
                val problem = try {
                    app.phone.talk(body, stop::get) { event ->
                        if (event.optString("type") == "token") {
                            words.append(event.getString("text"))
                            if (System.nanoTime() - sent > 60_000_000) flush()
                        } else {
                            flush()
                            show(event)
                        }
                    }.also { flush() }
                } catch (error: Exception) {
                    Phone.Answer(500, JSONObject().put("detail", "Something went wrong in the app."))
                }
                talks.remove(id)
                answer(id, problem?.status ?: 200, problem?.body?.toString() ?: "{}")
                app.wake()
                app.releaseSoon(Work.ANSWER)
            }, "talk").start()
        }

        @JavascriptInterface
        fun stop(id: Int) {
            talks[id]?.set(true)
        }

        /** A web address that you've seen in full and said yes to. */
        @JavascriptInterface
        fun open(address: String) {
            val url = Uri.parse(address)
            val action = when (url.scheme) {
                "https", "http" -> Intent.ACTION_VIEW
                "mailto" -> Intent.ACTION_SENDTO
                else -> return
            }
            runOnUiThread { runCatching { startActivity(Intent(action, url)) } }
        }

        /** Voice typing. The words come back as the answer to [id]. */
        @JavascriptInterface
        fun listen(id: Int) = runOnUiThread { listenFor(id) }

        @JavascriptInterface
        fun speak(text: String) = runOnUiThread { readOut(text.take(40_000)) }

        @JavascriptInterface
        fun hush() = runOnUiThread { hushNow() }

        /** A voice chat keeps the screen on, so it isn't cut off half way. */
        @JavascriptInterface
        fun awake(on: Boolean) = runOnUiThread {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        /** What opened Sally, handed over once. */
        @JavascriptInterface
        fun taken(): String = brought.orEmpty().also { brought = null }

        /** "save", "open" or "skill": you choose the file, in Android's own file screen. */
        @JavascriptInterface
        fun file(id: Int, action: String) = runOnUiThread { pickFile(id, action) }

        @JavascriptInterface
        fun look(colour: String, dark: Boolean) {
            val parsed = runCatching { Color.parseColor(colour) }.getOrNull() ?: return
            runOnUiThread { paint(parsed, dark) }
        }

        @JavascriptInterface
        fun share(text: String) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            runOnUiThread { startActivity(Intent.createChooser(send, null)) }
        }

        @JavascriptInterface
        fun copy(text: String) {
            val clip = ClipData(ClipDescription("Sally", arrayOf("text/plain")), ClipData.Item(text))
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }

        /** A light touch back, as strong as Android's own settings allow. */
        @JavascriptInterface
        fun buzz() = runOnUiThread { web.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }

        /** Opens or shares one of a job's files in another app. */
        @JavascriptInterface
        fun show(job: String, number: Int, how: String) = runOnUiThread { showFile(job, number, how) }

        /** The page asks to be allowed to notify you, when you switch notices on. */
        @JavascriptInterface
        fun notices() = askForNotices(again = true)

        @JavascriptInterface
        fun openMika(): Boolean {
            val mika = packageManager.getLaunchIntentForPackage("com.wangzan101.mika") ?: return false
            runOnUiThread { startActivity(mika) }
            return true
        }
    }

    private inner class Pages : WebViewClient() {
        /** Every request is answered from the app's files, or refused. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            val path = url.path.orEmpty().trimStart('/')
            if ("${url.scheme}://${url.host}" == HOME && path.startsWith("media/")) return media(path)
            if ("${url.scheme}://${url.host}" == HOME && path.startsWith("attach/")) return photo(path.substringAfter('/'))
            val file = if ("${url.scheme}://${url.host}" == HOME && ".." !in path) {
                runCatching { assets.open("web/$path") }.getOrNull()
            } else {
                null
            } ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, ByteArrayInputStream(ByteArray(0)))
            val kind = when (path.substringAfterLast('.')) {
                "html" -> "text/html"
                "js" -> "text/javascript"
                "css" -> "text/css"
                "woff2" -> "font/woff2"
                "svg" -> "image/svg+xml"
                else -> "application/octet-stream"
            }
            return WebResourceResponse(kind, "utf-8", file)
        }

        /**
         * A picture, video or sound that a job made. Nothing else is handed to the
         * page, so a file can never run in it. Android's WebView cuts out the part
         * a player asks for by itself.
         */
        private fun media(path: String): WebResourceResponse {
            val parts = path.split('/')
            val found = parts.getOrNull(2)?.toIntOrNull()?.let { app.phone.jobs.runCatching { file(parts[1], it) }.getOrNull() }
            val type = found?.let { (_, name) -> Media.type(name).takeIf { Media.kind(name) != "file" } }
            return if (found != null && type != null) {
                WebResourceResponse(type, null, found.first.inputStream())
            } else {
                WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, ByteArrayInputStream(ByteArray(0)))
            }
        }

        /** A photo you sent, by the name Sally gave it. */
        private fun photo(name: String): WebResourceResponse {
            val file = app.photos.resolve(name)
            return if (Phone.PHOTO.matches(name) && file.isFile) WebResourceResponse("image/jpeg", null, file.inputStream())
            else WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, ByteArrayInputStream(ByteArray(0)))
        }

        /** A link leaves Sally and opens in the browser. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url: Uri = request.url
            if (request.hasGesture() && url.scheme in setOf("http", "https") && "${url.scheme}://${url.host}" != HOME) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
            }
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            frame.removeView(view)
            view.destroy()
            open()
            return true
        }
    }

    private companion object {
        const val HOME = "https://sally.invalid"
        const val SAVE = 2
        const val OPEN = 3
        const val SKILL = 8
        const val VOICE = 9
        const val PHOTO = 10
        const val MOST_SIDE = 1280
        const val LAST = "end"
        const val MAX_SHARED = 6_000
        const val MAX_COPY = 50_000_000
    }
}
