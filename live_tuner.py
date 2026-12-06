"""Live GUI tuner for AYN Thor CH13726A 120Hz Low/Mid/High Gray & White curves over ADB."""
import math
import os
import re
import subprocess
import threading
import tkinter as tk
from tkinter import ttk, messagebox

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

TX = "/sys/kernel/debug/dri/0/DSI-2/tx_cmd"
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
OUT_SH = os.path.join(BASE_DIR, "apply_120hz_fix.sh")


def scale_curve_3pt(stock, low_s, mid_s, high_s, master=1.0):
    out = [0]
    for i in range(1, len(stock)):
        if i <= 17:
            u = (i - 1) / 16.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (low_s + (mid_s - low_s) * w) * master
        else:
            u = (i - 17) / 16.0
            w = 0.5 - 0.5 * math.cos(math.pi * u)
            s = (mid_s + (high_s - mid_s) * w) * master
        v = int(round(stock[i] * s))
        v = max(out[-1], min(1023, v))
        out.append(v)
    return out


def enc(taps):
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


def dec_taps(buf):
    taps = []
    for i in range(0, len(buf), 5):
        msb = buf[i]
        for j in range(1, min(5, len(buf) - i)):
            lo = buf[i + j]
            hi = (msb >> (2 * (j - 1))) & 0x03
            taps.append((hi << 8) | lo)
    return taps


def pkt(reg, taps):
    s = enc(taps)
    dlen = len(s.split()) + 1
    return f"0x39 0x01 0x00 0x00 0x00 0x00 0x{dlen:02x} 0x{reg:02x} {s}"


def build_gamma_cmds(r, g, b):
    return [
        "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x52",
        pkt(0xB2, r[0:12]), pkt(0xB3, r[12:24]), pkt(0xB4, r[24:34]),
        pkt(0xB5, g[0:12]), pkt(0xB6, g[12:24]), pkt(0xB7, g[24:34]),
        pkt(0xB8, b[0:12]), pkt(0xB9, b[12:24]), pkt(0xBA, b[24:34]),
    ]


def cmds_to_dt_bytes(cmds):
    out = bytearray()
    for c in cmds:
        out.extend(int(tok, 16) for tok in c.split())
    return bytes(out)


class LiveTunerApp:
    def __init__(self, root):
        self.root = root
        root.title("AYN Thor CH13726A Live 120Hz Gamma & Brightness Tuner")
        root.geometry("620x820")

        self.busy = False
        self.auto_var = tk.BooleanVar(value=True)

        self.vars = {
            "master": tk.DoubleVar(value=1.000),
            "r_low":  tk.DoubleVar(value=0.580),
            "r_mid":  tk.DoubleVar(value=0.674),
            "r_high": tk.DoubleVar(value=0.680),
            "g_low":  tk.DoubleVar(value=0.390),
            "g_mid":  tk.DoubleVar(value=0.662),
            "g_high": tk.DoubleVar(value=0.680),
            "b_low":  tk.DoubleVar(value=0.479),
            "b_mid":  tk.DoubleVar(value=0.682),
            "b_high": tk.DoubleVar(value=0.695),
        }

        frame = ttk.Frame(root, padding=12)
        frame.pack(fill="both", expand=True)

        sliders = [
            ("Master Brightness",      "master", 0.30, 1.40, 0.005),
            ("Red Low Gray (tap 1)",   "r_low",  0.15, 1.10, 0.005),
            ("Red Mid Gray (tap 17)",  "r_mid",  0.20, 1.10, 0.005),
            ("Red High/White (33)",    "r_high", 0.30, 1.10, 0.005),
            ("Green Low Gray (tap 1)", "g_low",  0.15, 1.10, 0.005),
            ("Green Mid Gray (tap 17)","g_mid",  0.20, 1.10, 0.005),
            ("Green High/White (33)",  "g_high", 0.30, 1.10, 0.005),
            ("Blue Low Gray (tap 1)",  "b_low",  0.15, 1.10, 0.005),
            ("Blue Mid Gray (tap 17)", "b_mid",  0.20, 1.10, 0.005),
            ("Blue High/White (33)",   "b_high", 0.30, 1.10, 0.005),
        ]

        for row, (label, key, lo, hi, res) in enumerate(sliders):
            ttk.Label(frame, text=label, width=24).grid(row=row, column=0, sticky="w", pady=2)
            s = tk.Scale(
                frame, from_=lo, to=hi, resolution=res, orient="horizontal",
                variable=self.vars[key], length=320, showvalue=True,
                command=lambda _v: self.draw_curves()
            )
            s.grid(row=row, column=1, sticky="ew", padx=6)
            s.bind("<ButtonRelease-1>", self.on_release)

        self.canvas = tk.Canvas(frame, width=580, height=210, bg="#141418", highlightthickness=1, highlightbackground="#333")
        self.canvas.grid(row=10, column=0, columnspan=2, pady=8)

        ttk.Checkbutton(
            frame, text="Auto-apply on slider release", variable=self.auto_var
        ).grid(row=11, column=0, columnspan=2, sticky="w", pady=4)

        btns1 = ttk.Frame(frame)
        btns1.grid(row=12, column=0, columnspan=2, pady=3, sticky="ew")
        ttk.Button(btns1, text="Init 120Hz (B9 00)", command=self.init_120hz).pack(side="left", padx=3)
        ttk.Button(btns1, text="Apply Curve", command=self.apply_curve).pack(side="left", padx=3)
        ttk.Button(btns1, text="Load Saved .sh", command=self.load_saved_sh).pack(side="left", padx=3)
        ttk.Button(btns1, text="Stock Sliders", command=self.reset_stock_sliders).pack(side="left", padx=3)

        btns2 = ttk.Frame(frame)
        btns2.grid(row=13, column=0, columnspan=2, pady=3, sticky="ew")
        ttk.Button(btns2, text="Restore 60Hz Stock", command=self.restore_60hz).pack(side="left", padx=3)
        ttk.Button(btns2, text="Save .sh", command=self.save_sh).pack(side="left", padx=3)
        ttk.Button(btns2, text="Bake to DTBO", command=self.bake_dtbo).pack(side="left", padx=3)

        self.status = ttk.Label(frame, text="Ready. Click 'Init 120Hz (B9 00)' first if just booted.")
        self.status.grid(row=14, column=0, columnspan=2, sticky="w", pady=4)

        self.draw_curves()

    def current_curves(self):
        m = self.vars["master"].get()
        r = scale_curve_3pt(R60, self.vars["r_low"].get(), self.vars["r_mid"].get(), self.vars["r_high"].get(), m)
        g = scale_curve_3pt(G60, self.vars["g_low"].get(), self.vars["g_mid"].get(), self.vars["g_high"].get(), m)
        b = scale_curve_3pt(B60, self.vars["b_low"].get(), self.vars["b_mid"].get(), self.vars["b_high"].get(), m)
        return r, g, b

    def draw_curves(self):
        c = self.canvas
        c.delete("all")
        w, h, pad = 580, 210, 18
        for frac in (0.25, 0.5, 0.75):
            y = h - pad - frac * (h - 2 * pad)
            c.create_line(pad, y, w - pad, y, fill="#24242c")
        x_mid = pad + (17 / 33.0) * (w - 2 * pad)
        c.create_line(x_mid, pad, x_mid, h - pad, fill="#2a2a36", dash=(2, 4))

        def pts(arr):
            out = []
            for i, v in enumerate(arr):
                x = pad + (i / 33.0) * (w - 2 * pad)
                y = h - pad - (v / 1023.0) * (h - 2 * pad)
                out.extend((x, y))
            return out

        for arr, col in ((R60, "#552222"), (G60, "#225522"), (B60, "#223366")):
            c.create_line(*pts(arr), fill=col, dash=(3, 3), width=1)

        r, g, b = self.current_curves()
        for arr, col in ((r, "#ff5555"), (g, "#55dd55"), (b, "#5599ff")):
            c.create_line(*pts(arr), fill=col, width=2)

    def load_saved_sh(self):
        if not os.path.exists(OUT_SH):
            messagebox.showerror("Not Found", f"No saved script found at:\n{OUT_SH}")
            return
        reg_bytes = {}
        with open(OUT_SH, "r", encoding="utf-8") as f:
            for line in f:
                m = re.search(r'"([^"]+)"', line)
                if not m:
                    continue
                toks = [int(t, 16) for t in m.group(1).split()]
                if len(toks) > 8 and toks[0] == 0x39 and 0xB2 <= toks[7] <= 0xBA:
                    reg_bytes[toks[7]] = toks[8:]
        if not all(r in reg_bytes for r in range(0xB2, 0xBB)):
            messagebox.showerror("Invalid .sh", "Saved .sh does not contain full B2..BA gamma packets.")
            return

        r = dec_taps(reg_bytes[0xB2] + reg_bytes[0xB3] + reg_bytes[0xB4])
        g = dec_taps(reg_bytes[0xB5] + reg_bytes[0xB6] + reg_bytes[0xB7])
        b = dec_taps(reg_bytes[0xB8] + reg_bytes[0xB9] + reg_bytes[0xBA])

        self.vars["master"].set(1.000)
        self.vars["r_low"].set(round(r[1] / R60[1], 3))
        self.vars["r_mid"].set(round(r[17] / R60[17], 3))
        self.vars["r_high"].set(round(r[33] / R60[33], 3))
        self.vars["g_low"].set(round(g[1] / G60[1], 3))
        self.vars["g_mid"].set(round(g[17] / G60[17], 3))
        self.vars["g_high"].set(round(g[33] / G60[33], 3))
        self.vars["b_low"].set(round(b[1] / B60[1], 3))
        self.vars["b_mid"].set(round(b[17] / B60[17], 3))
        self.vars["b_high"].set(round(b[33] / B60[33], 3))

        self.draw_curves()
        if self.auto_var.get():
            self.send_cmds(build_gamma_cmds(r, g, b), "Loaded & applied last saved .sh curve")
        else:
            self.status.config(text="Loaded last saved .sh curve into sliders")

    def reset_stock_sliders(self):
        for k in self.vars:
            self.vars[k].set(1.000)
        self.draw_curves()
        if self.auto_var.get():
            self.apply_curve()
        else:
            self.status.config(text="Sliders reset to stock (1.000)")

    def on_release(self, _evt=None):
        self.draw_curves()
        if self.auto_var.get():
            self.apply_curve()

    def send_cmds(self, cmds, msg):
        if self.busy:
            self.status.config(text="Busy sending previous update...")
            return
        self.busy = True
        self.status.config(text=msg)

        def worker():
            script = "; ".join(f'echo "{c}" > {TX}' for c in cmds)
            proc = subprocess.run(
                ["adb", "shell", f"su -c '{script}'"],
                capture_output=True, text=True
            )
            def done():
                self.busy = False
                if proc.returncode == 0:
                    self.status.config(text=f"OK: {msg}")
                else:
                    self.status.config(text=f"Error ({proc.returncode}): {proc.stderr.strip()}")
            self.root.after(0, done)

        threading.Thread(target=worker, daemon=True).start()

    def apply_curve(self):
        r, g, b = self.current_curves()
        self.send_cmds(build_gamma_cmds(r, g, b), "Applied live F0=52 curve")

    def init_120hz(self):
        r, g, b = self.current_curves()
        cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
        ] + build_gamma_cmds(r, g, b) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        self.send_cmds(cmds, "Initialized 120Hz (B9 00) + curve")

    def restore_60hz(self):
        cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x11",
        ] + build_gamma_cmds(R60, G60, B60) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        self.send_cmds(cmds, "Restored 60Hz (B9 11) + stock curve")

    def save_sh(self):
        r, g, b = self.current_curves()
        cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
        ] + build_gamma_cmds(r, g, b) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        lines = ["#!/system/bin/sh", f"TX={TX}"] + [f'echo "{c}" > "$TX"' for c in cmds]
        with open(OUT_SH, "w", encoding="utf-8", newline="\n") as f:
            f.write("\n".join(lines) + "\n")
        self.status.config(text=f"Saved {OUT_SH}")
        messagebox.showinfo("Saved", f"Saved to:\n{OUT_SH}")

    def bake_dtbo(self):
        r, g, b = self.current_curves()
        bypass_cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x00",
        ] + build_gamma_cmds(r, g, b) + [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x29 0x00",
        ]
        ram_cmds = [
            "0x05 0x01 0x00 0x00 0x00 0x00 0x02 0x28 0x00",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xf0 0x50",
            "0x39 0x01 0x00 0x00 0x00 0x00 0x02 0xb9 0x11",
        ] + build_gamma_cmds(R60, G60, B60) + [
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
