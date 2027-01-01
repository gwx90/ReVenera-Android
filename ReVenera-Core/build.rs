#[cfg(feature = "sources")]
fn build_sources() {
    // Use exactly the version (and local patches) shipped by the Android host.
    let qjs = "../core/jsengine/src/main/cpp/third_party/quickjs-ng";
    println!("cargo:rerun-if-changed={qjs}");
    println!("cargo:rerun-if-changed=src/sources/engine.c");
    let mut build = cc::Build::new();
    build
        .std("c11")
        .include(qjs)
        .define("_GNU_SOURCE", None)
        .define("QUICKJS_NG_BUILD", None)
        .warnings(false);
    for file in ["quickjs", "dtoa", "libregexp", "libunicode"] {
        build.file(format!("{qjs}/{file}.c"));
    }
    build
        .file("src/sources/engine.c")
        .compile("revenera_sources");
}

fn main() {
    #[cfg(feature = "sources")]
    build_sources();
}
