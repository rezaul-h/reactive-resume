package me.rxresu.core.applications

import kotlinx.serialization.json.*

/** Only the document’s exact application link may choose a companion. No newest/first-letter fallback. */
fun selectedCompanionLetter(resume: JsonObject, applications: List<JsonObject>): String? {
    val applicationId = resume["applicationId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: return null
    return applications.firstOrNull { it["id"]?.jsonPrimitive?.contentOrNull == applicationId }
        ?.get("coverLetterId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}
