import argparse, asyncio, json, os, sys, threading, urllib.request, webbrowser
from pathlib import Path
from server import App

def data_dir():
    return Path(os.environ.get("APPDATA") or Path.home() / ".config") / "Hobab"

def fail(msg):
    if os.name == "nt":
        import ctypes; ctypes.windll.user32.MessageBoxW(0, msg, "Hobab", 0x10)
    else: print(msg)
    sys.exit(1)

def show_running(info: Path):
    """If Hobab is already open (maybe hidden in the tray), bring it up."""
    try:
        base, token = info.read_text("utf-8").split("#")
        req = urllib.request.Request(base + "api/show", data=b"", headers={"X-Token": token})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(req, timeout=2) as r: return json.load(r).get("app") == "hobab"
    except (OSError, ValueError): return False

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--minimized", action="store_true")
    ap.add_argument("--demo", action="store_true", help="fake audio, for UI testing")
    ap.add_argument("--headless", action="store_true")
    ap.add_argument("--admin-port", type=int, default=0)
    a = ap.parse_args()
    info = data_dir() / "instance"
    if show_running(info): return
    app = App(data_dir(), a.demo)
    ready = threading.Event(); box = {}
    def run():
        try: asyncio.run(app.serve(a.admin_port, lambda u: (box.update(url=u), ready.set())))
        except OSError as e: box["error"] = str(e); ready.set()
    t = threading.Thread(target=run, daemon=True); t.start()
    if not ready.wait(20) or "url" not in box:
        fail("Hobab could not start\n" + box.get("error", ""))
    info.write_text(box["url"], "utf-8")
    if a.headless:
        print(box["url"], flush=True); t.join(); return
    try: import webview
    except ImportError:
        webbrowser.open(box["url"]); t.join(); return
    run_window(app, box["url"], a.minimized)
    app.engine.stop(); app.engine.mic_stop_all()

def run_window(app, url, minimized):
    import webview
    tray = None; quitting = threading.Event()
    try:
        import pystray
        from PIL import Image, ImageDraw
        img = Image.new("RGBA", (64, 64), (0, 0, 0, 0)); d = ImageDraw.Draw(img)
        d.ellipse((4, 4, 60, 60), fill=(20, 20, 22, 255), outline=(235, 235, 240, 255), width=4)
        d.ellipse((18, 15, 29, 26), fill=(255, 255, 255, 255))
    except ImportError: pystray = None
    win = webview.create_window("Hobab", url, width=1180, height=780, min_size=(900, 620),
                                background_color="#0b0b0c", hidden=bool(minimized and pystray),
                                minimized=bool(minimized and not pystray))
    if pystray:
        def show(*_): win.show(); win.restore()
        def quit_(*_): quitting.set(); tray.stop(); win.destroy()
        tray = pystray.Icon("Hobab", img, "Hobab", pystray.Menu(
            pystray.MenuItem("Open / باز کردن", show, default=True), pystray.MenuItem("Exit / خروج", quit_)))
        tray.run_detached()
        def on_closing():
            if app.cfg["minimize_tray"] and not quitting.is_set():
                threading.Timer(0.05, win.hide).start(); return False
        def on_minimized():
            if app.cfg["minimize_tray"]: win.hide()
        win.events.closing += on_closing
        win.events.minimized += on_minimized
    def bring_up():
        try: win.show(); win.restore()
        except Exception: pass
    app.on_show = bring_up
    webview.start()
    if tray and not quitting.is_set(): tray.stop()

if __name__ == "__main__":
    main()
