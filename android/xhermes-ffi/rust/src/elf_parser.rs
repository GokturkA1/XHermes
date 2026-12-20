use serde::Serialize;
use std::collections::BTreeSet;
use std::fs;
use std::path::Path;

const MAX_ELF_FILE_BYTES: u64 = 128 * 1024 * 1024;
pub const MAX_SYMBOLS_PER_TABLE: usize = 250_000;

const SHT_DYNSYM: u32 = 11;
pub const SHN_UNDEF: u16 = 0;
pub const STB_GLOBAL: u8 = 1;
pub const STB_WEAK: u8 = 2;
pub const STT_OBJECT: u8 = 1;
pub const STT_FUNC: u8 = 2;

#[derive(Clone, Debug, Default, Serialize)]
pub struct ExportedSymbols {
    pub functions: Vec<String>,
    pub objects: Vec<String>,
    pub other: Vec<String>,
    pub total: usize,
}

pub fn has_jni_exports(syms: &ExportedSymbols) -> bool {
    syms.functions
        .iter()
        .chain(syms.other.iter())
        .any(|s| s == "JNI_OnLoad" || s == "JNI_OnUnload" || s.starts_with("Java_"))
}

fn read_u16(bytes: &[u8], off: usize, big_endian: bool) -> Option<u16> {
    let slice: [u8; 2] = bytes.get(off..off + 2)?.try_into().ok()?;
    Some(if big_endian {
        u16::from_be_bytes(slice)
    } else {
        u16::from_le_bytes(slice)
    })
}

fn read_u32(bytes: &[u8], off: usize, big_endian: bool) -> Option<u32> {
    let slice: [u8; 4] = bytes.get(off..off + 4)?.try_into().ok()?;
    Some(if big_endian {
        u32::from_be_bytes(slice)
    } else {
        u32::from_le_bytes(slice)
    })
}

fn read_u64(bytes: &[u8], off: usize, big_endian: bool) -> Option<u64> {
    let slice: [u8; 8] = bytes.get(off..off + 8)?.try_into().ok()?;
    Some(if big_endian {
        u64::from_be_bytes(slice)
    } else {
        u64::from_le_bytes(slice)
    })
}

fn read_elf_cstr(bytes: &[u8], str_off: usize, str_size: usize, idx: usize) -> Option<String> {
    if idx == 0 || idx >= str_size {
        return None;
    }
    let start = str_off.checked_add(idx)?;
    let end_limit = str_off.saturating_add(str_size).min(bytes.len());
    if start >= end_limit {
        return None;
    }
    let mut end = start;
    while end < end_limit && bytes[end] != 0 {
        end += 1;
    }
    if end == start {
        return None;
    }
    Some(String::from_utf8_lossy(&bytes[start..end]).into_owned())
}

/// Pure safe-Rust ELF32 / ELF64 exported dynamic symbol (`.dynsym` / `.dynstr`) parser.
/// Used for on-disk `.so` files (including staged unloaded libraries) and cross-platform tests.
pub fn parse_elf_bytes_symbols(bytes: &[u8]) -> Result<ExportedSymbols, String> {
    if bytes.len() < 64 || &bytes[0..4] != b"\x7fELF" {
        return Err("Not a valid ELF shared library".to_owned());
    }
    let elf_class = bytes[4]; // 1 = ELF32, 2 = ELF64
    let big_endian = bytes[5] == 2;

    let mut functions = BTreeSet::new();
    let mut objects = BTreeSet::new();
    let mut other = BTreeSet::new();

    if elf_class == 2 {
        let e_shoff = read_u64(bytes, 40, big_endian).unwrap_or(0) as usize;
        let e_shentsize = read_u16(bytes, 58, big_endian).unwrap_or(0) as usize;
        let e_shnum = read_u16(bytes, 60, big_endian).unwrap_or(0) as usize;
        if e_shoff == 0 || e_shoff >= bytes.len() || e_shentsize < 64 || e_shnum == 0 {
            return Ok(ExportedSymbols::default());
        }

        for i in 0..e_shnum {
            let sh_base = match e_shoff.checked_add(i.saturating_mul(e_shentsize)) {
                Some(b) if b + 64 <= bytes.len() => b,
                _ => break,
            };
            let sh_type = read_u32(bytes, sh_base + 4, big_endian).unwrap_or(0);
            if sh_type != SHT_DYNSYM {
                continue;
            }
            let sym_off = read_u64(bytes, sh_base + 24, big_endian).unwrap_or(0) as usize;
            let sym_size = read_u64(bytes, sh_base + 32, big_endian).unwrap_or(0) as usize;
            let sh_link = read_u32(bytes, sh_base + 40, big_endian).unwrap_or(0) as usize;
            let raw_entsize = read_u64(bytes, sh_base + 56, big_endian).unwrap_or(0) as usize;
            let entsize = raw_entsize.max(24);
            if sh_link >= e_shnum {
                continue;
            }
            let str_sh_base = match e_shoff.checked_add(sh_link.saturating_mul(e_shentsize)) {
                Some(b) if b + 64 <= bytes.len() => b,
                _ => continue,
            };
            let str_off = read_u64(bytes, str_sh_base + 24, big_endian).unwrap_or(0) as usize;
            let str_size = read_u64(bytes, str_sh_base + 32, big_endian).unwrap_or(0) as usize;
            if sym_off >= bytes.len() || sym_size == 0 || str_off >= bytes.len() || str_size == 0 {
                continue;
            }
            let max_avail = (bytes.len() - sym_off) / entsize;
            let count = (sym_size / entsize).min(max_avail).min(MAX_SYMBOLS_PER_TABLE);
            for s in 0..count {
                let entry_off = sym_off + s * entsize;
                if entry_off + 24 > bytes.len() {
                    break;
                }
                let st_name = read_u32(bytes, entry_off, big_endian).unwrap_or(0) as usize;
                let st_info = bytes[entry_off + 4];
                let st_shndx = read_u16(bytes, entry_off + 6, big_endian).unwrap_or(0);
                let bind = st_info >> 4;
                let stype = st_info & 0x0f;
                if st_shndx == SHN_UNDEF || (bind != STB_GLOBAL && bind != STB_WEAK) {
                    continue;
                }
                if let Some(name) = read_elf_cstr(bytes, str_off, str_size, st_name) {
                    match stype {
                        STT_FUNC => {
                            functions.insert(name);
                        }
                        STT_OBJECT => {
                            objects.insert(name);
                        }
                        _ => {
                            other.insert(name);
                        }
                    }
                }
            }
        }
    } else if elf_class == 1 {
        let e_shoff = read_u32(bytes, 32, big_endian).unwrap_or(0) as usize;
        let e_shentsize = read_u16(bytes, 46, big_endian).unwrap_or(0) as usize;
        let e_shnum = read_u16(bytes, 48, big_endian).unwrap_or(0) as usize;
        if e_shoff == 0 || e_shoff >= bytes.len() || e_shentsize < 40 || e_shnum == 0 {
            return Ok(ExportedSymbols::default());
        }

        for i in 0..e_shnum {
            let sh_base = match e_shoff.checked_add(i.saturating_mul(e_shentsize)) {
                Some(b) if b + 40 <= bytes.len() => b,
                _ => break,
            };
            let sh_type = read_u32(bytes, sh_base + 4, big_endian).unwrap_or(0);
            if sh_type != SHT_DYNSYM {
                continue;
            }
            let sym_off = read_u32(bytes, sh_base + 16, big_endian).unwrap_or(0) as usize;
            let sym_size = read_u32(bytes, sh_base + 20, big_endian).unwrap_or(0) as usize;
            let sh_link = read_u32(bytes, sh_base + 24, big_endian).unwrap_or(0) as usize;
            let raw_entsize = read_u32(bytes, sh_base + 36, big_endian).unwrap_or(0) as usize;
            let entsize = raw_entsize.max(16);
            if sh_link >= e_shnum {
                continue;
            }
            let str_sh_base = match e_shoff.checked_add(sh_link.saturating_mul(e_shentsize)) {
                Some(b) if b + 40 <= bytes.len() => b,
                _ => continue,
            };
            let str_off = read_u32(bytes, str_sh_base + 16, big_endian).unwrap_or(0) as usize;
            let str_size = read_u32(bytes, str_sh_base + 20, big_endian).unwrap_or(0) as usize;
            if sym_off >= bytes.len() || sym_size == 0 || str_off >= bytes.len() || str_size == 0 {
                continue;
            }
            let max_avail = (bytes.len() - sym_off) / entsize;
            let count = (sym_size / entsize).min(max_avail).min(MAX_SYMBOLS_PER_TABLE);
            for s in 0..count {
                let entry_off = sym_off + s * entsize;
                if entry_off + 16 > bytes.len() {
                    break;
                }
                let st_name = read_u32(bytes, entry_off, big_endian).unwrap_or(0) as usize;
                let st_info = bytes[entry_off + 12];
                let st_shndx = read_u16(bytes, entry_off + 14, big_endian).unwrap_or(0);
                let bind = st_info >> 4;
                let stype = st_info & 0x0f;
                if st_shndx == SHN_UNDEF || (bind != STB_GLOBAL && bind != STB_WEAK) {
                    continue;
                }
                if let Some(name) = read_elf_cstr(bytes, str_off, str_size, st_name) {
                    match stype {
                        STT_FUNC => {
                            functions.insert(name);
                        }
                        STT_OBJECT => {
                            objects.insert(name);
                        }
                        _ => {
                            other.insert(name);
                        }
                    }
                }
            }
        }
    } else {
        return Err(format!("Unsupported ELF class: {elf_class}"));
    }

    let total = functions.len() + objects.len() + other.len();
    Ok(ExportedSymbols {
        functions: functions.into_iter().collect(),
        objects: objects.into_iter().collect(),
        other: other.into_iter().collect(),
        total,
    })
}

pub fn parse_elf_file_symbols(path: &Path) -> Result<ExportedSymbols, String> {
    let meta = fs::metadata(path).map_err(|e| format!("Cannot stat {}: {e}", path.display()))?;
    if !meta.is_file() {
        return Err(format!("Not a regular file: {}", path.display()));
    }
    if meta.len() > MAX_ELF_FILE_BYTES {
        return Err(format!("ELF file too large ({} bytes)", meta.len()));
    }
    let bytes = fs::read(path).map_err(|e| format!("Cannot read {}: {e}", path.display()))?;
    parse_elf_bytes_symbols(&bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_synthetic_elf64(symbols: &[(&str, u8, u16)]) -> Vec<u8> {
        let mut strtab: Vec<u8> = vec![0];
        let mut sym_entries: Vec<u8> = Vec::new();
        sym_entries.extend_from_slice(&[0u8; 24]);

        for &(name, info, shndx) in symbols {
            let name_off = strtab.len() as u32;
            strtab.extend_from_slice(name.as_bytes());
            strtab.push(0);

            sym_entries.extend_from_slice(&name_off.to_le_bytes());
            sym_entries.push(info);
            sym_entries.push(0);
            sym_entries.extend_from_slice(&shndx.to_le_bytes());
            sym_entries.extend_from_slice(&0x1000u64.to_le_bytes());
            sym_entries.extend_from_slice(&0x20u64.to_le_bytes());
        }

        let sym_off: u64 = 64;
        let sym_size = sym_entries.len() as u64;
        let str_off = sym_off + sym_size;
        let str_size = strtab.len() as u64;
        let shoff = str_off + str_size;

        let mut buf = vec![0u8; 64];
        buf[0..4].copy_from_slice(b"\x7fELF");
        buf[4] = 2;
        buf[5] = 1;
        buf[40..48].copy_from_slice(&shoff.to_le_bytes());
        buf[58..60].copy_from_slice(&64u16.to_le_bytes());
        buf[60..62].copy_from_slice(&3u16.to_le_bytes());

        buf.extend_from_slice(&sym_entries);
        buf.extend_from_slice(&strtab);
        buf.extend_from_slice(&[0u8; 64]);

        let mut sh1 = [0u8; 64];
        sh1[4..8].copy_from_slice(&SHT_DYNSYM.to_le_bytes());
        sh1[24..32].copy_from_slice(&sym_off.to_le_bytes());
        sh1[32..40].copy_from_slice(&sym_size.to_le_bytes());
        sh1[40..44].copy_from_slice(&2u32.to_le_bytes());
        sh1[56..64].copy_from_slice(&24u64.to_le_bytes());
        buf.extend_from_slice(&sh1);

        let mut sh2 = [0u8; 64];
        sh2[4..8].copy_from_slice(&3u32.to_le_bytes());
        sh2[24..32].copy_from_slice(&str_off.to_le_bytes());
        sh2[32..40].copy_from_slice(&str_size.to_le_bytes());
        buf.extend_from_slice(&sh2);

        buf
    }

    fn build_synthetic_elf32(symbols: &[(&str, u8, u16)]) -> Vec<u8> {
        let mut strtab: Vec<u8> = vec![0];
        let mut sym_entries: Vec<u8> = Vec::new();
        sym_entries.extend_from_slice(&[0u8; 16]);

        for &(name, info, shndx) in symbols {
            let name_off = strtab.len() as u32;
            strtab.extend_from_slice(name.as_bytes());
            strtab.push(0);

            sym_entries.extend_from_slice(&name_off.to_le_bytes());
            sym_entries.extend_from_slice(&0x1000u32.to_le_bytes());
            sym_entries.extend_from_slice(&0x10u32.to_le_bytes());
            sym_entries.push(info);
            sym_entries.push(0);
            sym_entries.extend_from_slice(&shndx.to_le_bytes());
        }

        let sym_off: u32 = 64;
        let sym_size = sym_entries.len() as u32;
        let str_off = sym_off + sym_size;
        let str_size = strtab.len() as u32;
        let shoff = str_off + str_size;

        let mut buf = vec![0u8; 64];
        buf[0..4].copy_from_slice(b"\x7fELF");
        buf[4] = 1;
        buf[5] = 1;
        buf[32..36].copy_from_slice(&shoff.to_le_bytes());
        buf[46..48].copy_from_slice(&40u16.to_le_bytes());
        buf[48..50].copy_from_slice(&3u16.to_le_bytes());

        buf.extend_from_slice(&sym_entries);
        buf.extend_from_slice(&strtab);
        buf.extend_from_slice(&[0u8; 40]);

        let mut sh1 = [0u8; 40];
        sh1[4..8].copy_from_slice(&SHT_DYNSYM.to_le_bytes());
        sh1[16..20].copy_from_slice(&sym_off.to_le_bytes());
        sh1[20..24].copy_from_slice(&sym_size.to_le_bytes());
        sh1[24..28].copy_from_slice(&2u32.to_le_bytes());
        sh1[36..40].copy_from_slice(&16u32.to_le_bytes());
        buf.extend_from_slice(&sh1);

        let mut sh2 = [0u8; 40];
        sh2[4..8].copy_from_slice(&3u32.to_le_bytes());
        sh2[16..20].copy_from_slice(&str_off.to_le_bytes());
        sh2[20..24].copy_from_slice(&str_size.to_le_bytes());
        buf.extend_from_slice(&sh2);

        buf
    }

    #[test]
    fn parses_elf64_symbols_and_detects_jni() {
        let elf = build_synthetic_elf64(&[
            ("JNI_OnLoad", (STB_GLOBAL << 4) | STT_FUNC, 1),
            ("Java_com_example_App_init", (STB_GLOBAL << 4) | STT_FUNC, 1),
            ("g_version", (STB_GLOBAL << 4) | STT_OBJECT, 2),
            ("undef_import", (STB_GLOBAL << 4) | STT_FUNC, SHN_UNDEF),
            ("local_helper", STT_FUNC, 1),
        ]);
        let syms = parse_elf_bytes_symbols(&elf).expect("valid elf64");
        assert_eq!(syms.functions, vec!["JNI_OnLoad", "Java_com_example_App_init"]);
        assert_eq!(syms.objects, vec!["g_version"]);
        assert_eq!(syms.total, 3);
        assert!(has_jni_exports(&syms));
    }

    #[test]
    fn parses_elf32_symbols_non_jni() {
        let elf = build_synthetic_elf32(&[
            ("sum", (STB_GLOBAL << 4) | STT_FUNC, 1),
            ("weak_obj", (STB_WEAK << 4) | STT_OBJECT, 2),
        ]);
        let syms = parse_elf_bytes_symbols(&elf).expect("valid elf32");
        assert_eq!(syms.functions, vec!["sum"]);
        assert_eq!(syms.objects, vec!["weak_obj"]);
        assert!(!has_jni_exports(&syms));
    }
}
