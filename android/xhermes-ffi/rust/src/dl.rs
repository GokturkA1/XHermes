use libc::c_void;
#[cfg(unix)]
use libc::{dlerror, dlopen, dlsym, RTLD_DEFAULT, RTLD_GLOBAL, RTLD_NOLOAD, RTLD_NOW};
#[cfg(unix)]
use std::collections::HashMap;
#[cfg(unix)]
use std::ffi::{CStr, CString};
#[cfg(unix)]
use std::sync::{Mutex, OnceLock};

#[cfg(unix)]
fn lib_cache() -> &'static Mutex<HashMap<String, usize>> {
    static CACHE: OnceLock<Mutex<HashMap<String, usize>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Opens a shared library with `RTLD_NOW | RTLD_GLOBAL`, caching successful handles
/// per path to avoid repeated Bionic linker overhead while never holding the mutex
/// during `dlopen` itself (preventing deadlocks in library constructors).
#[cfg(unix)]
pub fn open_lib(path: &str) -> Result<*mut c_void, String> {
    if path.is_empty() {
        return Err("Library path is empty".to_owned());
    }

    {
        let guard = match lib_cache().lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        if let Some(&addr) = guard.get(path) {
            if addr != 0 {
                return Ok(addr as *mut c_void);
            }
        }
    }

    let c_path =
        CString::new(path).map_err(|_| "Library path contains interior NUL byte".to_owned())?;

    let handle = unsafe {
        dlerror();
        dlopen(c_path.as_ptr(), RTLD_NOW | RTLD_GLOBAL)
    };

    if handle.is_null() {
        let err = unsafe {
            let err_ptr = dlerror();
            if err_ptr.is_null() {
                "dlopen failed".to_owned()
            } else {
                CStr::from_ptr(err_ptr).to_string_lossy().into_owned()
            }
        };
        return Err(err);
    }

    {
        let mut guard = match lib_cache().lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        guard.insert(path.to_owned(), handle as usize);
    }

    Ok(handle)
}

#[cfg(not(unix))]
pub fn open_lib(path: &str) -> Result<*mut c_void, String> {
    if path.is_empty() {
        return Err("Library path is empty".to_owned());
    }
    Err("dlopen is only supported on Unix/Android targets".to_owned())
}

#[cfg(unix)]
pub fn resolve_symbol(handle: *mut c_void, sym_name: &str) -> Result<*mut c_void, String> {
    if sym_name.is_empty() {
        return Err("Symbol name is empty".to_owned());
    }
    let c_sym =
        CString::new(sym_name).map_err(|_| "Symbol name contains interior NUL byte".to_owned())?;

    let sym = unsafe {
        dlerror();
        dlsym(handle, c_sym.as_ptr())
    };

    if sym.is_null() {
        let dl_err = unsafe {
            let err_ptr = dlerror();
            if err_ptr.is_null() {
                None
            } else {
                Some(CStr::from_ptr(err_ptr).to_string_lossy().into_owned())
            }
        };
        let msg = match dl_err {
            Some(e) => format!("Symbol not found: {sym_name} ({e})"),
            None => format!("Symbol not found: {sym_name}"),
        };
        return Err(msg);
    }

    Ok(sym)
}

#[cfg(not(unix))]
pub fn resolve_symbol(_handle: *mut c_void, sym_name: &str) -> Result<*mut c_void, String> {
    if sym_name.is_empty() {
        return Err("Symbol name is empty".to_owned());
    }
    Err("dlsym is only supported on Unix/Android targets".to_owned())
}

#[cfg(unix)]
pub fn open_lib_noload(path: &str) -> Result<*mut c_void, String> {
    if path.is_empty() {
        return Err("Library path is empty".to_owned());
    }
    {
        let guard = match lib_cache().lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        if let Some(&addr) = guard.get(path) {
            if addr != 0 {
                return Ok(addr as *mut c_void);
            }
        }
    }
    let c_path =
        CString::new(path).map_err(|_| "Library path contains interior NUL byte".to_owned())?;
    let handle = unsafe {
        dlerror();
        dlopen(c_path.as_ptr(), RTLD_NOW | RTLD_NOLOAD)
    };
    if handle.is_null() {
        return Err(format!("Library not loaded: {path}"));
    }
    Ok(handle)
}

#[cfg(not(unix))]
pub fn open_lib_noload(path: &str) -> Result<*mut c_void, String> {
    if path.is_empty() {
        return Err("Library path is empty".to_owned());
    }
    Err("dlopen is only supported on Unix/Android targets".to_owned())
}

#[cfg(unix)]
pub fn resolve_default_symbol(sym_name: &str) -> Result<*mut c_void, String> {
    resolve_symbol(RTLD_DEFAULT, sym_name)
}

#[cfg(not(unix))]
pub fn resolve_default_symbol(sym_name: &str) -> Result<*mut c_void, String> {
    if sym_name.is_empty() {
        return Err("Symbol name is empty".to_owned());
    }
    Err("dlsym is only supported on Unix/Android targets".to_owned())
}

pub fn has_symbol(lib_path: &str, sym_name: &str) -> bool {
    if let Ok(handle) = open_lib(lib_path) {
        if resolve_symbol(handle, sym_name).is_ok() {
            return true;
        }
    }
    matches!(crate::introspect::get_symbol_ptr(lib_path, sym_name), Ok(addr) if addr != 0)
}
