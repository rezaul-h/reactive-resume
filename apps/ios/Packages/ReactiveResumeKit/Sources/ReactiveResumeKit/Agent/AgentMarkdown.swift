import MarkdownUI
import SwiftUI

/// GFM tables, lists, fenced code and links, matching web's remark-gfm. Never load model-supplied remote images, and
/// open only safe link schemes: model output can carry injected links.
public struct AgentMarkdown: View {
  public let text: String
  public init(text: String) { self.text = text }
  public var body: some View {
    Markdown(text).markdownImageProvider(.asset).markdownInlineImageProvider(.asset).textSelection(
      .enabled
    )
    .environment(\.openURL, .safeLinks)
  }
}

extension OpenURLAction {
  /// Opens http, https, mailto and tel links; drops every other scheme from untrusted content.
  public static let safeLinks = OpenURLAction { url in
    ResumeReflow.safeURL(url.absoluteString) == nil ? .discarded : .systemAction
  }
}
