import MarkdownUI
import SwiftUI

/// GFM tables, lists, fenced code and links, matching web's remark-gfm. Never load model-supplied remote images.
public struct AgentMarkdown: View {
  public let text: String
  public init(text: String) { self.text = text }
  public var body: some View {
    Markdown(text).markdownImageProvider(.asset).markdownInlineImageProvider(.asset).textSelection(
      .enabled)
  }
}
