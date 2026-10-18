import Foundation
import Testing
@testable import ReactiveResumeKit

struct WriteModelTests {
	private func document() -> JSONValue {
		.object([
			"sections": .object(["experience": .object(["items": .array([])]), "education": .object(["items": .array([])]), "skills": .object(["items": .array([])])]),
			"summary": .object(["content": .string("<p></p>")]), "customSections": .array([]),
			"metadata": .object(["layout": .object(["pages": .array([
				.object(["fullWidth": .bool(false), "main": .array([.string("experience"), .string("education")]), "sidebar": .array([.string("skills")])]),
			])])]), "futureField": .string("keep me"),
		])
	}

	@Test func sectionMovesPreserveColumnsAndOtherData() {
		var data = document()
		for type in ["experience", "education", "skills"] { ResumeWriteModel.addSection(&data, type: type, custom: false) }
		let sidebar = ResumeWriteModel.outline(data).first { $0.id == "skills" }!
		ResumeWriteModel.moveSection(&data, id: "experience", to: sidebar, after: true)
		#expect(data[path: ["metadata", "layout", "pages"]]?.array?.first?["main"] == .array([.string("education")]))
		#expect(data[path: ["metadata", "layout", "pages"]]?.array?.first?["sidebar"] == .array([.string("skills"), .string("experience")]))
		#expect(data["futureField"] == .string("keep me"))
	}

	@Test func identityPathsSurviveReorderAndNeverResurrectDeletedItems() {
		var data = document()
		let first = ResumeWriteModel.appendEntry(&data, sectionID: "experience")
		let second = ResumeWriteModel.appendEntry(&data, sectionID: "experience")
		let path = ["sections", "experience", "items"]
		let items = ResumeWriteModel.value(data, at: path)!.array!
		ResumeWriteModel.set(&data, at: path, to: .array(Array(items.reversed())))
		ResumeWriteModel.set(&data, at: path + ["@" + first, "company"], to: .string("Correct Company"))
		#expect(ResumeWriteModel.value(data, at: path + ["0", "id"]) == .string(second))
		#expect(ResumeWriteModel.value(data, at: path + ["1", "company"]) == .string("Correct Company"))
		ResumeWriteModel.set(&data, at: path, to: .array([items[1]]))
		let before = data
		ResumeWriteModel.set(&data, at: path + ["@" + first, "description"], to: .string("Stale export"))
		#expect(data == before)
	}

	@Test func customSectionsAndDuplicatesHaveIndependentIDs() {
		var data = document()
		let id = ResumeWriteModel.addSection(&data, type: "experience", custom: true, title: "Leadership")
		let section = ResumeWriteModel.section(data, id: id)!
		#expect(section["title"] == .string("Leadership"))
		#expect(ResumeWriteModel.outline(data).map(\.id) == [id])
		var item = section["items"]!.array![0]
		item["roles"] = .array([.object(["id": .string("role"), "position": .string("Lead")])])
		let copy = ResumeWriteModel.duplicate(item)
		#expect(copy["id"] != item["id"])
		#expect(copy["roles"]?.array?.first?["id"] != .string("role"))
		#expect(copy["roles"]?.array?.first?["position"] == .string("Lead"))
		ResumeWriteModel.set(&data, at: ResumeWriteModel.sectionPath(id) + ["hidden"], to: .bool(true))
		#expect(ResumeWriteModel.outline(data).map(\.id) == [id])
	}

	#if os(iOS)
	@Test func datesUseCoreAndKeepYearPrecision() async throws {
		#expect(try await WriteDates.read("Mar 2022", locale: "en-US") == .string("2022-03"))
		#expect(try await WriteDates.read("2022", locale: "en-US") == .string("2022"))
		#expect(try await WriteDates.read("", locale: "en-US") == .null)
		#expect(try await WriteDates.read("not a date", locale: "en-US") == nil)
		let dates: JSONValue = .object(["start": .string("2022-03"), "end": .null, "present": .bool(true)])
		let printed = try await WriteDates.format(dates, page: .object(["locale": .string("en-US"), "dateFormat": .string("short")]))
		#expect(printed == "Mar 2022 – Present")
	}
	#endif
}
