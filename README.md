# thor-120hz (Pure Rust for Android)

Zero-dependency (`std`-only) pure-Rust Android CLI & APK for the AYN Thor's CH13726A bottom panel 120 Hz RAM-bypass (`B9 00`) gamma fix and DTBO baking. See `GAMMA_MAPPING.md` for the full `F0 50` / `F0 52` (`B2–BA`) register map and 10-bit packing format.

## Build (aarch64-linux-android)

```powershell
cargo build --target aarch64-linux-android --release
```

Output binary: `target/aarch64-linux-android/release/thor-120hz`

## Install & Run on Thor (Rooted)

```powershell
adb push target/aarch64-linux-android/release/thor-120hz /data/local/tmp/thor-120hz
adb shell "chmod 755 /data/local/tmp/thor-120hz"
```

### Commands

```sh
# Enable 120Hz (B9 00) + apply saved /data/local/tmp/apply_120hz_fix.sh (or built-in default)
su -c '/data/local/tmp/thor-120hz init'

# Live-update F0=52 gamma curve without screen-off flicker
su -c '/data/local/tmp/thor-120hz apply'

# Custom 3-point tuning (Low=tap 1, Mid=tap 17, High=tap 33) and save .sh
su -c '/data/local/tmp/thor-120hz tune --master 0.95 --g-low 0.38 --b-low 0.47 --save /data/local/tmp/apply_120hz_fix.sh'

# Restore stock 60Hz (B9 11 + stock F0=52)
su -c '/data/local/tmp/thor-120hz restore-60hz'

# Bake into a pulled DTBO image (pure-Rust FDT/DTBO rebuilder)
su -c 'dd if=/dev/block/bootdevice/by-name/dtbo_a of=/data/local/tmp/dtbo_stock.img'
su -c '/data/local/tmp/thor-120hz bake-dtbo /data/local/tmp/dtbo_stock.img /data/local/tmp/dtbo_patched.img --dtsi /data/local/tmp/dtbo_patch.dtsi'
```
