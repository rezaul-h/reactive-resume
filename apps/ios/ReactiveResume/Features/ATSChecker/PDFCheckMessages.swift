import Foundation

// English source copy from web ats-checker/messages.ts; native catalogs remain independent.
enum PDFCheckMessages {
  static let all: [String: (String, String)] = [
    "NO_TEXT_LAYER": (
      String(localized: "No text could be read from this file."),
      String(localized: "Export the resume as a text PDF rather than as an image or a scan.")
    ),
    "IMAGE_ONLY_DOCUMENT": (
      String(localized: "The pages are pictures, with no text behind them."),
      String(
        localized: "Export from the original document instead of scanning or screenshotting it.")
    ),
    "GARBLED_TEXT": (
      String(localized: "The text comes out unreadable."),
      String(
        localized:
          "Re-export with fonts embedded, then open the file and check that the text copies out cleanly."
      )
    ),
    "INVALID_EMBEDDED_FONT": (
      String(localized: "An embedded font could not be read."),
      String(localized: "Re-export from the original document with fonts embedded properly.")
    ),
    "FILE_TOO_LARGE": (
      String(localized: "This file is larger than many application forms accept."),
      String(localized: "Keep it under 2.5 MB, usually by removing or shrinking images.")
    ),
    "ENCRYPTED_PDF": (
      String(localized: "This file is encrypted."),
      String(
        localized: "Save an unprotected copy, with no password and no permissions restrictions.")
    ),
    "XFA_FORM": (
      String(localized: "This is an XFA form, so most software reads only the empty shell."),
      String(localized: "Print or export the form to a flat PDF before sending it.")
    ),
    "PDF_PORTFOLIO": (
      String(localized: "This is a PDF Portfolio: the visible page is only a cover."),
      String(localized: "Send the resume itself rather than a portfolio wrapper.")
    ),
    "ACROFORM_FIELDS": (
      String(localized: "This file contains form fields."),
      String(localized: "Flatten the form so the text is part of the page.")
    ),
    "REPLACEMENT_CHARACTERS": (
      String(localized: "Some characters come out as question marks."),
      String(localized: "Re-export with fonts embedded, and check the text copies out cleanly.")
    ),
    "PRIVATE_USE_CHARACTERS": (
      String(localized: "Some glyphs have no meaning outside this file."),
      String(localized: "Replace icon fonts with plain text, then re-export.")
    ),
    "LIGATURE_CHARACTERS": (
      String(localized: "Ligatures can drop letters out of words such as \"workflow\"."),
      String(localized: "Turn off discretionary ligatures when exporting.")
    ),
    "NON_EMBEDDED_FONTS": (
      String(localized: "A font is referenced but not embedded."),
      String(localized: "Embed all fonts when exporting, so characters map the way you intended.")
    ),
    "LOST_WORD_SPACING": (
      String(localized: "Words run together when the text is extracted."),
      String(
        localized:
          "Re-export from the original document rather than converting from another format.")
    ),
    "SPLIT_CHARACTER_SPACING": (
      String(localized: "Text is written one character at a time."),
      String(localized: "Avoid heavy letter-spacing effects, then re-export.")
    ),
    "INVISIBLE_TEXT": (
      String(localized: "This file contains text drawn invisibly."),
      String(
        localized:
          "If it came from a scan, that is expected. Otherwise remove it; recruiters read it as keyword stuffing."
      )
    ),
    "WHITE_TEXT": (
      String(localized: "This file contains white-on-white text."),
      String(
        localized:
          "Delete it. Hidden keywords are treated as a deliberate attempt to game the search.")
    ),
    "LOW_TEXT_DENSITY": (
      String(localized: "Very little text was recovered for this many pages."),
      String(
        localized: "Open the exported file and confirm you can select and copy every part of it.")
    ),
    "HIGH_IMAGE_COVERAGE": (
      String(localized: "Images cover most of the page."),
      String(localized: "Keep resume content as real text rather than as pictures of text.")
    ),
    "VERTICAL_TEXT": (
      String(localized: "Some text is rotated."),
      String(
        localized: "Lay the text out horizontally. Rotated runs are often dropped or misplaced.")
    ),
    "ROTATED_PAGES": (
      String(localized: "A page is rotated."),
      String(localized: "Save the file with every page upright.")
    ),
    "NON_STANDARD_PAGE_SIZE": (
      String(localized: "This is not a common resume page size."),
      String(localized: "Use A4 or US Letter so the layout survives being re-rendered.")
    ),
    "UNTAGGED_PDF": (
      String(localized: "This file has no accessibility tags."),
      String(
        localized:
          "Tags give software an explicit reading order. Enable them when exporting, if your tool offers it."
      )
    ),
    "MISSING_DOCUMENT_LANGUAGE": (
      String(localized: "This file declares no language."),
      String(localized: "Set the document language when exporting.")
    ),
    "LARGE_FILE_SIZE": (
      String(localized: "This file is large for a resume."),
      String(localized: "Compress or remove large images to keep uploads quick.")
    ),
    "TRUNCATED_ANALYSIS": (
      String(localized: "Only the first pages were checked."),
      String(
        localized: "Nothing to fix. The remaining pages were simply not covered by this report.")
    ),
    "MULTI_COLUMN_LAYOUT": (
      String(localized: "This page is in columns, and the text extracts out of order."),
      String(localized: "Use a single column for anything that has to be read in sequence.")
    ),
    "READING_ORDER_INVERSION": (
      String(
        localized: "The order the text is stored in disagrees badly with the order it reads in."),
      String(
        localized:
          "Re-export from a single-column layout, then copy the text out and check it reads top to bottom."
      )
    ),
    "READING_ORDER_RISK": (
      String(localized: "Some lines are stored out of reading order."),
      String(
        localized:
          "Copy the text out of the exported file and read it through; fix anything that arrives in the wrong place."
      )
    ),
    "COLUMN_GUTTER": (
      String(localized: "A full-height gap splits this page into two columns."),
      String(
        localized: "Prefer a single column, or keep the side column to short, self-contained lists."
      )
    ),
    "TABLE_LIKE_LAYOUT": (
      String(localized: "Content is laid out in a grid."),
      String(
        localized:
          "Replace tables with plain paragraphs and lists. Cells extract in storage order, not reading order."
      )
    ),
    "TEXT_IN_MARGIN_ZONE": (
      String(localized: "Text sits in the header or footer area."),
      String(
        localized:
          "Move real content into the body of the page; some software discards the margins.")
    ),
    "TIGHT_LINE_SPACING": (
      String(localized: "Your lines are packed very tightly."),
      String(localized: "Increase line spacing so two lines are not merged into one.")
    ),
    "SMALL_BODY_TEXT": (
      String(localized: "Your body text is very small."), String(localized: "Use at least 9pt.")
    ),
    "MANY_DISTINCT_FONTS": (
      String(localized: "This file uses a lot of different fonts."),
      String(
        localized:
          "Keep to two or three families. Each extra font is another chance for one to map badly.")
    ),
    "NARROW_PAGE_MARGINS": (
      String(localized: "Your margins are very narrow."),
      String(localized: "Leave at least half an inch around the page.")
    ),
    "TEXT_OUTSIDE_PAGE": (
      String(localized: "Some text falls outside the page."),
      String(localized: "Move all content inside the page boundaries and re-export.")
    ),
    "NON_STANDARD_BULLET_GLYPHS": (
      String(localized: "Your bullets are drawn with unusual characters."),
      String(
        localized: "Use your editor's normal bullet list, so stray glyphs do not land mid-sentence."
      )
    ),
    "DENSE_PAGE": (
      String(localized: "This page is very densely packed."),
      String(localized: "Add some whitespace between sections so a person can skim it.")
    ),
    "REPEATED_HEADER_FOOTER": (
      String(localized: "The same line repeats on every page."),
      String(
        localized: "Keep running heads short, or drop them. They repeat in the extracted text too.")
    ),
    "NO_EXPERIENCE_SECTION": (
      String(localized: "No work-experience section was found."),
      String(
        localized:
          "Add a section headed \"Experience\" or \"Work Experience\". It is the field most systems rank on."
      )
    ),
    "NO_RECOGNIZED_HEADINGS": (
      String(localized: "No conventional section headings were found."),
      String(localized: "Use plain headings such as \"Experience\", \"Education\" and \"Skills\".")
    ),
    "FEW_SECTION_HEADINGS": (
      String(localized: "Only one recognisable section heading was found."),
      String(localized: "Break the resume into the usual sections so it can be segmented.")
    ),
    "NO_EDUCATION_SECTION": (
      String(localized: "No education section was found."),
      String(
        localized:
          "Add a section headed \"Education\". Many systems have a required education field.")
    ),
    "NO_SKILLS_SECTION": (
      String(localized: "No skills section was found."),
      String(
        localized:
          "List the tools and technologies you use. Recruiters search skills more than any other field."
      )
    ),
    "HEADINGS_NOT_DISTINGUISHED": (
      String(localized: "Your headings look the same as your body text."),
      String(localized: "Make them visibly larger, bolder or capitalised.")
    ),
    "VERY_SHORT_DOCUMENT": (
      String(localized: "Very few words were recovered for a resume."),
      String(
        localized:
          "Check the exported file contains everything you expect, and that all of it is selectable text."
      )
    ),
    "NO_BULLET_POINTS": (
      String(localized: "No bullet lists were found."),
      String(
        localized:
          "Describe each role with short bullets. Solid paragraphs are harder to skim and to segment."
      )
    ),
    "NO_ROLE_LINES": (
      String(localized: "No lines look like a job title paired with an employer."),
      String(
        localized: "Write each role as a clear title and company line, with the dates alongside.")
    ),
    "NO_SUMMARY_SECTION": (
      String(localized: "There is no summary paragraph."),
      String(localized: "Add two or three lines at the top describing what you do.")
    ),
    "NO_EMAIL": (
      String(localized: "No email address was found."),
      String(
        localized:
          "Put a plain email address near the top of the first page. It is what most systems file you under."
      )
    ),
    "NO_PHONE": (
      String(localized: "No phone number was found."),
      String(
        localized:
          "Add one with its country code; some application forms require it before you can submit.")
    ),
    "NO_NAME_LINE": (
      String(localized: "The top of the first page does not look like a name."),
      String(localized: "Start the resume with your name on its own line.")
    ),
    "CONTACT_NOT_ON_FIRST_PAGE": (
      String(localized: "Your contact details are not on the first page."),
      String(localized: "Move your email and phone number to the top of page one.")
    ),
    "EMAIL_SPLIT_ACROSS_ITEMS": (
      String(localized: "Your email address is broken across pieces of text."),
      String(localized: "Write it as one uninterrupted piece, with no special spacing.")
    ),
    "LINK_TEXT_URL_MISMATCH": (
      String(localized: "A link points somewhere other than the address it shows."),
      String(localized: "Make the visible text and the destination match.")
    ),
    "MULTIPLE_EMAILS": (
      String(localized: "More than one email address appears."),
      String(
        localized: "Keep a single address, so software does not have to guess which one to use.")
    ),
    "NO_PROFESSIONAL_LINK": (
      String(localized: "There is no link to a profile, portfolio or repository."),
      String(localized: "Add one link that shows your work.")
    ),
    "BARE_URL_WITHOUT_PROTOCOL": (
      String(localized: "A web address is written without https://."),
      String(localized: "Write the full address so it is recognised as a link.")
    ),
    "PHONE_FORMAT_UNUSUAL": (
      String(localized: "Your phone number is written in an unusual shape."),
      String(localized: "Use a plain international form, such as +1 555 010 1234.")
    ),
    "NO_DATES_FOUND": (
      String(localized: "No dates were found."),
      String(
        localized:
          "Give every role a period, such as \"Jan 2020 - Present\", so your timeline can be reconstructed."
      )
    ),
    "FEW_DATES": (
      String(localized: "Most entries have no dates."),
      String(localized: "Give every role and qualification a date range.")
    ),
    "UNPARSEABLE_DATE_RANGE": (
      String(localized: "A date range is written in a form most software cannot read."),
      String(localized: "Use a recognised form such as \"Jan 2020 - Mar 2022\" or \"2020 - 2022\".")
    ),
    "REVERSED_DATE_RANGE": (
      String(localized: "A date range ends before it starts."),
      String(localized: "Swap the start and end dates.")
    ),
    "FUTURE_DATED_ENTRY": (
      String(localized: "A date is in the future."),
      String(localized: "Correct the year, or write \"Present\" for ongoing work.")
    ),
    "MIXED_DATE_FORMATS": (
      String(localized: "Your dates are written several different ways."),
      String(localized: "Pick one format and use it everywhere.")
    ),
    "NO_CURRENT_ROLE_MARKER": (
      String(localized: "Nothing marks a role as ongoing."),
      String(localized: "Write \"Present\" as the end date of your current role.")
    ),
    "AMBIGUOUS_NUMERIC_DATE": (
      String(localized: "A numeric date reads differently in different countries."),
      String(localized: "Spell the month, as in \"Mar 2022\".")
    ),
    "NO_QUANTIFIED_IMPACT": (
      String(localized: "Almost none of your bullets carry a number."),
      String(
        localized: "Add figures where you have them: volumes, percentages, timeframes, team sizes.")
    ),
    "WEAK_ACTION_VERBS": (
      String(localized: "Most bullets open with filler rather than something you did."),
      String(localized: "Start each one with a concrete verb: built, led, reduced, migrated.")
    ),
    "FIRST_PERSON_PRONOUNS": (
      String(localized: "Your resume uses \"I\" and \"my\"."),
      String(
        localized:
          "Drop the pronouns and start from the verb. That is the convention in most markets.")
    ),
    "LONG_BULLETS": (
      String(localized: "Some bullets run long."),
      String(localized: "Keep them to roughly two lines, so a skim-reader finishes them.")
    ),
    "HIGH_PAGE_COUNT": (
      String(localized: "This resume is long."),
      String(
        localized:
          "Length is not a defect, and there is no universal one-page rule. Keep the pages that earn their place."
      )
    ),
    "EMPLOYMENT_GAP": (
      String(localized: "There is a gap between two dated roles."),
      String(
        localized:
          "A gap is not a problem. Add a one-line explanation if you want to; many strong resumes simply do not."
      )
    ),
    "ALL_CAPS_RUNS": (
      String(localized: "Long stretches are set in capitals."),
      String(
        localized:
          "Reserve capitals for short headings. They slow reading and can defeat case-sensitive search."
      )
    ),
    "REPEATED_PHRASES": (
      String(localized: "Many bullets start with the same phrase."),
      String(localized: "Vary the openings so the section does not read as boilerplate.")
    ),
  ]
}
