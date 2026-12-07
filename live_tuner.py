"""Thor Rescreen: Live GUI tuner for AYN Thor Bottom (CH13726A) & Top (ICNA3520) curves over ADB."""
import math
import os
import re
import subprocess
import threading
import tkinter as tk
from tkinter import ttk, messagebox, filedialog

import dtbo_baker

R60 = [0, 134, 166, 207, 229, 266, 296, 320, 356, 383, 408, 431,
       469, 503, 531, 559, 572, 585, 612, 637, 661, 674, 686, 698,
       712, 727, 739, 751, 765, 770, 773, 777, 780, 783]

G60 = [0, 208, 230, 231, 254, 274, 295, 315, 346, 372, 395, 416,
       453, 486, 512, 537, 550, 562, 586, 609, 632, 643, 654, 665,
       676, 687, 698, 709, 720, 726, 729, 732, 735, 736]

B60 = [0, 226, 240, 255, 279, 309, 336, 359, 394, 423, 446, 469,
       505, 538, 566, 592, 605, 617, 643, 665, 689, 700, 711, 723,
       735, 746, 758, 770, 781, 787, 790, 793, 796, 798]

ICNA_STOCK = [
    0, 2, 5, 9, 15, 22, 42, 69, 103, 123,
    1021, 1304, 1380, 1459, 1541, 1625, 1800, 1891, 1985, 2032,
]

TX_BOTTOM = "/sys/kernel/debug/dri/0/DSI-2/tx_cmd"
TX_TOP = "/sys/kernel/debug/dri/0/DSI-1/tx_cmd"
BASE_DIR = os.path.dirname(os.path.abspath(__file__))


def scale_bottom_4pt(stock, low_s, mid_s, high_s, white_s, master=1.0):
    out = [0]
    for i in range(1, len(stock)):
        if i <= 9:
            u = (i - 1) / 8.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (low_s + (mid_s - low_s) * w) * master
        elif i <= 19:
            u = (i - 9) / 10.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (mid_s + (high_s - mid_s) * w) * master
        else:
            u = (i - 19) / 14.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (high_s + (white_s - high_s) * w) * master
        v = int(round(stock[i] * s))
        v = max(out[-1], min(1023, v))
        out.append(v)
    return out


def icna_to_brightness(taps):
    return [max(0, 2047 - taps[19 - j]) for j in range(20)]


def scale_top_3pt(stock, low_s, mid_s, _high_s, white_s, master=1.0):
    bright = []
    for j in range(20):
        if j <= 9:
            u = j / 9.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (low_s + (mid_s - low_s) * w) * master
        else:
            u = (j - 9) / 10.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (mid_s + (white_s - mid_s) * w) * master
        base_b = max(0, 2047 - stock[19 - j])
        b = int(round(base_b * s))
        b = max(0, min(2047, b))
        if bright:
            b = max(bright[-1], b)
        bright.append(b)
    out = [0] * 20
    for j in range(20):
        out[19 - j] = max(0, 2047 - bright[j])
    return out


def enc_10bit(taps):
    buf = []
    for i in range(0, len(taps), 4):
        chunk = taps[i:i + 4]
        msb = 0
        los = []
        for j, v in enumerate(chunk):
            msb |= ((v >> 8) & 0x03) << (2 * j)
            los.append(v & 0xFF)
        buf.append(msb)
        buf.extend(los)
    return " ".join(f"0x{b:02x}" for b in buf)


def dec_10bit(buf):
    taps = []
    for i in range(0, len(buf), 5):
        msb = buf[i]
        for j in range(1, min(5, len(buf) - i)):
            lo = buf[i + j]
            hi = (msb >> (2 * (j - 1))) & 0x03
            taps.append((hi << 8) | lo)
    return taps


def pkt_bytes(reg, payload):
    dlen = len(payload) + 1
    body = " ".join(f"0x{b:02x}" for b in payload)
    return f"0x39 0x01 0x00 0x00 0x00 0x00 0x{dlen:02x} 0x{reg:02x}" + (f" {body}" if body else "")


def pkt(reg, taps):
    s = enc_10bit(taps)
    dlen = len(s.split()) + 1
    return f"0x39 0x01 0x00 0x00 0x00 0x00 0x{dlen:02x} 0x{reg:02x} {s}"


def build_bottom_gamma_cmds(r, g, b):
    return [
        "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x52",
        pkt(0xB2, r[0:12]), pkt(0xB3, r[12:24]), pkt(0xB4, r[24:34]),
        pkt(0xB5, g[0:12]), pkt(0xB6, g[12:24]), pkt(0xB7, g[24:34]),
        pkt(0xB8, b[0:12]), pkt(0xB9, b[12:24]), pkt(0xBA, b[24:34]),
    ]


def enc_icna_half(taps, trailer):
    out = [0] * 16
    for k in range(5):
        a = min(2047, max(0, taps[2 * k]))
        b = min(2047, max(0, taps[2 * k + 1]))
        out[3 * k] = (((b >> 8) & 0x0F) << 4) | ((a >> 8) & 0x0F)
        out[3 * k + 1] = a & 0xFF
        out[3 * k + 2] = b & 0xFF
    out[15] = trailer
    return out


def dec_icna_half(buf):
    taps = [0] * 10
    for k in range(5):
        hi = buf[3 * k]
        taps[2 * k] = ((hi & 0x0F) << 8) | buf[3 * k + 1]
        taps[2 * k + 1] = (((hi >> 4) & 0x0F) << 8) | buf[3 * k + 2]
    return taps


def build_top_gamma_cmds(r, g, b):
    return [
        pkt_bytes(0x9C, [0xA5, 0xA5]),
        pkt_bytes(0xFD, [0x5A, 0x5A]),
        pkt_bytes(0x9F, [0x0A]),
        pkt_bytes(0xB9, enc_icna_half(r[0:10], 0x00)),
        pkt_bytes(0xBA, enc_icna_half(r[10:20], 0x88)),
        pkt_bytes(0xBB, enc_icna_half(g[0:10], 0x00)),
        pkt_bytes(0xBC, enc_icna_half(g[10:20], 0x88)),
        pkt_bytes(0xBD, enc_icna_half(b[0:10], 0x00)),
        pkt_bytes(0xBE, enc_icna_half(b[10:20], 0x88)),
        pkt_bytes(0x9F, [0x00]),
    ]


def cmds_to_dt_bytes(cmds):
    out = bytearray()
    for c in cmds:
        out.extend(int(tok, 16) for tok in c.split())
    return bytes(out)


class LiveTunerApp:
    def __init__(self, root):
        self.root = root
        root.title("Thor Rescreen — Live Gamma Tuner")
        root.geometry("620x920")

        self.busy = False
        self.pending_job = None
        self.is_top = False
        self.save_dir = BASE_DIR
        self.auto_var = tk.BooleanVar(value=True)

        keys = [
            "master",
            "r_low", "r_mid", "r_high", "r_white",
            "g_low", "g_mid", "g_high", "g_white",
            "b_low", "b_mid", "b_high", "b_white",
        ]
        self.vals_bottom = {
            "master": 75,
            "r_low": 44, "r_mid": 48, "r_high": 51, "r_white": 51,
            "g_low": 29, "g_mid": 40, "g_high": 50, "g_white": 51,
            "b_low": 36, "b_mid": 44, "b_high": 51, "b_white": 52,
        }
        self.vals_top = {k: 75 for k in keys}
        self.vars = {k: tk.IntVar(value=self.vals_bottom[k]) for k in keys}

        frame = ttk.Frame(root, padding=12)
        frame.pack(fill="both", expand=True)

        tab_row = ttk.Frame(frame)
        tab_row.grid(row=0, column=0, columnspan=2, sticky="ew", pady=(0, 8))
        self.btn_bottom = ttk.Button(tab_row, text="Bottom (CH13726A)", command=lambda: self.switch_tab(False))
        self.btn_bottom.pack(side="left", expand=True, fill="x", padx=3)
        self.btn_top = ttk.Button(tab_row, text="Top (ICNA3520)", command=lambda: self.switch_tab(True))
        self.btn_top.pack(side="left", expand=True, fill="x", padx=3)

        self.canvas = tk.Canvas(frame, width=580, height=200, bg="#141418", highlightthickness=1, highlightbackground="#333")
        self.canvas.grid(row=1, column=0, columnspan=2, pady=(0, 8))

        sections = [
            ("Master Brightness", [("Master Brightness", "master")]),
            ("White", [("Red White", "r_white"), ("Green White", "g_white"), ("Blue White", "b_white")]),
            ("Red", [("Red Low", "r_low"), ("Red Mid", "r_mid"), ("Red High", "r_high")]),
            ("Green", [("Green Low", "g_low"), ("Green Mid", "g_mid"), ("Green High", "g_high")]),
            ("Blue", [("Blue Low", "b_low"), ("Blue Mid", "b_mid"), ("Blue High", "b_high")]),
        ]

        r_idx = 2
        for sec_i, (sec_title, items) in enumerate(sections):
            if sec_i > 0:
                ttk.Separator(frame, orient="horizontal").grid(row=r_idx, column=0, columnspan=2, sticky="ew", pady=4)
                r_idx += 1
            ttk.Label(frame, text=sec_title, font=("TkDefaultFont", 9, "bold")).grid(row=r_idx, column=0, columnspan=2, sticky="w")
            r_idx += 1
            for label, key in items:
                ttk.Label(frame, text=label, width=20).grid(row=r_idx, column=0, sticky="w", pady=1)
                s = tk.Scale(
                    frame, from_=1, to=100, resolution=1, orient="horizontal",
                    variable=self.vars[key], length=350, showvalue=True,
                    command=lambda _v, k=key: self.on_slider(k)
                )
                s.grid(row=r_idx, column=1, sticky="ew", padx=6)
                s.bind("<ButtonRelease-1>", self.on_release)
                r_idx += 1

        ttk.Separator(frame, orient="horizontal").grid(row=r_idx, column=0, columnspan=2, sticky="ew", pady=6)
        r_idx += 1

        ttk.Checkbutton(
            frame, text="Auto-apply on slider release", variable=self.auto_var
        ).grid(row=r_idx, column=0, columnspan=2, sticky="w", pady=2)
        r_idx += 1

        ttk.Separator(frame, orient="horizontal").grid(row=r_idx, column=0, columnspan=2, sticky="ew", pady=6)
        r_idx += 1

        self.btns1 = ttk.Frame(frame)
        self.btns1.grid(row=r_idx, column=0, columnspan=2, pady=3, sticky="ew")
        self.btn_init = ttk.Button(self.btns1, text="Init 120Hz (B9 00)", command=self.init_120hz)
        self.btn_init.pack(side="left", padx=3)
        ttk.Button(self.btns1, text="Apply", command=self.apply_curve).pack(side="left", padx=3)
        ttk.Button(self.btns1, text="Load .sh", command=self.load_saved_sh).pack(side="left", padx=3)
        ttk.Button(self.btns1, text="Stock (75)", command=self.reset_stock_sliders).pack(side="left", padx=3)
        r_idx += 1

        self.btns2 = ttk.Frame(frame)
        self.btns2.grid(row=r_idx, column=0, columnspan=2, pady=3, sticky="ew")
        self.btn_restore = ttk.Button(self.btns2, text="Restore 60Hz", command=self.restore_60hz)
        self.btn_restore.pack(side="left", padx=3)
        ttk.Button(self.btns2, text="Save .sh", command=self.save_sh).pack(side="left", padx=3)
        ttk.Button(self.btns2, text="Save Folder", command=self.choose_folder).pack(side="left", padx=3)
        self.btn_bake = ttk.Button(self.btns2, text="Bake DTBO", command=self.bake_dtbo)
        self.btn_bake.pack(side="left", padx=3)
        r_idx += 1

        self.status = ttk.Label(frame, text="Ready. Click 'Init 120Hz (B9 00)' first if just booted.")
        self.status.grid(row=r_idx, column=0, columnspan=2, sticky="w", pady=4)

        self.switch_tab(False)

    def active_dict(self):
        return self.vals_top if self.is_top else self.vals_bottom

    def switch_tab(self, top):
        self.is_top = top
        self.btn_bottom.state(["disabled"] if not top else ["!disabled"])
        self.btn_top.state(["disabled"] if top else ["!disabled"])
        for w in (self.btn_init, self.btn_restore, self.btn_bake):
            if top:
                w.pack_forget()
            elif not w.winfo_ismapped():
                w.pack(side="left", padx=3)
        cur = self.active_dict()
        for k, v in cur.items():
            self.vars[k].set(v)
        self.draw_curves()
        self.status.config(
            text="Top (ICNA3520 / DSI-1): 75 = Stock." if top else "Bottom (CH13726A / DSI-2): 75 = Stock."
        )

    def on_slider(self, key):
        self.active_dict()[key] = self.vars[key].get()
        self.draw_curves()

    def s(self, key):
        return self.vars[key].get() / 75.0

    def current_curves(self):
        m = self.s("master")
        if self.is_top:
            r = scale_top_3pt(ICNA_STOCK, self.s("r_low"), self.s("r_mid"), self.s("r_high"), self.s("r_white"), m)
            g = scale_top_3pt(ICNA_STOCK, self.s("g_low"), self.s("g_mid"), self.s("g_high"), self.s("g_white"), m)
            b = scale_top_3pt(ICNA_STOCK, self.s("b_low"), self.s("b_mid"), self.s("b_high"), self.s("b_white"), m)
        else:
            r = scale_bottom_4pt(R60, self.s("r_low"), self.s("r_mid"), self.s("r_high"), self.s("r_white"), m)
            g = scale_bottom_4pt(G60, self.s("g_low"), self.s("g_mid"), self.s("g_high"), self.s("g_white"), m)
            b = scale_bottom_4pt(B60, self.s("b_low"), self.s("b_mid"), self.s("b_high"), self.s("b_white"), m)
        return r, g, b

    def draw_curves(self):
        c = self.canvas
        c.delete("all")
        w, h, pad = 580, 200, 18
        for frac in (0.25, 0.5, 0.75):
            y = h - pad - frac * (h - 2 * pad)
            c.create_line(pad, y, w - pad, y, fill="#24242c")
        x_mid = pad + 0.5 * (w - 2 * pad)
        c.create_line(x_mid, pad, x_mid, h - pad, fill="#2a2a36", dash=(2, 4))

        max_v = 2047.0 if self.is_top else 1023.0
        denom = 19.0 if self.is_top else 33.0

        def pts(arr):
            out = []
            for i, v in enumerate(arr):
                x = pad + (i / denom) * (w - 2 * pad)
                y = h - pad - (v / max_v) * (h - 2 * pad)
                out.extend((x, y))
            return out

        if self.is_top:
            top_stock_b = icna_to_brightness(ICNA_STOCK)
            for col in ("#552222", "#225522", "#223366"):
                c.create_line(*pts(top_stock_b), fill=col, dash=(3, 3), width=1)
            r, g, b = self.current_curves()
            for arr, col in ((icna_to_brightness(r), "#ff5555"), (icna_to_brightness(g), "#55dd55"), (icna_to_brightness(b), "#5599ff")):
                c.create_line(*pts(arr), fill=col, width=2)
        else:
            for arr, col in ((R60, "#552222"), (G60, "#225522"), (B60, "#223366")):
                c.create_line(*pts(arr), fill=col, dash=(3, 3), width=1)
            r, g, b = self.current_curves()
            for arr, col in ((r, "#ff5555"), (g, "#55dd55"), (b, "#5599ff")):
                c.create_line(*pts(arr), fill=col, width=2)

    def choose_folder(self):
        d = filedialog.askdirectory(initialdir=self.save_dir, title="Select .sh Save Folder")
        if d:
            self.save_dir = d
            self.status.config(text=f"Save folder: {d}")

    def load_saved_sh(self):
        path = filedialog.askopenfilename(
            initialdir=self.save_dir,
            title="Load Saved .sh Profile",
            filetypes=[("Shell scripts", "*.sh"), ("All files", "*.*")],
        )
        if not path:
            return
        self.save_dir = os.path.dirname(path)
        reg_bytes = {}
        with open(path, "r", encoding="utf-8") as f:
            for line in f:
                m = re.search(r'"([^"]+)"', line)
                if not m:
                    continue
                toks = [int(t, 16) for t in m.group(1).split()]
                if len(toks) > 8 and toks[0] == 0x39:
                    reg_bytes[toks[7]] = toks[8:]

        if self.is_top:
            if not all(r in reg_bytes for r in range(0xB9, 0xBF)):
                messagebox.showerror("Invalid .sh", "Selected .sh does not contain Top B9..BE packets.")
                return
            r = dec_icna_half(reg_bytes[0xB9]) + dec_icna_half(reg_bytes[0xBA])
            g = dec_icna_half(reg_bytes[0xBB]) + dec_icna_half(reg_bytes[0xBC])
            b = dec_icna_half(reg_bytes[0xBD]) + dec_icna_half(reg_bytes[0xBE])
            bs = icna_to_brightness(ICNA_STOCK)
            br, bg, bb = icna_to_brightness(r), icna_to_brightness(g), icna_to_brightness(b)
            scales = {
                "master": 1.0,
                "r_low": br[0] / bs[0], "r_mid": br[9] / bs[9], "r_high": br[9] / bs[9], "r_white": br[19] / bs[19],
                "g_low": bg[0] / bs[0], "g_mid": bg[9] / bs[9], "g_high": bg[9] / bs[9], "g_white": bg[19] / bs[19],
                "b_low": bb[0] / bs[0], "b_mid": bb[9] / bs[9], "b_high": bb[9] / bs[9], "b_white": bb[19] / bs[19],
            }
            cmds = build_top_gamma_cmds(r, g, b)
        else:
            if not all(r in reg_bytes for r in range(0xB2, 0xBB)):
                messagebox.showerror("Invalid .sh", "Selected .sh does not contain Bottom B2..BA packets.")
                return
            r = dec_10bit(reg_bytes[0xB2] + reg_bytes[0xB3] + reg_bytes[0xB4])
            g = dec_10bit(reg_bytes[0xB5] + reg_bytes[0xB6] + reg_bytes[0xB7])
            b = dec_10bit(reg_bytes[0xB8] + reg_bytes[0xB9] + reg_bytes[0xBA])
            scales = {
                "master": 1.0,
                "r_low": r[1] / R60[1], "r_mid": r[9] / R60[9], "r_high": r[19] / R60[19], "r_white": r[33] / R60[33],
                "g_low": g[1] / G60[1], "g_mid": g[9] / G60[9], "g_high": g[19] / G60[19], "g_white": g[33] / G60[33],
                "b_low": b[1] / B60[1], "b_mid": b[9] / B60[9], "b_high": b[19] / B60[19], "b_white": b[33] / B60[33],
            }
            cmds = build_bottom_gamma_cmds(r, g, b)

        cur = self.active_dict()
        for k, sc in scales.items():
            val = max(1, min(100, int(round(sc * 75.0))))
            cur[k] = val
            self.vars[k].set(val)

        self.draw_curves()
        if self.auto_var.get():
            self.send_cmds(cmds, TX_TOP if self.is_top else TX_BOTTOM, f"Loaded & applied {os.path.basename(path)}")
        else:
            self.status.config(text=f"Loaded {os.path.basename(path)}")

    def reset_stock_sliders(self):
        cur = self.active_dict()
        for k in cur:
            cur[k] = 75
            self.vars[k].set(75)
        self.draw_curves()
        if self.auto_var.get():
            self.apply_curve()
        else:
            self.status.config(text="Sliders reset to stock (75)")

    def on_release(self, _evt=None):
        self.draw_curves()
        if self.auto_var.get():
            self.apply_curve()

    def send_cmds(self, cmds, tx_path, msg):
        if self.busy:
            self.pending_job = (cmds, tx_path, msg)
            return
        self.busy = True
        self.status.config(text=msg)

        def worker():
            script = "; ".join(f'echo "{c}" > {tx_path}' for c in cmds)
            proc = subprocess.run(["adb", "shell", f"su -c '{script}'"], capture_output=True, text=True)

            def done():
                self.busy = False
                if proc.returncode == 0:
                    self.status.config(text=f"OK: {msg}")
                else:
                    self.status.config(text=f"Error ({proc.returncode}): {proc.stderr.strip()}")
                if self.pending_job is not None:
                    nxt = self.pending_job
                    self.pending_job = None
                    self.send_cmds(*nxt)

            self.root.after(0, done)

        threading.Thread(target=worker, daemon=True).start()

    def apply_curve(self):
        r, g, b = self.current_curves()
        if self.is_top:
            self.send_cmds(build_top_gamma_cmds(r, g, b), TX_TOP, "Applied Top (ICNA3520) curve")
        else:
            self.send_cmds(build_bottom_gamma_cmds(r, g, b), TX_BOTTOM, "Applied live F0=52 curve")

    def init_120hz(self):
        r, g, b = self.current_curves()
        cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
        ] + build_bottom_gamma_cmds(r, g, b) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        self.send_cmds(cmds, TX_BOTTOM, "Initialized 120Hz (B9 00) + curve")

    def restore_60hz(self):
        cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x11",
        ] + build_bottom_gamma_cmds(R60, G60, B60) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        self.send_cmds(cmds, TX_BOTTOM, "Restored 60Hz (B9 11) + stock curve")

    def save_sh(self):
        default_name = "apply_top_curve.sh" if self.is_top else "apply_120hz_fix.sh"
        path = filedialog.asksaveasfilename(
            initialdir=self.save_dir,
            initialfile=default_name,
            defaultextension=".sh",
            filetypes=[("Shell scripts", "*.sh")],
            title="Save .sh Profile",
        )
        if not path:
            return
        self.save_dir = os.path.dirname(path)
        r, g, b = self.current_curves()
        if self.is_top:
            tx = TX_TOP
            cmds = build_top_gamma_cmds(r, g, b)
        else:
            tx = TX_BOTTOM
            cmds = [
                "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
                "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
                "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
            ] + build_bottom_gamma_cmds(r, g, b) + [
                "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
            ]
        lines = ["#!/system/bin/sh", f"TX={tx}"] + [f'echo "{c}" > "$TX"' for c in cmds]
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(lines) + "\n")
        self.status.config(text=f"Saved {os.path.basename(path)}")
        messagebox.showinfo("Saved", f"Saved to:\n{path}")

    def bake_dtbo(self):
        r, g, b = self.current_curves()
        bypass_cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
        ] + build_bottom_gamma_cmds(r, g, b) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        ram_cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x11",
        ] + build_bottom_gamma_cmds(R60, G60, B60) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        bypass_bytes = cmds_to_dt_bytes(bypass_cmds)
        ram_bytes = cmds_to_dt_bytes(ram_cmds)

        dtsi_path = os.path.join(BASE_DIR, "dtbo_patch_commands.dtsi")
        with open(dtsi_path, "w", encoding="utf-8") as f:
            f.write("qcom,mdss-dsi-bypass-ram-command = [" + " ".join(f"{x:02x}" for x in bypass_bytes) + "];\n")
            f.write("qcom,mdss-dsi-ram-command = [" + " ".join(f"{x:02x}" for x in ram_bytes) + "];\n")

        slot = subprocess.run(["adb", "shell", "getprop ro.boot.slot_suffix"], capture_output=True, text=True).stdout.strip()
        part = f"/dev/block/bootdevice/by-name/dtbo{slot}"
        stock_img = os.path.join(BASE_DIR, f"dtbo_stock{slot}.img")
        patched_img = os.path.join(BASE_DIR, f"dtbo_patched{slot}.img")

        pull_cmd = f"dd if={part} of=/data/local/tmp/dtbo_stock.img && chmod 644 /data/local/tmp/dtbo_stock.img"
        p1 = subprocess.run(["adb", "shell", f"su -c '{pull_cmd}'"], capture_output=True, text=True)
        p2 = subprocess.run(["adb", "pull", "/data/local/tmp/dtbo_stock.img", stock_img], capture_output=True, text=True)
        if p1.returncode != 0 or p2.returncode != 0 or not os.path.exists(stock_img):
            messagebox.showinfo(
                "DTSI Saved (ADB DTBO Pull Skipped)",
                f"Saved DTSI snippet to:\n{dtsi_path}\n\nCould not pull {part} from device."
            )
            return

        with open(stock_img, "rb") as f:
            raw_dtbo = f.read()
        try:
            patched_dtbo, replaced = dtbo_baker.patch_dtbo_image(raw_dtbo, bypass_bytes, ram_bytes)
        except Exception as e:
            messagebox.showerror("DTBO Patch Error", f"Saved DTSI to {dtsi_path}, but DTBO patch failed:\n{e}")
            return

        with open(patched_img, "wb") as f:
            f.write(patched_dtbo)

        self.status.config(text=f"Baked DTBO ({replaced} props patched): {os.path.basename(patched_img)}")
        messagebox.showinfo(
            "DTBO Baked (Not Flashed)",
            f"Backup saved:\n{stock_img}\n\n"
            f"Patched DTBO ({replaced} properties updated):\n{patched_img}\n\n"
            f"DTSI snippet:\n{dtsi_path}\n\n"
            f"To flash manually:\nadb reboot bootloader\nfastboot flash dtbo{slot} \"{patched_img}\""
        )


if __name__ == "__main__":
    root = tk.Tk()
    LiveTunerApp(root)
    root.mainloop()
