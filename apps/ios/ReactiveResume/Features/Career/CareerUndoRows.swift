import ReactiveResumeKit
import SwiftUI

struct CareerUndoRows: View {
  let actions: CareerDeferredActions
  var body: some View {
    ForEach(actions.pending.keys.sorted(), id: \.self) { id in
      HStack {
        Text(actions.pending[id] ?? "")
        Spacer()
        if actions.committing.contains(id) {
          ProgressView()
        } else {
          Button("Undo") { actions.undo(id) }
        }
      }.accessibilityElement(children: .contain)
    }
  }
}
