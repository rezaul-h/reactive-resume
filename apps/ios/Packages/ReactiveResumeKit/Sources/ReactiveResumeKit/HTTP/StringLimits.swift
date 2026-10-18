import Foundation

extension String {
  /// JS/Zod string limits count UTF-16 code units, not Swift grapheme clusters.
  /// Keep whole Unicode scalars when truncating so a supplementary character is never split.
  public func prefixUTF16(_ limit: Int) -> String {
    var units = 0
    var result = ""
    for scalar in unicodeScalars {
      let width = scalar.value > 0xFFFF ? 2 : 1
      guard units + width <= limit else { break }
      result.unicodeScalars.append(scalar)
      units += width
    }
    return result
  }
}
