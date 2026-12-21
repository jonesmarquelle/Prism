"""Renders prism.svg to prism.png (512 px, the window and tray icon) and prism.ico (16-256 px, the installer, the
Start menu and the taskbar). Run from this folder: python make-icons.py. Needs Microsoft Edge and Pillow."""
import pathlib, subprocess, tempfile, time
from PIL import Image

here = pathlib.Path(__file__).resolve().parent
edge = r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
svg = (here / "prism.svg").read_text(encoding="utf-8")
with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
    tmp = pathlib.Path(tmp)
    page = tmp / "icon.html"
    page.write_text("<html><body style='margin:0;background:transparent'>" + svg + "</body></html>", encoding="utf-8")
    shot = tmp / "icon.png"
    subprocess.run([edge, "--headless", "--no-first-run", "--disable-gpu", "--hide-scrollbars",
                    "--default-background-color=00000000", "--user-data-dir=" + str(tmp / "profile"),
                    "--window-size=1024,1024", "--screenshot=" + str(shot), page.as_uri()], timeout=60)
    # Edge hands the work to a child process and returns before the picture is written.
    for _ in range(30):
        if shot.exists() and shot.stat().st_size > 0:
            time.sleep(1)
            break
        time.sleep(1)
    big = Image.open(shot).convert("RGBA").crop((0, 0, 1024, 1024))
    big.load()
big.resize((512, 512), Image.LANCZOS).save(here / "prism.png")
sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
big.save(here / "prism.ico", sizes=[(s, s) for s in sizes])
print("wrote prism.png and prism.ico")
