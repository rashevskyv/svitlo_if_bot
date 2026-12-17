"""Frameless, resizable, live schedule window with the two Telegram views:
ring ("classic") and interval list ("list"). Can be pinned above other windows."""
import ctypes
import math
import tkinter as tk
from datetime import datetime, timedelta

from PIL import Image, ImageDraw, ImageTk

SS = 4  # supersampling: Tk canvas has no antialiasing, so shapes are drawn big with PIL and shrunk


def rgb(h):
    return tuple(int(h[i:i + 2], 16) for i in (1, 3, 5))

BG, CARD, TEXT, MUTED = "#14161B", "#1F232B", "#F2F4F8", "#8B93A1"
ACCENT = "#FF8A2B"
RING = {"on": "#4CAF50", "off": "#D32F2F", "possible": "#81D4FA", "unknown": "#3A3F4B"}
PILL = {"off": "#C2185B", "possible": "#0288D1"}
STATE = {"on": "Світло є", "off": "Світла немає", "possible": "Можливе відключення", "unknown": "Немає даних"}
FONT = "Segoe UI"
ICONS = "Segoe MDL2 Assets"
HEADER, TABS, FOOT, POWER = 46, 40, 30, 46


def hms(delta):
    t = max(int(delta.total_seconds()), 0)
    return f"{t // 3600}:{t % 3600 // 60:02d}:{t % 60:02d}"


def hm(i):
    return f"{i * 30 // 60 % 24:02d}:{i * 30 % 60:02d}"


def dur(n):
    m = n * 30
    return (f"{m // 60} год" + (f" {m % 60} хв" if m % 60 else "")) if m >= 60 else f"{m} хв"


def intervals(half):
    """[(state, start_idx, end_idx)] for consecutive off/possible slots."""
    out, i = [], 0
    while i < len(half):
        if half[i] in PILL:
            j = i
            while j < len(half) and half[j] == half[i]:
                j += 1
            out.append((half[i], i, j))
            i = j
        else:
            i += 1
    return out


class ScheduleWindow:
    def __init__(self, root, app):
        self.root, self.app = root, app
        self.win = None
        self.hits = []
        self.drag = None
        self._after = None
        self._minute = ""
        self.dyn = []  # (canvas text item, now -> text): the only things that change every second
        self.cache = {}

    # ---- lifecycle ----
    def toggle(self):
        if self.win and self.win.winfo_viewable():
            self.hide()
        else:
            self.show()

    def show(self):
        if self.win is None:
            self.build()
        self.win.deiconify()
        self.win.attributes("-topmost", True)  # bring to front even when unpinned
        self.win.lift()
        if not self.app.cfg["pinned"]:
            self.win.after(150, lambda: self.win.attributes("-topmost", False))
        self.tick()

    def hide(self):
        self.app.cfg["geometry"] = self.win.geometry()
        self.app.save()
        self.win.withdraw()

    def build(self):
        w = self.win = tk.Toplevel(self.root)
        w.overrideredirect(True)
        w.configure(bg="#2A2E38")
        w.geometry(self.app.cfg.get("geometry") or "430x560+200+120")
        w.minsize(320, 380)
        self.cv = tk.Canvas(w, bg=BG, highlightthickness=0, bd=0)
        self.cv.pack(fill="both", expand=True, padx=1, pady=1)
        self.cv.bind("<Button-1>", self.on_down)
        self.cv.bind("<B1-Motion>", self.on_move)
        self.cv.bind("<ButtonRelease-1>", lambda e: setattr(self, "drag", None))
        self.cv.bind("<Configure>", lambda e: self.draw())
        self.cv.bind("<Motion>", self.on_hover)
        w.attributes("-topmost", self.app.cfg["pinned"])
        try:  # rounded corners on Windows 11 (ignored on 10)
            w.update_idletasks()
            hwnd = ctypes.windll.user32.GetParent(w.winfo_id())
            ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 33, ctypes.byref(ctypes.c_int(2)), 4)
        except Exception:
            pass

    def tick(self):
        if not (self.win and self.win.winfo_viewable()):
            return
        now = datetime.now()
        if now.strftime("%H%M") != self._minute:  # everything but the seconds changes once a minute
            self._minute = now.strftime("%H%M")
            self.draw()
        else:
            for item, fn in self.dyn:
                self.cv.itemconfigure(item, text=fn(now))
        if self._after:
            self.win.after_cancel(self._after)
        self._after = self.win.after(1000, self.tick)

    # ---- input ----
    def on_down(self, e):
        for x0, y0, x1, y1, fn in self.hits:
            if x0 <= e.x <= x1 and y0 <= e.y <= y1:
                fn()
                return
        W, H = self.cv.winfo_width(), self.cv.winfo_height()
        if e.x > W - 22 and e.y > H - 22:
            self.drag = ("size", e.x_root, e.y_root, self.win.winfo_width(), self.win.winfo_height())
        elif e.y < HEADER:
            self.drag = ("move", e.x_root - self.win.winfo_x(), e.y_root - self.win.winfo_y())

    def on_move(self, e):
        d = self.drag
        if not d:
            return
        if d[0] == "move":
            self.win.geometry(f"+{e.x_root - d[1]}+{e.y_root - d[2]}")
        else:
            self.win.geometry(f"{max(320, d[3] + e.x_root - d[1])}x{max(380, d[4] + e.y_root - d[2])}")

    def on_hover(self, e):
        over = any(x0 <= e.x <= x1 and y0 <= e.y <= y1 for x0, y0, x1, y1, _ in self.hits)
        W, H = self.cv.winfo_width(), self.cv.winfo_height()
        grip = e.x > W - 22 and e.y > H - 22
        self.cv.config(cursor="hand2" if over else "size_nw_se" if grip else "")

    def set_mode(self, m):
        self.app.cfg["mode"] = m
        self.app.save()
        self.draw()

    def toggle_pin(self):
        c = self.app.cfg
        c["pinned"] = not c["pinned"]
        self.app.save()
        self.win.attributes("-topmost", c["pinned"])
        self.draw()

    # ---- drawing helpers ----
    def photo(self, key, make):
        """PhotoImage cache (kept alive here; Tk drops images that are garbage collected)."""
        if key not in self.cache:
            if len(self.cache) > 300:
                self.cache.clear()
            self.cache[key] = ImageTk.PhotoImage(make())
        return self.cache[key]

    def rr(self, x0, y0, x1, y1, r, fill, outline="", width=1):
        w, h = max(int(x1 - x0), 2), max(int(y1 - y0), 2)

        def make():
            im = Image.new("RGBA", (w * SS, h * SS), (0, 0, 0, 0))
            d = ImageDraw.Draw(im)
            kw = dict(outline=rgb(outline), width=width * SS) if outline else {}
            d.rounded_rectangle((0, 0, w * SS - 1, h * SS - 1), min(r, w / 2, h / 2) * SS, fill=rgb(fill), **kw)
            return im.resize((w, h), Image.LANCZOS)

        return self.cv.create_image(int(x0), int(y0), anchor="nw", image=self.photo(("rr", w, h, r, fill, outline, width), make))

    def button(self, x0, y0, x1, y1, label, fn, active=False, font=(FONT, 10, "bold"), fg=None):
        self.rr(x0, y0, x1, y1, (y1 - y0) / 2, ACCENT if active else CARD)
        self.cv.create_text((x0 + x1) / 2, (y0 + y1) / 2, text=label, font=font,
                            fill=fg or ("#1A1206" if active else TEXT))
        self.hits.append((x0, y0, x1, y1, fn))

    # ---- main draw ----
    def draw(self):
        cv = self.cv
        cv.delete("all")
        self.hits = []
        self.dyn = []
        W, H = cv.winfo_width(), cv.winfo_height()
        if W < 50:
            return
        today, tomorrow = self.app.halves()
        data = self.app.data
        now = datetime.now()
        cfg = self.app.cfg
        region = self.app.region_name()
        queue = cfg["queue"] or "—"

        # header
        cv.create_text(16, 16, anchor="w", text="Світло", font=(FONT, 14, "bold"), fill=TEXT)
        cv.create_text(16, 34, anchor="w", text=region, font=(FONT, 9), fill=MUTED)
        pinned = cfg["pinned"]
        px = W - 78
        cv.create_text(px, 23, text="" if pinned else "", font=(ICONS, 13), fill=ACCENT if pinned else MUTED)
        self.hits.append((px - 14, 8, px + 14, 38, self.toggle_pin))
        cv.create_text(W - 30, 23, text="", font=(ICONS, 12), fill=MUTED)
        self.hits.append((W - 46, 8, W - 14, 38, self.hide))
        cv.create_line(0, HEADER, W, HEADER, fill="#242832")

        # view switch
        y0, y1 = HEADER + 8, HEADER + 8 + 28
        mode = cfg["mode"]
        for k, (m, name) in enumerate((("classic", "Кільце"), ("line", "Лінія"), ("list", "Список"))):
            self.button(14 + k * 80, y0, 88 + k * 80, y1, name, lambda m=m: self.set_mode(m), mode == m, (FONT, 9, "bold"))

        bx0, by0, bx1, by1 = 0, HEADER + TABS + 6, W, H - FOOT - POWER
        lab = lambda s: f"{s[8:10]}.{s[5:7]}" if len(s) >= 10 else ""
        if not today:
            cv.create_text(W / 2, (by0 + by1) / 2, text="Оберіть чергу в налаштуваннях\nабо зачекайте на дані",
                           font=(FONT, 11), fill=MUTED, justify="center")
        else:
            # like the bot: tomorrow only once its schedule is published
            days = [("Сьогодні " + lab(data["date_today"]), today, True)]
            if tomorrow and any(x != "unknown" for x in tomorrow):
                days.append(("Завтра " + lab(data["date_tomorrow"]), tomorrow, False))
            if all(x == "unknown" for x in today) and len(days) == 1:
                cv.create_text(W / 2, (by0 + by1) / 2, text="Графік на сьогодні\nще не опубліковано",
                               font=(FONT, 12), fill=MUTED, justify="center")
            elif mode == "classic":
                self.rings(days, bx0, by0, bx1, by1, now, queue, today, tomorrow)
            elif mode == "line":
                self.lines(days, bx0, by0, bx1, by1, now, today, tomorrow)
            else:
                self.listing(days, bx0, by0, bx1, by1, now)

        self.power_row(W, H - FOOT - POWER + 4)

        # footer: legend + live time
        fy = H - FOOT / 2
        clock = lambda n: f"Станом на {n:%H:%M:%S}"
        self.dyn.append((cv.create_text(16, fy, anchor="w", text=clock(now), font=(FONT, 8), fill=MUTED), clock))
        if W > 480:
            x = 150
            for s in ("on", "off", "possible"):
                cv.create_oval(x, fy - 4, x + 8, fy + 4, fill=RING[s], outline="")
                cv.create_text(x + 13, fy, anchor="w", text={"on": "є", "off": "немає", "possible": "можливо"}[s],
                               font=(FONT, 8), fill=MUTED)
                x += 70
        self.rr(W - 78, fy - 10, W - 36, fy + 10, 10, ACCENT)
        cv.create_text(W - 57, fy, text=queue, font=(FONT, 9, "bold"), fill="#1A1206")

    def power_row(self, W, y):
        """Switch for the Windows Power Saver plan while the power is off + what it is doing now."""
        on = self.app.cfg["low_power"]
        active = on and self.app.last_state == "off"
        status = ("Активна зараз: ПК працює в економному режимі" if active
                  else "Увімкнеться, коли зникне світло" if on else "Вимкнено")
        self.rr(14, y, W - 14, y + POWER - 8, 14, CARD)
        self.cv.create_text(30, y + 13, anchor="w", text="Економія енергії", font=(FONT, 10, "bold"), fill=TEXT)
        self.cv.create_text(30, y + 29, anchor="w", text=status, font=(FONT, 8),
                            fill="#7BD88F" if active else MUTED)
        x1, cy = W - 30, y + (POWER - 8) / 2
        self.rr(x1 - 40, cy - 11, x1, cy + 11, 11, "#4CAF50" if active else ACCENT if on else "#3A3F4B")  # green: saving now, orange: armed, grey: off
        kx = x1 - 12 if on else x1 - 28
        self.rr(kx - 8, cy - 8, kx + 8, cy + 8, 8, "#FFFFFF")
        self.hits.append((14, y, W - 14, y + POWER - 8, self.toggle_power))

    def toggle_power(self):
        self.app.set_low_power(not self.app.cfg["low_power"])
        self.draw()

    def rings(self, days, x0, y0, x1, y1, now, queue, today, tomorrow):
        """One ring per published day: side by side in a wide window, stacked in a narrow one."""
        w, h = x1 - x0, y1 - y0
        n = len(days)
        wide = w >= h * 1.15
        for k, (label, half, is_today) in enumerate(days):
            if n == 1:
                box = (x0, y0, x1, y1)
            elif wide:
                box = (x0 + k * w / 2, y0, x0 + (k + 1) * w / 2, y1)
            else:
                box = (x0, y0 + k * h / 2, x1, y0 + (k + 1) * h / 2)
            self.ring(label, half, is_today, *box, now, queue, today, tomorrow, compact=n > 1)

    def ring(self, label, half, is_today, x0, y0, x1, y1, now, queue, today, tomorrow, compact):
        cv = self.cv
        cv.create_text((x0 + x1) / 2, y0 + 10, text=label, font=(FONT, 9, "bold"), fill="#B8BEC9")
        y0 += 18
        cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
        R = min(x1 - x0, y1 - y0) / 2 - 10
        if R < 40:
            return
        th = max(R * 0.26, 14)
        r = R - th / 2
        marker = (now.hour * 60 + now.minute) / 1440 * 360 if is_today else None  # one render a minute
        size = int(R + 12) * 2
        img = self.photo(("ring", int(R), int(th), tuple(half), marker), lambda: self.ring_image(half, R, th, size, marker))
        cv.create_image(cx - size / 2, cy - size / 2, anchor="nw", image=img)
        step = 1 if R > 170 else 3
        for hh in range(0, 24, step):
            a = math.radians(90 - (hh + 0.5) * 15)
            cv.create_text(cx + r * math.cos(a), cy - r * math.sin(a), text=f"{hh:02d}",
                           font=(FONT, max(6, int(R / 22)), "bold"), fill="#FFFFFF")
        inner = R - th
        if not is_today:
            cv.create_text(cx, cy, text="Завтра", font=(FONT, max(9, int(inner / 6)), "bold"), fill="#B8BEC9")
            return
        cv.create_text(cx, cy - inner * 0.42, text=queue, font=(FONT, max(12, int(inner / 3.2)), "bold"), fill=TEXT)
        state, nxt, when = self.app.analyze(today, tomorrow, now)
        cv.create_text(cx, cy - inner * 0.08, text=STATE[state], font=(FONT, max(8, int(inner / 9)), "bold"),
                       fill=RING[state] if state != "unknown" else MUTED)
        if when:
            cd = lambda n: hms(when - n)
            self.dyn.append((cv.create_text(cx, cy + inner * 0.24, text=cd(now),
                                            font=(FONT, max(10, int(inner / 4.2)), "bold"), fill=TEXT), cd))
            cv.create_text(cx, cy + inner * 0.52, text=f"до {when:%H:%M} ({'увімк.' if nxt == 'on' else 'вимк.'})",
                           font=(FONT, max(7, int(inner / 11))), fill=MUTED)

    def lines(self, days, x0, y0, x1, y1, now, today, tomorrow):
        """One horizontal bar (48 half-hour cells) per published day, hour ticks below, 'now' on today's."""
        cv = self.cv
        W = int(x1 - x0 - 36)
        n = len(days)
        bh = 36
        blk = bh + 62
        top = y0 + max((y1 - y0 - blk * n) / 2, 0)
        for k, (label, half, is_today) in enumerate(days):
            y = top + k * blk
            cv.create_text(18, y + 8, anchor="w", text=label, font=(FONT, 10, "bold"), fill=TEXT)
            marker = (now.hour * 60 + now.minute) / 1440 if is_today else None
            img = self.photo(("bar", W, bh, tuple(half), marker), lambda: self.bar_image(half, W, bh, marker))
            cv.create_image(18, y + 22, anchor="nw", image=img)
            step = 1 if W > 700 else 3
            for hh in range(0, 25, step):
                cv.create_text(18 + hh / 24 * W, y + 22 + bh + 22, text=str(hh), font=(FONT, 8), fill=MUTED)
            if is_today:
                state, nxt, when = self.app.analyze(today, tomorrow, now)
                if when:
                    msg = lambda n, st=state, nx=nxt, wh=when: f"{STATE[st]} · до {wh:%H:%M} ({'увімк.' if nx == 'on' else 'вимк.'}) · {hms(wh - n)}"
                else:
                    msg = lambda n, st=state: STATE[st]
                item = cv.create_text(W + 18, y + 8, anchor="e", text=msg(now), font=(FONT, 9, "bold"),
                                      fill=RING[state] if state != "unknown" else MUTED)
                self.dyn.append((item, msg))

    @staticmethod
    def bar_image(half, W, bh, marker):
        pad = 8  # room for the marker above/below the bar
        w, h = W * SS, (bh + 2 * pad) * SS
        im = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        bar = Image.new("RGBA", (w, bh * SS), (0, 0, 0, 0))
        d = ImageDraw.Draw(bar)
        cw = w / 48
        for i, st in enumerate(half):
            d.rectangle((i * cw, 0, (i + 1) * cw, bh * SS), fill=rgb(RING[st]))
        for i in range(1, 48):  # transparent gaps, wider on the hour
            x = i * cw
            d.line((x, 0, x, bh * SS), fill=(0, 0, 0, 0), width=int(SS * (1.6 if i % 2 == 0 else 0.9)))
        mask = Image.new("L", (w, bh * SS), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, w - 1, bh * SS - 1), 10 * SS, fill=255)
        bar.putalpha(Image.composite(bar.getchannel("A"), Image.new("L", bar.size, 0), mask))
        im.paste(bar, (0, pad * SS))
        if marker is not None:
            d2 = ImageDraw.Draw(im)
            x = marker * w
            d2.line((x, 0, x, h), fill=(255, 255, 255, 255), width=3 * SS)
            e = 5 * SS
            d2.ellipse((x - e, h - 2 * e, x + e, h), fill=(33, 150, 243, 255), outline=(255, 255, 255, 255), width=2 * SS)
        return im.resize((W, bh + 2 * pad), Image.LANCZOS)

    @staticmethod
    def ring_image(half, R, th, size, marker):
        n = size * SS
        c = n / 2
        Rs = R * SS
        im = Image.new("RGBA", (n, n), (0, 0, 0, 0))
        d = ImageDraw.Draw(im)
        for i, st in enumerate(half):
            d.pieslice((c - Rs, c - Rs, c + Rs, c + Rs), -90 + i * 7.5, -90 + (i + 1) * 7.5, fill=rgb(RING[st]))
        for i in range(48):  # transparent gaps between slices; wider on the hour
            a = math.radians(-90 + i * 7.5)
            d.line((c, c, c + (Rs + 4) * math.cos(a), c + (Rs + 4) * math.sin(a)), fill=(0, 0, 0, 0),
                   width=int(SS * (1.6 if i % 2 == 0 else 0.9)))
        hole = Rs - th * SS
        d.ellipse((c - hole, c - hole, c + hole, c + hole), fill=(0, 0, 0, 0))
        if marker is not None:
            a = math.radians(-90 + marker)
            ca, sa = math.cos(a), math.sin(a)
            r0, r1 = hole - 6 * SS, Rs + 4 * SS
            d.line((c + r0 * ca, c + r0 * sa, c + r1 * ca, c + r1 * sa), fill=(255, 255, 255, 255), width=3 * SS)
            e = 6 * SS
            d.ellipse((c + r1 * ca - e, c + r1 * sa - e, c + r1 * ca + e, c + r1 * sa + e),
                      fill=(33, 150, 243, 255), outline=(255, 255, 255, 255), width=2 * SS)
        return im.resize((size, size), Image.LANCZOS)

    def listing(self, days, x0, y0, x1, y1, now):
        """Intervals of every published day, one section per day."""
        cv = self.cv
        W = x1 - x0
        secs = [(label, intervals(half), is_today) for label, half, is_today in days]
        rows_n = sum(max(len(r), 1) for _, r, _ in secs)
        head = 28
        avail = y1 - y0 - head * len(secs) - 8 * (rows_n)
        rh = max(40, min(64, avail / max(rows_n, 1)))
        y = y0 + 4
        for label, rows, is_today in secs:
            total = sum(e - s for st, s, e in rows if st == "off")
            cv.create_text(18, y + 12, anchor="w", text=label, font=(FONT, 11, "bold"), fill=TEXT)
            if total:
                cv.create_text(W - 18, y + 12, anchor="e", text=f"Без світла: {dur(total)}", font=(FONT, 9), fill=MUTED)
            y += head
            if not rows:
                self.rr(14, y, W - 14, y + rh, 14, "#1B3A22")
                cv.create_text(W / 2, y + rh / 2, text="Відключень не заплановано", font=(FONT, 11, "bold"), fill="#7BD88F")
                y += rh + 8
                continue
            cur = now.hour * 2 + (now.minute >= 30) if is_today else -1
            for k, (st, s_, e) in enumerate(rows):
                if y + rh > y1 + 2:
                    cv.create_text(W / 2, y + 6, text=f"… ще {len(rows) - k}", font=(FONT, 9), fill=MUTED)
                    return
                active = s_ <= cur < e
                self.rr(14, y, W - 14, y + rh, 14, PILL[st], outline="#FFFFFF" if active else "", width=2)
                e_h = "00:00" if e == 48 else hm(e)
                cv.create_text(30, y + rh * 0.36, anchor="w", text=f"{hm(s_)}  —  {e_h}",
                               font=(FONT, int(max(12, min(18, rh / 3))), "bold"), fill="#FFFFFF")
                sub = "Можливі інтервали" if st == "possible" else "Відключення"
                text = None
                if active:
                    end = datetime.combine(now.date(), datetime.min.time()) + timedelta(minutes=30 * e)
                    text = lambda n, sub=sub, end=end: f"{sub} · лишилось {hms(end - n)}"
                item = cv.create_text(30, y + rh * 0.74, anchor="w", text=text(now) if text else sub,
                                      font=(FONT, 9), fill="#FFE0EC")
                if text:
                    self.dyn.append((item, text))
                bw = 64
                self.rr(W - 30 - bw, y + rh / 2 - 12, W - 30, y + rh / 2 + 12, 8, "#FFFFFF")
                cv.create_text(W - 30 - bw / 2, y + rh / 2, text=dur(e - s_), font=(FONT, 9, "bold"), fill=PILL[st])
                y += rh + 8
