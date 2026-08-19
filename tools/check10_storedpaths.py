"""
CHECK 20 — a stored photo path is never treated as a file.

Photos are written through MediaStore, so what the database holds is a content
URI. File(uri) and BitmapFactory.decodeFile(uri) both fail silently — no
exception, just a picture that never appears. That is invisible in a build and
easy to miss on a screen you do not happen to open.

Everything must read through ImageFileStore.openStream, which handles both
content URIs and the plain paths recorded before the change.
"""
import os, re, sys

def _find_app_dir():
    here = os.path.dirname(os.path.abspath(__file__))
    for base in (os.path.dirname(here), here, os.getcwd()):
        for candidate in ("app", os.path.join("android", "app")):
            path = os.path.join(base, candidate)
            if os.path.isfile(os.path.join(path, "build.gradle.kts")):
                return path
    raise SystemExit("check: could not locate the app module")

APP = _find_app_dir()
SRC = os.path.join(APP, "src/main/java/com/middleeastcontainer")

# Names that hold a value read from the database, as opposed to a temp capture.
STORED = re.compile(
    r'\b(photoAbsolutePath|imagePath|absolutePath|relativePath|photoPath|stored|previewPath)\b'
)

# Where a real java.io.File is legitimate: the camera's own scratch files.
ALLOWED = {
    "ImageFileStore.kt",      # owns the distinction
    "CaptureFileProvider.kt", # temp capture files
    "WatermarkUtil.kt",       # operates on the temp file before storing
    "MlKitContainerOcrEngine.kt",  # reads the raw capture, never a stored path
}

problems = []
for dp, _, fns in os.walk(SRC):
    for fn in fns:
        if not fn.endswith(".kt") or fn in ALLOWED:
            continue
        src = open(os.path.join(dp, fn)).read()
        for m in re.finditer(r'(?:File\(|decodeFile\()\s*([\w.]+)', src):
            arg = m.group(1)
            if STORED.search(arg):
                line = src[:m.start()].count("\n") + 1
                problems.append(f"{fn}:{line}: {m.group(0)}{arg}) — use fileStore.openStream")

print("CHECK 20 — stored photo paths are not opened as files")
if problems:
    for p in sorted(set(problems)):
        print(f"  *** {p}")
    sys.exit(1)
print("  [PASS] every stored path is read through the store")
