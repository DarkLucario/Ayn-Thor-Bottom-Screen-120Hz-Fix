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
}
