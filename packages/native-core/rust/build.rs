use rquickjs::{Context, Module, Runtime, WriteOptions, WriteOptionsEndianness};

fn main() {
    harfbuzz_subset();
    bytecode();
    println!("cargo:rerun-if-changed=build.rs");
}

/// HarfBuzz's subsetter, built as the web's harfbuzzjs builds `harfbuzz-subset.wasm` (same HarfBuzz commit, from the
/// `harfbuzz` submodule, and the same configuration), so subsets match the web byte for byte. To upgrade, check out
/// the commit harfbuzzjs's own `harfbuzz` submodule pins for the version packages/pdf depends on.
fn harfbuzz_subset() {
    let root = std::path::Path::new(env!("CARGO_MANIFEST_DIR"));
    let amalgamation = root.join("harfbuzz/src/harfbuzz-subset.cc");
    if !amalgamation.exists() {
        let status = std::process::Command::new("git")
            .args(["submodule", "update", "--init", "--depth", "1", "harfbuzz"])
            .current_dir(root)
            .status();
        assert!(
            matches!(status, Ok(status) if status.success()) && amalgamation.exists(),
            "HarfBuzz sources are missing: run `git submodule update --init packages/native-core/rust/harfbuzz`"
        );
    }
    cc::Build::new()
        .cpp(true)
        .std("c++11")
        .warnings(false)
        .file(&amalgamation)
        .include(root)
        // harfbuzzjs's Makefile: COMMON_CXXFLAGS and HARFBUZZ_SUBSET_CXXFLAGS.
        .define("HB_TINY", None)
        .define("HB_USE_INTERNAL_QSORT", None)
        .define("HB_EXPERIMENTAL_API", None)
        .define("HB_CONFIG_OVERRIDE_H", "\"hb-config-override.h\"")
        .define("HAVE_PTHREAD", "1")
        // HB_TINY leaves hb_style_get_value calling the compiled-out hb_ot_layout_get_size_params. Hidden, unused
        // functions like it are dead-stripped instead of exported (Xcode's debug dylibs link with -rdynamic).
        .flag("-fvisibility=hidden")
        .compile("harfbuzz_subset");
    println!("cargo:rerun-if-changed=hb-config-override.h");
    println!("cargo:rerun-if-changed=harfbuzz/src");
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
