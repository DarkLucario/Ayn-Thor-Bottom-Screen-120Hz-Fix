# Thor Rescreen release 0.4

This release contains the Android app and helper tools for the AYN Thor display panels.

## Files

- `ThorRescreen.apk` — app for editing the top and bottom panel color curves.
- `apply_120hz_fix.sh` — applies the calibrated 120 Hz profile to the bottom panel.
- `restore_60hz.sh` — restores the bottom panel's stock 60 Hz profile.
- `live_tuner.py` — desktop live tuner with `.sh` profile save/load.
- `dtbo_baker.py` — DTBO image patching support.
- `GAMMA_MAPPING.md` — bottom panel register and gamma curve reference.
- `LICENSE` — MIT license.

## Install

Copy `ThorRescreen.apk` to the device, open it in an Android file explorer, and install it. Android may ask you to allow installs from that file explorer.

## Requirements

Live panel commands and shell scripts require root access and the relevant panel command interface. Save and Load `.sh` profiles use Android's system file picker, so profiles can be stored in shared folders such as Downloads and opened with regular file explorers. The desktop tuner requires Python 3 and Tkinter.

## Apply the bottom panel profile with ADB

```powershell
adb push apply_120hz_fix.sh /data/local/tmp/apply_120hz_fix.sh
adb shell "su -c 'sh /data/local/tmp/apply_120hz_fix.sh'"
```

To restore stock 60 Hz:

```powershell
adb push restore_60hz.sh /data/local/tmp/restore_60hz.sh
adb shell "su -c 'sh /data/local/tmp/restore_60hz.sh'"
```

Script changes are in memory and may reset after reboot or screen sleep/wake.
