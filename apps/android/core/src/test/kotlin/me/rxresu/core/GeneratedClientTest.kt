package me.rxresu.core

import kotlinx.serialization.json.*
import me.rxresu.core.generated.model.*
import org.junit.Assert.*
import org.junit.Test

class GeneratedClientTest {
    @Test
    fun stageActivityDoesNotRequireNoteAndInterviewFields() {
        // Real local-server shape: a stage event has neither note text nor interview kind.
        val applications =
            NativeApi.json.decodeFromString<List<ListApplications200ResponseInner>>(
                """[{"id": "01a14e86-9c6f-72ff-87f8-dd70446629cf", "company": "Northstar", "role": "Senior Product Designer", "location": null, "salary": null, "status": "saved", "closedReason": null, "resumeId": null, "coverLetterId": null, "sentResumeVersionId": null, "sentCheckScore": null, "sentCoverLetterVersionId": null, "source": null, "tags": [], "sourceUrl": null, "jobDescription": null, "postingSource": null, "requirements": [], "matchScore": null, "aiMetadata": null, "notes": null, "resumeFileUrl": null, "resumeFileName": null, "coverLetterUrl": null, "coverLetterName": null, "followUpAt": null, "followUpNote": null, "contacts": [], "activity": [{"id": "01a14e86-9c6f-72ff-87f8-e3f092680a32", "at": "2026-10-18T10:20:07.151Z", "type": "stage", "stage": "saved"}], "appliedAt": "2026-10-18T10:20:07.151Z", "createdAt": "2026-10-18T10:20:07.152Z", "updatedAt": "2026-10-18T10:20:07.152Z"}]"""
            )
        val activity =
            NativeApi.json
                .encodeToJsonElement(applications)
                .jsonArray
                .single()
                .jsonObject
                .getValue("activity")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("stage", activity["type"]?.jsonPrimitive?.content)
        assertEquals("saved", activity["stage"]?.jsonPrimitive?.content)
    }

    @Test
    fun defaultCoverLetterPreservesUntypedLegacyRules() {
        val metadata =
            NativeApi.json.decodeFromString<
                ExportAccountData200ResponseCoverLettersInnerStyleMetadata
            >(
                """{"template":"azurill","page":{"gapX":12,"gapY":8,"marginX":16,"marginY":16,"format":"a4","locale":"en-US","dateFormat":"long","hideLinkUnderline":false,"hideIcons":false,"hideSectionIcons":false},"design":{"level":{"icon":"star","type":"icon"},"colors":{"primary":"rgba(0, 112, 178, 1)","text":"rgba(0, 0, 0, 1)","background":"rgba(255, 255, 255, 1)"}},"typography":{"body":{"fontFamily":"IBM Plex Serif","fontWeights":["400","600"],"fontSize":10,"lineHeight":1.5},"heading":{"fontFamily":"Fira Sans Condensed","fontWeights":["500"],"fontSize":12,"lineHeight":1.5}},"styleRules":[]}"""
            )
        assertEquals(
            JsonArray(emptyList()),
            NativeApi.json.encodeToJsonElement(metadata).jsonObject["styleRules"],
        )
    }

    @Test
    fun optionalDefaultsAreOmittedButExplicitUnlinkIsRetained() {
        val create =
            NativeApi.json
                .encodeToJsonElement(CreateResumeRequest("Untitled resume", emptyList()))
                .jsonObject
        assertFalse(create.containsKey("slug"))
        assertFalse(create.containsKey("autoName"))
        val unlink =
            NativeApi.json
                .encodeToJsonElement(
                    LinkDocumentApplicationRequest(
                        LinkDocumentApplicationRequest.Type.LETTER,
                        "letter-id",
                        null,
                    )
                )
                .jsonObject
        assertTrue(unlink.containsKey("applicationId"))
        assertEquals(JsonNull, unlink["applicationId"])
    }
}
