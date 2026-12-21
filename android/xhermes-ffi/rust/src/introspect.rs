use crate::dl;
use crate::elf_parser::{
    has_jni_exports, parse_elf_file_symbols, ExportedSymbols, MAX_SYMBOLS_PER_TABLE, SHN_UNDEF,
    STB_GLOBAL, STB_WEAK, STT_FUNC, STT_OBJECT,
};
#[cfg(any(target_os = "linux", target_os = "android"))]
use libc::c_void;
#[cfg(any(target_os = "linux", target_os = "android"))]
use std::collections::BTreeSet;
#[cfg(any(target_os = "linux", target_os = "android"))]
use std::fs;
use std::path::Path;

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
        if q.contains('/') {
            return candidate_path.ends_with(q);
        }
        return true;
    }
    if !q.contains('/') && !q.ends_with(".so") {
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
    if dt_hash != 0 && (dt_hash % std::mem::align_of::<u32>() == 0) {
        let hash_ptr = dt_hash as *const u32;
        let nchain = *hash_ptr.add(1) as usize;
        if nchain > 0 && nchain <= MAX_SYMBOLS_PER_TABLE {
            return nchain;
        }
    }
    if dt_gnu_hash != 0 && (dt_gnu_hash % std::mem::align_of::<u32>() == 0) {
        let hdr = dt_gnu_hash as *const u32;
        let nbuckets = *hdr as usize;
        let symoffset = *hdr.add(1) as usize;
        let bloom_size = *hdr.add(2) as usize;
        if nbuckets == 0
            || nbuckets > 262_144
            || bloom_size > 262_144
            || symoffset > MAX_SYMBOLS_PER_TABLE
        {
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
        if max_sym == 0 || max_sym < symoffset {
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
    let mut dyn_segment: Option<(usize, usize)> = None;
    for i in 0..(info.dlpi_phnum as usize) {
        let phdr = &*info.dlpi_phdr.add(i);
        if phdr.p_type == PT_DYNAMIC {
            let addr = base.wrapping_add(phdr.p_vaddr as usize);
            if addr != 0 {
                dyn_segment = Some((addr, phdr.p_memsz as usize));
            }
            break;
        }
    }
    let (dyn_addr, dyn_memsz) = dyn_segment?;
    let entry_size = std::mem::size_of::<ElfDynNative>();
    let max_entries = if dyn_memsz >= entry_size {
        (dyn_memsz / entry_size).min(4096)
    } else {
        4096
    };

    let mut strtab: usize = 0;
    let mut strsz: usize = 0;
    let mut symtab: usize = 0;
    let mut syment: usize = std::mem::size_of::<ElfSymNative>();
    let mut dt_hash: usize = 0;
    let mut dt_gnu_hash: usize = 0;

    let dyn_slice = std::slice::from_raw_parts(dyn_addr as *const ElfDynNative, max_entries);
    for entry in dyn_slice {
        let tag = entry.d_tag;
        let val = entry.d_val;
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

    if let Ok(handle) = dl::open_lib_noload(lib) {
        if let Ok(p) = dl::resolve_symbol(handle, sym) {
            return Ok(p as usize);
        }
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    if let Some(addr) = resolve_symbol_via_phdr(lib, sym) {
        return Ok(addr);
    }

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

pub fn is_jni(lib_query: &str) -> bool {
    match get_symbols(lib_query) {
        Ok(syms) => has_jni_exports(&syms),
        Err(_) => false,
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub fn is_frida_active() -> bool {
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

    #[test]
    fn lib_name_matching_handles_paths_basenames_and_stems() {
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "libc.so"));
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "libc"));
        assert!(lib_name_matches("/apex/com.android.runtime/lib64/bionic/libc.so", "c"));
        assert!(lib_name_matches("/data/user/0/app/files/xhermes_libs/libdemo.so", "libdemo.so"));
        assert!(!lib_name_matches("/data/user/0/app/files/xhermes_libs/libdemo.so", "/other/libdemo.so"));
    }
}
