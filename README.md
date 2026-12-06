# AYN Thor 120 Hz Bottom Panel Fix (CH13726A)

![Version](https://img.shields.io/badge/version-0.1-blue)
![License](https://img.shields.io/badge/license-MIT-green)
<a href="https://buymeacoffee.com/darklucario"><img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-FFDD00?logo=buymeacoffee&logoColor=black" alt="Buy Me a Coffee"></a>

Fix for the **green tint** and **brightness jump** on the AYN Thor's secondary (bottom) 3.92" 1080×1240 AMOLED panel (`ChipWealth CH13726A`) when running in **120 Hz RAM-bypass mode (`B9 00`)**.

> **AI-assisted disclaimer:** this was built with substantial help from AI coding assistants. AI tools helped write and review much of the code, documentation, release notes and promo material. The maintainer directed the work, and tested the results on a real device. Expect bugs, check results before relying on them, and report problems on the Issue Tracker.

## How It Works

- On `F0 50`, register `0xB9` controls internal frame RAM (`B9 11` = internal GRAM enabled, neutral grays but capped at ~63 Hz physical refresh; `B9 00` = RAM bypass, true 120 Hz physical refresh but uncalibrated 60 Hz gamma causes a green cast and higher brightness).
- On `F0 52`, registers `B2–B4` (Red), `B5–B7` (Green), and `B8–BA` (Blue) hold the DDIC's **34-tap 10-bit per-channel gamma curves** (packed as 1 byte of 2-bit MSBs + 4 low bytes per 4 taps).
- By writing `B9 00` along with a re-scaled 120 Hz `F0 52` gamma table directly over `/sys/kernel/debug/dri/0/DSI-2/tx_cmd`, the panel runs at **true 120 Hz** with calibrated gray/white balance and matched brightness—no host-side LUTs required.

## Requirements

- **Rooted AYN Thor** (Android) with `/sys/kernel/debug/dri/0/DSI-2/tx_cmd` available.
- **ADB** on your PC (`adb` in `PATH`).
- **Python 3** with `tkinter` (included with standard Windows Python) if you want to use `live_tuner.py`.

## Files

- `apply_120hz_fix.sh` — Applies `B9 00` (true 120 Hz) and the calibrated `F0 52` `B2–BA` gamma curves to `DSI-2`.
- `restore_60hz.sh` — Restores `B9 11` and the stock 60 Hz `F0 52` `B2–BA` gamma curves.
- `live_tuner.py` — Live GUI tuner with **Master Brightness**, **Low Gray (tap 1)**, **Mid Gray (tap 17)**, and **High/White (tap 33)** R/G/B sliders, a live 34-tap curve preview, **Load Saved `.sh`**, **Stock Sliders**, **Restore 60Hz Stock**, **Save `.sh`**, and **Bake to DTBO**.
- `dtbo_baker.py` — Pure-Python FDT and Qualcomm DTBO image patcher used by `Bake to DTBO`.

## Quick Start

### 1. Apply the pre-tuned 120 Hz fix
```powershell
adb push apply_120hz_fix.sh /data/local/tmp/apply_120hz_fix.sh
adb shell "su -c 'sh /data/local/tmp/apply_120hz_fix.sh'"
```

### 2. Tune live on your own panel
Panels vary slightly unit-to-unit. To dial in your own Low/Mid/High gray and brightness balance in real time:
```powershell
python live_tuner.py
```
1. Click **Init 120Hz (B9 00)** if you just booted or woke the screen.
2. Adjust the sliders (auto-applies on release).
3. Click **Save .sh** to overwrite `apply_120hz_fix.sh` with your custom curve.

### 3. Restore stock 60 Hz
```powershell
adb push restore_60hz.sh /data/local/tmp/restore_60hz.sh
adb shell "su -c 'sh /data/local/tmp/restore_60hz.sh'"
```

## Notes

- Writes to `tx_cmd` are **RAM-only** in the DDIC: a reboot or screen-off/wake cycle that re-runs the panel init sequence will reset `B9` and `F0 52` back to stock defaults.
- To run `apply_120hz_fix.sh` on boot via Magisk, place a copy in `/data/adb/service.d/` (`chmod 755`) with a `sleep 15` at the top so `DSI-2` is initialized first.
