"""Execution helper used by the Android host."""

from contextlib import redirect_stderr, redirect_stdout


class _BrowserLogWriter:
    def __init__(self, browser):
        self.browser = browser
        self.pending = ""

    def write(self, text):
        text = str(text)
        self.pending += text
        while "\n" in self.pending:
            line, self.pending = self.pending.split("\n", 1)
            self.browser.log(line.rstrip("\r"))
        return len(text)

    def flush(self):
        if self.pending:
            self.browser.log(self.pending.rstrip("\r"))
            self.pending = ""


def run_script(source, browser):
    """Run a selected script with the deliberately small browser API."""
    namespace = {
        "__name__": "__main__",
        "__file__": "<selected-script>",
        "browser": browser,
    }
    writer = _BrowserLogWriter(browser)
    try:
        with redirect_stdout(writer), redirect_stderr(writer):
            exec(compile(source, namespace["__file__"], "exec"), namespace, namespace)
    finally:
        writer.flush()
