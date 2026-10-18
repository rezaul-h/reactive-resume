// Probe: DOCX/ODT exports run inside QuickJS and produce zip files.
#[test]
fn docx_and_odt_export() {
    let mut core = native_core::Core::new().expect("core");
    let (data, _) = core.call("resume.defaults", b"{}", &[]).unwrap();
    let input = format!("{{\"data\":{}}}", String::from_utf8(data).unwrap());
    for method in ["export.docx", "export.odt"] {
        let (_, blobs) = core.call(method, input.as_bytes(), &[]).unwrap_or_else(|e| panic!("{method}: {e}"));
        let file = &blobs.iter().find(|(name, _)| name == "file").expect("file blob").1;
        assert_eq!(&file[..2], b"PK", "{method} is a zip");
        println!("{method}: {} bytes", file.len());
    }
}
