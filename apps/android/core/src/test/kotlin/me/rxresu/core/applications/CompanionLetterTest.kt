package me.rxresu.core.applications

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CompanionLetterTest {
    private val applications = listOf(
        buildJsonObject { put("id", "other"); put("resumeId", "resume"); put("coverLetterId", "wrong") },
        buildJsonObject { put("id", "linked"); put("coverLetterId", "chosen") },
        buildJsonObject { put("id", "empty"); put("coverLetterId", JsonNull) },
    )

    @Test fun selectsOnlyExactApplicationChosenLetter() {
        assertEquals("chosen", selectedCompanionLetter(buildJsonObject { put("applicationId", "linked") }, applications))
        assertNull(selectedCompanionLetter(buildJsonObject { put("id", "resume") }, applications))
        assertNull(selectedCompanionLetter(buildJsonObject { put("applicationId", "missing") }, applications))
        assertNull(selectedCompanionLetter(buildJsonObject { put("applicationId", "empty") }, applications))
    }
}
