#!/usr/bin/env python3
"""
The note of a beta: what changed, what to test and how to go back. Checked and printed, for publish.sh (it goes into the
build, under "What's new", and to the update server) and for the approval page (.github/workflows/driftwood-beta.yml).

    beta_note.py "<what changed>" "<what to test>"
"""
import sys
import unicodedata

# True as long as every public build gets a higher number than the beta (publish.sh sees to that).
BACK = ("turn off Beta updates in Settings. The car keeps this beta until the next public build, which then replaces it. "
        "Android can't put an older build over a newer one.")


def line(name: str, text: str, most: int) -> str:
    text = text.strip()
    if not text:
        sys.exit(f"Say {name}.")
    if len(text) > most:
        sys.exit(f"Say {name} in {most} characters at most (it has {len(text)}).")
    # line breaks, other control characters, and invisible ones that could turn the text around
    if any(unicodedata.category(c) in ("Cc", "Cf", "Zl", "Zp", "Cs") for c in text):
        sys.exit(f"Say {name} on one line, in plain text.")
    return text


def note(what: str, test: str) -> str:
    return (f"This is a beta.\n• What changed: {line('what changed', what, 200)}\n"
            f"• What to test: {line('what to test', test, 300)}\n• How to go back: {BACK}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    print(note(sys.argv[1], sys.argv[2]))
