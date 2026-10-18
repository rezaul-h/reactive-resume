import Foundation

enum AssistantLabels {
  static func tool(_ name: String) -> String {
    switch name {
    case "read_resume": String(localized: "Read the resume")
    case "read_letter": String(localized: "Read the letter")
    case "read_attachment": String(localized: "Read the attachment")
    case "propose_edits": String(localized: "Proposed edits")
    case "read_page": String(localized: "Read the page")
    case "web_search", "google_search", "search_web": String(localized: "Web Search")
    case "ask_user_question": String(localized: "Question")
    case "apply_resume_patch": String(localized: "Proposed edits")
    default: String(localized: "Assistant")
    }
  }

  static func proposal(_ state: String) -> String {
    switch state {
    case "pending": String(localized: "Pending")
    case "accepted": String(localized: "Change applied")
    case "rejected": String(localized: "Rejected")
    default: String(localized: "Out of date")
    }
  }
}
