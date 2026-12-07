//! Pure-Rust FDT (0xd00dfeed) & Qualcomm DTBO (0xd7b7ab1e) parser and patcher.

const FDT_MAGIC: u32 = 0xD00D_FEED;
const DTBO_MAGIC: u32 = 0xD7B7_AB1E;
const FDT_BEGIN_NODE: u32 = 1;
const FDT_END_NODE: u32 = 2;
const FDT_PROP: u32 = 3;
const FDT_NOP: u32 = 4;
const FDT_END: u32 = 9;

fn align4(n: usize) -> usize {
    (n + 3) & !3
}

fn read_be32(buf: &[u8], off: usize) -> Result<u32, String> {
    let slice = buf
        .get(off..off + 4)
        .ok_or_else(|| format!("Unexpected EOF reading u32 at 0x{off:x}"))?;
    Ok(u32::from_be_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

fn contains_ascii_ci(haystack: &[u8], needle: &[u8]) -> bool {
    if needle.is_empty() || haystack.len() < needle.len() {
        return false;
    }
    haystack
        .windows(needle.len())
        .any(|w| w.eq_ignore_ascii_case(needle))
}

fn read_cstr(buf: &[u8], off: usize) -> Result<&str, String> {
    let tail = buf
        .get(off..)
        .ok_or_else(|| format!("String offset out of range: 0x{off:x}"))?;
    let nul = tail
        .iter()
        .position(|&b| b == 0)
        .ok_or_else(|| "Unterminated FDT string".to_string())?;
    std::str::from_utf8(&tail[..nul]).map_err(|e| e.to_string())
}

pub fn patch_fdt_bytes(
    dtb: &[u8],
    bypass_cmd: &[u8],
    ram_cmd: &[u8],
) -> Result<(Vec<u8>, usize), String> {
    if dtb.len() < 40 {
        return Err("DTB too small".to_string());
    }
    let magic = read_be32(dtb, 0)?;
    if magic != FDT_MAGIC {
        return Err(format!("Invalid FDT magic: 0x{magic:08x}"));
    }
    let off_struct = read_be32(dtb, 8)? as usize;
    let off_strings = read_be32(dtb, 12)? as usize;
    let off_rsv = read_be32(dtb, 16)? as usize;
    let version = read_be32(dtb, 20)?;
    let last_comp = read_be32(dtb, 24)?;
    let boot_cpu = read_be32(dtb, 28)?;
    let sz_strings = read_be32(dtb, 32)? as usize;
    let sz_struct = read_be32(dtb, 36)? as usize;

    let end = off_struct + sz_struct;
    if end > dtb.len() || off_strings + sz_strings > dtb.len() || off_rsv > off_struct {
        return Err("Corrupt FDT header offsets".to_string());
    }

    let mut pos = off_struct;
    let mut out_struct = Vec::with_capacity(sz_struct + 512);
    let mut path_depth = 0usize;
    let mut ch_depth: Option<usize> = None;
    let mut replaced = 0usize;

    while pos < end {
        let tok = read_be32(dtb, pos)?;
        pos += 4;
        match tok {
            FDT_BEGIN_NODE => {
                let name = read_cstr(dtb, pos)?;
                let padded = align4(name.len() + 1);
                out_struct.extend_from_slice(&FDT_BEGIN_NODE.to_be_bytes());
                out_struct.extend_from_slice(&dtb[pos..pos + padded]);
                pos += padded;
                path_depth += 1;
                if ch_depth.is_none() && contains_ascii_ci(name.as_bytes(), b"ch13726a") {
                    ch_depth = Some(path_depth);
                }
            }
            FDT_END_NODE => {
                out_struct.extend_from_slice(&FDT_END_NODE.to_be_bytes());
                if ch_depth == Some(path_depth) {
                    ch_depth = None;
                }
                path_depth = path_depth.saturating_sub(1);
            }
            FDT_PROP => {
                let plen = read_be32(dtb, pos)? as usize;
                let nameoff = read_be32(dtb, pos + 4)?;
                pos += 8;
                let orig_val = &dtb[pos..pos + plen];
                pos += align4(plen);

                let pname = read_cstr(dtb, off_strings + nameoff as usize)?;
                let new_val = if ch_depth.is_some() && pname == "qcom,mdss-dsi-bypass-ram-command" {
                    replaced += 1;
                    bypass_cmd
                } else if ch_depth.is_some() && pname == "qcom,mdss-dsi-ram-command" {
                    replaced += 1;
                    ram_cmd
                } else {
                    orig_val
                };

                out_struct.extend_from_slice(&FDT_PROP.to_be_bytes());
                out_struct.extend_from_slice(&(new_val.len() as u32).to_be_bytes());
                out_struct.extend_from_slice(&nameoff.to_be_bytes());
                out_struct.extend_from_slice(new_val);
                let pad = (4 - (new_val.len() & 3)) & 3;
                out_struct.resize(out_struct.len() + pad, 0);
            }
            FDT_NOP => out_struct.extend_from_slice(&FDT_NOP.to_be_bytes()),
            FDT_END => {
                out_struct.extend_from_slice(&FDT_END.to_be_bytes());
                break;
            }
            other => return Err(format!("Unknown FDT token: {other}")),
        }
    }

    let extra_pre = &dtb[40..off_rsv];
    let rsv_block = &dtb[off_rsv..off_struct];
    let str_block = &dtb[off_strings..off_strings + sz_strings];

    let new_off_struct = off_rsv + rsv_block.len();
    let new_sz_struct = out_struct.len();
    let new_off_strings = new_off_struct + new_sz_struct;
    let new_totalsize = new_off_strings + str_block.len();

    let mut out = Vec::with_capacity(new_totalsize);
    for word in [
        FDT_MAGIC,
        new_totalsize as u32,
        new_off_struct as u32,
        new_off_strings as u32,
        off_rsv as u32,
        version,
        last_comp,
        boot_cpu,
        str_block.len() as u32,
        new_sz_struct as u32,
    ] {
        out.extend_from_slice(&word.to_be_bytes());
    }
    out.extend_from_slice(extra_pre);
    out.extend_from_slice(rsv_block);
    out.extend_from_slice(&out_struct);
    out.extend_from_slice(str_block);
    Ok((out, replaced))
}

pub fn patch_dtbo_image(
    dtbo: &[u8],
    bypass_cmd: &[u8],
    ram_cmd: &[u8],
) -> Result<(Vec<u8>, usize), String> {
    if dtbo.len() < 32 {
        return Err("DTBO image too small".to_string());
    }
    let magic = read_be32(dtbo, 0)?;
    if magic != DTBO_MAGIC {
        return Err(format!("Invalid DTBO magic: 0x{magic:08x}"));
    }
    let header_size = read_be32(dtbo, 8)?;
    let dt_entry_size = read_be32(dtbo, 12)? as usize;
    let dt_entry_count = read_be32(dtbo, 16)? as usize;
    let dt_entries_offset = read_be32(dtbo, 20)? as usize;
    let page_size = read_be32(dtbo, 24)?;
    let version = read_be32(dtbo, 28)?;

    if dt_entry_size < 32 || dt_entries_offset < 32 {
        return Err("Invalid DTBO entry layout".to_string());
    }

    let mut total_replaced = 0usize;
    let mut entries = Vec::with_capacity(dt_entry_count);
    let mut blobs = Vec::with_capacity(dt_entry_count);

    for i in 0..dt_entry_count {
        let off = dt_entries_offset + i * dt_entry_size;
        let mut fields = [0u32; 8];
        for (j, slot) in fields.iter_mut().enumerate() {
            *slot = read_be32(dtbo, off + j * 4)?;
        }
        let extra = &dtbo[off + 32..off + dt_entry_size];
        let dt_size = fields[0] as usize;
        let dt_offset = fields[1] as usize;
        let blob = dtbo
            .get(dt_offset..dt_offset + dt_size)
            .ok_or_else(|| format!("DTB entry {i} out of bounds"))?;
        if contains_ascii_ci(blob, b"ch13726a") {
            let (patched, rep) = patch_fdt_bytes(blob, bypass_cmd, ram_cmd)?;
            total_replaced += rep;
            blobs.push(patched);
        } else {
            blobs.push(blob.to_vec());
        }
        entries.push((fields, extra));
    }

    let header_area_size = dt_entries_offset + dt_entry_count * dt_entry_size;
    let mut cur_offset = header_area_size;
    let mut entry_bytes = Vec::with_capacity(dt_entry_count * dt_entry_size);
    let mut payload = Vec::new();

    for ((mut fields, extra), blob) in entries.into_iter().zip(blobs.into_iter()) {
        fields[0] = blob.len() as u32;
        fields[1] = cur_offset as u32;
        for w in fields {
            entry_bytes.extend_from_slice(&w.to_be_bytes());
        }
        entry_bytes.extend_from_slice(extra);
        payload.extend_from_slice(&blob);
        let pad = (4 - (blob.len() & 3)) & 3;
        payload.resize(payload.len() + pad, 0);
        cur_offset += blob.len() + pad;
    }

    let new_total_size = (header_area_size + payload.len()) as u32;
    let mut out = Vec::with_capacity(new_total_size as usize);
    for w in [
        magic,
        new_total_size,
        header_size,
        dt_entry_size as u32,
        dt_entry_count as u32,
        dt_entries_offset as u32,
        page_size,
        version,
    ] {
        out.extend_from_slice(&w.to_be_bytes());
    }
    out.extend_from_slice(&dtbo[32..dt_entries_offset]);
    out.extend_from_slice(&entry_bytes);
    out.extend_from_slice(&payload);
    Ok((out, total_replaced))
}
