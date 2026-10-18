use rquickjs::{Context, Module, Runtime, WriteOptions, WriteOptionsEndianness};

fn main() {
    harfbuzz_subset();
    bytecode();
    println!("cargo:rerun-if-changed=build.rs");
}

/// HarfBuzz's subsetter, which harfbuzz-sys doesn't build.
fn harfbuzz_subset() {
    let include = std::env::var("DEP_HARFBUZZ_INCLUDE").expect("bundled HarfBuzz include path");
    let mut build = cc::Build::new();
    build.cpp(true).std("c++11").warnings(false).include(&include);
    for file in [
        "hb-subset.cc",
        "hb-subset-input.cc",
        "hb-subset-plan.cc",
        "hb-subset-cff-common.cc",
        "hb-subset-cff1.cc",
        "hb-subset-cff2.cc",
        "hb-subset-instancer-iup.cc",
        "hb-subset-instancer-solver.cc",
        "hb-subset-repacker.cc",
        "graph/gsubgpos-context.cc",
    ] {
        build.file(std::path::Path::new(&include).join(file));
    }
    build.define("HAVE_PTHREAD", "1").compile("harfbuzz_subset");
}

/// Compiles dist/core.js (from `pnpm --filter @reactive-resume/native-core build`) to little-endian QuickJS
/// bytecode with the same QuickJS version the library links.
fn bytecode() {
    let source_path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../dist/core.js");
    println!("cargo:rerun-if-changed={}", source_path.display());
    let source = std::fs::read(&source_path).unwrap_or_else(|_| {
        panic!("{} is missing: run `pnpm --filter @reactive-resume/native-core build` first", source_path.display())
    });
    let runtime = Runtime::new().expect("QuickJS runtime");
    let context = Context::full(&runtime).expect("QuickJS context");
    let bytecode = context.with(|ctx| {
        let module = Module::declare(ctx.clone(), "core.js", source).unwrap_or_else(|error| {
            let detail = ctx.catch().as_exception().map(|e| e.to_string()).unwrap_or_default();
            panic!("core.js does not compile: {error} {detail}")
        });
        module
            .write(WriteOptions {
                endianness: WriteOptionsEndianness::Little,
                strip_source: true,
                ..Default::default()
            })
            .expect("bytecode")
    });
    let out = std::path::PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("core.qjsbc");
    std::fs::write(out, bytecode).expect("write bytecode");
}
