use crate::dl;
use libc::c_void;
use serde::Serialize;
use std::collections::BTreeSet;
use std::fs;
use std::path::Path;

const MAX_ELF_FILE_BYTES: u64 = 128 * 1024 * 1024;
const MAX_SYMBOLS_PER_TABLE: usize = 250_000;

const SHT_DYNSYM: u32 = 11;
const SHN_UNDEF: u16 = 0;
const STB_GLOBAL: u8 = 1;
const STB_WEAK: u8 = 2;
const STT_OBJECT: u8 = 1;
const STT_FUNC: u8 = 2;

#[cfg(any(target_os = "linux", target_os = "android"))]
const PT_LOAD: u32 = 1;
#[cfg(any(target_os = "linux", target_os = "android"))]
const PT_DYNAMIC: u32 = 2;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_NULL: isize = 0;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_HASH: isize = 4;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_STRTAB: isize = 5;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_SYMTAB: isize = 6;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_STRSZ: isize = 10;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_SYMENT: isize = 11;
#[cfg(any(target_os = "linux", target_os = "android"))]
const DT_GNU_HASH: isize = 0x6fff_fef5_u32 as isize;

#[derive(Clone, Debug, Default, Serialize)]
pub struct ExportedSymbols {
    pub functions: Vec<String>,
    pub objects: Vec<String>,
    pub other: Vec<String>,
    pub total: usize,
}

#[derive(Clone, Debug, Default)]
pub struct LoadedModuleInfo {
    pub path: String,
    pub base_addr: usize,
    pub load_bias: usize,
}

pub fn format_hex_ptr(addr: usize) -> String {
    format!("0x{:x}", addr as u64)
}

fn lib_name_matches(candidate_path: &str, query: &str) -> bool {
    let q = query.trim();
    if q.is_empty() || candidate_path.is_empty() {
        return false;
    }
    if candidate_path == q {
        return true;
    }
    let cand_base = candidate_path.rsplit('/').next().unwrap_or(candidate_path);
    let query_base = q.rsplit('/').next().unwrap_or(q);
    if cand_base == q || cand_base == query_base {
        // If query included a directory path, require suffix match to avoid matching wrong copy
        if q.contains('/') {
            return candidate_path.ends_with(q);
        }
        return true;
    }
    if !q.contains('/') {
        // Allow short stem queries like "c" -> "libc.so" or "libsum" -> "libsum.so"
        if !q.ends_with(".so") {
            let with_so = format!("{q}.so");
            if cand_base == with_so {
                return true;
            }
            if !q.starts_with("lib") {
                let with_lib_so = format!("lib{q}.so");
                if cand_base == with_lib_so {
                    return true;
                }
            }
        }
    }
    false
}

#[cfg(any(target_os = "linux", target_os = "android"))]
#[repr(C)]
struct ElfDynNative {
    d_tag: isize,
    d_val: usize,
}

#[cfg(all(any(target_os = "linux", target_os = "android"), target_pointer_width = "64"))]
#[repr(C)]
struct ElfSymNative {
    st_name: u32,
    st_info: u8,
    st_other: u8,
    st_shndx: u16,
    st_value: u64,
    st_size: u64,
}

#[cfg(all(any(target_os = "linux", target_os = "android"), target_pointer_width = "32"))]
#[repr(C)]
struct ElfSymNative {
    st_name: u32,
    st_value: u32,
    st_size: u32,
    st_info: u8,
    st_other: u8,
    st_shndx: u16,
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn relocate_dyn_ptr(dlpi_addr: usize, raw: usize) -> usize {
    if raw == 0 {
        return 0;
    }
    if dlpi_addr != 0 && raw < dlpi_addr {
        dlpi_addr.wrapping_add(raw)
    } else {
        raw
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
unsafe fn dyn_sym_count(dt_hash: usize, dt_gnu_hash: usize) -> usize {
    if dt_hash != 0 {
        let hash_ptr = dt_hash as *const u32;
        let nchain = *hash_ptr.add(1) as usize;
        if nchain > 0 && nchain <= MAX_SYMBOLS_PER_TABLE {
            return nchain;
        }
    }
    if dt_gnu_hash != 0 {
        let hdr = dt_gnu_hash as *const u32;
        let nbuckets = *hdr as usize;
        let symoffset = *hdr.add(1) as usize;
        let bloom_size = *hdr.add(2) as usize;
        if nbuckets == 0 || nbuckets > 262_144 || bloom_size > 262_144 || symoffset > MAX_SYMBOLS_PER_TABLE {
            return 0;
        }
        let bloom_bytes = bloom_size.saturating_mul(std::mem::size_of::<usize>());
        let buckets_addr = dt_gnu_hash.saturating_add(16).saturating_add(bloom_bytes);
        let buckets = buckets_addr as *const u32;
        let mut max_sym: usize = 0;
        for i in 0..nbuckets {
            let b = *buckets.add(i) as usize;
            if b > max_sym {
                max_sym = b;
            }
        }
        if max_sym == 0 {
            return symoffset.min(MAX_SYMBOLS_PER_TABLE);
        }
        if max_sym < symoffset {
            return symoffset.min(MAX_SYMBOLS_PER_TABLE);
        }
        let chains_addr = buckets_addr.saturating_add(nbuckets.saturating_mul(4));
        let chains = chains_addr as *const u32;
        let mut idx = max_sym - symoffset;
        let mut guard = 0usize;
        while guard < MAX_SYMBOLS_PER_TABLE {
            let val = *chains.add(idx);
            if (val & 1) != 0 {
                break;
            }
            max_sym += 1;
            idx += 1;
            guard += 1;
        }
        return (max_sym + 1).min(MAX_SYMBOLS_PER_TABLE);
    }
    0
}

#[cfg(any(target_os = "linux", target_os = "android"))]
unsafe fn read_cstr_bounded(strtab: *const u8, strsz: usize, offset: usize) -> Option<String> {
    if strtab.is_null() || offset == 0 || offset >= strsz {
        return None;
    }
    let start = strtab.add(offset);
    let max_len = (strsz - offset).min(4096);
    let mut len = 0usize;
    while len < max_len && *start.add(len) != 0 {
        len += 1;
    }
    if len == 0 {
        return None;
    }
    let bytes = std::slice::from_raw_parts(start, len);
    Some(String::from_utf8_lossy(bytes).into_owned())
}

#[cfg(any(target_os = "linux", target_os = "android"))]
struct DynTables {
    strtab: *const u8,
    strsz: usize,
    symtab: usize,
    syment: usize,
    sym_count: usize,
}

#[cfg(any(target_os = "linux", target_os = "android"))]
unsafe fn extract_dyn_tables(info: &libc::dl_phdr_info) -> Option<DynTables> {
    if info.dlpi_phdr.is_null() || info.dlpi_phnum == 0 {
        return None;
    }
    let base = info.dlpi_addr as usize;
    let mut dyn_ptr: *const ElfDynNative = std::ptr::null();
    for i in 0..(info.dlpi_phnum as usize) {
        let phdr = &*info.dlpi_phdr.add(i);
        if phdr.p_type == PT_DYNAMIC {
            dyn_ptr = base.wrapping_add(phdr.p_vaddr as usize) as *const ElfDynNative;
            break;
        }
    }
    if dyn_ptr.is_null() {
        return None;
    }

    let mut strtab: usize = 0;
    let mut strsz: usize = 0;
    let mut symtab: usize = 0;
    let mut syment: usize = std::mem::size_of::<ElfSymNative>();
    let mut dt_hash: usize = 0;
    let mut dt_gnu_hash: usize = 0;

    let mut cur = dyn_ptr;
    for _ in 0..4096 {
        let tag = (*cur).d_tag;
        let val = (*cur).d_val;
        if tag == DT_NULL {
            break;
        }
        match tag {
            DT_STRTAB => strtab = relocate_dyn_ptr(base, val),
            DT_STRSZ => strsz = val,
            DT_SYMTAB => symtab = relocate_dyn_ptr(base, val),
            DT_SYMENT if val >= std::mem::size_of::<ElfSymNative>() => syment = val,
            DT_HASH => dt_hash = relocate_dyn_ptr(base, val),
            DT_GNU_HASH => dt_gnu_hash = relocate_dyn_ptr(base, val),
            _ => {}
        }
        cur = cur.add(1);
    }

    if strtab == 0 || symtab == 0 || strsz == 0 || strsz > 64 * 1024 * 1024 {
        return None;
    }
    let sym_count = dyn_sym_count(dt_hash, dt_gnu_hash);
    if sym_count == 0 {
        return None;
    }

    Some(DynTables {
        strtab: strtab as *const u8,
        strsz,
        symtab,
        syment,
        sym_count,
    })
}

#[cfg(any(target_os = "linux", target_os = "android"))]
unsafe fn module_base_from_phdr(info: &libc::dl_phdr_info) -> usize {
    let load_bias = info.dlpi_addr as usize;
    if !info.dlpi_phdr.is_null() && info.dlpi_phnum > 0 {
        let mut min_vaddr: Option<usize> = None;
        for i in 0..(info.dlpi_phnum as usize) {
            let phdr = &*info.dlpi_phdr.add(i);
            if phdr.p_type == PT_LOAD {
                let v = phdr.p_vaddr as usize;
                min_vaddr = Some(match min_vaddr {
                    Some(prev) => prev.min(v),
                    None => v,
                });
            }
        }
        if let Some(v) = min_vaddr {
            return load_bias.wrapping_add(v);
        }
    }
    load_bias
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub fn find_loaded_module(lib_query: &str) -> Option<LoadedModuleInfo> {
    if lib_query.trim().is_empty() {
        return None;
    }

    struct SearchCtx<'a> {
        query: &'a str,
        found: Option<LoadedModuleInfo>,
    }

    unsafe extern "C" fn cb(
        info: *mut libc::dl_phdr_info,
        _size: libc::size_t,
        data: *mut c_void,
    ) -> libc::c_int {
        if info.is_null() || data.is_null() {
            return 0;
        }
        let ctx = &mut *(data as *mut SearchCtx);
        let info_ref = &*info;
        if info_ref.dlpi_name.is_null() {
            return 0;
        }
        let name = std::ffi::CStr::from_ptr(info_ref.dlpi_name)
            .to_string_lossy()
            .into_owned();
        if lib_name_matches(&name, ctx.query) {
            ctx.found = Some(LoadedModuleInfo {
                path: name,
                base_addr: module_base_from_phdr(info_ref),
                load_bias: info_ref.dlpi_addr as usize,
            });
            return 1;
        }
        0
    }

    let mut ctx = SearchCtx {
        query: lib_query,
        found: None,
    };
    unsafe {
        libc::dl_iterate_phdr(Some(cb), &mut ctx as *mut SearchCtx as *mut c_void);
    }
    if ctx.found.is_some() {
        return ctx.found;
    }

    // Fallback: inspect /proc/self/maps for custom-mapped shared objects
    find_module_in_proc_maps(lib_query)
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
pub fn find_loaded_module(_lib_query: &str) -> Option<LoadedModuleInfo> {
    None
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn find_module_in_proc_maps(lib_query: &str) -> Option<LoadedModuleInfo> {
    let maps = fs::read_to_string("/proc/self/maps").ok()?;
    for line in maps.lines() {
        let mut parts = line.split_whitespace();
        let range = parts.next()?;
        let _perms = parts.next()?;
        let _offset = parts.next()?;
        let _dev = parts.next()?;
        let _inode = parts.next()?;
        let path = match parts.next() {
            Some(p) => p,
            None => continue,
        };
        if lib_name_matches(path, lib_query) {
            let start_hex = range.split('-').next()?;
            let base = usize::from_str_radix(start_hex, 16).ok()?;
            return Some(LoadedModuleInfo {
                path: path.to_owned(),
                base_addr: base,
                load_bias: base,
            });
        }
    }
    None
}

pub fn is_loaded(lib_query: &str) -> bool {
    find_loaded_module(lib_query).is_some()
}

pub fn get_base_address(lib_query: &str) -> usize {
    find_loaded_module(lib_query)
        .map(|m| m.base_addr)
        .unwrap_or(0)
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn resolve_symbol_via_phdr(lib_query: &str, sym_name: &str) -> Option<usize> {
    if lib_query.trim().is_empty() || sym_name.trim().is_empty() {
        return None;
    }

    struct SymSearchCtx<'a> {
        query: &'a str,
        symbol: &'a str,
        addr: Option<usize>,
    }

    unsafe extern "C" fn cb(
        info: *mut libc::dl_phdr_info,
        _size: libc::size_t,
        data: *mut c_void,
    ) -> libc::c_int {
        if info.is_null() || data.is_null() {
            return 0;
        }
        let ctx = &mut *(data as *mut SymSearchCtx);
        let info_ref = &*info;
        if info_ref.dlpi_name.is_null() {
            return 0;
        }
        let name = std::ffi::CStr::from_ptr(info_ref.dlpi_name)
            .to_string_lossy()
            .into_owned();
        if !lib_name_matches(&name, ctx.query) {
            return 0;
        }
        let tables = match extract_dyn_tables(info_ref) {
            Some(t) => t,
            None => return 0,
        };
        let load_bias = info_ref.dlpi_addr as usize;
        for i in 0..tables.sym_count {
            let sym = &*((tables.symtab + i * tables.syment) as *const ElfSymNative);
            if sym.st_shndx == SHN_UNDEF || sym.st_value == 0 {
                continue;
            }
            let bind = sym.st_info >> 4;
            if bind != STB_GLOBAL && bind != STB_WEAK {
                continue;
            }
            if let Some(s) = read_cstr_bounded(tables.strtab, tables.strsz, sym.st_name as usize) {
                if s == ctx.symbol {
                    ctx.addr = Some(load_bias.wrapping_add(sym.st_value as usize));
                    return 1;
                }
            }
        }
        0
    }

    let mut ctx = SymSearchCtx {
        query: lib_query,
        symbol: sym_name,
        addr: None,
    };
    unsafe {
        libc::dl_iterate_phdr(Some(cb), &mut ctx as *mut SymSearchCtx as *mut c_void);
    }
    ctx.addr
}

/// Resolves the runtime address of an exported symbol inside a library (or across
/// `RTLD_DEFAULT` when `lib_query` is empty / `"*"` / `"RTLD_DEFAULT"`).
/// Uses `dlsym` first and falls back to namespace-independent `PT_DYNAMIC` lookup.
pub fn get_symbol_ptr(lib_query: &str, sym_name: &str) -> Result<usize, String> {
    let sym = sym_name.trim();
    if sym.is_empty() {
        return Err("Symbol name is empty".to_owned());
    }
    let lib = lib_query.trim();

    if lib.is_empty() || lib == "*" || lib.eq_ignore_ascii_case("RTLD_DEFAULT") {
        return match dl::resolve_default_symbol(sym) {
            Ok(p) => Ok(p as usize),
            Err(_) => Ok(0),
        };
    }

    // 1. Try RTLD_NOLOAD / cached handle dlsym (never loads an unloaded library)
    if let Ok(handle) = dl::open_lib_noload(lib) {
        if let Ok(p) = dl::resolve_symbol(handle, sym) {
            return Ok(p as usize);
        }
    }

    // 2. Namespace-independent PT_DYNAMIC walk via dl_iterate_phdr (bypasses Android clns/RTLD_LOCAL)
    #[cfg(any(target_os = "linux", target_os = "android"))]
    if let Some(addr) = resolve_symbol_via_phdr(lib, sym) {
        return Ok(addr);
    }

    // 3. If an explicit staged path was given, try dl::open_lib + dlsym
    if lib.starts_with('/') {
        if let Ok(handle) = dl::open_lib(lib) {
            if let Ok(p) = dl::resolve_symbol(handle, sym) {
                return Ok(p as usize);
            }
        }
    }

    Ok(0)
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn get_symbols_from_phdr(lib_query: &str) -> Option<ExportedSymbols> {
    struct ListCtx<'a> {
        query: &'a str,
        result: Option<ExportedSymbols>,
    }

    unsafe extern "C" fn cb(
        info: *mut libc::dl_phdr_info,
        _size: libc::size_t,
        data: *mut c_void,
    ) -> libc::c_int {
        if info.is_null() || data.is_null() {
            return 0;
        }
        let ctx = &mut *(data as *mut ListCtx);
        let info_ref = &*info;
        if info_ref.dlpi_name.is_null() {
            return 0;
        }
        let name = std::ffi::CStr::from_ptr(info_ref.dlpi_name)
            .to_string_lossy()
            .into_owned();
        if !lib_name_matches(&name, ctx.query) {
            return 0;
        }
        let tables = match extract_dyn_tables(info_ref) {
            Some(t) => t,
            None => return 0,
        };

        let mut functions = BTreeSet::new();
        let mut objects = BTreeSet::new();
        let mut other = BTreeSet::new();

        for i in 0..tables.sym_count {
            let sym = &*((tables.symtab + i * tables.syment) as *const ElfSymNative);
            if sym.st_shndx == SHN_UNDEF {
                continue;
            }
            let bind = sym.st_info >> 4;
            let stype = sym.st_info & 0x0f;
            if bind != STB_GLOBAL && bind != STB_WEAK {
                continue;
            }
            if let Some(s) = read_cstr_bounded(tables.strtab, tables.strsz, sym.st_name as usize) {
                match stype {
                    STT_FUNC => {
                        functions.insert(s);
                    }
                    STT_OBJECT => {
                        objects.insert(s);
                    }
                    _ => {
                        other.insert(s);
                    }
                }
            }
        }

        let total = functions.len() + objects.len() + other.len();
        ctx.result = Some(ExportedSymbols {
            functions: functions.into_iter().collect(),
            objects: objects.into_iter().collect(),
            other: other.into_iter().collect(),
            total,
        });
        1
    }

    let mut ctx = ListCtx {
        query: lib_query,
        result: None,
    };
    unsafe {
        libc::dl_iterate_phdr(Some(cb), &mut ctx as *mut ListCtx as *mut c_void);
    }
    ctx.result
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

/// Pure-Rust ELF32 / ELF64 exported dynamic symbol (`.dynsym` / `.dynstr`) parser.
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

fn parse_elf_file_symbols(path: &Path) -> Result<ExportedSymbols, String> {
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

/// Lists exported ELF dynamic symbols (`functions`, `objects`, `other`, `total`)
/// of a loaded `.so` (via in-memory `PT_DYNAMIC`) or an on-disk `.so` file path.
pub fn get_symbols(lib_query: &str) -> Result<ExportedSymbols, String> {
    let q = lib_query.trim();
    if q.is_empty() {
        return Err("Library name or path is empty".to_owned());
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    if let Some(syms) = get_symbols_from_phdr(q) {
        if syms.total > 0 {
            return Ok(syms);
        }
    }

    // Fallback to on-disk ELF parsing (works for unloaded staged .so or libs without DT_HASH/DT_GNU_HASH)
    if let Some(m) = find_loaded_module(q) {
        let p = Path::new(&m.path);
        if p.is_file() {
            if let Ok(syms) = parse_elf_file_symbols(p) {
                return Ok(syms);
            }
        }
    }

    let direct = Path::new(q);
    if direct.is_file() {
        return parse_elf_file_symbols(direct);
    }

    Err(format!("Library not found or unreadable: {q}"))
}

pub fn has_jni_exports(syms: &ExportedSymbols) -> bool {
    syms.functions
        .iter()
        .chain(syms.other.iter())
        .any(|s| s == "JNI_OnLoad" || s == "JNI_OnUnload" || s.starts_with("Java_"))
}

pub fn is_jni(lib_query: &str) -> bool {
    match get_symbols(lib_query) {
        Ok(syms) => has_jni_exports(&syms),
        Err(_) => false,
    }
}

/// Non-intrusively detects whether Frida Gadget or Frida Agent runtime is active
/// in the current process (no blocking network probes or SELinux-sensitive syscalls).
#[cfg(any(target_os = "linux", target_os = "android"))]
pub fn is_frida_active() -> bool {
    // 1. Check loaded ELF modules via dl_iterate_phdr
    unsafe extern "C" fn phdr_cb(
        info: *mut libc::dl_phdr_info,
        _size: libc::size_t,
        data: *mut c_void,
    ) -> libc::c_int {
        if info.is_null() || data.is_null() {
            return 0;
        }
        let detected = &mut *(data as *mut bool);
        let info_ref = &*info;
        if !info_ref.dlpi_name.is_null() {
            let name = std::ffi::CStr::from_ptr(info_ref.dlpi_name)
                .to_string_lossy()
                .to_ascii_lowercase();
            if name.contains("frida-gadget")
                || name.contains("frida-agent")
                || name.contains("libfrida")
                || name.contains("linjector")
            {
                *detected = true;
                return 1;
            }
        }
        0
    }

    let mut found = false;
    unsafe {
        libc::dl_iterate_phdr(Some(phdr_cb), &mut found as *mut bool as *mut c_void);
    }
    if found {
        return true;
    }

    // 2. Check /proc/self/maps for Frida agent/gadget/memfd mappings
    if let Ok(maps) = fs::read_to_string("/proc/self/maps") {
        for line in maps.lines() {
            let lower = line.to_ascii_lowercase();
            if lower.contains("frida-gadget")
                || lower.contains("frida-agent")
                || lower.contains("linjector")
            {
                return true;
            }
        }
    }

    // 3. Check process thread names in /proc/self/task/*/comm for Frida Gum threads
    if let Ok(entries) = fs::read_dir("/proc/self/task") {
        for entry in entries.flatten() {
            let comm_path = entry.path().join("comm");
            if let Ok(comm) = fs::read_to_string(comm_path) {
                let t = comm.trim();
                if t == "gum-js-loop" || t == "pool-frida" || t.starts_with("frida-") {
                    return true;
                }
            }
        }
    }

    false
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
pub fn is_frida_active() -> bool {
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_synthetic_elf64(symbols: &[(&str, u8, u16)]) -> Vec<u8> {
        let mut strtab: Vec<u8> = vec![0];
        let mut sym_entries: Vec<u8> = Vec::new();
        // Null symbol entry 0
        sym_entries.extend_from_slice(&[0u8; 24]);

        for &(name, info, shndx) in symbols {
            let name_off = strtab.len() as u32;
            strtab.extend_from_slice(name.as_bytes());
            strtab.push(0);

            sym_entries.extend_from_slice(&name_off.to_le_bytes()); // st_name
            sym_entries.push(info); // st_info
            sym_entries.push(0); // st_other
            sym_entries.extend_from_slice(&shndx.to_le_bytes()); // st_shndx
            sym_entries.extend_from_slice(&0x1000u64.to_le_bytes()); // st_value
            sym_entries.extend_from_slice(&0x20u64.to_le_bytes()); // st_size
        }

        let sym_off: u64 = 64;
        let sym_size = sym_entries.len() as u64;
        let str_off = sym_off + sym_size;
        let str_size = strtab.len() as u64;
        let shoff = str_off + str_size;

        let mut buf = vec![0u8; 64];
        buf[0..4].copy_from_slice(b"\x7fELF");
        buf[4] = 2; // ELF64
        buf[5] = 1; // Little-endian
        buf[40..48].copy_from_slice(&shoff.to_le_bytes()); // e_shoff
        buf[58..60].copy_from_slice(&64u16.to_le_bytes()); // e_shentsize
        buf[60..62].copy_from_slice(&3u16.to_le_bytes()); // e_shnum (0=null, 1=dynsym, 2=dynstr)

        buf.extend_from_slice(&sym_entries);
        buf.extend_from_slice(&strtab);

        // Section 0: SHT_NULL
        buf.extend_from_slice(&[0u8; 64]);

        // Section 1: SHT_DYNSYM (sh_link = 2)
        let mut sh1 = [0u8; 64];
        sh1[4..8].copy_from_slice(&SHT_DYNSYM.to_le_bytes());
        sh1[24..32].copy_from_slice(&sym_off.to_le_bytes());
        sh1[32..40].copy_from_slice(&sym_size.to_le_bytes());
        sh1[40..44].copy_from_slice(&2u32.to_le_bytes());
        sh1[56..64].copy_from_slice(&24u64.to_le_bytes());
        buf.extend_from_slice(&sh1);

        // Section 2: SHT_STRTAB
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

            sym_entries.extend_from_slice(&name_off.to_le_bytes()); // st_name
            sym_entries.extend_from_slice(&0x1000u32.to_le_bytes()); // st_value
            sym_entries.extend_from_slice(&0x10u32.to_le_bytes()); // st_size
            sym_entries.push(info); // st_info
            sym_entries.push(0); // st_other
            sym_entries.extend_from_slice(&shndx.to_le_bytes()); // st_shndx
        }

        let sym_off: u32 = 64;
        let sym_size = sym_entries.len() as u32;
        let str_off = sym_off + sym_size;
        let str_size = strtab.len() as u32;
        let shoff = str_off + str_size;

        let mut buf = vec![0u8; 64];
        buf[0..4].copy_from_slice(b"\x7fELF");
        buf[4] = 1; // ELF32
        buf[5] = 1; // Little-endian
        buf[32..36].copy_from_slice(&shoff.to_le_bytes()); // e_shoff
        buf[46..48].copy_from_slice(&40u16.to_le_bytes()); // e_shentsize
        buf[48..50].copy_from_slice(&3u16.to_le_bytes()); // e_shnum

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
            ("local_helper", STT_FUNC, 1), // STB_LOCAL = 0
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

    #[test]
    fn lib_name_matching_handles_paths_basenames_and_stems() {
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "libc.so"));
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "libc"));
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "c"));
        assert!(lib_name_matches("/data/user/0/app/files/xhermes_libs/libdemo.so", "libdemo.so"));
        assert!(!lib_name_matches("/data/user/0/app/files/xhermes_libs/libdemo.so", "/other/libdemo.so"));
    }
}
