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
    let end = off
        .checked_add(4)
        .ok_or_else(|| format!("Invalid u32 offset: 0x{off:x}"))?;
    let slice = buf
        .get(off..end)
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
    let total_size = read_be32(dtb, 4)? as usize;
    let off_struct = read_be32(dtb, 8)? as usize;
    let off_strings = read_be32(dtb, 12)? as usize;
    let off_rsv = read_be32(dtb, 16)? as usize;
    let version = read_be32(dtb, 20)?;
    let last_comp = read_be32(dtb, 24)?;
    let boot_cpu = read_be32(dtb, 28)?;
    let sz_strings = read_be32(dtb, 32)? as usize;
    let sz_struct = read_be32(dtb, 36)? as usize;

    let end = off_struct
        .checked_add(sz_struct)
        .ok_or_else(|| "Corrupt FDT structure size".to_string())?;
    let strings_end = off_strings
        .checked_add(sz_strings)
        .ok_or_else(|| "Corrupt FDT strings size".to_string())?;
    if total_size < 40
        || total_size > dtb.len()
        || off_struct < 40
        || off_rsv < 40
        || end > total_size
        || strings_end > total_size
        || off_rsv > off_struct
        || off_strings < end
    {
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
                let name = read_cstr(&dtb[..end], pos)?;
                let padded = align4(name.len() + 1);
                let name_end = pos
                    .checked_add(padded)
                    .ok_or_else(|| "Corrupt FDT node name".to_string())?;
                if name_end > end {
                    return Err("FDT node name exceeds structure block".to_string());
                }
                out_struct.extend_from_slice(&FDT_BEGIN_NODE.to_be_bytes());
                out_struct.extend_from_slice(&dtb[pos..name_end]);
                pos = name_end;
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
                if pos.checked_add(8).filter(|&v| v <= end).is_none() {
                    return Err("Truncated FDT property header".to_string());
                }
                let plen = read_be32(dtb, pos)? as usize;
                let nameoff = read_be32(dtb, pos + 4)?;
                pos += 8;
                let val_end = pos
                    .checked_add(plen)
                    .ok_or_else(|| "Corrupt FDT property size".to_string())?;
                let padded_end = pos
                    .checked_add(align4(plen))
                    .ok_or_else(|| "Corrupt FDT property padding".to_string())?;
                if padded_end > end {
                    return Err("FDT property exceeds structure block".to_string());
                }
                let orig_val = &dtb[pos..val_end];
                pos = padded_end;

                let name_pos = off_strings
                    .checked_add(nameoff as usize)
                    .ok_or_else(|| "Corrupt FDT property name offset".to_string())?;
                if name_pos >= strings_end {
                    return Err("FDT property name offset out of range".to_string());
                }
                let pname = read_cstr(&dtb[..strings_end], name_pos)?;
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
    let image_size = read_be32(dtbo, 4)? as usize;
    let header_size = read_be32(dtbo, 8)?;
    let dt_entry_size = read_be32(dtbo, 12)? as usize;
    let dt_entry_count = read_be32(dtbo, 16)? as usize;
    let dt_entries_offset = read_be32(dtbo, 20)? as usize;
    let page_size = read_be32(dtbo, 24)?;
    let version = read_be32(dtbo, 28)?;

    if image_size < 32
        || image_size > dtbo.len()
        || header_size < 32
        || dt_entry_size < 32
        || dt_entries_offset < header_size as usize
    {
        return Err("Invalid DTBO entry layout".to_string());
    }

    let entries_bytes = dt_entry_count
        .checked_mul(dt_entry_size)
        .ok_or_else(|| "DTBO entry table size overflow".to_string())?;
    let header_area_size = dt_entries_offset
        .checked_add(entries_bytes)
        .ok_or_else(|| "DTBO entry table offset overflow".to_string())?;
    if header_area_size > image_size {
        return Err("DTBO entry table exceeds image size".to_string());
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
        if dt_offset < header_area_size {
            return Err(format!("DTB entry {i} overlaps DTBO header"));
        }
        let blob_end = dt_offset
            .checked_add(dt_size)
            .ok_or_else(|| format!("DTB entry {i} size overflow"))?;
        if blob_end > image_size {
            return Err(format!("DTB entry {i} exceeds declared image size"));
        }
        let blob = dtbo
            .get(dt_offset..blob_end)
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

    let total_size = header_area_size
        .checked_add(payload.len())
        .ok_or_else(|| "Patched DTBO size overflow".to_string())?;
    let new_total_size =
        u32::try_from(total_size).map_err(|_| "Patched DTBO exceeds 4 GiB".to_string())?;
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

#[cfg(test)]
mod tests {
    use super::*;

    fn push_u32(dst: &mut Vec<u8>, value: u32) {
        dst.extend_from_slice(&value.to_be_bytes());
    }

    fn push_node(dst: &mut Vec<u8>, name: &str) {
        push_u32(dst, FDT_BEGIN_NODE);
        dst.extend_from_slice(name.as_bytes());
        dst.push(0);
        while dst.len() & 3 != 0 {
            dst.push(0);
        }
    }

    fn push_property(dst: &mut Vec<u8>, name_offset: u32, value: &[u8]) {
        push_u32(dst, FDT_PROP);
        push_u32(dst, value.len() as u32);
        push_u32(dst, name_offset);
        dst.extend_from_slice(value);
        while dst.len() & 3 != 0 {
            dst.push(0);
        }
    }

    fn test_fdt() -> Vec<u8> {
        let strings = b"qcom,mdss-dsi-bypass-ram-command\0qcom,mdss-dsi-ram-command\0status\0";
        let ram_name = (b"qcom,mdss-dsi-bypass-ram-command\0").len() as u32;
        let status_name = ram_name + (b"qcom,mdss-dsi-ram-command\0").len() as u32;
        let mut structure = Vec::new();
        push_node(&mut structure, "");
        push_node(&mut structure, "panel-ch13726a");
        push_property(&mut structure, 0, &[0xAA, 0xBB]);
        push_property(&mut structure, ram_name, &[0xCC, 0xDD]);
        push_property(&mut structure, status_name, &[1]);
        push_u32(&mut structure, FDT_END_NODE);
        push_u32(&mut structure, FDT_END_NODE);
        push_u32(&mut structure, FDT_END);

        let off_rsv = 40usize;
        let off_struct = 56usize;
        let off_strings = off_struct + structure.len();
        let total_size = off_strings + strings.len();
        let mut fdt = Vec::with_capacity(total_size);
        for word in [
            FDT_MAGIC,
            total_size as u32,
            off_struct as u32,
            off_strings as u32,
            off_rsv as u32,
            17,
            16,
            0,
            strings.len() as u32,
            structure.len() as u32,
        ] {
            push_u32(&mut fdt, word);
        }
        fdt.extend_from_slice(&[0; 16]);
        fdt.extend_from_slice(&structure);
        fdt.extend_from_slice(strings);
        fdt
    }

    fn test_dtbo(dtb: &[u8]) -> Vec<u8> {
        let entry_offset = 64usize;
        let mut image = Vec::with_capacity(entry_offset + dtb.len());
        for word in [
            DTBO_MAGIC,
            (entry_offset + dtb.len()) as u32,
            32,
            32,
            1,
            32,
            4096,
            0,
        ] {
            push_u32(&mut image, word);
        }
        for word in [dtb.len() as u32, entry_offset as u32, 0, 0, 0, 0, 0, 0] {
            push_u32(&mut image, word);
        }
        image.extend_from_slice(dtb);
        image
    }

    #[test]
    fn patch_dtbo_replaces_both_panel_commands_and_preserves_magic() {
        let image = test_dtbo(&test_fdt());
        let bypass = [0x10, 0x20, 0x30];
        let ram = [0x40, 0x50];
        let (patched, replaced) = patch_dtbo_image(&image, &bypass, &ram).unwrap();
        assert_eq!(replaced, 2);
        assert_eq!(read_be32(&patched, 0).unwrap(), DTBO_MAGIC);
        assert_eq!(read_be32(&patched, 4).unwrap() as usize, patched.len());
        assert!(patched.windows(bypass.len()).any(|window| window == bypass));
        assert!(patched.windows(ram.len()).any(|window| window == ram));
    }

    #[test]
    fn malformed_dtbo_headers_are_rejected_without_panicking() {
        assert!(patch_dtbo_image(&[0; 40], &[], &[]).is_err());
        let mut image = test_dtbo(&test_fdt());
        image[16..20].copy_from_slice(&u32::MAX.to_be_bytes());
        assert!(patch_dtbo_image(&image, &[], &[]).is_err());
    }

    #[test]
    fn malformed_fdt_offsets_are_rejected_without_panicking() {
        let mut dtb = test_fdt();
        dtb[8..12].copy_from_slice(&u32::MAX.to_be_bytes());
        assert!(patch_fdt_bytes(&dtb, &[], &[]).is_err());
    }
}
