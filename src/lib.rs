pub mod dsi;
pub mod dtbo;
pub mod gamma;
#[cfg(target_os = "android")]
pub mod jni;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_10bit_taps() {
        let enc = gamma::encode_10bit_taps(&gamma::R60);
        let dec = gamma::decode_10bit_taps(&enc);
        assert_eq!(dec.as_slice(), &gamma::R60);
    }

    #[test]
    fn scale_curve_stays_monotonic() {
        let p = gamma::TuneParams::default();
        let (r, g, b) = gamma::generate_curves(p);
        for arr in [&r, &g, &b] {
            assert_eq!(arr[0], 0);
            assert!(arr.windows(2).all(|w| w[0] <= w[1]));
            assert!(arr[33] <= 1023);
        }
    }

    #[test]
    fn sh_roundtrip_parse() {
        let p = gamma::TuneParams::default();
        let (r, g, b) = gamma::generate_curves(p);
        let cmds = gamma::build_120hz_init_cmds(&r, &g, &b);
        let sh: String = cmds
            .iter()
            .map(|c| format!("echo \"{}\" > \"$TX\"\n", gamma::format_tx_cmd(c)))
            .collect();
        let (r2, g2, b2) = gamma::parse_sh_curves(&sh).unwrap();
        assert_eq!(r, r2);
        assert_eq!(g, g2);
        assert_eq!(b, b2);
    }

    #[test]
    fn top_sh_roundtrip_parse() {
        let params = gamma::TuneParams::default();
        let (r, g, b) = gamma::generate_icna_curves(params);
        let commands = gamma::build_icna_gamma_cmds(&r, &g, &b);
        let script: String = commands
            .iter()
            .map(|command| format!("echo \"{}\" > \"$TX\"\n", gamma::format_tx_cmd(command)))
            .collect();
        let (parsed_r, parsed_g, parsed_b) = gamma::parse_top_sh_curves(&script).unwrap();
        assert_eq!(r, parsed_r);
        assert_eq!(g, parsed_g);
        assert_eq!(b, parsed_b);
    }

    #[test]
    fn malformed_shell_profiles_are_rejected() {
        assert!(gamma::parse_sh_curves("#!/system/bin/sh\necho not-a-packet\n").is_err());
        assert!(gamma::parse_top_sh_curves("#!/system/bin/sh\necho not-a-packet\n").is_err());
    }

    #[test]
    fn generated_curves_clamp_and_stay_monotonic() {
        let params = gamma::TuneParams {
            master: 4.0,
            r_low: 4.0,
            r_mid: 4.0,
            r_high: 4.0,
            r_white: 4.0,
            g_low: 4.0,
            g_mid: 4.0,
            g_high: 4.0,
            g_white: 4.0,
            b_low: 4.0,
            b_mid: 4.0,
            b_high: 4.0,
            b_white: 4.0,
        };
        let (red, green, blue) = gamma::generate_curves(params);
        for curve in [&red, &green, &blue] {
            assert!(curve.iter().all(|value| *value <= 1023));
            assert!(curve.windows(2).all(|pair| pair[0] <= pair[1]));
        }
    }

    #[test]
    fn top_curve_uses_low_mid_white_anchors_without_high_controls() {
        let base = gamma::TuneParams::default();
        let baseline = gamma::generate_icna_curves(base);

        let mut changed_high = base;
        changed_high.r_high = 0.1;
        changed_high.g_high = 1.4;
        changed_high.b_high = 0.2;
        assert_eq!(baseline, gamma::generate_icna_curves(changed_high));

        let mut changed_mid = base;
        changed_mid.r_mid += 0.25;
        assert_ne!(baseline.0, gamma::generate_icna_curves(changed_mid).0);
    }
}
