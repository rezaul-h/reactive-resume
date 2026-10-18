//! Renders the parity cases written by `src/parity.test.ts` through the C ABI, and benchmarks the core.
//!
//! `parity <cases-dir>`: for each case, on a fresh core, `*.assets` then `*.render` (writes assets.json, native.json
//! and native.pdf next to case.json), or any other method once (writes native.json).
//! `parity bench <case-dir> [runs]`: core start, then renders with assets cached; prints p50/p95.
use native_core::{rr_core_call, rr_core_free, rr_core_new, rr_result_free, take_host_nanos, RrBlob, RrCore};
use std::{ffi::CString, fs, path::Path, time::Instant};

struct Case {
    method: String,
    input: Vec<u8>,
    names: Vec<CString>,
    data: Vec<Vec<u8>>,
}

fn load(dir: &Path) -> Case {
    let case: serde_json::Value = serde_json::from_slice(&fs::read(dir.join("case.json")).unwrap()).unwrap();
    let names: Vec<String> = serde_json::from_value(case["blobs"].clone()).unwrap();
    Case {
        method: case["method"].as_str().unwrap().to_string(),
        input: serde_json::to_vec(&case["input"]).unwrap(),
        data: (0..names.len()).map(|i| fs::read(dir.join("blobs").join(i.to_string())).unwrap()).collect(),
        names: names.into_iter().map(|name| CString::new(name).unwrap()).collect(),
    }
}

/// Calls through the C ABI; returns JSON and blobs, or panics with the core's error.
fn call(core: *mut RrCore, method: &str, input: &[u8], blobs: &[RrBlob]) -> (String, Vec<(String, Vec<u8>)>) {
    let method = CString::new(method).unwrap();
    unsafe {
        let result = rr_core_call(core, method.as_ptr(), input.as_ptr(), input.len(), blobs.as_ptr(), blobs.len());
        let r = &*result;
        if !r.error.is_null() {
            let error = std::ffi::CStr::from_ptr(r.error).to_string_lossy().into_owned();
            rr_result_free(result);
            panic!("{}: {error}", method.to_string_lossy());
        }
        let json = String::from_utf8(std::slice::from_raw_parts(r.json, r.json_len).to_vec()).unwrap();
        let out = (0..r.blob_count)
            .map(|i| {
                let blob = &*r.blobs.add(i);
                let name = std::ffi::CStr::from_ptr(blob.name).to_string_lossy().into_owned();
                (name, std::slice::from_raw_parts(blob.data, blob.len).to_vec())
            })
            .collect();
        rr_result_free(result);
        (json, out)
    }
}

fn blobs(case: &Case) -> Vec<RrBlob> {
    case.names
        .iter()
        .zip(&case.data)
        .map(|(name, data)| RrBlob { name: name.as_ptr(), data: data.as_ptr(), len: data.len() })
        .collect()
}

fn render_cases(root: &Path) {
    let mut dirs: Vec<_> = fs::read_dir(root).unwrap().map(|entry| entry.unwrap().path()).collect();
    dirs.sort();
    for dir in dirs {
        let case = load(&dir);
        let core = rr_core_new();
        assert!(!core.is_null(), "core failed to start");
        if case.method.ends_with(".render") {
            let assets = case.method.replace(".render", ".assets");
            let (json, _) = call(core, &assets, &case.input, &[]);
            fs::write(dir.join("assets.json"), json).unwrap();
        }
        let (json, out) = call(core, &case.method, &case.input, &blobs(&case));
        fs::write(dir.join("native.json"), json).unwrap();
        if let Some((_, pdf)) = out.into_iter().find(|(name, _)| name == "pdf") {
            fs::write(dir.join("native.pdf"), pdf).unwrap();
        }
        unsafe { rr_core_free(core) };
        println!("rendered {}", dir.file_name().unwrap().to_string_lossy());
    }
}

fn percentiles(label: &str, mut values: Vec<f64>) {
    values.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let at = |p: f64| values[((values.len() as f64 * p).ceil() as usize).clamp(1, values.len()) - 1];
    println!("{label}: p50 {:.1} ms, p95 {:.1} ms (n={})", at(0.5), at(0.95), values.len());
}

fn bench(dir: &Path, runs: usize) {
    let case = load(dir);
    let mut starts = Vec::new();
    for _ in 0..runs {
        let start = Instant::now();
        let core = rr_core_new();
        starts.push(start.elapsed().as_secs_f64() * 1000.0);
        unsafe { rr_core_free(core) };
    }
    percentiles("core start", starts);
    let core = rr_core_new();
    let blobs = blobs(&case);
    let first = Instant::now();
    call(core, &case.method, &case.input, &blobs); // Reads and prepares the fonts; loads lazy modules (pdf.js).
    println!("first call: {:.1} ms", first.elapsed().as_secs_f64() * 1000.0);
    let (mut totals, mut js) = (Vec::new(), Vec::new());
    let mut pages = 0;
    for _ in 0..runs {
        take_host_nanos();
        let start = Instant::now();
        let (json, _) = call(core, &case.method, &case.input, &blobs);
        let total = start.elapsed().as_secs_f64() * 1000.0;
        totals.push(total);
        js.push(total - take_host_nanos() as f64 / 1e6);
        pages = serde_json::from_str::<serde_json::Value>(&json).unwrap()["pageMap"]["pages"].as_array().map_or(0, Vec::len);
    }
    println!("pages: {pages}");
    percentiles("render total", totals);
    percentiles("render JS stage", js);
    unsafe { rr_core_free(core) };
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match args.as_slice() {
        [mode, dir, rest @ ..] if mode == "bench" => bench(Path::new(dir), rest.first().map_or(20, |n| n.parse().unwrap())),
        [dir] => render_cases(Path::new(dir)),
        _ => eprintln!("usage: parity <cases-dir> | parity bench <case-dir> [runs]"),
    }
}
