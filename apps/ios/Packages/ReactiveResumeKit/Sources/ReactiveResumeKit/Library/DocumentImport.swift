import Foundation

/// What a chosen file holds, read from its bytes and shape (several formats share `.json`). Mirrors the web's
/// `detectImportKind` in `apps/web/src/features/resume/import/read-file.ts`.
public enum ImportKind: Equatable, Sendable {
	case pdf, docx, linkedIn
	case reactiveResume, reactiveResumeV4, jsonResume
	case coverLetter
}

/// An import the device can tell is impossible before asking the server.
public enum ImportProblem: Error, Equatable, Sendable {
	case unsupported
	case legacyWord
	/// Word files are read by the AI provider, and none is set up and tested.
	case wordNeedsAI
}

extension ImportKind {
	public static func detect(data: Data, filename: String) throws(ImportProblem) -> ImportKind {
		let name = filename.lowercased()
		let header = [UInt8](data.prefix(4))
		if header == [0x25, 0x50, 0x44, 0x46] || name.hasSuffix(".pdf") { return .pdf }
		if name.hasSuffix(".doc") { throw .legacyWord }
		// Word documents are ZIPs too; LinkedIn exports are always named .zip.
		if name.hasSuffix(".zip") { return .linkedIn }
		if header == [0x50, 0x4B, 0x03, 0x04] || name.hasSuffix(".docx") { return .docx }
		guard let json = try? JSONSerialization.jsonObject(with: data), let kind = detect(json: json) else {
			throw .unsupported
		}
		return kind
	}

	static func detect(json: Any) -> ImportKind? {
		guard let object = json as? [String: Any] else { return nil }
		// Account archives wrap the importable content in `data`.
		if let inner = object["data"] as? [String: Any], object["sections"] == nil, object["metadata"] == nil {
			return detect(json: inner)
		}
		if object["format"] as? String == "reactive-resume-cover-letter" { return .coverLetter }
		if object["basics"] != nil, object["sections"] == nil, object["metadata"] == nil { return .jsonResume }
		guard object["sections"] != nil || object["metadata"] != nil else { return nil }
		let metadata = object["metadata"] as? [String: Any]
		if metadata?["layout"] is [Any] { return .reactiveResumeV4 }
		if let metadata, metadata["page"] == nil { return .reactiveResumeV4 }
		return .reactiveResume
	}

	/// The JSON to import: an account archive's inner `data`, else the file as it is.
	static func unwrapped(_ data: Data) -> Data {
		guard
			let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
			let inner = object["data"] as? [String: Any], object["sections"] == nil, object["metadata"] == nil,
			let encoded = try? JSONSerialization.data(withJSONObject: inner)
		else { return data }
		return encoded
	}
}
