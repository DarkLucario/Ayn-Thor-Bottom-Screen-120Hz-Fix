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

Live Tuner: Provides Master Brightness and Low / Mid / High Gray (taps 1, 17, 33) R/G/B sliders with a live 34-tap curve preview that pushes updates over ADB in real time without screen-off flicker.
Save / Load .sh: Exports or reloads your custom curve in apply_120hz_fix.sh.
Bake to DTBO: Exports a .dtsi snippet and rebuilds a patched dtbo_patched<slot>.img (backing up dtbo_stock<slot>.img first) so the F0 52 gamma tables can be flashed permanently into qcom,mdss-dsi-bypass-ram-command and qcom,mdss-dsi-ram-command.
