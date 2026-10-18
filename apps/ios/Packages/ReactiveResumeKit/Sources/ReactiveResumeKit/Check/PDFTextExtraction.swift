#if canImport(PDFKit)
  import Foundation
  import PDFKit

  /// The PDF's text layer in the `RawExtraction` shape the web builds with pdf.js (`packages/resume/src/ats-pdf`): runs
  /// of characters on one baseline with their positions (PDF points, origin bottom left) and the link annotations.
  /// PDFKit gives no font facts, so every run uses one unnamed font and size is read from the glyph boxes.
  public enum PDFTextExtraction {
    public static func raw(_ pdf: Data) -> JSONValue? {
      guard let document = PDFDocument(data: pdf), !document.isLocked else { return nil }
      var pages: [JSONValue] = []
      var links: [JSONValue] = []
      for index in 0..<min(document.pageCount, 30) {
        guard let page = document.page(at: index) else { continue }
        let box = page.bounds(for: .mediaBox)
        for annotation in page.annotations {
          guard let url = annotation.url?.absoluteString else { continue }
          let rect = annotation.bounds.offsetBy(dx: -box.minX, dy: -box.minY)
          links.append(
            .object([
              "page": .number(Double(index + 1)), "url": .string(url),
              "rect": numbers(rect.minX, rect.minY, rect.maxX, rect.maxY),
            ]))
        }
        pages.append(
          .object([
            "pageNumber": .number(Double(index + 1)), "width": .number(box.width),
            "height": .number(box.height),
            "rotation": .number(Double(page.rotation)),
            "items": .array(items(page, origin: box.origin)), "operators": .null,
          ]))
      }
      return .object([
        "version": .number(1),
        "file": .object([
          "name": .string("resume.pdf"), "sizeBytes": .number(Double(pdf.count)),
          "magicBytesOk": .bool(pdf.starts(with: Data("%PDF-".utf8))),
        ]),
        "pageCount": .number(Double(document.pageCount)),
        "truncated": .bool(document.pageCount > 30),
        "pages": .array(pages),
        "fonts": .array([
          .object([
            "ref": .string("f"), "name": .null, "isType3": .bool(false), "isInvalid": .bool(false),
            "missingFile": .bool(false),
            "isMonospace": .null, "isSerif": .null, "vertical": .null,
          ])
        ]),
        "links": .array(links),
        "metadata": .object([:]),
        "operatorsAvailable": .bool(false),
      ])
    }

    /// Characters grouped into runs: a new run starts at a line break, a change of baseline, or a gap wider than a
    /// couple of spaces (so columns side by side stay apart, as pdf.js reports them).
    private static func items(_ page: PDFPage, origin: CGPoint) -> [JSONValue] {
      let text = (page.string ?? "") as NSString
      var items: [JSONValue] = []
      var units: [unichar] = []
      var rect = CGRect.null
      func flush() {
        let string = String(utf16CodeUnits: units, count: units.count)
        if !rect.isNull, !string.trimmingCharacters(in: .whitespaces).isEmpty {
          let size = rect.height / 1.2
          let x = rect.minX - origin.x
          let y = rect.minY - origin.y + rect.height * 0.2
          items.append(
            .object([
              "str": .string(string), "transform": numbers(size, 0, 0, size, x, y),
              "width": .number(rect.width),
              "height": .number(size), "fontRef": .string("f"), "hasEol": .bool(true),
            ]))
        }
        units = []
        rect = .null
      }
      for index in 0..<text.length {
        let unit = text.character(at: index)
        if unit == 10 || unit == 13 {
          flush()
          continue
        }
        let bounds = page.characterBounds(at: index)
        if bounds.width <= 0 || bounds.height <= 0 {
          if !units.isEmpty { units.append(unit) }
          continue
        }
        if !rect.isNull {
          let newLine = abs(bounds.midY - rect.midY) > rect.height * 0.5
          let gap = bounds.minX - rect.maxX > max(rect.height, 6) * 1.5
          if newLine || gap || bounds.maxX < rect.minX { flush() }
        }
        units.append(unit)
        rect = rect.isNull ? bounds : rect.union(bounds)
      }
      flush()
      return items
    }

    private static func numbers(_ values: CGFloat...) -> JSONValue {
      .array(values.map { .number(Double($0)) })
    }
  }

#endif
