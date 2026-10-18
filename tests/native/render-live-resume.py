#!/usr/bin/env python3
"""Render a live client's fetched resume through the existing Rust C-ABI host runner.

Mobile bindings are unavailable in macOS Swift/JVM tests. This proves the fetched
JSON reaches the real embedded engine; it does not exercise those mobile bindings.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import urllib.request

root = Path(__file__).resolve().parents[2]
runner = Path(os.environ.get("RR_NATIVE_CORE_RUNNER", root / "packages/native-core/rust/target/release/examples/parity"))
if not runner.is_file():
    raise SystemExit("Build host runner: cargo build --manifest-path packages/native-core/rust/Cargo.toml --release --example parity")
document = json.loads(Path(sys.argv[1]).read_text())
fonts = json.loads((root / "packages/fonts/src/webfontlist.json").read_text())
faces = [("IBM Plex Serif", "400", "ibm-plex-serif-400.ttf"),
         ("IBM Plex Serif", "600", "ibm-plex-serif-600.ttf"),
         ("Fira Sans Condensed", "500", "fira-sans-condensed-500.ttf")]
with tempfile.TemporaryDirectory(prefix="rr-live-render-") as temporary:
    case = Path(temporary) / "fetched"
    (case / "blobs").mkdir(parents=True)
    def run(method, names):
        (case / "case.json").write_text(json.dumps({"method": method, "input": {"data": document["data"]}, "blobs": names}))
        subprocess.run([str(runner), temporary], check=True, timeout=60, stdout=subprocess.DEVNULL)
    run("pdf.assets", [])
    assets = json.loads((case / "native.json").read_text())
    assert not assets["images"], "Live blank resume should not require pictures"
    local = {next(font for font in fonts if font["family"] == family)["files"][weight]:
             root / "apps/web/public/fonts" / filename for family, weight, filename in faces}
    names = assets["fonts"]
    for index, source in enumerate(names):
        if source in local:
            data = local[source].read_bytes()
        else:
            assert source.startswith("https://fonts.gstatic.com/"), "Unexpected font origin"
            with urllib.request.urlopen(source, timeout=30) as response:
                data = response.read(40 * 1024 * 1024)
        (case / "blobs" / str(index)).write_bytes(data)
    run("pdf.render", names)
    pdf = (case / "native.pdf").read_bytes()
    result = json.loads((case / "native.json").read_text())
    assert pdf.startswith(b"%PDF-"), "Missing PDF output"
    assert len(result["pageMap"]["pages"]) >= 1, "Missing rendered page"
    print(f"C-ABI render: {len(result['pageMap']['pages'])} pages, {len(pdf)} bytes")
