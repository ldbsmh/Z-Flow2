#!/usr/bin/env python3
"""Static check: JVM library sources must not depend on Android or on the app."""
import sys, pathlib, re, json

ROOT = pathlib.Path(__file__).resolve().parents[1]
JVM_LIBS = ["gesture-core", "foundation", "window-core", "contracts", "audio-core", "zflow-core", "diagnostics-core"]  # grows as more libs are extracted

ANDROID_IMPORT = re.compile(r'^\s*import\s+(android|androidx|com\.android|io\.github\.libxposed)', re.M)

def main():
    bad = []
    for lib in JVM_LIBS:
        src = ROOT / lib / "src" / "main"
        if not src.exists():
            bad.append(f"{lib}: missing src/main")
            continue
        for f in sorted(src.rglob("*")):
            if f.suffix not in (".kt", ".java"):
                continue
            text = f.read_text(encoding="utf-8")
            m = ANDROID_IMPORT.search(text)
            if m:
                bad.append(f"{f.relative_to(ROOT)}: forbidden import {m.group(1)}")
    if bad:
        print("\n".join(bad)); return 1
    print("JVM library boundary OK:", ", ".join(JVM_LIBS))
    return 0

if __name__ == "__main__":
    sys.exit(main())
