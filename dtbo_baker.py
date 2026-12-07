"""Pure-Python FDT & Qualcomm DTBO patcher for CH13726A 120Hz gamma commands."""
import struct

FDT_MAGIC = 0xD00DFEED
DTBO_MAGIC = 0xD7B7AB1E
FDT_BEGIN_NODE = 1
FDT_END_NODE = 2
FDT_PROP = 3
FDT_NOP = 4
FDT_END = 9


def _align4(n: int) -> int:
    return (n + 3) & ~3


def patch_fdt_bytes(dtb: bytes, bypass_cmd: bytes, ram_cmd: bytes) -> tuple[bytes, int]:
    """Rebuild an FDT blob, replacing qcom,mdss-dsi-bypass-ram-command & ram-command inside ch13726a."""
    (magic, totalsize, off_struct, off_strings, off_rsv,
     version, last_comp, boot_cpu, sz_strings, sz_struct) = struct.unpack(">10I", dtb[:40])
    if magic != FDT_MAGIC:
        raise ValueError(f"Invalid FDT magic: {hex(magic)}")

    def get_str(off: int) -> str:
        end = dtb.find(b"\x00", off_strings + off)
        return dtb[off_strings + off:end].decode("ascii", "replace")

    pos = off_struct
    end = off_struct + sz_struct
    out_struct = bytearray()
    path = []
    in_ch13726a = False
    ch_depth = 0
    replaced = 0

    while pos < end:
        tok, = struct.unpack(">I", dtb[pos:pos + 4])
        pos += 4
        if tok == FDT_BEGIN_NODE:
            nul = dtb.find(b"\x00", pos)
            name = dtb[pos:nul].decode("ascii", "replace")
            name_padded_len = _align4((nul - pos) + 1)
            out_struct += struct.pack(">I", FDT_BEGIN_NODE)
            out_struct += dtb[pos:pos + name_padded_len]
            pos += name_padded_len
            path.append(name)
            if "ch13726a" in name.lower():
                in_ch13726a = True
                ch_depth = len(path)
        elif tok == FDT_END_NODE:
            out_struct += struct.pack(">I", FDT_END_NODE)
            if in_ch13726a and len(path) == ch_depth:
                in_ch13726a = False
            path.pop()
        elif tok == FDT_PROP:
            plen, nameoff = struct.unpack(">II", dtb[pos:pos + 8])
            pos += 8
            pval = dtb[pos:pos + plen]
            pos += _align4(plen)
            pname = get_str(nameoff)
            if in_ch13726a and pname == "qcom,mdss-dsi-bypass-ram-command":
                pval = bypass_cmd
                replaced += 1
            elif in_ch13726a and pname == "qcom,mdss-dsi-ram-command":
                pval = ram_cmd
                replaced += 1
            out_struct += struct.pack(">III", FDT_PROP, len(pval), nameoff)
            out_struct += pval
            pad = (-len(pval)) & 3
            if pad:
                out_struct += b"\x00" * pad
        elif tok == FDT_NOP:
            out_struct += struct.pack(">I", FDT_NOP)
        elif tok == FDT_END:
            out_struct += struct.pack(">I", FDT_END)
            break
        else:
            raise ValueError(f"Unknown FDT token {tok}")

    rsv_block = dtb[off_rsv:off_struct]
    str_block = dtb[off_strings:off_strings + sz_strings]

    new_off_struct = off_rsv + len(rsv_block)
    new_sz_struct = len(out_struct)
    new_off_strings = new_off_struct + new_sz_struct
    new_totalsize = new_off_strings + len(str_block)

    header = struct.pack(
        ">10I", FDT_MAGIC, new_totalsize, new_off_struct, new_off_strings,
        off_rsv, version, last_comp, boot_cpu, len(str_block), new_sz_struct
    )
    extra_pre = dtb[40:off_rsv]
    return header + extra_pre + rsv_block + bytes(out_struct) + str_block, replaced


def patch_dtbo_image(dtbo: bytes, bypass_cmd: bytes, ram_cmd: bytes) -> tuple[bytes, int]:
    """Patch all matching ch13726a DTB entries in a Qualcomm/Android DTBO image."""
    (magic, total_size, header_size, dt_entry_size, dt_entry_count,
     dt_entries_offset, page_size, version) = struct.unpack(">8I", dtbo[:32])
    if magic != DTBO_MAGIC:
        raise ValueError(f"Invalid DTBO magic: {hex(magic)}")

    entries = []
    for i in range(dt_entry_count):
        off = dt_entries_offset + i * dt_entry_size
        fields = list(struct.unpack(">8I", dtbo[off:off + 32]))
        extra = dtbo[off + 32:off + dt_entry_size]
        entries.append((fields, extra))

    total_replaced = 0
    new_blobs = []
    for fields, _extra in entries:
        dt_size, dt_offset = fields[0], fields[1]
        blob = dtbo[dt_offset:dt_offset + dt_size]
        if b"ch13726a" in blob.lower():
            new_blob, rep = patch_fdt_bytes(blob, bypass_cmd, ram_cmd)
            total_replaced += rep
            new_blobs.append(new_blob)
        else:
            new_blobs.append(blob)

    out_header_area_size = dt_entries_offset + dt_entry_count * dt_entry_size
    cur_offset = out_header_area_size
    new_entry_bytes = bytearray()
    payload = bytearray()

    for (fields, extra), blob in zip(entries, new_blobs):
        fields[0] = len(blob)
        fields[1] = cur_offset
        new_entry_bytes += struct.pack(">8I", *fields) + extra
        payload += blob
        pad = (-len(blob)) & 3
        if pad:
            payload += b"\x00" * pad
        cur_offset += len(blob) + pad

    new_total_size = out_header_area_size + len(payload)
    new_hdr = struct.pack(
        ">8I", magic, new_total_size, header_size, dt_entry_size,
        dt_entry_count, dt_entries_offset, page_size, version
    )
    between = dtbo[32:dt_entries_offset]
    return new_hdr + between + bytes(new_entry_bytes) + bytes(payload), total_replaced
