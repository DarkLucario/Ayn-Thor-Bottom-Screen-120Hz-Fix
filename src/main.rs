//! Pure-Rust CLI for AYN Thor CH13726A 120Hz RAM-bypass gamma tuning and DTBO baking.

use std::env;
use std::fs;
use std::process;

use thor_120hz::dsi::{send_commands, TX_CMD_PATH};
use thor_120hz::dtbo::patch_dtbo_image;
use thor_120hz::gamma::{
    build_120hz_init_cmds, build_60hz_restore_cmds, build_gamma_cmds, cmds_to_dt_bytes,
    format_tx_cmd, generate_curves, parse_sh_curves, TuneParams,
};

const DEFAULT_SH: &str = "/data/local/tmp/apply_120hz_fix.sh";

fn print_usage() {
    eprintln!(
        "thor-120hz - AYN Thor CH13726A 120Hz gamma & DTBO tool\n\n\
         USAGE:\n  \
           thor-120hz init [--sh <path>]          Enable B9 00 (120Hz) + apply curve\n  \
           thor-120hz apply [--sh <path>]         Apply F0 52 gamma curve without screen-off\n  \
           thor-120hz restore-60hz                Restore B9 11 + stock 60Hz F0 52 curve\n  \
           thor-120hz tune [OPTIONS]              Generate & apply 3-point scaled curve\n  \
           thor-120hz bake-dtbo <in.img> <out.img> [--dtsi <path>] [--sh <path>]\n\n\
         TUNE OPTIONS:\n  \
           --init                 Also send Display Off -> B9 00 -> Display On\n  \
           --dry-run              Print commands without writing to tx_cmd\n  \
           --save <path>          Save generated sequence as a shell script\n  \
           --master <f>           Master brightness multiplier (default 1.000)\n  \
           --r-low <f> --r-mid <f> --r-high <f>\n  \
           --g-low <f> --g-mid <f> --g-high <f>\n  \
           --b-low <f> --b-mid <f> --b-high <f>"
    );
}

fn load_curves_or_default(sh_path: Option<&str>) -> Result<([u16; 34], [u16; 34], [u16; 34]), String> {
    if let Some(p) = sh_path {
        let txt = fs::read_to_string(p).map_err(|e| format!("Failed reading {p}: {e}"))?;
        parse_sh_curves(&txt)
    } else if let Ok(txt) = fs::read_to_string(DEFAULT_SH) {
        parse_sh_curves(&txt)
    } else {
        Ok(generate_curves(TuneParams::default()))
    }
}

fn parse_f64_arg(args: &[String], i: &mut usize, flag: &str) -> Result<f64, String> {
    *i += 1;
    let val = args.get(*i).ok_or_else(|| format!("Missing value for {flag}"))?;
    val.parse::<f64>().map_err(|_| format!("Invalid float for {flag}: {val}"))
}

fn run() -> Result<(), String> {
    let args: Vec<String> = env::args().skip(1).collect();
    let Some(cmd) = args.first().map(String::as_str) else {
        print_usage();
        return Ok(());
    };

    match cmd {
        "init" => {
            let mut sh = None;
            let mut i = 1;
            while i < args.len() {
                if args[i] == "--sh" {
                    i += 1;
                    sh = args.get(i).map(String::as_str);
                }
                i += 1;
            }
            let (r, g, b) = load_curves_or_default(sh)?;
            send_commands(&build_120hz_init_cmds(&r, &g, &b))?;
            println!("Initialized 120Hz (B9 00) + F0 52 gamma curve.");
        }
        "apply" => {
            let mut sh = None;
            let mut i = 1;
            while i < args.len() {
                if args[i] == "--sh" {
                    i += 1;
                    sh = args.get(i).map(String::as_str);
                }
                i += 1;
            }
            let (r, g, b) = load_curves_or_default(sh)?;
            send_commands(&build_gamma_cmds(&r, &g, &b))?;
            println!("Applied F0 52 gamma curve.");
        }
        "restore-60hz" => {
            send_commands(&build_60hz_restore_cmds())?;
            println!("Restored 60Hz (B9 11) + stock F0 52 gamma curve.");
        }
        "tune" => {
            let mut p = TuneParams::default();
            let mut do_init = false;
            let mut dry_run = false;
            let mut save_path: Option<String> = None;
            let mut i = 1;
            while i < args.len() {
                match args[i].as_str() {
                    "--init" => do_init = true,
                    "--dry-run" => dry_run = true,
                    "--save" => {
                        i += 1;
                        save_path = Some(args.get(i).ok_or("Missing --save path")?.clone());
                    }
                    "--master" => p.master = parse_f64_arg(&args, &mut i, "--master")?,
                    "--r-low" => p.r_low = parse_f64_arg(&args, &mut i, "--r-low")?,
                    "--r-mid" => p.r_mid = parse_f64_arg(&args, &mut i, "--r-mid")?,
                    "--r-high" => p.r_high = parse_f64_arg(&args, &mut i, "--r-high")?,
                    "--g-low" => p.g_low = parse_f64_arg(&args, &mut i, "--g-low")?,
                    "--g-mid" => p.g_mid = parse_f64_arg(&args, &mut i, "--g-mid")?,
                    "--g-high" => p.g_high = parse_f64_arg(&args, &mut i, "--g-high")?,
                    "--b-low" => p.b_low = parse_f64_arg(&args, &mut i, "--b-low")?,
                    "--b-mid" => p.b_mid = parse_f64_arg(&args, &mut i, "--b-mid")?,
                    "--b-high" => p.b_high = parse_f64_arg(&args, &mut i, "--b-high")?,
                    other => return Err(format!("Unknown flag: {other}")),
                }
                i += 1;
            }
            let (r, g, b) = generate_curves(p);
            let cmds = if do_init {
                build_120hz_init_cmds(&r, &g, &b)
            } else {
                build_gamma_cmds(&r, &g, &b)
            };
            if let Some(path) = save_path {
                let full_cmds = build_120hz_init_cmds(&r, &g, &b);
                let mut script = format!("#!/system/bin/sh\nTX={TX_CMD_PATH}\n");
                for c in &full_cmds {
                    script.push_str(&format!("echo \"{}\" > \"$TX\"\n", format_tx_cmd(c)));
                }
                fs::write(&path, script).map_err(|e| format!("Failed writing {path}: {e}"))?;
                println!("Saved {path}");
            }
            if dry_run {
                for c in &cmds {
                    println!("{}", format_tx_cmd(c));
                }
            } else {
                send_commands(&cmds)?;
                println!("Applied tuned curve.");
            }
        }
        "bake-dtbo" => {
            if args.len() < 3 {
                return Err("Usage: thor-120hz bake-dtbo <in.img> <out.img> [--dtsi <path>] [--sh <path>]".into());
            }
            let in_img = &args[1];
            let out_img = &args[2];
            let mut dtsi_path: Option<&str> = None;
            let mut sh_path: Option<&str> = None;
            let mut i = 3;
            while i < args.len() {
                match args[i].as_str() {
                    "--dtsi" => {
                        i += 1;
                        dtsi_path = Some(args.get(i).ok_or("Missing --dtsi path")?);
                    }
                    "--sh" => {
                        i += 1;
                        sh_path = Some(args.get(i).ok_or("Missing --sh path")?);
                    }
                    other => return Err(format!("Unknown flag: {other}")),
                }
                i += 1;
            }

            let (r, g, b) = load_curves_or_default(sh_path)?;
            let bypass_bytes = cmds_to_dt_bytes(&build_120hz_init_cmds(&r, &g, &b));
            let ram_bytes = cmds_to_dt_bytes(&build_60hz_restore_cmds());

            if let Some(dp) = dtsi_path {
                let fmt = |bs: &[u8]| bs.iter().map(|x| format!("{x:02x}")).collect::<Vec<_>>().join(" ");
                let dtsi = format!(
                    "qcom,mdss-dsi-bypass-ram-command = [{}];\nqcom,mdss-dsi-ram-command = [{}];\n",
                    fmt(&bypass_bytes),
                    fmt(&ram_bytes)
                );
                fs::write(dp, dtsi).map_err(|e| format!("Failed writing {dp}: {e}"))?;
                println!("Wrote {dp}");
            }

            let raw_dtbo = fs::read(in_img).map_err(|e| format!("Failed reading {in_img}: {e}"))?;
            let (patched, replaced) = patch_dtbo_image(&raw_dtbo, &bypass_bytes, &ram_bytes)?;
            fs::write(out_img, patched).map_err(|e| format!("Failed writing {out_img}: {e}"))?;
            println!("Baked {out_img} ({replaced} DT properties updated).");
        }
        "-h" | "--help" | "help" => print_usage(),
        other => return Err(format!("Unknown command: {other}")),
    }
    Ok(())
}

fn main() {
    if let Err(e) = run() {
        eprintln!("Error: {e}");
        process::exit(1);
    }
}
