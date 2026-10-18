import PDFKit
import SwiftUI

/// Parse PDF bytes off the main thread, then let stock PDFKit own zoom, selection and accessibility.
struct PublicPDFView: View {
  let data: Data
  @State private var loaded: LoadedPDF?
  var body: some View {
    Group {
      if let loaded { PDFSurface(document: loaded.document) } else { ProgressView() }
    }
    .task(id: data) {
      loaded = await Task.detached { LoadedPDF(document: PDFDocument(data: data)) }.value
    }
  }
}
private nonisolated struct LoadedPDF: @unchecked Sendable { let document: PDFDocument? }
private struct PDFSurface: UIViewRepresentable {
  let document: PDFDocument?
  func makeUIView(context: Context) -> PDFView {
    let view = PDFView()
    view.autoScales = true
    view.displayMode = .singlePageContinuous
    return view
  }
  func updateUIView(_ view: PDFView, context: Context) {
    if view.document !== document { view.document = document }
  }
}
struct PublicExport: Identifiable {
  let id = UUID()
  let url: URL
}
struct PublicExportSheet: UIViewControllerRepresentable {
  let url: URL
  let completed: (Bool) -> Void
  func makeUIViewController(context: Context) -> UIActivityViewController {
    let view = UIActivityViewController(activityItems: [url], applicationActivities: nil)
    view.completionWithItemsHandler = { _, success, _, _ in completed(success) }
    return view
  }
  func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
