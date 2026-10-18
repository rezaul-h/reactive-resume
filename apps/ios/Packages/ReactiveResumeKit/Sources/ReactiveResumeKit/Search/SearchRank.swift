import Foundation

public enum SearchRank {
  private static func fold(_ text: String) -> String {
    text.folding(
      options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
  }
  /// Every term must match; title prefix > word prefix > substring > supporting keywords.
  public static func score(query: String, title: String, keywords: String = "") -> Int? {
    let title = fold(title)
    let keywords = fold(keywords)
    let terms = fold(query).split(whereSeparator: \.isWhitespace).map(String.init)
    var score = 0
    for term in terms {
      if title.hasPrefix(term) {
        score += 100
      } else if title.split(whereSeparator: { !$0.isLetter && !$0.isNumber }).contains(where: {
        $0.hasPrefix(term)
      }) {
        score += 70
      } else if title.contains(term) {
        score += 40
      } else if keywords.contains(term) {
        score += 10
      } else {
        return nil
      }
    }
    return score
  }
}
