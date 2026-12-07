//! Pure-Rust CH13726A 34-tap 10-bit gamma encoding, scaling, and MIPI-DSI packet builder.

use std::f64::consts::PI;

pub const R60: [u16; 34] = [
    0, 134, 166, 207, 229, 266, 296, 320, 356, 383, 408, 431,
    469, 503, 531, 559, 572, 585, 612, 637, 661, 674, 686, 698,
    712, 727, 739, 751, 765, 770, 773, 777, 780, 783,
];

pub const G60: [u16; 34] = [
    0, 208, 230, 231, 254, 274, 295, 315, 346, 372, 395, 416,
    453, 486, 512, 537, 550, 562, 586, 609, 632, 643, 654, 665,
    676, 687, 698, 709, 720, 726, 729, 732, 735, 736,
];

pub const B60: [u16; 34] = [
    0, 226, 240, 255, 279, 309, 336, 359, 394, 423, 446, 469,
    505, 538, 566, 592, 605, 617, 643, 665, 689, 700, 711, 723,
    735, 746, 758, 770, 781, 787, 790, 793, 796, 798,
];

#[derive(Clone, Copy, Debug)]
pub struct TuneParams {
    pub master: f64,
    pub r_low: f64,
    pub r_mid: f64,
    pub r_high: f64,
    pub r_white: f64,
    pub g_low: f64,
    pub g_mid: f64,
    pub g_high: f64,
    pub g_white: f64,
    pub b_low: f64,
    pub b_mid: f64,
    pub b_high: f64,
    pub b_white: f64,
}

impl Default for TuneParams {
    fn default() -> Self {
        Self {
            master: 1.000,
            r_low: 0.580,
            r_mid: 0.640,
            r_high: 0.680,
            r_white: 0.680,
            g_low: 0.390,
            g_mid: 0.533,
            g_high: 0.667,
            g_white: 0.680,
            b_low: 0.479,
            b_mid: 0.587,
            b_high: 0.680,
            b_white: 0.695,
        }
    }
}

pub fn scale_curve_3pt(
    stock: &[u16; 34],
    low_s: f64,
    mid_s: f64,
    high_s: f64,
    white_s: f64,
    master: f64,
) -> [u16; 34] {
    let mut out = [0u16; 34];
    for i in 1..34 {
        // 4-point cosine blend: Low (1), Mid (9), High (19), White (33)
        let s = if i <= 9 {
            let u = (i - 1) as f64 / 8.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            low_s + (mid_s - low_s) * w
        } else if i <= 19 {
            let u = (i - 9) as f64 / 10.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            mid_s + (high_s - mid_s) * w
        } else {
            let u = (i - 19) as f64 / 14.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            high_s + (white_s - high_s) * w
        } * master;
        let raw = (stock[i] as f64 * s).round().clamp(0.0, 1023.0) as u16;
        out[i] = raw.max(out[i - 1]);
    }
    out
}

pub fn generate_curves(p: TuneParams) -> ([u16; 34], [u16; 34], [u16; 34]) {
    (
        scale_curve_3pt(&R60, p.r_low, p.r_mid, p.r_high, p.r_white, p.master),
        scale_curve_3pt(&G60, p.g_low, p.g_mid, p.g_high, p.g_white, p.master),
        scale_curve_3pt(&B60, p.b_low, p.b_mid, p.b_high, p.b_white, p.master),
    )
}

/// Pack 10-bit taps into CH13726A format: 1 MSB byte (2 bits/tap) + up to 4 LSB bytes.
pub fn encode_10bit_taps(taps: &[u16]) -> Vec<u8> {
    let mut buf = Vec::with_capacity((taps.len() + 3) / 4 * 5);
    for chunk in taps.chunks(4) {
        let mut msb = 0u8;
        for (j, &v) in chunk.iter().enumerate() {
            msb |= (((v >> 8) & 0x03) as u8) << (2 * j);
        }
        buf.push(msb);
        for &v in chunk {
            buf.push((v & 0xFF) as u8);
        }
    }
    buf
}

pub fn decode_10bit_taps(buf: &[u8]) -> Vec<u16> {
    let mut taps = Vec::new();
    for chunk in buf.chunks(5) {
        let msb = chunk[0];
        for (j, &lo) in chunk[1..].iter().enumerate() {
            let hi = ((msb >> (2 * j)) & 0x03) as u16;
            taps.push((hi << 8) | lo as u16);
        }
    }
    taps
}

fn dcs_long_write(reg: u8, payload: &[u8]) -> Vec<u8> {
    let dlen = (payload.len() + 1) as u16;
    let mut pkt = Vec::with_capacity(8 + payload.len());
    pkt.extend_from_slice(&[
        0x39,
        0x01,
        0x00,
        0x00,
        0x00,
        (dlen >> 8) as u8,
        (dlen & 0xFF) as u8,
        reg,
    ]);
    pkt.extend_from_slice(payload);
    pkt
}

fn dcs_short_write(cmd: u8) -> Vec<u8> {
    vec![0x05, 0x01, 0x00, 0x00, 0x00, 0x00, 0x02, cmd, 0x00]
}

pub fn build_gamma_cmds(r: &[u16; 34], g: &[u16; 34], b: &[u16; 34]) -> Vec<Vec<u8>> {
    vec![
        dcs_long_write(0xF0, &[0x52]),
        dcs_long_write(0xB2, &encode_10bit_taps(&r[0..12])),
        dcs_long_write(0xB3, &encode_10bit_taps(&r[12..24])),
        dcs_long_write(0xB4, &encode_10bit_taps(&r[24..34])),
        dcs_long_write(0xB5, &encode_10bit_taps(&g[0..12])),
        dcs_long_write(0xB6, &encode_10bit_taps(&g[12..24])),
        dcs_long_write(0xB7, &encode_10bit_taps(&g[24..34])),
        dcs_long_write(0xB8, &encode_10bit_taps(&b[0..12])),
        dcs_long_write(0xB9, &encode_10bit_taps(&b[12..24])),
        dcs_long_write(0xBA, &encode_10bit_taps(&b[24..34])),
    ]
}

pub fn build_120hz_init_cmds(r: &[u16; 34], g: &[u16; 34], b: &[u16; 34]) -> Vec<Vec<u8>> {
    let mut cmds = vec![
        dcs_short_write(0x28),
        dcs_long_write(0xF0, &[0x50]),
        dcs_long_write(0xB9, &[0x00]),
    ];
    cmds.extend(build_gamma_cmds(r, g, b));
    cmds.push(dcs_short_write(0x29));
    cmds
}

pub fn build_60hz_restore_cmds() -> Vec<Vec<u8>> {
    let mut cmds = vec![
        dcs_short_write(0x28),
        dcs_long_write(0xF0, &[0x50]),
        dcs_long_write(0xB9, &[0x11]),
    ];
    cmds.extend(build_gamma_cmds(&R60, &G60, &B60));
    cmds.push(dcs_short_write(0x29));
    cmds
}

pub fn format_tx_cmd(pkt: &[u8]) -> String {
    pkt.iter()
        .map(|b| format!("0x{b:02x}"))
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn cmds_to_dt_bytes(cmds: &[Vec<u8>]) -> Vec<u8> {
    cmds.iter().flatten().copied().collect()
}

pub fn parse_sh_curves(contents: &str) -> Result<([u16; 34], [u16; 34], [u16; 34]), String> {
    let mut regs: [Option<Vec<u8>>; 9] = Default::default();
    for line in contents.lines() {
        let Some(start) = line.find('"') else { continue };
        let Some(end) = line[start + 1..].find('"') else { continue };
        let inner = &line[start + 1..start + 1 + end];
        let mut bytes = Vec::new();
        let mut ok = true;
        for tok in inner.split_whitespace() {
            let clean = tok.strip_prefix("0x").or_else(|| tok.strip_prefix("0X")).unwrap_or(tok);
            match u8::from_str_radix(clean, 16) {
                Ok(v) => bytes.push(v),
                Err(_) => {
                    ok = false;
                    break;
                }
            }
        }
        if ok && bytes.len() > 8 && bytes[0] == 0x39 && (0xB2..=0xBA).contains(&bytes[7]) {
            regs[(bytes[7] - 0xB2) as usize] = Some(bytes[8..].to_vec());
        }
    }

    for (idx, r) in regs.iter().enumerate() {
        if r.is_none() {
            return Err(format!("Missing register 0x{:02X} in .sh file", 0xB2 + idx));
        }
    }

    let decode_group = |a: usize, b: usize, c: usize| -> Result<[u16; 34], String> {
        let mut raw = Vec::new();
        raw.extend_from_slice(regs[a].as_ref().unwrap());
        raw.extend_from_slice(regs[b].as_ref().unwrap());
        raw.extend_from_slice(regs[c].as_ref().unwrap());
        let taps = decode_10bit_taps(&raw);
        taps.try_into()
            .map_err(|v: Vec<u16>| format!("Expected 34 taps, got {}", v.len()))
    };

    Ok((
        decode_group(0, 1, 2)?,
        decode_group(3, 4, 5)?,
        decode_group(6, 7, 8)?,
    ))
}

// --- Top Screen (ICNA3520 on DSI-1, page 9f=0x0a regs 0xb9..0xbe) ---

pub const ICNA_STOCK: [u16; 20] = [
    0, 2, 5, 9, 15, 22, 42, 69, 103, 123,
    1021, 1304, 1380, 1459, 1541, 1625, 1800, 1891, 1985, 2032,
];

pub fn icna_to_brightness(taps: &[u16; 20]) -> [u16; 20] {
    let mut out = [0u16; 20];
    for j in 0..20 {
        out[j] = 2047u16.saturating_sub(taps[19 - j]);
    }
    out
}

pub fn scale_icna_curve_3pt(
    stock: &[u16; 20],
    low_s: f64,
    mid_s: f64,
    high_s: f64,
    white_s: f64,
    master: f64,
) -> [u16; 20] {
    // Non-inverted brightness space: Low (0), Mid (5), High (11), White (19)
    let mut bright = [0u16; 20];
    for j in 0..20 {
        let s = if j <= 5 {
            let u = j as f64 / 5.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            low_s + (mid_s - low_s) * w
        } else if j <= 11 {
            let u = (j - 5) as f64 / 6.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            mid_s + (high_s - mid_s) * w
        } else {
            let u = (j - 11) as f64 / 8.0;
            let w = 0.5 - 0.5 * (PI * u).cos();
            high_s + (white_s - high_s) * w
        } * master;
        let base_b = 2047u16.saturating_sub(stock[19 - j]) as f64;
        let b = (base_b * s).round().clamp(0.0, 2047.0) as u16;
        bright[j] = if j == 0 { b } else { b.max(bright[j - 1]) };
    }
    let mut out = [0u16; 20];
    for j in 0..20 {
        out[19 - j] = 2047u16.saturating_sub(bright[j]);
    }
    out
}

pub fn generate_icna_curves(p: TuneParams) -> ([u16; 20], [u16; 20], [u16; 20]) {
    (
        scale_icna_curve_3pt(&ICNA_STOCK, p.r_low, p.r_mid, p.r_high, p.r_white, p.master),
        scale_icna_curve_3pt(&ICNA_STOCK, p.g_low, p.g_mid, p.g_high, p.g_white, p.master),
        scale_icna_curve_3pt(&ICNA_STOCK, p.b_low, p.b_mid, p.b_high, p.b_white, p.master),
    )
}

pub fn encode_icna_half(taps: &[u16], trailer: u8) -> [u8; 16] {
    let mut out = [0u8; 16];
    for k in 0..5 {
        let a = taps[2 * k].min(2047);
        let b = taps[2 * k + 1].min(2047);
        out[3 * k] = ((((b >> 8) & 0x0F) as u8) << 4) | (((a >> 8) & 0x0F) as u8);
        out[3 * k + 1] = (a & 0xFF) as u8;
        out[3 * k + 2] = (b & 0xFF) as u8;
    }
    out[15] = trailer;
    out
}

pub fn decode_icna_half(buf: &[u8]) -> Result<[u16; 10], String> {
    if buf.len() < 15 {
        return Err(format!("Expected >=15 bytes, got {}", buf.len()));
    }
    let mut taps = [0u16; 10];
    for k in 0..5 {
        let hi = buf[3 * k];
        let a_hi = (hi & 0x0F) as u16;
        let b_hi = ((hi >> 4) & 0x0F) as u16;
        taps[2 * k] = (a_hi << 8) | buf[3 * k + 1] as u16;
        taps[2 * k + 1] = (b_hi << 8) | buf[3 * k + 2] as u16;
    }
    Ok(taps)
}

pub fn build_icna_gamma_cmds(r: &[u16; 20], g: &[u16; 20], b: &[u16; 20]) -> Vec<Vec<u8>> {
    vec![
        dcs_long_write(0x9C, &[0xA5, 0xA5]),
        dcs_long_write(0xFD, &[0x5A, 0x5A]),
        dcs_long_write(0x9F, &[0x0A]),
        dcs_long_write(0xB9, &encode_icna_half(&r[0..10], 0x00)),
        dcs_long_write(0xBA, &encode_icna_half(&r[10..20], 0x88)),
        dcs_long_write(0xBB, &encode_icna_half(&g[0..10], 0x00)),
        dcs_long_write(0xBC, &encode_icna_half(&g[10..20], 0x88)),
        dcs_long_write(0xBD, &encode_icna_half(&b[0..10], 0x00)),
        dcs_long_write(0xBE, &encode_icna_half(&b[10..20], 0x88)),
        dcs_long_write(0x9F, &[0x00]),
    ]
}

pub fn parse_top_sh_curves(contents: &str) -> Result<([u16; 20], [u16; 20], [u16; 20]), String> {
    let mut regs: [Option<Vec<u8>>; 6] = Default::default();
    for line in contents.lines() {
        let Some(start) = line.find('"') else { continue };
        let Some(end) = line[start + 1..].find('"') else { continue };
        let inner = &line[start + 1..start + 1 + end];
        let mut bytes = Vec::new();
        let mut ok = true;
        for tok in inner.split_whitespace() {
            let clean = tok.strip_prefix("0x").or_else(|| tok.strip_prefix("0X")).unwrap_or(tok);
            match u8::from_str_radix(clean, 16) {
                Ok(v) => bytes.push(v),
                Err(_) => {
                    ok = false;
                    break;
                }
            }
        }
        if ok && bytes.len() > 8 && bytes[0] == 0x39 && (0xB9..=0xBE).contains(&bytes[7]) {
            regs[(bytes[7] - 0xB9) as usize] = Some(bytes[8..].to_vec());
        }
    }
    for (idx, r) in regs.iter().enumerate() {
        if r.is_none() {
            return Err(format!("Missing register 0x{:02X} in top .sh file", 0xB9 + idx));
        }
    }
    let join_pair = |a: usize, b: usize| -> Result<[u16; 20], String> {
        let lo = decode_icna_half(regs[a].as_ref().unwrap())?;
        let hi = decode_icna_half(regs[b].as_ref().unwrap())?;
        let mut out = [0u16; 20];
        out[0..10].copy_from_slice(&lo);
        out[10..20].copy_from_slice(&hi);
        Ok(out)
    };
    Ok((join_pair(0, 1)?, join_pair(2, 3)?, join_pair(4, 5)?))
}
