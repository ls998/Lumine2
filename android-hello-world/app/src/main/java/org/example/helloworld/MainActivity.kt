package org.example.helloworld

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.InputDevice
import android.view.inputmethod.EditorInfo
import android.view.PixelCopy
import android.webkit.WebChromeClient
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var address: EditText
    private lateinit var status: TextView
    private lateinit var apiInfo: TextView
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("webview-capture").apply { start() }
    private val captureHandler by lazy { Handler(captureThread.looper) }
    private val appLog = AppLog()
    private val scriptRunning = AtomicBoolean(false)
    private var sidebandServer: SidebandServer? = null
    private var sidebandToken: String? = null
    // Kept as a constant to make it clear that scripts receive only this small API.
    private val pythonBridge by lazy { BrowserApi() }
    private val pagePrefs by lazy { getSharedPreferences("browser", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        CookieManager.getInstance().setAcceptCookie(true)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        pagePrefs.edit().putString(LAST_URL_KEY, url).apply()
                        address.setText(url)
                    }
                }
            }
            webChromeClient = WebChromeClient()
        }
        address = EditText(this).apply {
            hint = "https://example.com"
            setSingleLine(true)
            setText("https://example.com")
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                    navigateFromAddress(); true
                } else false
            }
        }
        status = TextView(this).apply { text = "Ready"; setPadding(12, 6, 12, 6) }
        apiInfo = TextView(this).apply {
            text = "LAN control API stopped"
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(8, 4, 8, 4)
        }

        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(address, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(Button(this@MainActivity).apply {
                text = "Go"
                setOnClickListener { navigateFromAddress() }
            })
        }
        val scriptRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "Run Python"
                setOnClickListener { chooseScript() }
            })
            addView(status, LinearLayout.LayoutParams(0, dp(48), 1f).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        val apiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "Start LAN API"
                setOnClickListener { toggleSideband(this) }
            })
            addView(apiInfo, LinearLayout.LayoutParams(0, -2, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(addressRow)
            addView(scriptRow)
            addView(apiRow)
            addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        appLog.add("App started")
        webView.loadUrl(pagePrefs.getString(LAST_URL_KEY, "https://example.com") ?: "https://example.com")
    }

    private fun navigateFromAddress() {
        var url = address.text.toString().trim()
        if (url.isBlank()) return
        if (!url.contains("://")) url = "https://$url"
        address.setText(url)
        webView.loadUrl(url)
    }

    private fun chooseScript() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/x-python"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/x-python", "text/plain", "application/octet-stream"))
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, PICK_SCRIPT)
    }

    @Deprecated("Use document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_SCRIPT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            try {
                val code = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Could not read selected Python file")
                startPython(code, uri.lastPathSegment ?: "selected.py")
            } catch (t: Throwable) {
                appLog.add("Script load failed: ${t.message ?: t.javaClass.simpleName}")
                mainHandler.post { status.text = "Script error: ${t.message ?: t.javaClass.simpleName}" }
            }
        }.start()
        status.text = "Loading script…"
    }

    private fun startPython(source: String, label: String): Boolean {
        if (!scriptRunning.compareAndSet(false, true)) return false
        appLog.add("Running Python script: $label")
        mainHandler.post { status.text = "Running script…" }
        Thread {
            try {
                Python.getInstance().getModule("runner").callAttr("run_script", source, pythonBridge)
                appLog.add("Script finished: $label")
                mainHandler.post { status.text = "Script finished" }
            } catch (t: Throwable) {
                val message = t.message ?: t.javaClass.simpleName
                appLog.add("Script error ($label): $message")
                mainHandler.post { status.text = "Script error: $message" }
            } finally {
                scriptRunning.set(false)
            }
        }.start()
        return true
    }

    private fun toggleSideband(button: Button) {
        if (sidebandServer != null) {
            sidebandServer?.close()
            sidebandServer = null
            sidebandToken = null
            apiInfo.text = "LAN control API stopped"
            button.text = "Start LAN API"
            appLog.add("LAN control API stopped")
            return
        }
        try {
            val token = randomToken()
            val server = SidebandServer(token, sidebandActions)
            val port = server.start()
            sidebandServer = server
            sidebandToken = token
            val addresses = ipv4Addresses().ifEmpty { listOf("<device-ip>") }
            apiInfo.text = addresses.joinToString("\n") { "http://$it:$port  Bearer $token" }
            button.text = "Stop LAN API"
            appLog.add("LAN control API listening on port $port")
        } catch (t: Throwable) {
            appLog.add("LAN API failed to start: ${t.message ?: t.javaClass.simpleName}")
            apiInfo.text = "Could not start: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun ipv4Addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            .map { it.hostAddress }
            .distinct()
    } catch (_: Exception) { emptyList() }

    private val sidebandActions = object : SidebandServer.Actions {
        override fun status() = JSONObject()
            .put("url", pythonBridge.currentUrl())
            .put("script_running", scriptRunning.get())
            .put("api_port", sidebandServer?.port ?: JSONObject.NULL)

        override fun logs(after: Long) = appLog.after(after)
        override fun screenshot() = pythonBridge.screenshotPng()
        override fun scripts(): JSONObject {
            val dir = File(filesDir, "scripts")
            val names = dir.listFiles()?.filter { it.isFile && it.extension == "py" }?.map { it.name } ?: emptyList()
            return JSONObject().put("scripts", org.json.JSONArray(names))
        }
        override fun uploadScript(name: String, source: String) {
            require(name.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,79}\\.py")) && !name.contains("..")) {
                "Script name must be a simple .py filename"
            }
            val dir = File(filesDir, "scripts").apply { mkdirs() }
            File(dir, name).writeText(source)
            appLog.add("Uploaded Python script: $name (${source.length} characters)")
        }
        override fun runScript(name: String): Boolean {
            val source = File(File(filesDir, "scripts"), name).takeIf { it.isFile }?.readText()
                ?: throw IllegalArgumentException("No uploaded script named $name")
            return startPython(source, name)
        }
        override fun navigate(url: String) { appLog.add("Navigate: $url"); pythonBridge.navigate(url) }
        override fun click(x: Int, y: Int) { appLog.add("Click: $x,$y"); pythonBridge.click(x, y) }
        override fun typeText(text: String) { appLog.add("Typed text (${text.length} characters)"); pythonBridge.typeText(text) }
        override fun pressKey(key: String) { appLog.add("Key: $key"); pythonBridge.pressKey(key) }
        override fun moveMouse(dx: Int, dy: Int) = pythonBridge.moveMouse(dx, dy)
        override fun mouseButton(button: String, down: Boolean) {
            if (down) pythonBridge.mouseButtonDown(button) else pythonBridge.mouseButtonUp(button)
        }
        override fun scroll(delta: Int) = pythonBridge.scroll(delta)
        override fun key(key: String, down: Boolean) {
            if (down) pythonBridge.keyDown(key) else pythonBridge.keyUp(key)
        }
    }

    inner class BrowserApi {
        private var pointerX = 0f
        private var pointerY = 0f
        private var pointerInitialized = false
        private var touchDownTime = 0L
        private val heldButtons = mutableSetOf<String>()
        private val heldKeys = mutableSetOf<Int>()

        fun currentUrl(): String = onMain { webView.url ?: "" }

        fun log(message: String) {
            appLog.add("Python: $message")
        }

        fun navigate(url: String) = onMain {
            val normalized = if (url.contains("://")) url else "https://$url"
            address.setText(normalized)
            webView.loadUrl(normalized)
        }

        /** Tap the WebView at local view-pixel coordinates. This enters through Android touch dispatch. */
        fun click(x: Int, y: Int) = onMain {
            require(x >= 0 && y >= 0 && x < webView.width && y < webView.height) {
                "Click coordinates must be within the WebView (${webView.width}x${webView.height})"
            }
            val downTime = android.os.SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0).apply {
                source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            val up = MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0).apply {
                source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                webView.dispatchTouchEvent(down)
                webView.dispatchTouchEvent(up)
            } finally {
                down.recycle()
                up.recycle()
            }
        }

        /** Move the mouse pointer by relative WebView pixel deltas. */
        fun moveMouse(dx: Int, dy: Int) = onMain {
            initializePointer()
            pointerX = (pointerX + dx).coerceIn(0f, (webView.width - 1).coerceAtLeast(0).toFloat())
            pointerY = (pointerY + dy).coerceIn(0f, (webView.height - 1).coerceAtLeast(0).toFloat())
            if ("LMB" in heldButtons) dispatchTouch(MotionEvent.ACTION_MOVE)
            else dispatchMouse(MotionEvent.ACTION_MOVE)
        }

        fun mouseButtonDown(button: String) = onMain {
            initializePointer()
            val name = button.uppercase()
            require(name in setOf("LMB", "RMB", "MMB")) { "Mouse button must be LMB, RMB, or MMB" }
            if (heldButtons.add(name)) {
                if (name == "LMB") dispatchTouch(MotionEvent.ACTION_DOWN)
                else dispatchMouse(MotionEvent.ACTION_DOWN)
            }
        }

        fun mouseButtonUp(button: String) = onMain {
            initializePointer()
            val name = button.uppercase()
            require(name in setOf("LMB", "RMB", "MMB")) { "Mouse button must be LMB, RMB, or MMB" }
            heldButtons.remove(name)
            if (name == "LMB") dispatchTouch(MotionEvent.ACTION_UP)
            else dispatchMouse(MotionEvent.ACTION_UP)
        }

        fun scroll(delta: Int) = onMain {
            if (delta == 0) return@onMain
            initializePointer()
            val now = android.os.SystemClock.uptimeMillis()
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = pointerX
                y = pointerY
                pressure = 1f
                size = 1f
                setAxisValue(MotionEvent.AXIS_VSCROLL, delta / 120f)
            }
            val event = MotionEvent.obtain(
                now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(properties), arrayOf(coordinates), 0, 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
            )
            try { webView.dispatchGenericMotionEvent(event) } finally { event.recycle() }
        }

        fun keyDown(key: String) = dispatchKey(key, true)
        fun keyUp(key: String) = dispatchKey(key, false)

        /** Sleep between action frames; milliseconds are clamped to prevent accidental long hangs. */
        fun pause(ms: Int) { Thread.sleep(ms.coerceIn(0, 10_000).toLong()) }

        fun releaseAll() = onMain {
            heldButtons.toList().forEach { mouseButtonUp(it) }
            heldKeys.toList().forEach { code -> dispatchKeyCode(code, false) }
        }

        private fun dispatchMouse(action: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            val resolvedAction = if (action == MotionEvent.ACTION_MOVE && heldButtons.isEmpty()) {
                MotionEvent.ACTION_HOVER_MOVE
            } else action
            val buttonState = heldButtons.fold(0) { state, button -> state or when (button) {
                "LMB" -> MotionEvent.BUTTON_PRIMARY
                "RMB" -> MotionEvent.BUTTON_SECONDARY
                else -> MotionEvent.BUTTON_TERTIARY
            } }
            val properties = MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = pointerX
                y = pointerY
                pressure = 1f
                size = 1f
            }
            val event = MotionEvent.obtain(
                now, now, resolvedAction, 1, arrayOf(properties), arrayOf(coordinates), 0, buttonState,
                1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
            )
            try {
                webView.dispatchGenericMotionEvent(event)
                webView.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }

        private fun dispatchTouch(action: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) touchDownTime = now
            val downTime = if (touchDownTime == 0L) now else touchDownTime
            val event = MotionEvent.obtain(downTime, now, action, pointerX, pointerY, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { webView.dispatchTouchEvent(event) } finally { event.recycle() }
            if (action == MotionEvent.ACTION_UP) touchDownTime = 0L
        }

        private fun initializePointer() {
            if (!pointerInitialized && webView.width > 0 && webView.height > 0) {
                pointerX = webView.width / 2f
                pointerY = webView.height / 2f
                pointerInitialized = true
            }
        }

        private fun dispatchKey(key: String, down: Boolean) = onMain {
            val code = keyCode(key)
            if (down) heldKeys.add(code) else heldKeys.remove(code)
            dispatchKeyCode(code, down)
        }

        private fun dispatchKeyCode(code: Int, down: Boolean) {
            webView.dispatchKeyEvent(KeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code))
        }

        private fun keyCode(key: String): Int {
            val named = mapOf("a" to KeyEvent.KEYCODE_A, "d" to KeyEvent.KEYCODE_D, "w" to KeyEvent.KEYCODE_W,
                "s" to KeyEvent.KEYCODE_S, "space" to KeyEvent.KEYCODE_SPACE, "enter" to KeyEvent.KEYCODE_ENTER,
                "esc" to KeyEvent.KEYCODE_ESCAPE, "escape" to KeyEvent.KEYCODE_ESCAPE, "tab" to KeyEvent.KEYCODE_TAB,
                "left" to KeyEvent.KEYCODE_DPAD_LEFT, "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
                "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN,
                "shift" to KeyEvent.KEYCODE_SHIFT_LEFT, "ctrl" to KeyEvent.KEYCODE_CTRL_LEFT,
                "alt" to KeyEvent.KEYCODE_ALT_LEFT, "backspace" to KeyEvent.KEYCODE_DEL,
                "altright" to KeyEvent.KEYCODE_ALT_RIGHT, "ctrlright" to KeyEvent.KEYCODE_CTRL_RIGHT,
                "shiftright" to KeyEvent.KEYCODE_SHIFT_RIGHT, "capslock" to KeyEvent.KEYCODE_CAPS_LOCK,
                "delete" to KeyEvent.KEYCODE_FORWARD_DEL, "home" to KeyEvent.KEYCODE_MOVE_HOME,
                "end" to KeyEvent.KEYCODE_MOVE_END, "pageup" to KeyEvent.KEYCODE_PAGE_UP,
                "pagedown" to KeyEvent.KEYCODE_PAGE_DOWN,
                "insert" to KeyEvent.KEYCODE_INSERT, "printscreen" to KeyEvent.KEYCODE_SYSRQ,
                "f1" to KeyEvent.KEYCODE_F1, "f2" to KeyEvent.KEYCODE_F2, "f3" to KeyEvent.KEYCODE_F3,
                "f4" to KeyEvent.KEYCODE_F4, "f5" to KeyEvent.KEYCODE_F5, "f6" to KeyEvent.KEYCODE_F6,
                "f7" to KeyEvent.KEYCODE_F7, "f8" to KeyEvent.KEYCODE_F8, "f9" to KeyEvent.KEYCODE_F9,
                "f10" to KeyEvent.KEYCODE_F10, "f11" to KeyEvent.KEYCODE_F11, "f12" to KeyEvent.KEYCODE_F12)
            named[key.lowercase()]?.let { return it }
            val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(key.lowercase().toCharArray())
            return events?.firstOrNull()?.keyCode ?: error("Unsupported key: $key")
        }

        /** Insert text through WebView's native IME connection, without evaluating page JavaScript. */
        fun typeText(text: String) {
            val insertedNatively = onMain {
                // Keep the DOM input focused after a WebView touch tap. Calling requestFocus
                // unconditionally steals focus from the page's active input on some Android builds.
                if (!webView.hasFocus()) webView.requestFocus()
                val input = webView.onCreateInputConnection(EditorInfo()) ?: return@onMain false
                input.beginBatchEdit()
                try { input.commitText(text, 1) } finally { input.endBatchEdit() }
            }
            if (insertedNatively) return
            // Some WebView builds don't expose an InputConnection to the host view even
            // after a DOM input has focus. Keep typing usable with the page's active field.
            val value = JSONObject.quote(text)
            val inserted = evalJavascript("""
                (() => {
                  const el = document.activeElement;
                  if (!el) return false;
                  if (el.isContentEditable) return document.execCommand('insertText', false, $value);
                  if (!(el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement)) return false;
                  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                  const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                  if (setter) setter.call(el, el.value + $value); else el.value += $value;
                  el.dispatchEvent(new InputEvent('input', {bubbles:true, data:$value, inputType:'insertText'}));
                  return true;
                })()
            """.trimIndent())
            check(inserted == "true") { "Tap an editable field before typing" }
        }

        /** Send a named Android key, or a single printable character, to the focused WebView. */
        fun pressKey(key: String) = onMain {
            val namedKeys = mapOf(
                "Enter" to KeyEvent.KEYCODE_ENTER,
                "Tab" to KeyEvent.KEYCODE_TAB,
                "Escape" to KeyEvent.KEYCODE_ESCAPE,
                "Backspace" to KeyEvent.KEYCODE_DEL,
                "Delete" to KeyEvent.KEYCODE_FORWARD_DEL,
                "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
                "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
                "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP,
                "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN,
                "Home" to KeyEvent.KEYCODE_MOVE_HOME,
                "End" to KeyEvent.KEYCODE_MOVE_END,
                "PageUp" to KeyEvent.KEYCODE_PAGE_UP,
                "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN,
            )
            val events = namedKeys[key]?.let { keyCode ->
                arrayOf(
                    KeyEvent(KeyEvent.ACTION_DOWN, keyCode),
                    KeyEvent(KeyEvent.ACTION_UP, keyCode),
                )
            } ?: run {
                require(key.length == 1) { "Use a named key or a single printable character" }
                KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(key.toCharArray())
                    ?: error("Android has no key event mapping for '$key'")
            }
            for (event in events) webView.dispatchKeyEvent(event)
        }

        /** Returns a PNG of the visible WebView as a byte array. Capture runs on the UI thread. */
        fun screenshotPng(): ByteArray {
            val latch = CountDownLatch(1)
            val error = AtomicReference<Int?>(null)
            val bitmap = onMain {
                check(webView.width > 0 && webView.height > 0) { "WebView is not laid out" }
                val output = Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
                val location = IntArray(2)
                webView.getLocationInWindow(location)
                val rect = Rect(location[0], location[1], location[0] + webView.width, location[1] + webView.height)
                PixelCopy.request(window, rect, output, { result -> error.set(result); latch.countDown() }, captureHandler)
                output
            }
            check(latch.await(5, TimeUnit.SECONDS)) { bitmap.recycle(); "Screenshot timed out" }
            check(error.get() == PixelCopy.SUCCESS) { bitmap.recycle(); "PixelCopy failed: ${error.get()}" }
            return ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); bitmap.recycle(); out.toByteArray() }
        }

        private fun <T> onMain(block: () -> T): T {
            if (Looper.myLooper() == Looper.getMainLooper()) return block()
            val latch = CountDownLatch(1)
            val value = AtomicReference<T>()
            val error = AtomicReference<Throwable>()
            mainHandler.post {
                try { value.set(block()) } catch (t: Throwable) { error.set(t) } finally { latch.countDown() }
            }
            check(latch.await(10, TimeUnit.SECONDS)) { "Timed out waiting for UI thread" }
            error.get()?.let { throw it }
            return value.get()
        }

        private fun evalJavascript(js: String): String {
            val latch = CountDownLatch(1)
            val result = AtomicReference<String>("null")
            onMain {
                webView.evaluateJavascript(js) { value -> result.set(value ?: "null"); latch.countDown() }
            }
            check(latch.await(5, TimeUnit.SECONDS)) { "JavaScript timed out" }
            return result.get()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onPause() {
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        sidebandServer?.close()
        sidebandServer = null
        captureThread.quitSafely()
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val PICK_SCRIPT = 1001
        private const val LAST_URL_KEY = "last_url"
    }
}
