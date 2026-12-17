# Web Python for Android

Web Python is an Android browser built around a `WebView`. You can browse from the app, run a local Python file that controls the page, or control the app over your local network with its optional HTTP API.

## Requirements

- Android 8.0 (API 26) or later.
- For building: JDK 17 and Android SDK with API 36 / Build Tools 36.0.0.

## Build and install

From this directory, build a debug APK:

```sh
./gradlew assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it with Android Studio, `adb install -r app/build/outputs/apk/debug/app-debug.apk`, or copy it to the device and open it there.

## Browse the web

1. Open the app. It starts at `https://example.com`.
2. Enter a URL in the address field. If you omit `https://`, the app adds it.
3. Tap **Go** or press the keyboard's Go action to load the page.

WebView cookies are enabled and stored by Android's persistent `CookieManager`; the app flushes the cookie store when it pauses. JavaScript and DOM storage are enabled for site compatibility.

## Run a Python file

Tap **Run Python**, choose a `.py` file in Android's document picker, and the app executes it in its embedded Python 3.13 runtime. Scripts receive a single object named `browser`:

```python
browser.navigate("https://example.com")
browser.click(120, 240)
browser.typeText("hello")
browser.pressKey("Enter")

png_bytes = browser.screenshotPng()
with open("/data/data/org.example.helloworld/files/page.png", "wb") as image:
    image.write(png_bytes)
```

API reference:

| Method | Description |
| --- | --- |
| `browser.navigate(url)` | Load a URL. Adds `https://` when the URL has no scheme. |
| `browser.click(x, y)` | Tap at local WebView pixel coordinates. Coordinates start at the WebView's top-left and match screenshot pixels. |
| `browser.typeText(text)` | Enter text into the focused editable field through WebView's Android input connection. Tap a field first. |
| `browser.pressKey(key)` | Send a named key or one printable character. Supported names: `Enter`, `Tab`, `Escape`, `Backspace`, `Delete`, `ArrowLeft`, `ArrowRight`, `ArrowUp`, `ArrowDown`, `Home`, `End`, `PageUp`, `PageDown`. |
| `browser.moveMouse(dx, dy)` | Move the mouse pointer by relative WebView pixel deltas. |
| `browser.mouseButtonDown(button)` / `browser.mouseButtonUp(button)` | Hold or release `LMB`, `RMB`, or `MMB`. |
| `browser.keyDown(key)` / `browser.keyUp(key)` | Hold or release a named key. |
| `browser.scroll(delta)` | Send a wheel delta (`120` is one standard wheel notch). |
| `browser.wait(milliseconds)` | Wait between action frames (clamped to 10 seconds). |
| `browser.screenshotPng()` | Return PNG bytes for the currently visible WebView. |
| `browser.currentUrl()` | Return the current page URL. |
| `browser.log(message)` | Add a message to the app's in-memory log. Python `print()` and errors are also logged. |

The input methods use Android WebView touch and key events. Text entry uses the WebView input connection when available, with a focused-field fallback for WebView builds which don't expose one. Calls are synchronous to the script and UI work is performed on Android's UI thread. Scripts run in the app process with access to the app's files and runtime, so only run Python files you trust. A script runs at a time.

The browser restores the last successfully loaded HTTP(S) URL after the app restarts. Cookies continue to use Android's persistent WebView cookie store.

## Run the Lumine client

Select `app/src/main/python/lumine_client.py` with **Run Python**. It uses only the Python standard library, captures WebView PNG screenshots, calls the OpenAI-compatible Lumine `/v1/chat/completions` API, and maps the existing six-slice action protocol to browser events. Set `API_URL`, `INSTRUCTION`, and optionally `API_KEY` near the top of the script for your model server. The default URL `http://10.0.2.2:8000/v1/chat/completions` is for an Android emulator talking to a server on its host; for a physical device use an address reachable on the same network. `MAX_STEPS` bounds a run.

## Optional LAN control API

The API is off by default. Tap **Start LAN API** in the app to listen on port `8765`. The app displays one or more device IP addresses and a randomly generated bearer token. Use an address reachable from your computer on the same network and send the token in the `Authorization` header on every request. Tap **Stop LAN API** when finished; the server also stops when the app process exits.

The server uses plain HTTP, not TLS. Anyone who has the token can control the browser, upload Python files, and execute them in the app. Keep the token private and use the API only on a trusted network.

### Endpoints

All endpoints require `Authorization: Bearer <token>`.

| Method and path | Purpose |
| --- | --- |
| `GET /v1/status` | Get the current URL, script-running state, and API port. |
| `GET /v1/logs?after=<id>` | Read log entries with IDs greater than `id`. Omit `after` or use `0` to read available entries. The response includes `latest` for polling. |
| `GET /v1/screenshot.png` | Capture the visible WebView and return a PNG image. |
| `GET /v1/scripts` | List uploaded Python files. |
| `PUT /v1/scripts/<name>.py` | Upload a Python file as the raw request body (up to 1 MiB). Names must be simple `.py` filenames. |
| `POST /v1/scripts/<name>.py/run` | Start an uploaded script. Returns `202` if started or `409` if another script is already running. |
| `POST /v1/navigate` | Navigate using JSON `{"url":"https://example.com"}`. |
| `POST /v1/click` | Tap using JSON `{"x":120,"y":240}` in WebView pixel coordinates. |
| `POST /v1/type` | Type into the focused field using JSON `{"text":"hello"}`. |
| `POST /v1/key` | Send a supported key using JSON `{"key":"Enter"}`. |
| `POST /v1/mouse/move` | Relative pointer movement: `{"dx":12,"dy":-4}`. |
| `POST /v1/mouse/button` | Hold/release button: `{"button":"LMB","down":true}`. |
| `POST /v1/mouse/scroll` | Wheel delta: `{"delta":120}`. |
| `POST /v1/key/state` | Hold/release key: `{"key":"w","down":true}`. |

Example commands (replace `PHONE-IP` and `TOKEN` with the values shown in the app):

```sh
export API='http://PHONE-IP:8765'
export TOKEN='paste-token-here'

curl -H "Authorization: Bearer $TOKEN" "$API/v1/status"
curl -H "Authorization: Bearer $TOKEN" "$API/v1/logs?after=0"
curl -H "Authorization: Bearer $TOKEN" -o page.png "$API/v1/screenshot.png"

curl -X POST -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  --data '{"url":"https://example.com"}' "$API/v1/navigate"

curl -X PUT -H "Authorization: Bearer $TOKEN" \
  --data-binary @script.py "$API/v1/scripts/script.py"
curl -X POST -H "Authorization: Bearer $TOKEN" "$API/v1/scripts/script.py/run"
```

Logs are kept in memory, limited to the most recent 500 entries, and are cleared when the app process exits. Each entry's message is limited to 4,000 characters. Uploaded scripts are stored in the app's private files and remain available until app data is cleared or the app is uninstalled.
