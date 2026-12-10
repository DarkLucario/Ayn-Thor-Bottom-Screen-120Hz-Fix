# Thor Rescreen - Oled Panel Controller
Top Panel (ICNA3520) Bottom Panel (CH13726A)

![Version](https://img.shields.io/badge/version-0.4-blue)
![License](https://img.shields.io/badge/license-MIT-green)
> This project was developed with AI assistance. Review results before relying on them, and report problems on the Issue Tracker.

Thor Rescreen — Summary

Thor Rescreen (com.thor.fix120hz) is a pure-Rust (std + JNI) Android display gamma tuner for the AYN Thor's Top (ICNA3520 / DSI-1) and Bottom (CH13726A / DSI-2) AMOLED panels, with full touch and controller/D-pad support. The Live Editor requires root access, the script method does not.

Panel Controls & Curve Structure

All controls use a 1–100 scale where 75 = Stock (1.000) — values below 75 darken and values above 75 brighten. Both panels have Master Brightness and separate Red, Green, and Blue White controls. The Bottom panel also exposes Low, Mid, and High controls for each color; the Top panel exposes Low and Mid controls because its calibrated curve uses three anchors.

Master Brightness: Scales the entire curve uniformly.
Whites (separated): Red White, Green White, Blue White (peak white: tap 33 on Bottom / brightness index 19 on Top).
Reds: Red Low, Red Mid, Red High
Greens: Green Low, Green Mid, Green High
Blues: Blue Low, Blue Mid, Blue High
Bottom (CH13726A, 34 taps 0..33): Smooth raised-cosine blend across Low (tap 1) → Mid (tap 9) → High (tap 19) → White (tap 33) (tap 0 fixed at 0).
Top (ICNA3520, 20 taps 0..19): Hardware registers (`9f=0x0a`, `0xb9..0xbe`) are converted into non-inverted brightness space (`2047 - reg[19 - j]`). Its curve blends across Low (tap 0) → Mid (tap 9) → White (tap 19). The Top panel does not show a High control because its curve uses no separate High anchor.
Stock Settings & 120 Hz Defaults
Stock (75 on all sliders):
Tapping Stock resets all sliders on the active tab to 75 (1.000 stock factory curve: R60/G60/B60 on Bottom, ICNA_STOCK on Top).
Bottom 120 Hz Fix Defaults:
Master = 75 | Whites = 51 / 51 / 52 | Reds = 44 / 48 / 51 | Greens = 29 / 40 / 50 | Blues = 36 / 44 / 51
Corrects the green tint and brightness jump caused by switching CH13726A into 120 Hz (B9 00) mode.


Non-Flash vs. Flash DTBO (and Reboots)
Non-Flash (Live DSI Commands & .sh Scripts):
Init 120Hz, Apply, Restore 60Hz, Save .sh, and Save Top .sh send MIPI-DSI packets directly to /sys/kernel/debug/dri/0/DSI-2/tx_cmd (Bottom) or DSI-1/tx_cmd (Top) with root (su).
Takes effect immediately with no reboot and no partition changes.
Does not persist across reboots or screen sleep/wake: when the panel powers off/on, the kernel's device-tree commands re-run, so you need to tap Init 120Hz (or re-run /data/local/tmp/apply_120hz_fix.sh / /data/local/tmp/apply_top_curve.sh) again.
Flash DTBO (Persistent Bottom Panel Fix):
Bake DTBO pulls the active dtbo slot (dtbo_stock.img) and patches qcom,mdss-dsi-bypass-ram-command (120 Hz init + your tuned curve) and qcom,mdss-dsi-ram-command (60 Hz stock) into dtbo_patched.img.
Flash DTBO writes dtbo_patched.img to /dev/block/bootdevice/by-name/dtbo<slot>. A reboot is required for the flashed DTBO to take effect, after which it persists across reboots and sleep/wake cycles.
Reflash Stock (inside the Flash DTBO dialog) flashes dtbo_stock.img back to the active dtbo slot to undo the DTBO patch (reboot required).
Warning: Flashing DTBO

Flashing a dtbo partition carries risk. A bad, corrupted, or incompatible DTBO image can cause a bootloop or blank screen (soft-brick).

Only flash if your bootloader is unlocked and you know how to recover via fastboot.
Back up dtbo_stock.img off-device before flashing so you can restore it from bootloader mode if needed: fastboot flash dtbo_<slot> dtbo_stock.img
System 120 Hz / 60 Hz Toggle Limitation
The stock Android 120 Hz / 60 Hz display toggle cannot properly regulate switching the bottom panel back to 60 Hz once the 120 Hz mode (B9 00) or patched DTBO is active.
To return the bottom screen to 60 Hz:
Temporarily (until reboot/sleep): Tap Restore 60Hz in the app.
Permanently: Open Flash DTBO → Reflash Stock, then reboot.

Fix for the **green tint** and **brightness jump** on the AYN Thor's secondary (bottom) 3.92" 1080×1240 AMOLED panel (`ChipWealth CH13726A`) when running in **120 Hz RAM-bypass mode (`B9 00`)**.

## How It Works

- On `F0 50`, register `0xB9` controls internal frame RAM (`B9 11` = internal GRAM enabled, neutral grays but capped at ~63 Hz physical refresh; `B9 00` = RAM bypass, true 120 Hz physical refresh but uncalibrated 60 Hz gamma causes a green cast and higher brightness).
- On `F0 52`, registers `B2–B4` (Red), `B5–B7` (Green), and `B8–BA` (Blue) hold the DDIC's **34-tap 10-bit per-channel gamma curves** (packed as 1 byte of 2-bit MSBs + 4 low bytes per 4 taps).
- By writing `B9 00` along with a re-scaled 120 Hz `F0 52` gamma table directly over `/sys/kernel/debug/dri/0/DSI-2/tx_cmd`, the panel runs at **true 120 Hz** with calibrated gray/white balance and matched brightness—no host-side LUTs required.

On the AYN Thor's secondary (bottom) 3.92" 1080×1240 AMOLED panel (ChipWealth CH13726A, DSI-2), stock firmware exposes two RAM-mode commands under F0 50:

B9 11 enables internal frame RAM—keeping neutral colors, but capping the panel's physical refresh rate at ~63 Hz.
B9 00 bypasses internal frame RAM—unlocking true 120 Hz physical scanout, but running the 60 Hz OTP gamma calibration at half the frame period (8.33 ms vs 16.67 ms), which causes a green tint in dark grays and a noticeable brightness jump.
How This Fix Solves It (Natively in the DDIC)

Unlocks the CH13726A Gamma Bank (F0 52): Using live MIPI-DSI readback (/sys/kernel/debug/dri/0/DSI-2/rx_cmd with the full 7-byte Qualcomm packet header) and tx_cmd, we mapped the panel's 34-tap 10-bit per-channel RGB gamma registers on F0 52:

Red: 0xB2–0xB4
Green: 0xB5–0xB7
Blue: 0xB8–0xBA (Each 4 taps are packed as 1 byte of 2-bit MSBs + 4 low bytes.)

Balances 120 Hz Color & Brightness Without Host LUTs: apply_120hz_fix.sh switches the panel to B9 00 (true 120 Hz) and writes a proportionally re-scaled 34-tap F0 52 gamma table directly into the DDIC, neutralizing the dark-gray green cast and matching 60 Hz brightness/white balance at true 120 Hz. restore_60hz.sh restores B9 11 and the stock 60 Hz F0 52 values.

Live Tuning & Permanent DTBO Baking (live_tuner.py + dtbo_baker.py):

Live Tuner: Provides Master Brightness and Low / Mid / High / White R/G/B sliders with a live curve preview. Bottom and Top slider values, selected panel, and live-apply preference are saved locally and restored when the app reopens. Before sending panel commands, the app checks that root was granted and that the selected panel command interface exists and is writable.
Save / Load .sh: Save opens Android's system file picker so the script can be placed in Downloads or another shared folder visible to regular file explorers. Load previews the filename, target panel, and slider values, then lets you apply the profile or load it into the sliders without immediately sending display commands.
Bake / Flash DTBO: Bake identifies the active A/B slot, checks the partition size, validates a full stock backup, and rejects a patch unless both panel command properties were updated. Flash rechecks the active slot, partition size, backup, and image before writing. Export the stock backup off-device before flashing so it is available for fastboot recovery.
