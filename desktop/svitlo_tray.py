"""Svitlo tray: Windows tray app. Shows time left to the next power state change,
opens the full schedule on click, and can switch Windows to the Power Saver plan
while the schedule says the power is off (PC runs from a battery / EcoFlow).

Run:  pythonw desktop/svitlo_tray.py  (or desktop/run_tray.bat)
Needs: pip install pystray pillow aiohttp
"""
import asyncio
import json
import os
import queue
import subprocess
import sys
import threading
import time
import tkinter as tk
from datetime import date, datetime, timedelta
from tkinter import ttk

import pystray
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from services.api_client import REGIONS, SvitloApiClient  # noqa: E402
from schedule_window import ScheduleWindow  # noqa: E402

COLORS = {"on": "#4CAF50", "off": "#E53935", "possible": "#4FC3F7", "unknown": "#9E9E9E"}
STATE_TEXT = {"on": "Світло є", "off": "Світла немає", "possible": "Можливе відключення", "unknown": "Дані відсутні"}
POWER_SAVER = "a1841308-3541-4fab-bc81-f71556f20b4a"
CFG_PATH = os.path.join(os.getenv("APPDATA", "."), "SvitloTray", "config.json")
NOFLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)


# ---------- config ----------
def load_cfg():
    cfg = {"region": "ivano-frankivska-oblast", "queue": "", "low_power": True, "saved_scheme": "",
           "pinned": False, "mode": "ring", "ring": "day", "geometry": ""}
    try:
        with open(CFG_PATH, encoding="utf-8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    return cfg


def save_cfg(cfg):
    os.makedirs(os.path.dirname(CFG_PATH), exist_ok=True)
    with open(CFG_PATH, "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=1)


# ---------- Windows power plan ----------
def _powercfg(*args):
    return subprocess.run(["powercfg", *args], capture_output=True, text=True, creationflags=NOFLAGS)


def active_scheme():
    out = _powercfg("/getactivescheme").stdout
    for tok in out.split():
        if len(tok) == 36 and tok.count("-") == 4:
            return tok
    return ""


def set_scheme(guid):
    return _powercfg("/setactive", guid).returncode == 0


def enter_low_power(cfg):
    cur = active_scheme()
    if cur == POWER_SAVER:
        return
    cfg["saved_scheme"] = cur
    save_cfg(cfg)
    if not set_scheme(POWER_SAVER):  # plan hidden on some PCs: re-create it
        _powercfg("/duplicatescheme", POWER_SAVER)
        set_scheme(POWER_SAVER)


def leave_low_power(cfg):
    if cfg.get("saved_scheme") and active_scheme() == POWER_SAVER:
        set_scheme(cfg["saved_scheme"])
    cfg["saved_scheme"] = ""
    save_cfg(cfg)


# ---------- schedule logic ----------
def to_half(day):
    code = {1: "on", 2: "off", 3: "possible"}
    return [code.get(day.get(f"{h:02d}:{m:02d}", 0), "unknown") for h in range(24) for m in (0, 30)]


def analyze(today, tomorrow, now):
    """-> (state, next_state, change_dt or None). Next change = next known slot with another state."""
    comb = today + tomorrow
    idx = now.hour * 2 + (now.minute >= 30)
    state = comb[idx]
    for i in range(idx + 1, len(comb)):
        if comb[i] != state and comb[i] != "unknown":
            midnight = datetime.combine(now.date(), datetime.min.time())
            return state, comb[i], midnight + timedelta(minutes=30 * i)
    return state, None, None


def fmt_left(delta):
    m = max(int(delta.total_seconds() // 60), 0)
    return f"{m // 60} год {m % 60:02d} хв" if m >= 60 else f"{m} хв"


def icon_text(delta):
    """-> (text, segs). Under an hour: (":28", None). Else (hours, 0..11): hours inside a ring of 12 five-minute segments, the grey elapsed part grows clockwise from 12 o'clock, the coloured rest ends at 12 (3 segments per quarter hour)."""
    if delta is None:
        return "∞", None
    m = int(delta.total_seconds() // 60)
    if m < 60:
        return f":{m:02d}", None
    h, segs = divmod(round(delta.total_seconds() / 300), 12)
    return str(h), segs


def make_icon(text, color, segs=None):
    S = 4  # supersample: PIL has no antialiasing
    img = Image.new("RGBA", (64 * S, 64 * S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((0, 0, 64 * S - 1, 64 * S - 1), 10 * S, fill="#1E1E1E")
    inner = 58
    if segs is not None:  # ring of 12 x 5 min; filled part in the state colour
        box = (3 * S, 3 * S, 61 * S, 61 * S)
        for i in range(12):
            d.arc(box, -90 + 30 * i + 2, -90 + 30 * (i + 1) - 2, fill=color if i >= 12 - segs else "#3C3C3C", width=7 * S)
        inner = 38
    size = 52 if segs is None else 40
    while size > 12:  # biggest bold font that fits
        try:
            font = ImageFont.truetype("arialbd.ttf", size * S)
        except Exception:
            font = ImageFont.load_default(); break
        if d.textlength(text, font=font) <= inner * S:
            break
        size -= 2
    d.text((32 * S, 34 * S), text, font=font, fill=color, anchor="mm")
    return img.resize((64, 64), Image.LANCZOS)


# ---------- app ----------
class App:
    def __init__(self):
        self.cfg = load_cfg()
        self.data = None  # last fetch result
        self.root = tk.Tk()
        self.root.withdraw()
        self.sw = ScheduleWindow(self.root, self)
        self.calls = queue.SimpleQueue()
        self.loop = asyncio.new_event_loop()
        threading.Thread(target=self.loop.run_forever, daemon=True).start()
        self.client = None
        self.icon = pystray.Icon(
            "svitlo", make_icon("…", COLORS["unknown"]), "Світло",
            menu=pystray.Menu(
                pystray.MenuItem("Графік", lambda: self.ui(self.sw.toggle), default=True),
                pystray.MenuItem("Налаштування", lambda: self.ui(self.show_settings)),
                pystray.MenuItem("Вихід", lambda: self.ui(self.quit)),
            ),
        )
        self.last_state = None

    analyze = staticmethod(analyze)

    def ui(self, fn):
        """Run fn on the Tk thread (called from the tray thread)."""
        self.calls.put(fn)

    def pump(self):
        while not self.calls.empty():
            self.calls.get()()
        self.root.after(100, self.pump)

    def save(self):
        save_cfg(self.cfg)

    def set_low_power(self, on):
        self.cfg["low_power"] = on
        self.save()
        if not on:
            leave_low_power(self.cfg)
        self.last_state = None  # tick() re-applies the plan for the current state
        self.tick()

    def region_name(self):
        return REGIONS.get(self.cfg["region"], "")

    # -- data --
    async def _fetch(self):
        if self.client is None:
            self.client = SvitloApiClient(cache_ttl=240)
        if not self.cfg["queue"]:
            await self.client._refresh_cache(force=True)
            return None
        return await self.client.fetch_schedule(self.cfg["region"], self.cfg["queue"])

    def refresh_data(self):
        fut = asyncio.run_coroutine_threadsafe(self._fetch(), self.loop)
        try:
            self.data = fut.result(timeout=60)
        except Exception:
            pass  # keep old data when offline

    def halves(self):
        if not self.data:
            return None, None
        s = self.data["schedule"]
        d = date.today()  # by the clock, not by the fetched dates: yesterday disappears exactly at midnight
        return to_half(s.get(d.isoformat(), {})), to_half(s.get((d + timedelta(days=1)).isoformat(), {}))

    def queues(self, region):
        """Queue ids known for the region, from the client cache."""
        try:
            for r in self.client._cached_data["regions"]:
                if r.get("cpu") == region:
                    return sorted((r.get("schedule") or {}).keys())
        except Exception:
            pass
        return []

    # -- tray tick --
    def tick(self):
        today, tomorrow = self.halves()
        now = datetime.now()
        if not today:
            self.icon.icon = make_icon("?", COLORS["unknown"])
            self.icon.title = "Світло: оберіть чергу в налаштуваннях" if not self.cfg["queue"] else "Світло: немає даних"
            return
        state, nxt, when = analyze(today, tomorrow, now)
        left = (when - now) if when else None
        text, segs = icon_text(left)
        self.icon.icon = make_icon(text, COLORS[state], segs)
        tip = STATE_TEXT[state]
        if when:
            tip += f"\n{'Вимкнення' if nxt != 'on' else 'Увімкнення'} о {when:%H:%M}, через {fmt_left(left)}"
        self.icon.title = tip
        if state != self.last_state:
            self.last_state = state
            if self.cfg["low_power"]:
                (enter_low_power if state == "off" else leave_low_power)(self.cfg)

    def worker(self):
        n = 0
        while True:
            if self.data and self.data.get("date_today") != date.today().isoformat():
                n = 0  # new day: fetch at once
            if n % 5 == 0:  # fetch every 5 min, redraw every minute
                self.refresh_data()
            self.tick()
            n += 1
            threading.Event().wait(61 - time.time() % 60)  # wake just after each minute starts, with the window

    # -- windows --
    def show_settings(self):
        w = tk.Toplevel(self.root)
        w.title("Налаштування")
        w.resizable(False, False)
        names = {v: k for k, v in REGIONS.items()}
        reg = tk.StringVar(value=REGIONS.get(self.cfg["region"], ""))
        que = tk.StringVar(value=self.cfg["queue"])
        low = tk.BooleanVar(value=self.cfg["low_power"])
        ttk.Label(w, text="Регіон").grid(row=0, column=0, padx=8, pady=6, sticky="w")
        rc = ttk.Combobox(w, textvariable=reg, values=list(names), width=36, state="readonly")
        rc.grid(row=0, column=1, padx=8)
        ttk.Label(w, text="Черга").grid(row=1, column=0, padx=8, pady=6, sticky="w")
        qc = ttk.Combobox(w, textvariable=que, values=self.queues(self.cfg["region"]), width=36)
        qc.grid(row=1, column=1, padx=8)
        rc.bind("<<ComboboxSelected>>", lambda e: (qc.config(values=self.queues(names[reg.get()])), que.set("")))
        ttk.Checkbutton(w, text="Економія енергії (Power Saver) під час відключення", variable=low).grid(
            row=2, column=0, columnspan=2, padx=8, pady=6, sticky="w")

        def ok():
            self.cfg.update(region=names.get(reg.get(), self.cfg["region"]), queue=que.get().strip(), low_power=low.get())
            save_cfg(self.cfg)
            if not low.get():
                leave_low_power(self.cfg)
            self.last_state = None  # re-apply power plan for the current state
            w.destroy()
            threading.Thread(target=lambda: (self.refresh_data(), self.tick()), daemon=True).start()

        ttk.Button(w, text="Зберегти", command=ok).grid(row=3, column=1, pady=8, sticky="e", padx=8)

    def quit(self):
        leave_low_power(self.cfg)  # never leave the PC stuck in Power Saver
        self.icon.stop()
        self.root.destroy()

    def run(self):
        self.icon.run_detached()
        threading.Thread(target=self.worker, daemon=True).start()
        if not self.cfg["queue"]:
            self.root.after(500, self.show_settings)
        self.pump()
        self.root.mainloop()


if __name__ == "__main__":
    App().run()
