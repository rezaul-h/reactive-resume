//! Native core: QuickJS-ng runs `core.js` (embedded as bytecode); Forme, HarfBuzz subsetting and WHATWG URL
//! parsing are host functions it calls. One JSON-in/JSON-out entry point, `Core::call`, behind a C ABI (below)
//! and JNI (`jni_bridge`).

use base64::Engine as _;
use rquickjs::{
    function::Opt, prelude::Func, promise::PromiseState, qjs, Context, Ctx, Exception, Function, Module, Object,
    Persistent, Promise, Runtime, TypedArray, Value,
};
use std::{
    ffi::{c_char, CStr, CString},
    panic::{catch_unwind, AssertUnwindSafe},
    ptr, slice, str,
    sync::atomic::{AtomicU64, Ordering},
    time::Instant,
};

#[cfg(target_os = "android")]
mod jni_bridge;

static BYTECODE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/core.qjsbc"));

/// Time spent in host functions (Forme, HarfBuzz), so benchmarks can report the JS stage on its own.
static HOST_NANOS: AtomicU64 = AtomicU64::new(0);

/// Returns and resets the nanoseconds spent in host functions since the last call (all cores, all threads).
pub fn take_host_nanos() -> u64 {
    HOST_NANOS.swap(0, Ordering::Relaxed)
}

fn timed<T>(f: impl FnOnce() -> T) -> T {
    let start = Instant::now();
    let result = f();
    HOST_NANOS.fetch_add(start.elapsed().as_nanos() as u64, Ordering::Relaxed);
    result
}

/// Named bytes passed into or returned from a call (font files, pictures, the PDF).
pub type Blobs = Vec<(String, Vec<u8>)>;

/// One QuickJS runtime with `core.js` loaded. Not thread-safe: use one instance from one thread at a time.
pub struct Core {
    // Field order matters: the persistent function and context drop before the runtime.
    call: Persistent<Function<'static>>,
    run_timer: Persistent<Function<'static>>,
    context: Context,
    _runtime: Runtime,
}

fn js_error(ctx: &Ctx<'_>, error: rquickjs::Error) -> String {
    match error {
        rquickjs::Error::Exception => {
            let value = ctx.catch();
            match value.as_exception() {
                Some(exception) => exception.to_string(),
                None => format!("Uncaught: {value:?}"),
            }
        }
        other => other.to_string(),
    }
}

impl Core {
    /// Starts QuickJS and evaluates the embedded bytecode.
    pub fn new() -> Result<Self, String> {
        let runtime = Runtime::new().map_err(|e| e.to_string())?;
        let context = Context::full(&runtime).map_err(|e| e.to_string())?;
        let (call, run_timer) = context.with(|ctx| -> Result<_, String> {
            install_host(&ctx).map_err(|e| js_error(&ctx, e))?;
            // SAFETY: BYTECODE is written by build.rs with the same QuickJS version, and is 'static (ROM data).
            let module = unsafe { Module::load(ctx.clone(), BYTECODE) }.map_err(|e| js_error(&ctx, e))?;
            let (module, promise) = module.eval().map_err(|e| js_error(&ctx, e))?;
            drive::<()>(&ctx, &promise, None)?;
            let call: Function = module.get("call").map_err(|e| js_error(&ctx, e))?;
            let run_timer: Function = ctx.globals().get("__runTimer").map_err(|e| js_error(&ctx, e))?;
            Ok((Persistent::save(&ctx, call), Persistent::save(&ctx, run_timer)))
        })?;
        Ok(Self { call, run_timer, context, _runtime: runtime })
    }

    /// Calls a `core.js` method: JSON in, JSON out, with named byte buffers both ways.
    pub fn call(&mut self, method: &str, json: &[u8], blobs: &[(&str, &[u8])]) -> Result<(Vec<u8>, Blobs), String> {
        let json = str::from_utf8(json).map_err(|e| format!("Input is not UTF-8: {e}"))?;
        self.context.with(|ctx| {
            // The calling thread may differ from the last one; QuickJS measures stack depth from here.
            unsafe { qjs::JS_UpdateStackTop(qjs::JS_GetRuntime(ctx.as_raw().as_ptr())) };
            let call = self.call.clone().restore(&ctx).map_err(|e| js_error(&ctx, e))?;
            let run_timer = self.run_timer.clone().restore(&ctx).map_err(|e| js_error(&ctx, e))?;
            let input = Object::new(ctx.clone()).map_err(|e| js_error(&ctx, e))?;
            for (name, bytes) in blobs {
                let array = TypedArray::<u8>::new_copy(ctx.clone(), bytes).map_err(|e| js_error(&ctx, e))?;
                input.set(*name, array).map_err(|e| js_error(&ctx, e))?;
            }
            let promise: Promise = call.call((method, json, input)).map_err(|e| js_error(&ctx, e))?;
            let result: Object = drive(&ctx, &promise, Some(&run_timer))?;
            let json: String = result.get("json").map_err(|e| js_error(&ctx, e))?;
            let out: Object = result.get("blobs").map_err(|e| js_error(&ctx, e))?;
            let mut blobs = Vec::new();
            for entry in out.props::<String, TypedArray<u8>>() {
                let (name, bytes) = entry.map_err(|e| js_error(&ctx, e))?;
                // SAFETY: copied before any JS runs again.
                let data = unsafe { bytes.as_bytes() }.ok_or("Output blob is detached")?.to_vec();
                blobs.push((name, data));
            }
            Ok((json.into_bytes(), blobs))
        })
    }
}

/// Runs promise jobs, then due timers (in virtual time), until the promise settles.
fn drive<'js, T: rquickjs::FromJs<'js>>(
    ctx: &Ctx<'js>,
    promise: &Promise<'js>,
    run_timer: Option<&Function<'js>>,
) -> Result<T, String> {
    loop {
        match promise.state() {
            PromiseState::Pending => {}
            _ => return promise.result::<T>().expect("settled").map_err(|e| js_error(ctx, e)),
        }
        if ctx.execute_pending_job() {
            continue;
        }
        let ran = match run_timer {
            Some(run) => run.call::<_, bool>(()).map_err(|e| js_error(ctx, e))?,
            None => false,
        };
        if !ran {
            return Err("core.js stalled: a promise never settled".into());
        }
    }
}

fn install_host(ctx: &Ctx<'_>) -> rquickjs::Result<()> {
    let native = Object::new(ctx.clone())?;
    native.set("renderWithLayout", Func::from(render_with_layout))?;
    native.set("prepareFont", Func::from(prepare_font))?;
    native.set("parseUrl", Func::from(parse_url))?;
    ctx.globals().set("__native", native)
}

fn throw(ctx: &Ctx<'_>, message: impl AsRef<str>) -> rquickjs::Error {
    Exception::throw_message(ctx, message.as_ref())
}

fn render_with_layout<'js>(ctx: Ctx<'js>, json: String) -> rquickjs::Result<Object<'js>> {
    let rendered = timed(|| {
        catch_unwind(AssertUnwindSafe(|| {
            forme::render_json_with_layout_and_options(&json, forme::RenderOptions::default())
        }))
    });
    let (pdf, layout, warnings, _) = match rendered {
        Ok(Ok(result)) => result,
        Ok(Err(error)) => return Err(throw(&ctx, error.to_string())),
        Err(_) => return Err(throw(&ctx, "Forme panicked")),
    };
    let result = Object::new(ctx.clone())?;
    result.set("pdf", TypedArray::<u8>::new(ctx.clone(), pdf)?)?;
    let layout = serde_json::to_string(&layout).map_err(|e| throw(&ctx, e.to_string()))?;
    let warnings = serde_json::to_string(&warnings).map_err(|e| throw(&ctx, e.to_string()))?;
    result.set("layout", layout)?;
    result.set("warnings", warnings)?;
    Ok(result)
}

/// Same output as `createFontPreparer` in packages/pdf: the subset (or, when HarfBuzz can't cut it, the whole
/// font) as a base64 data URI.
fn prepare_font<'js>(ctx: Ctx<'js>, bytes: TypedArray<'js, u8>, text: String) -> rquickjs::Result<String> {
    // SAFETY: no JS runs while the slice is borrowed.
    let bytes = unsafe { bytes.as_bytes() }.ok_or_else(|| throw(&ctx, "Font buffer is detached"))?;
    Ok(timed(|| {
        let subset = catch_unwind(AssertUnwindSafe(|| subset_font(bytes, &text))).ok().and_then(Result::ok);
        let font = subset.as_deref().unwrap_or(bytes);
        format!("data:font/ttf;base64,{}", base64::engine::general_purpose::STANDARD.encode(font))
    }))
}

/// WHATWG URL parts for the `URL` shim in core.js, or null when the input doesn't parse.
fn parse_url<'js>(ctx: Ctx<'js>, input: String, base: Opt<String>) -> rquickjs::Result<Value<'js>> {
    let parsed = match base.0 {
        Some(base) => url::Url::parse(&base).and_then(|base| base.join(&input)),
        None => url::Url::parse(&input),
    };
    let Ok(url) = parsed else { return Ok(Value::new_null(ctx)) };
    let parts = Object::new(ctx.clone())?;
    let hostname = url.host_str().unwrap_or("").to_string();
    let port = url.port().map(|port| port.to_string()).unwrap_or_default();
    let prefixed = |prefix: &str, value: Option<&str>| match value {
        Some(value) if !value.is_empty() => format!("{prefix}{value}"),
        _ => String::new(),
    };
    parts.set("href", url.as_str())?;
    parts.set("origin", url.origin().ascii_serialization())?;
    parts.set("protocol", format!("{}:", url.scheme()))?;
    parts.set("username", url.username())?;
    parts.set("password", url.password().unwrap_or(""))?;
    parts.set("host", if port.is_empty() { hostname.clone() } else { format!("{hostname}:{port}") })?;
    parts.set("hostname", hostname)?;
    parts.set("port", port)?;
    parts.set("pathname", url.path())?;
    parts.set("search", prefixed("?", url.query()))?;
    parts.set("hash", prefixed("#", url.fragment()))?;
    Ok(parts.into_value())
}

/// The HarfBuzz calls `subset_font` makes (built in build.rs).
mod hb {
    use std::ffi::{c_char, c_uint, c_void};
    pub enum Blob {}
    pub enum Face {}
    pub enum Set {}
    pub enum SubsetInput {}
    pub const MEMORY_MODE_DUPLICATE: c_uint = 0;
    pub const SUBSET_SETS_LAYOUT_FEATURE_TAG: c_uint = 6;
    extern "C" {
        pub fn hb_blob_create(
            data: *const c_char,
            length: c_uint,
            mode: c_uint,
            user_data: *mut c_void,
            destroy: Option<unsafe extern "C" fn(*mut c_void)>,
        ) -> *mut Blob;
        pub fn hb_blob_destroy(blob: *mut Blob);
        pub fn hb_blob_get_data(blob: *mut Blob, length: *mut c_uint) -> *const c_char;
        pub fn hb_face_create(blob: *mut Blob, index: c_uint) -> *mut Face;
        pub fn hb_face_destroy(face: *mut Face);
        pub fn hb_face_get_glyph_count(face: *const Face) -> c_uint;
        pub fn hb_face_reference_blob(face: *mut Face) -> *mut Blob;
        pub fn hb_set_add(set: *mut Set, codepoint: u32);
        pub fn hb_set_clear(set: *mut Set);
        pub fn hb_set_invert(set: *mut Set);
        pub fn hb_subset_input_create_or_fail() -> *mut SubsetInput;
        pub fn hb_subset_input_destroy(input: *mut SubsetInput);
        pub fn hb_subset_input_set(input: *mut SubsetInput, set_type: c_uint) -> *mut Set;
        pub fn hb_subset_input_unicode_set(input: *mut SubsetInput) -> *mut Set;
        pub fn hb_subset_or_fail(face: *mut Face, input: *const SubsetInput) -> *mut Face;
    }
}

/// The font with only the glyphs `text` needs, keeping every layout feature (as the web's harfbuzzjs preparer).
pub fn subset_font(font: &[u8], text: &str) -> Result<Vec<u8>, String> {
    if font.is_empty() || font.len() > u32::MAX as usize {
        return Err("Invalid font length".into());
    }
    unsafe {
        // HB_MEMORY_MODE_DUPLICATE: HarfBuzz owns its copy, including on allocation failure.
        let blob = hb::hb_blob_create(
            font.as_ptr().cast(),
            font.len() as u32,
            hb::MEMORY_MODE_DUPLICATE,
            ptr::null_mut(),
            None,
        );
        let face = hb::hb_face_create(blob, 0);
        hb::hb_blob_destroy(blob);
        if hb::hb_face_get_glyph_count(face) == 0 {
            hb::hb_face_destroy(face);
            return Err("Invalid font".into());
        }
        let input = hb::hb_subset_input_create_or_fail();
        if input.is_null() {
            hb::hb_face_destroy(face);
            return Err("Cannot allocate font subset input".into());
        }
        let features = hb::hb_subset_input_set(input, hb::SUBSET_SETS_LAYOUT_FEATURE_TAG); // Keep every feature.
        hb::hb_set_clear(features);
        hb::hb_set_invert(features);
        let unicodes = hb::hb_subset_input_unicode_set(input);
        for ch in text.chars() {
            hb::hb_set_add(unicodes, ch as u32);
        }
        let subset = hb::hb_subset_or_fail(face, input);
        hb::hb_subset_input_destroy(input);
        hb::hb_face_destroy(face);
        if subset.is_null() {
            return Err("HarfBuzz could not subset font".into());
        }
        let result = hb::hb_face_reference_blob(subset);
        let mut len = 0;
        let data = hb::hb_blob_get_data(result, &mut len);
        let bytes = if data.is_null() || len == 0 {
            Err("Empty font subset".into())
        } else {
            Ok(slice::from_raw_parts(data.cast::<u8>(), len as usize).to_vec())
        };
        hb::hb_blob_destroy(result);
        hb::hb_face_destroy(subset);
        bytes
    }
}

// ---- C ABI -------------------------------------------------------------------------------------------------------

/// A named byte buffer. Inputs are borrowed for the call; outputs belong to their `RrResult`.
#[repr(C)]
pub struct RrBlob {
    /// NUL-terminated UTF-8 name.
    pub name: *const c_char,
    pub data: *const u8,
    pub len: usize,
}

/// A call's outcome. On success `error` is null and `json` holds UTF-8 JSON; on failure `error` holds a
/// NUL-terminated UTF-8 message and the rest is empty. Free with `rr_result_free`.
#[repr(C)]
pub struct RrResult {
    pub json: *const u8,
    pub json_len: usize,
    pub blobs: *const RrBlob,
    pub blob_count: usize,
    pub error: *const c_char,
}

/// Opaque core handle.
pub struct RrCore(Core);

fn c_string(text: String) -> *const c_char {
    CString::new(text.replace('\0', " ")).expect("NUL removed").into_raw()
}

fn leak(bytes: Vec<u8>) -> (*const u8, usize) {
    let len = bytes.len();
    (Box::into_raw(bytes.into_boxed_slice()).cast::<u8>(), len)
}

fn into_result(outcome: Result<(Vec<u8>, Blobs), String>) -> *mut RrResult {
    let result = match outcome {
        Ok((json, blobs)) => {
            let (json, json_len) = leak(json);
            let blobs: Box<[RrBlob]> = blobs
                .into_iter()
                .map(|(name, data)| {
                    let (data, len) = leak(data);
                    RrBlob { name: c_string(name), data, len }
                })
                .collect();
            let blob_count = blobs.len();
            RrResult { json, json_len, blobs: Box::into_raw(blobs).cast::<RrBlob>(), blob_count, error: ptr::null() }
        }
        Err(error) => RrResult {
            json: ptr::null(),
            json_len: 0,
            blobs: ptr::null(),
            blob_count: 0,
            error: c_string(error),
        },
    };
    Box::into_raw(Box::new(result))
}

unsafe fn bytes<'a>(data: *const u8, len: usize) -> Result<&'a [u8], String> {
    if len == 0 {
        return Ok(&[]);
    }
    if data.is_null() || len > isize::MAX as usize {
        return Err("Invalid buffer".into());
    }
    Ok(slice::from_raw_parts(data, len))
}

/// Starts a core (loads the embedded bytecode). Returns null if the engine fails to start.
#[no_mangle]
pub extern "C" fn rr_core_new() -> *mut RrCore {
    match catch_unwind(Core::new) {
        Ok(Ok(core)) => Box::into_raw(Box::new(RrCore(core))),
        _ => ptr::null_mut(),
    }
}

/// Calls `method` with UTF-8 JSON and named blobs. Never returns null.
///
/// # Safety
/// `core` comes from `rr_core_new` and is used by one thread at a time. `method` is NUL-terminated; `json` and
/// every blob stay readable for the call. Free the result exactly once with `rr_result_free`.
#[no_mangle]
pub unsafe extern "C" fn rr_core_call(
    core: *mut RrCore,
    method: *const c_char,
    json: *const u8,
    json_len: usize,
    blobs: *const RrBlob,
    blob_count: usize,
) -> *mut RrResult {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let core = core.as_mut().ok_or("Null core")?;
        if method.is_null() {
            return Err("Null method".into());
        }
        let method = CStr::from_ptr(method).to_str().map_err(|e| e.to_string())?;
        let json = bytes(json, json_len)?;
        let list = if blob_count == 0 {
            &[][..]
        } else if blobs.is_null() {
            return Err("Null blobs".into());
        } else {
            slice::from_raw_parts(blobs, blob_count)
        };
        let mut named = Vec::with_capacity(list.len());
        for blob in list {
            if blob.name.is_null() {
                return Err("Null blob name".into());
            }
            let name = CStr::from_ptr(blob.name).to_str().map_err(|e| e.to_string())?;
            named.push((name, bytes(blob.data, blob.len)?));
        }
        core.0.call(method, json, &named)
    }));
    into_result(outcome.unwrap_or_else(|_| Err("Native core panicked".into())))
}

/// # Safety
/// `result` comes from `rr_core_call` and has not been freed. Null is allowed.
#[no_mangle]
pub unsafe extern "C" fn rr_result_free(result: *mut RrResult) {
    if result.is_null() {
        return;
    }
    let result = Box::from_raw(result);
    let free_bytes = |data: *const u8, len: usize| {
        if !data.is_null() {
            drop(Box::from_raw(ptr::slice_from_raw_parts_mut(data.cast_mut(), len)));
        }
    };
    free_bytes(result.json, result.json_len);
    if !result.blobs.is_null() {
        let blobs = Box::from_raw(ptr::slice_from_raw_parts_mut(result.blobs.cast_mut(), result.blob_count));
        for blob in blobs.iter() {
            drop(CString::from_raw(blob.name.cast_mut()));
            free_bytes(blob.data, blob.len);
        }
    }
    if !result.error.is_null() {
        drop(CString::from_raw(result.error.cast_mut()));
    }
}

/// # Safety
/// `core` comes from `rr_core_new`, is not in use and has not been freed. Null is allowed.
#[no_mangle]
pub unsafe extern "C" fn rr_core_free(core: *mut RrCore) {
    if !core.is_null() {
        drop(Box::from_raw(core));
    }
}
