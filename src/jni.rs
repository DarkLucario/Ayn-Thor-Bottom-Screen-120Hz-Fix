//! Minimal zero-dependency JNI bridge for com.thor.fix120hz.MainActivity.

use std::ffi::{c_char, c_void, CStr, CString};
use std::fs;
use std::ptr;

use crate::dsi::{TOP_TX_CMD_PATH, TX_CMD_PATH};
use crate::dtbo::patch_dtbo_image;
use crate::gamma::{
    build_120hz_init_cmds, build_60hz_restore_cmds, build_gamma_cmds, build_icna_gamma_cmds,
    cmds_to_dt_bytes, format_tx_cmd, generate_curves, generate_icna_curves, icna_to_brightness,
    parse_sh_curves, parse_top_sh_curves, TuneParams, B60, G60, ICNA_STOCK, R60,
};

type JNIEnv = *mut *const JNINativeInterface;
type JObject = *mut c_void;
type JString = *mut c_void;
type JIntArray = *mut c_void;
type JDoubleArray = *mut c_void;
type JInt = i32;
type JDouble = f64;
type JBoolean = u8;
type JSize = i32;

// Standard JNI function table offsets (verified against NDK jni.h):
// NewStringUTF = 167, GetStringUTFChars = 169, ReleaseStringUTFChars = 170
// NewIntArray = 179, NewDoubleArray = 182
// SetIntArrayRegion = 211, SetDoubleArrayRegion = 214
#[repr(C)]
pub struct JNINativeInterface {
    _reserved: [*const c_void; 232],
}

unsafe fn new_jstring(env: JNIEnv, s: &str) -> JString {
    let table = *env as *const *const c_void;
    let f: unsafe extern "C" fn(JNIEnv, *const c_char) -> JString =
        std::mem::transmute(*table.add(167));
    let cstr = CString::new(s.replace('\0', "")).unwrap_or_else(|_| CString::new("").unwrap());
    f(env, cstr.as_ptr())
}

unsafe fn get_string(env: JNIEnv, js: JString) -> String {
    if js.is_null() {
        return String::new();
    }
    let table = *env as *const *const c_void;
    let get_f: unsafe extern "C" fn(JNIEnv, JString, *mut JBoolean) -> *const c_char =
        std::mem::transmute(*table.add(169));
    let rel_f: unsafe extern "C" fn(JNIEnv, JString, *const c_char) =
        std::mem::transmute(*table.add(170));
    let ptr = get_f(env, js, ptr::null_mut());
    if ptr.is_null() {
        return String::new();
    }
    let out = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    rel_f(env, js, ptr);
    out
}

unsafe fn new_int_array(env: JNIEnv, vals: &[i32]) -> JIntArray {
    let table = *env as *const *const c_void;
    let new_f: unsafe extern "C" fn(JNIEnv, JSize) -> JIntArray =
        std::mem::transmute(*table.add(179));
    let set_f: unsafe extern "C" fn(JNIEnv, JIntArray, JSize, JSize, *const JInt) =
        std::mem::transmute(*table.add(211));
    let arr = new_f(env, vals.len() as JSize);
    if !arr.is_null() && !vals.is_empty() {
        set_f(env, arr, 0, vals.len() as JSize, vals.as_ptr());
    }
    arr
}

unsafe fn new_double_array(env: JNIEnv, vals: &[f64]) -> JDoubleArray {
    let table = *env as *const *const c_void;
    let new_f: unsafe extern "C" fn(JNIEnv, JSize) -> JDoubleArray =
        std::mem::transmute(*table.add(182));
    let set_f: unsafe extern "C" fn(JNIEnv, JDoubleArray, JSize, JSize, *const JDouble) =
        std::mem::transmute(*table.add(214));
    let arr = new_f(env, vals.len() as JSize);
    if !arr.is_null() && !vals.is_empty() {
        set_f(env, arr, 0, vals.len() as JSize, vals.as_ptr());
    }
    arr
}

fn params(
    master: f64,
    r_low: f64,
    r_mid: f64,
    r_high: f64,
    r_white: f64,
    g_low: f64,
    g_mid: f64,
    g_high: f64,
    g_white: f64,
    b_low: f64,
    b_mid: f64,
    b_high: f64,
    b_white: f64,
) -> TuneParams {
    TuneParams {
        master,
        r_low,
        r_mid,
        r_high,
        r_white,
        g_low,
        g_mid,
        g_high,
        g_white,
        b_low,
        b_mid,
        b_high,
        b_white,
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeStockCurves(
    env: JNIEnv,
    _this: JObject,
) -> JIntArray {
    let mut flat = Vec::with_capacity(102);
    flat.extend(R60.iter().map(|&v| v as i32));
    flat.extend(G60.iter().map(|&v| v as i32));
    flat.extend(B60.iter().map(|&v| v as i32));
    new_int_array(env, &flat)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeComputeCurves(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JIntArray {
    let (r, g, b) = generate_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let mut flat = Vec::with_capacity(102);
    flat.extend(r.iter().map(|&v| v as i32));
    flat.extend(g.iter().map(|&v| v as i32));
    flat.extend(b.iter().map(|&v| v as i32));
    new_int_array(env, &flat)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeBuildApplyCmd(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
    with_init: JBoolean,
) -> JString {
    let (r, g, b) = generate_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let cmds = if with_init != 0 {
        build_120hz_init_cmds(&r, &g, &b)
    } else {
        build_gamma_cmds(&r, &g, &b)
    };
    let script: String = cmds
        .iter()
        .map(|c| format!("echo '{}' > {TX_CMD_PATH}", format_tx_cmd(c)))
        .collect::<Vec<_>>()
        .join("; ");
    new_jstring(env, &script)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeBuildRestore60Cmd(
    env: JNIEnv,
    _this: JObject,
) -> JString {
    let cmds = build_60hz_restore_cmds();
    let script: String = cmds
        .iter()
        .map(|c| format!("echo '{}' > {TX_CMD_PATH}", format_tx_cmd(c)))
        .collect::<Vec<_>>()
        .join("; ");
    new_jstring(env, &script)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeBuildShScript(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JString {
    let (r, g, b) = generate_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let cmds = build_120hz_init_cmds(&r, &g, &b);
    let mut out = format!("#!/system/bin/sh\nTX={TX_CMD_PATH}\n");
    for c in &cmds {
        out.push_str(&format!("echo \"{}\" > \"$TX\"\n", format_tx_cmd(c)));
    }
    new_jstring(env, &out)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeParseShCurves(
    env: JNIEnv,
    _this: JObject,
    contents: JString,
) -> JDoubleArray {
    let txt = get_string(env, contents);
    match parse_sh_curves(&txt) {
        Ok((r, g, b)) => {
            let vals = [
                1.0,
                r[1] as f64 / R60[1] as f64,
                r[9] as f64 / R60[9] as f64,
                r[19] as f64 / R60[19] as f64,
                r[33] as f64 / R60[33] as f64,
                g[1] as f64 / G60[1] as f64,
                g[9] as f64 / G60[9] as f64,
                g[19] as f64 / G60[19] as f64,
                g[33] as f64 / G60[33] as f64,
                b[1] as f64 / B60[1] as f64,
                b[9] as f64 / B60[9] as f64,
                b[19] as f64 / B60[19] as f64,
                b[33] as f64 / B60[33] as f64,
            ];
            new_double_array(env, &vals)
        }
        Err(_) => new_double_array(env, &[]),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeBakeDtbo(
    env: JNIEnv,
    _this: JObject,
    in_img: JString,
    out_img: JString,
    dtsi_out: JString,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JString {
    let in_path = get_string(env, in_img);
    let out_path = get_string(env, out_img);
    let dtsi_path = get_string(env, dtsi_out);

    let (r, g, b) = generate_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let bypass_bytes = cmds_to_dt_bytes(&build_120hz_init_cmds(&r, &g, &b));
    let ram_bytes = cmds_to_dt_bytes(&build_60hz_restore_cmds());

    if !dtsi_path.is_empty() {
        let fmt = |bs: &[u8]| bs.iter().map(|x| format!("{x:02x}")).collect::<Vec<_>>().join(" ");
        let dtsi = format!(
            "qcom,mdss-dsi-bypass-ram-command = [{}];\nqcom,mdss-dsi-ram-command = [{}];\n",
            fmt(&bypass_bytes),
            fmt(&ram_bytes)
        );
        if let Err(e) = fs::write(&dtsi_path, dtsi) {
            return new_jstring(env, &format!("ERR: write dtsi failed: {e}"));
        }
    }

    let raw = match fs::read(&in_path) {
        Ok(b) => b,
        Err(e) => return new_jstring(env, &format!("ERR: read {in_path} failed: {e}")),
    };
    match patch_dtbo_image(&raw, &bypass_bytes, &ram_bytes) {
        Ok((patched, replaced)) => match fs::write(&out_path, patched) {
            Ok(()) => new_jstring(env, &format!("OK: Baked {replaced} properties -> {out_path}")),
            Err(e) => new_jstring(env, &format!("ERR: write {out_path} failed: {e}")),
        },
        Err(e) => new_jstring(env, &format!("ERR: {e}")),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeTopStockCurves(
    env: JNIEnv,
    _this: JObject,
) -> JIntArray {
    let bright = icna_to_brightness(&ICNA_STOCK);
    let mut flat = Vec::with_capacity(60);
    for _ in 0..3 {
        flat.extend(bright.iter().map(|&v| v as i32));
    }
    new_int_array(env, &flat)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeTopComputeCurves(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JIntArray {
    let (r, g, b) = generate_icna_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let mut flat = Vec::with_capacity(60);
    flat.extend(icna_to_brightness(&r).iter().map(|&v| v as i32));
    flat.extend(icna_to_brightness(&g).iter().map(|&v| v as i32));
    flat.extend(icna_to_brightness(&b).iter().map(|&v| v as i32));
    new_int_array(env, &flat)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeTopBuildApplyCmd(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JString {
    let (r, g, b) = generate_icna_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let cmds = build_icna_gamma_cmds(&r, &g, &b);
    let script: String = cmds
        .iter()
        .map(|c| format!("echo '{}' > {TOP_TX_CMD_PATH}", format_tx_cmd(c)))
        .collect::<Vec<_>>()
        .join("; ");
    new_jstring(env, &script)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeTopBuildShScript(
    env: JNIEnv,
    _this: JObject,
    master: JDouble,
    r_low: JDouble,
    r_mid: JDouble,
    r_high: JDouble,
    r_white: JDouble,
    g_low: JDouble,
    g_mid: JDouble,
    g_high: JDouble,
    g_white: JDouble,
    b_low: JDouble,
    b_mid: JDouble,
    b_high: JDouble,
    b_white: JDouble,
) -> JString {
    let (r, g, b) = generate_icna_curves(params(
        master, r_low, r_mid, r_high, r_white, g_low, g_mid, g_high, g_white, b_low, b_mid, b_high, b_white,
    ));
    let cmds = build_icna_gamma_cmds(&r, &g, &b);
    let mut out = format!("#!/system/bin/sh\nTX={TOP_TX_CMD_PATH}\n");
    for c in &cmds {
        out.push_str(&format!("echo \"{}\" > \"$TX\"\n", format_tx_cmd(c)));
    }
    new_jstring(env, &out)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_thor_fix120hz_MainActivity_nativeTopParseShCurves(
    env: JNIEnv,
    _this: JObject,
    contents: JString,
) -> JDoubleArray {
    let txt = get_string(env, contents);
    match parse_top_sh_curves(&txt) {
        Ok((r, g, b)) => {
            let bs = icna_to_brightness(&ICNA_STOCK);
            let br = icna_to_brightness(&r);
            let bg = icna_to_brightness(&g);
            let bb = icna_to_brightness(&b);
            let vals = [
                1.0,
                br[0] as f64 / bs[0] as f64,
                br[5] as f64 / bs[5] as f64,
                br[11] as f64 / bs[11] as f64,
                br[19] as f64 / bs[19] as f64,
                bg[0] as f64 / bs[0] as f64,
                bg[5] as f64 / bs[5] as f64,
                bg[11] as f64 / bs[11] as f64,
                bg[19] as f64 / bs[19] as f64,
                bb[0] as f64 / bs[0] as f64,
                bb[5] as f64 / bs[5] as f64,
                bb[11] as f64 / bs[11] as f64,
                bb[19] as f64 / bs[19] as f64,
            ];
            new_double_array(env, &vals)
        }
        Err(_) => new_double_array(env, &[]),
    }
}
