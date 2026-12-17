"""Lumine WebView client. Select this file with Run Python to start controlling the page."""

import base64
import json
import os
import urllib.request


API_URL = os.environ.get("MODEL_API_URL", "http://10.0.2.2:8000/v1/chat/completions")
API_KEY = os.environ.get("MODEL_API_KEY", "")
INSTRUCTION = os.environ.get("LUMINE_INSTRUCTION", "Browse the current page and complete the requested task.")
OBS_SECONDS = 0.2
FRAME_MS = 33
MAX_STEPS = int(os.environ.get("LUMINE_MAX_STEPS", "1000"))

START, SEP, END = "<|action_start|>", "<|action_sep|>", "<|action_end|>"
KEYS = {
    "LB": "LMB", "RB": "RMB", "MB": "MMB", "LMB": "LMB", "RMB": "RMB", "MMB": "MMB", "SPACE": "space",
    "ZERO": "0", "ONE": "1", "TWO": "2", "THREE": "3", "FOUR": "4", "FIVE": "5",
    "SIX": "6", "SEVEN": "7", "EIGHT": "8", "NINE": "9", "CAPS": "capslock",
    "ESC": "esc", "ESCAPE": "esc", "ENTER": "enter", "TAB": "tab",
    "BACKSPACE": "backspace", "LEFT": "left", "RIGHT": "right",
    "UP": "up", "DOWN": "down", "SHIFT": "shift", "CTRL": "ctrl", "ALT": "alt",
}


def request(url, payload=None, timeout=90):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if API_KEY:
        headers["Authorization"] = "Bearer " + API_KEY
    req = urllib.request.Request(url, data=data, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def endpoint_for(suffix):
    return API_URL.split("/chat/completions", 1)[0].rstrip("/") + suffix


def parse_reply(raw):
    if raw.count(START) != 1 or raw.count(END) != 1:
        raise ValueError("Expected one complete Lumine action block")
    _, _, rest = raw.partition(START)
    body, _, trailing = rest.partition(END)
    if trailing.strip():
        raise ValueError("Unexpected text after action block")
    parts = body.split(SEP)
    if not 2 <= len(parts) <= 7:
        raise ValueError("Expected 1 to 6 keyboard slices")
    nums = parts[0].split()
    if len(nums) != 3:
        raise ValueError("Mouse action must be dx dy wheel")
    dx, dy, wheel = map(int, nums)
    if max(abs(dx), abs(dy)) > 10000 or abs(wheel) > 120:
        raise ValueError("Mouse action exceeds safety limits")
    count = len(parts) - 1
    def split(value):
        sign = -1 if value < 0 else 1
        q, r = divmod(abs(value), 6)
        return [sign * (q + (i < r)) for i in range(6)]
    mx, my = split(dx), split(dy)
    scroll = split(wheel)
    actions = []
    for i in range(6):
        names = []
        if i < count:
            for token in parts[i + 1].split():
                name = KEYS.get(token.upper(), token.lower())
                if name not in ("LMB", "RMB", "MMB") and len(name) != 1 and name not in {
                    "space", "enter", "esc", "tab", "backspace", "left", "right", "up", "down",
                    "shift", "ctrl", "alt", "altright", "ctrlright", "shiftright", "capslock",
                    "delete", "home", "end", "pageup", "pagedown", "insert", "printscreen",
                    "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12",
                }:
                    raise ValueError("Unsupported action key: " + token)
                names.append(name)
        actions.append(((mx[i], my[i], scroll[i]), names))
    return actions


def make_prompt(reasoning, history_rounds):
    mode = "Reasoning" if reasoning else "Instant"
    return f"""You control a web page shown in the attached screenshot. Your task: {INSTRUCTION}

Operating mode: {mode}. Return actions in this exact format:
{START}dx dy wheel{SEP}key key{SEP}key{END}
The first section is total relative mouse movement in screenshot pixels and wheel delta. Follow it with one to six keyboard/button states, one per 1/30 second action slice. Keys listed in a slice are held for that slice. Buttons: LB, RB, MB. Keyboard names include W A S D, Space, Enter, Esc, Tab, arrows, Shift, Ctrl, Alt. Mouse movement and scrolling affect the visible WebView. Use small actions, inspect a new screenshot, and continue until the task is done. Output exactly one action block per response."""


def extract_text(reply):
    try:
        content = reply["choices"][0]["message"]["content"]
        if isinstance(content, list):
            content = "".join(part.get("text", "") for part in content if isinstance(part, dict))
        if not isinstance(content, str) or not content.strip():
            raise RuntimeError("Model returned empty assistant content")
        return content
    except (KeyError, IndexError, TypeError):
        raise RuntimeError("Model response has no assistant message: " + repr(reply)[:500])


def run(browser):
    url = API_URL
    if not url.endswith("/chat/completions"):
        raise ValueError("MODEL_API_URL must end in /v1/chat/completions")
    reasoning, rounds = False, 0
    try:
        health = request(endpoint_for("/health"), timeout=15)
        reasoning = health.get("reasoning") is True
        rounds = health.get("reasoning_history_rounds", 0)
        browser.log("Connected to Lumine server; mode=" + ("reasoning" if reasoning else "instant"))
    except Exception as exc:
        browser.log("Server health check unavailable; continuing in instant mode: " + str(exc))
    try:
        request(endpoint_for("/reset"), {}, timeout=15)
    except Exception:
        pass
    system = make_prompt(reasoning, rounds)
    held_keys, held_buttons = set(), set()
    try:
        for step in range(MAX_STEPS):
            png = browser.screenshotPng()
            image = base64.b64encode(bytes(png)).decode("ascii")
            user_message = {"role": "user", "content": [
                {"type": "text", "text": "Current page: " + browser.currentUrl()},
                {"type": "image_url", "image_url": {"url": "data:image/png;base64," + image}},
            ]}
            if reasoning:
                user_message["observation_index"] = step
            payload = {"model": os.environ.get("MODEL_NAME", "Lumine2"),
                       "messages": [{"role": "system", "content": system}, user_message],
                       "max_tokens": int(os.environ.get("MODEL_MAX_TOKENS", "512")), "stream": False}
            if reasoning:
                payload["include_reasoning_context"] = True
            else:
                payload["action_only"] = True
            reply = request(url, payload)
            raw = extract_text(reply)
            action = parse_reply(raw)
            for (dx, dy, wheel), keys in action:
                browser.moveMouse(dx, dy)
                buttons = {key for key in keys if key in ("LMB", "RMB", "MMB")}
                next_keys = set(keys) - buttons
                for button in held_buttons - buttons:
                    browser.mouseButtonUp(button)
                for button in buttons - held_buttons:
                    browser.mouseButtonDown(button)
                for key in held_keys - next_keys:
                    browser.keyUp(key)
                for key in next_keys - held_keys:
                    browser.keyDown(key)
                held_buttons, held_keys = buttons, next_keys
                if wheel:
                    browser.scroll(wheel)
                browser.pause(FRAME_MS)
            browser.log("Lumine step " + str(step + 1) + " complete")
            elapsed = len(action) * FRAME_MS
            browser.pause(max(0, int(OBS_SECONDS * 1000) - elapsed))
    finally:
        browser.releaseAll()


run(browser)
