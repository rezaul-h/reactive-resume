package me.rxresu.feature.ats

import me.rxresu.R

/** PDF check rule code → (title, action), from web `ats-checker/messages.ts`. */
internal val PDF_MESSAGES: Map<String, Pair<Int, Int>> =
    mapOf(
        "NO_TEXT_LAYER" to (R.string.pdf_no_text_layer_title to R.string.pdf_no_text_layer_action),
        "IMAGE_ONLY_DOCUMENT" to
            (R.string.pdf_image_only_document_title to R.string.pdf_image_only_document_action),
        "GARBLED_TEXT" to (R.string.pdf_garbled_text_title to R.string.pdf_garbled_text_action),
        "TYPE3_FONT" to (R.string.pdf_type3_font_title to R.string.pdf_type3_font_action),
        "INVALID_EMBEDDED_FONT" to
            (R.string.pdf_invalid_embedded_font_title to R.string.pdf_invalid_embedded_font_action),
        "FILE_TOO_LARGE" to
            (R.string.pdf_file_too_large_title to R.string.pdf_file_too_large_action),
        "ENCRYPTED_PDF" to (R.string.pdf_encrypted_pdf_title to R.string.pdf_encrypted_pdf_action),
        "XFA_FORM" to (R.string.pdf_xfa_form_title to R.string.pdf_xfa_form_action),
        "PDF_PORTFOLIO" to (R.string.pdf_pdf_portfolio_title to R.string.pdf_pdf_portfolio_action),
        "ACROFORM_FIELDS" to
            (R.string.pdf_acroform_fields_title to R.string.pdf_acroform_fields_action),
        "REPLACEMENT_CHARACTERS" to
            (R.string.pdf_replacement_characters_title to
                R.string.pdf_replacement_characters_action),
        "PRIVATE_USE_CHARACTERS" to
            (R.string.pdf_private_use_characters_title to
                R.string.pdf_private_use_characters_action),
        "LIGATURE_CHARACTERS" to
            (R.string.pdf_ligature_characters_title to R.string.pdf_ligature_characters_action),
        "NON_EMBEDDED_FONTS" to
            (R.string.pdf_non_embedded_fonts_title to R.string.pdf_non_embedded_fonts_action),
        "LOST_WORD_SPACING" to
            (R.string.pdf_lost_word_spacing_title to R.string.pdf_lost_word_spacing_action),
        "SPLIT_CHARACTER_SPACING" to
            (R.string.pdf_split_character_spacing_title to
                R.string.pdf_split_character_spacing_action),
        "INVISIBLE_TEXT" to
            (R.string.pdf_invisible_text_title to R.string.pdf_invisible_text_action),
        "WHITE_TEXT" to (R.string.pdf_white_text_title to R.string.pdf_white_text_action),
        "LOW_TEXT_DENSITY" to
            (R.string.pdf_low_text_density_title to R.string.pdf_low_text_density_action),
        "HIGH_IMAGE_COVERAGE" to
            (R.string.pdf_high_image_coverage_title to R.string.pdf_high_image_coverage_action),
        "VERTICAL_TEXT" to (R.string.pdf_vertical_text_title to R.string.pdf_vertical_text_action),
        "ROTATED_PAGES" to (R.string.pdf_rotated_pages_title to R.string.pdf_rotated_pages_action),
        "NON_STANDARD_PAGE_SIZE" to
            (R.string.pdf_non_standard_page_size_title to
                R.string.pdf_non_standard_page_size_action),
        "UNTAGGED_PDF" to (R.string.pdf_untagged_pdf_title to R.string.pdf_untagged_pdf_action),
        "MISSING_DOCUMENT_LANGUAGE" to
            (R.string.pdf_missing_document_language_title to
                R.string.pdf_missing_document_language_action),
        "LARGE_FILE_SIZE" to
            (R.string.pdf_large_file_size_title to R.string.pdf_large_file_size_action),
        "TRUNCATED_ANALYSIS" to
            (R.string.pdf_truncated_analysis_title to R.string.pdf_truncated_analysis_action),
        "MULTI_COLUMN_LAYOUT" to
            (R.string.pdf_multi_column_layout_title to R.string.pdf_multi_column_layout_action),
        "READING_ORDER_INVERSION" to
            (R.string.pdf_reading_order_inversion_title to
                R.string.pdf_reading_order_inversion_action),
        "READING_ORDER_RISK" to
            (R.string.pdf_reading_order_risk_title to R.string.pdf_reading_order_risk_action),
        "COLUMN_GUTTER" to (R.string.pdf_column_gutter_title to R.string.pdf_column_gutter_action),
        "TABLE_LIKE_LAYOUT" to
            (R.string.pdf_table_like_layout_title to R.string.pdf_table_like_layout_action),
        "TEXT_IN_MARGIN_ZONE" to
            (R.string.pdf_text_in_margin_zone_title to R.string.pdf_text_in_margin_zone_action),
        "TIGHT_LINE_SPACING" to
            (R.string.pdf_tight_line_spacing_title to R.string.pdf_tight_line_spacing_action),
        "SMALL_BODY_TEXT" to
            (R.string.pdf_small_body_text_title to R.string.pdf_small_body_text_action),
        "MANY_DISTINCT_FONTS" to
            (R.string.pdf_many_distinct_fonts_title to R.string.pdf_many_distinct_fonts_action),
        "NARROW_PAGE_MARGINS" to
            (R.string.pdf_narrow_page_margins_title to R.string.pdf_narrow_page_margins_action),
        "TEXT_OUTSIDE_PAGE" to
            (R.string.pdf_text_outside_page_title to R.string.pdf_text_outside_page_action),
        "NON_STANDARD_BULLET_GLYPHS" to
            (R.string.pdf_non_standard_bullet_glyphs_title to
                R.string.pdf_non_standard_bullet_glyphs_action),
        "DENSE_PAGE" to (R.string.pdf_dense_page_title to R.string.pdf_dense_page_action),
        "REPEATED_HEADER_FOOTER" to
            (R.string.pdf_repeated_header_footer_title to
                R.string.pdf_repeated_header_footer_action),
        "NO_EXPERIENCE_SECTION" to
            (R.string.pdf_no_experience_section_title to R.string.pdf_no_experience_section_action),
        "NO_RECOGNIZED_HEADINGS" to
            (R.string.pdf_no_recognized_headings_title to
                R.string.pdf_no_recognized_headings_action),
        "FEW_SECTION_HEADINGS" to
            (R.string.pdf_few_section_headings_title to R.string.pdf_few_section_headings_action),
        "NO_EDUCATION_SECTION" to
            (R.string.pdf_no_education_section_title to R.string.pdf_no_education_section_action),
        "NO_SKILLS_SECTION" to
            (R.string.pdf_no_skills_section_title to R.string.pdf_no_skills_section_action),
        "HEADINGS_NOT_DISTINGUISHED" to
            (R.string.pdf_headings_not_distinguished_title to
                R.string.pdf_headings_not_distinguished_action),
        "VERY_SHORT_DOCUMENT" to
            (R.string.pdf_very_short_document_title to R.string.pdf_very_short_document_action),
        "NO_BULLET_POINTS" to
            (R.string.pdf_no_bullet_points_title to R.string.pdf_no_bullet_points_action),
        "NO_ROLE_LINES" to (R.string.pdf_no_role_lines_title to R.string.pdf_no_role_lines_action),
        "NO_SUMMARY_SECTION" to
            (R.string.pdf_no_summary_section_title to R.string.pdf_no_summary_section_action),
        "NO_EMAIL" to (R.string.pdf_no_email_title to R.string.pdf_no_email_action),
        "NO_PHONE" to (R.string.pdf_no_phone_title to R.string.pdf_no_phone_action),
        "NO_NAME_LINE" to (R.string.pdf_no_name_line_title to R.string.pdf_no_name_line_action),
        "CONTACT_NOT_ON_FIRST_PAGE" to
            (R.string.pdf_contact_not_on_first_page_title to
                R.string.pdf_contact_not_on_first_page_action),
        "EMAIL_SPLIT_ACROSS_ITEMS" to
            (R.string.pdf_email_split_across_items_title to
                R.string.pdf_email_split_across_items_action),
        "LINK_TEXT_URL_MISMATCH" to
            (R.string.pdf_link_text_url_mismatch_title to
                R.string.pdf_link_text_url_mismatch_action),
        "MULTIPLE_EMAILS" to
            (R.string.pdf_multiple_emails_title to R.string.pdf_multiple_emails_action),
        "NO_PROFESSIONAL_LINK" to
            (R.string.pdf_no_professional_link_title to R.string.pdf_no_professional_link_action),
        "BARE_URL_WITHOUT_PROTOCOL" to
            (R.string.pdf_bare_url_without_protocol_title to
                R.string.pdf_bare_url_without_protocol_action),
        "PHONE_FORMAT_UNUSUAL" to
            (R.string.pdf_phone_format_unusual_title to R.string.pdf_phone_format_unusual_action),
        "NO_DATES_FOUND" to
            (R.string.pdf_no_dates_found_title to R.string.pdf_no_dates_found_action),
        "FEW_DATES" to (R.string.pdf_few_dates_title to R.string.pdf_few_dates_action),
        "UNPARSEABLE_DATE_RANGE" to
            (R.string.pdf_unparseable_date_range_title to
                R.string.pdf_unparseable_date_range_action),
        "REVERSED_DATE_RANGE" to
            (R.string.pdf_reversed_date_range_title to R.string.pdf_reversed_date_range_action),
        "FUTURE_DATED_ENTRY" to
            (R.string.pdf_future_dated_entry_title to R.string.pdf_future_dated_entry_action),
        "MIXED_DATE_FORMATS" to
            (R.string.pdf_mixed_date_formats_title to R.string.pdf_mixed_date_formats_action),
        "NO_CURRENT_ROLE_MARKER" to
            (R.string.pdf_no_current_role_marker_title to
                R.string.pdf_no_current_role_marker_action),
        "AMBIGUOUS_NUMERIC_DATE" to
            (R.string.pdf_ambiguous_numeric_date_title to
                R.string.pdf_ambiguous_numeric_date_action),
        "NO_QUANTIFIED_IMPACT" to
            (R.string.pdf_no_quantified_impact_title to R.string.pdf_no_quantified_impact_action),
        "WEAK_ACTION_VERBS" to
            (R.string.pdf_weak_action_verbs_title to R.string.pdf_weak_action_verbs_action),
        "FIRST_PERSON_PRONOUNS" to
            (R.string.pdf_first_person_pronouns_title to R.string.pdf_first_person_pronouns_action),
        "LONG_BULLETS" to (R.string.pdf_long_bullets_title to R.string.pdf_long_bullets_action),
        "HIGH_PAGE_COUNT" to
            (R.string.pdf_high_page_count_title to R.string.pdf_high_page_count_action),
        "EMPLOYMENT_GAP" to
            (R.string.pdf_employment_gap_title to R.string.pdf_employment_gap_action),
        "ALL_CAPS_RUNS" to (R.string.pdf_all_caps_runs_title to R.string.pdf_all_caps_runs_action),
        "REPEATED_PHRASES" to
            (R.string.pdf_repeated_phrases_title to R.string.pdf_repeated_phrases_action),
    )

internal val PDF_CATEGORIES: Map<String, Pair<Int, Int>> =
    mapOf(
        "parseability" to
            (R.string.pdf_category_parseability to R.string.pdf_category_parseability_description),
        "layout" to (R.string.pdf_category_layout to R.string.pdf_category_layout_description),
        "sections" to
            (R.string.pdf_category_sections to R.string.pdf_category_sections_description),
        "contact" to (R.string.pdf_category_contact to R.string.pdf_category_contact_description),
        "dates" to (R.string.pdf_category_dates to R.string.pdf_category_dates_description),
        "content" to (R.string.pdf_category_content to R.string.pdf_category_content_description),
    )
