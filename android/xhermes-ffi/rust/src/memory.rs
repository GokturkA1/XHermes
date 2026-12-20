use libc::c_void;
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

const MAX_ALLOC_BYTES: usize = 64 * 1024 * 1024;
const MAX_RW_BYTES: usize = 16 * 1024 * 1024;
const MAX_UTF8_BYTES: usize = 4 * 1024 * 1024;

fn alloc_registry() -> &'static Mutex<HashMap<usize, usize>> {
    static REGISTRY: OnceLock<Mutex<HashMap<usize, usize>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

#[cfg(target_arch = "aarch64")]
#[inline]
fn untag_ptr(addr: usize) -> usize {
    addr & 0x00ff_ffff_ffff_ffff_usize
}

#[cfg(not(target_arch = "aarch64"))]
#[inline]
fn untag_ptr(addr: usize) -> usize {
    addr
}

/// Checks if `[addr, addr + len)` lies completely within a managed `alloc()` block.
fn is_in_managed_alloc(addr: usize, len: usize) -> bool {
    let end = match addr.checked_add(len) {
        Some(e) => e,
        None => return false,
    };
    let guard = match alloc_registry().lock() {
        Ok(g) => g,
        Err(p) => p.into_inner(),
    };
    for (&base, &size) in guard.iter() {
        if addr >= base && end <= base.saturating_add(size) {
            return true;
        }
    }
    false
}

/// Returns the remaining bytes available in a managed allocation starting at `addr`, if any.
fn managed_remaining_from(addr: usize) -> Option<usize> {
    let guard = match alloc_registry().lock() {
        Ok(g) => g,
        Err(p) => p.into_inner(),
    };
    for (&base, &size) in guard.iter() {
        let end = base.saturating_add(size);
        if addr >= base && addr < end {
            return Some(end - addr);
        }
    }
    None
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn verify_proc_maps_range(addr: usize, len: usize, require_write: bool) -> Result<(), String> {
    let start = untag_ptr(addr);
    let end = start
        .checked_add(len)
        .ok_or_else(|| "Memory range overflow".to_owned())?;
    let maps = std::fs::read_to_string("/proc/self/maps")
        .map_err(|e| format!("Cannot inspect /proc/self/maps: {e}"))?;

    let mut covered = start;
    for line in maps.lines() {
        let mut parts = line.split_whitespace();
        let range = match parts.next() {
            Some(r) => r,
            None => continue,
        };
        let perms = match parts.next() {
            Some(p) => p,
            None => continue,
        };
        let mut bounds = range.split('-');
        let vma_start = match bounds.next().and_then(|s| usize::from_str_radix(s, 16).ok()) {
            Some(v) => v,
            None => continue,
        };
        let vma_end = match bounds.next().and_then(|s| usize::from_str_radix(s, 16).ok()) {
            Some(v) => v,
            None => continue,
        };

        if vma_end <= covered {
            continue;
        }
        if vma_start > covered {
            break;
        }
        let has_perm = if require_write {
            perms.contains('w')
        } else {
            perms.contains('r')
        };
        if !has_perm {
            return Err(format!(
                "Memory address 0x{:x} lacks {} permission",
                addr as u64,
                if require_write { "write" } else { "read" }
            ));
        }
        if vma_end >= end {
            return Ok(());
        }
        covered = vma_end;
    }

    Err(format!(
        "Unmapped or inaccessible memory range at 0x{:x} ({len} bytes)",
        addr as u64
    ))
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn verify_proc_maps_range(_addr: usize, _len: usize, _require_write: bool) -> Result<(), String> {
    Ok(())
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn readable_limit_from_maps(addr: usize, max_len: usize) -> Result<usize, String> {
    let start = untag_ptr(addr);
    let maps = std::fs::read_to_string("/proc/self/maps")
        .map_err(|e| format!("Cannot inspect /proc/self/maps: {e}"))?;

    let mut covered = start;
    let target_end = start.saturating_add(max_len);
    for line in maps.lines() {
        let mut parts = line.split_whitespace();
        let range = match parts.next() {
            Some(r) => r,
            None => continue,
        };
        let perms = match parts.next() {
            Some(p) => p,
            None => continue,
        };
        let mut bounds = range.split('-');
        let vma_start = match bounds.next().and_then(|s| usize::from_str_radix(s, 16).ok()) {
            Some(v) => v,
            None => continue,
        };
        let vma_end = match bounds.next().and_then(|s| usize::from_str_radix(s, 16).ok()) {
            Some(v) => v,
            None => continue,
        };
        if vma_end <= covered {
            continue;
        }
        if vma_start > covered || !perms.contains('r') {
            break;
        }
        covered = vma_end.min(target_end);
        if covered >= target_end {
            break;
        }
    }

    let avail = covered.saturating_sub(start);
    if avail == 0 {
        return Err(format!("Unmapped or unreadable memory address 0x{:x}", addr as u64));
    }
    Ok(avail)
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn readable_limit_from_maps(_addr: usize, max_len: usize) -> Result<usize, String> {
    Ok(max_len)
}

/// Allocates a zero-initialized native scratch buffer tracked in `ALLOC_MAP`.
pub fn alloc_zeroed(size: usize) -> Result<usize, String> {
    if size == 0 {
        return Err("Allocation size must be greater than 0".to_owned());
    }
    if size > MAX_ALLOC_BYTES {
        return Err(format!(
            "Allocation size {size} exceeds maximum limit ({MAX_ALLOC_BYTES} bytes)"
        ));
    }
    let ptr = unsafe { libc::calloc(1, size) };
    if ptr.is_null() {
        return Err(format!("Native calloc({size}) failed (out of memory)"));
    }
    let addr = ptr as usize;
    let mut guard = match alloc_registry().lock() {
        Ok(g) => g,
        Err(p) => p.into_inner(),
    };
    guard.insert(addr, size);
    Ok(addr)
}

/// Allocates a managed buffer and copies `initial_bytes` into it (preserving trailing zero bytes
/// when `alloc_size > initial_bytes.len()`).
pub fn alloc_with_bytes(initial_bytes: &[u8], min_size: usize) -> Result<usize, String> {
    let size = initial_bytes.len().max(min_size).max(1);
    let addr = alloc_zeroed(size)?;
    if !initial_bytes.is_empty() {
        unsafe {
            std::ptr::copy_nonoverlapping(
                initial_bytes.as_ptr(),
                addr as *mut u8,
                initial_bytes.len(),
            );
        }
    }
    Ok(addr)
}

/// Safely frees a buffer previously allocated by `alloc_zeroed` / `alloc_with_bytes`.
/// Returns `Ok(true)` if freed, `Ok(false)` if null or not tracked (prevents double-free / invalid-free UB).
pub fn free_managed(addr: usize) -> bool {
    if addr == 0 {
        return false;
    }
    let removed = {
        let mut guard = match alloc_registry().lock() {
            Ok(g) => g,
            Err(p) => p.into_inner(),
        };
        guard.remove(&addr).is_some()
    };
    if removed {
        unsafe {
            libc::free(addr as *mut c_void);
        }
        true
    } else {
        false
    }
}

pub fn read_bytes(addr: usize, len: usize) -> Result<Vec<u8>, String> {
    if addr == 0 {
        return Err("Cannot read from null pointer (0x0)".to_owned());
    }
    if len == 0 {
        return Ok(Vec::new());
    }
    if len > MAX_RW_BYTES {
        return Err(format!("Read length {len} exceeds maximum limit ({MAX_RW_BYTES} bytes)"));
    }
    if !is_in_managed_alloc(addr, len) {
        verify_proc_maps_range(addr, len, false)?;
    }
    let mut out = vec![0u8; len];
    unsafe {
        std::ptr::copy_nonoverlapping(addr as *const u8, out.as_mut_ptr(), len);
    }
    Ok(out)
}

pub fn write_bytes(addr: usize, data: &[u8]) -> Result<usize, String> {
    if addr == 0 {
        return Err("Cannot write to null pointer (0x0)".to_owned());
    }
    if data.is_empty() {
        return Ok(0);
    }
    if data.len() > MAX_RW_BYTES {
        return Err(format!(
            "Write length {} exceeds maximum limit ({MAX_RW_BYTES} bytes)",
            data.len()
        ));
    }
    if !is_in_managed_alloc(addr, data.len()) {
        verify_proc_maps_range(addr, data.len(), true)?;
    }
    unsafe {
        std::ptr::copy_nonoverlapping(data.as_ptr(), addr as *mut u8, data.len());
    }
    Ok(data.len())
}

pub fn read_utf8(addr: usize, max_len: usize) -> Result<Option<String>, String> {
    if addr == 0 {
        return Ok(None);
    }
    let capped = if max_len == 0 {
        65536
    } else {
        max_len.min(MAX_UTF8_BYTES)
    };
    let limit = match managed_remaining_from(addr) {
        Some(rem) => capped.min(rem),
        None => readable_limit_from_maps(addr, capped)?,
    };

    let src = addr as *const u8;
    let mut len = 0usize;
    unsafe {
        while len < limit && *src.add(len) != 0 {
            len += 1;
        }
        let slice = std::slice::from_raw_parts(src, len);
        Ok(Some(String::from_utf8_lossy(slice).into_owned()))
    }
}

// --- Zero-dependency RFC 4648 Base64 codec ---

const B64_TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn base64_encode(input: &[u8]) -> String {
    if input.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(input.len().div_ceil(3) * 4);
    let mut i = 0;
    while i + 3 <= input.len() {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8) | (input[i + 2] as u32);
        out.push(B64_TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(B64_TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(B64_TABLE[((n >> 6) & 0x3f) as usize] as char);
        out.push(B64_TABLE[(n & 0x3f) as usize] as char);
        i += 3;
    }
    let rem = input.len() - i;
    if rem == 1 {
        let n = (input[i] as u32) << 16;
        out.push(B64_TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(B64_TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push('=');
        out.push('=');
    } else if rem == 2 {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8);
        out.push(B64_TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(B64_TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(B64_TABLE[((n >> 6) & 0x3f) as usize] as char);
        out.push('=');
    }
    out
}

fn b64_val(b: u8) -> Option<u8> {
    match b {
        b'A'..=b'Z' => Some(b - b'A'),
        b'a'..=b'z' => Some(b - b'a' + 26),
        b'0'..=b'9' => Some(b - b'0' + 52),
        b'+' | b'-' => Some(62),
        b'/' | b'_' => Some(63),
        _ => None,
    }
}

pub fn base64_decode(input: &str) -> Result<Vec<u8>, String> {
    let cleaned: Vec<u8> = input
        .bytes()
        .filter(|b| !b.is_ascii_whitespace())
        .collect();
    if cleaned.is_empty() {
        return Ok(Vec::new());
    }
    if cleaned.len() % 4 != 0 {
        return Err("Invalid base64 length".to_owned());
    }
    let mut out = Vec::with_capacity((cleaned.len() / 4) * 3);
    for chunk in cleaned.chunks_exact(4) {
        let a = b64_val(chunk[0]).ok_or_else(|| "Invalid base64 character".to_owned())?;
        let b = b64_val(chunk[1]).ok_or_else(|| "Invalid base64 character".to_owned())?;
        let pad2 = chunk[2] == b'=';
        let pad3 = chunk[3] == b'=';
        if pad2 && !pad3 {
            return Err("Invalid base64 padding".to_owned());
        }
        let c = if pad2 {
            0
        } else {
            b64_val(chunk[2]).ok_or_else(|| "Invalid base64 character".to_owned())?
        };
        let d = if pad3 {
            0
        } else {
            b64_val(chunk[3]).ok_or_else(|| "Invalid base64 character".to_owned())?
        };
        out.push((a << 2) | (b >> 4));
        if !pad2 {
            out.push((b << 4) | (c >> 2));
        }
        if !pad3 {
            out.push((c << 6) | d);
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn alloc_write_read_utf8_and_safe_double_free() {
        let addr = alloc_zeroed(32).expect("alloc");
        assert_ne!(addr, 0);

        let initial = read_bytes(addr, 8).expect("read zeroed");
        assert_eq!(initial, vec![0u8; 8]);

        let written = write_bytes(addr, b"XHermes!\0").expect("write");
        assert_eq!(written, 9);

        let text = read_utf8(addr, 64).expect("read utf8");
        assert_eq!(text.as_deref(), Some("XHermes!"));

        let raw = read_bytes(addr, 8).expect("read bytes");
        assert_eq!(raw, b"XHermes!");

        // First free succeeds; second free (double-free) safely returns false without UB
        assert!(free_managed(addr));
        assert!(!free_managed(addr));
        // Null and invalid pointers never crash
        assert!(!free_managed(0));
        assert!(!free_managed(0x1234_5678));
    }

    #[test]
    fn alloc_with_bytes_and_null_guards() {
        let addr = alloc_with_bytes(b"hello", 6).expect("alloc_with_bytes");
        assert_eq!(read_utf8(addr, 32).unwrap().as_deref(), Some("hello"));
        assert!(free_managed(addr));

        assert!(read_bytes(0, 4).is_err());
        assert!(write_bytes(0, b"a").is_err());
        assert_eq!(read_utf8(0, 16).unwrap(), None);
        assert!(alloc_zeroed(0).is_err());
        assert!(alloc_zeroed(MAX_ALLOC_BYTES + 1).is_err());
    }

    #[test]
    fn base64_round_trip() {
        for payload in [
            b"".as_slice(),
            b"A",
            b"AB",
            b"ABC",
            b"\x00\x01\x02\xfe\xffXHermes",
        ] {
            let enc = base64_encode(payload);
            let dec = base64_decode(&enc).expect("decode");
            assert_eq!(dec, payload);
        }
    }
}
