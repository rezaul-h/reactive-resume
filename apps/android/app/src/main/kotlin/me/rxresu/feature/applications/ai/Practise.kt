package me.rxresu.feature.applications.ai

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rxresu.R
import me.rxresu.core.ApiError
import me.rxresu.core.applications.Application
import me.rxresu.core.applications.dateLabel
import me.rxresu.core.applications.text
import me.rxresu.core.safety.ReportSource
import me.rxresu.core.voice.AnswerRecorder
import me.rxresu.core.voice.AudioClip
import me.rxresu.core.voice.MAX_AUDIO_BYTES
import me.rxresu.core.voice.MAX_SECONDS
import me.rxresu.core.voice.VoiceApi
import me.rxresu.core.voice.VoiceModels
import me.rxresu.core.voice.acceptAudioType
import me.rxresu.core.voice.writeNumbersAsDigits
import me.rxresu.feature.assistant.aiErrorText
import me.rxresu.feature.safety.ReportAiButton

// Practise (web `workspace/practise.tsx` + `recorder.ts`): one question at a time, a typed or
// spoken answer, and feedback. Spoken answers are recorded here and transcribed by an AI
// connection, or dictated by the device when none can. Audio stays in memory; never logged.

/** A transcribed answer; `id` is the server's transcript, null when the device dictated. */
private data class Spoken(val id: String?, val text: String, val seconds: Int?)

private sealed interface Step {
    data object Idle : Step

    data class Recording(val seconds: Int) : Step

    data object Transcribing : Step

    data object Blocked : Step

    data class Failed(val message: String) : Step

    data class Error(val error: Throwable) : Step
}

private fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/**
 * The answer being worked on, per application, interview and story: kept while the app runs (web
 * `useSessionDraft`), so leaving the tab or the application doesn't lose it.
 */
private class PractiseDraft(
    var index: Int = 0,
    var mode: String? = null,
    var answer: String = "",
    var spoken: Spoken? = null,
)

private val practiseDrafts = mutableMapOf<String, PractiseDraft>()

@Composable
internal fun PractiseTab(
    workspace: AiWorkspace,
    application: Application,
    story: String? = null,
    clearStory: () -> Unit = {},
) {
    // Practise a story from Knowledge: one question about it (web `?story=`).
    val selectedStory = story?.let { id -> workspace.stories.firstOrNull { it.text("id") == id } }
    if (story != null && selectedStory == null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ai_practise_story_missing))
            FilledTonalButton(onClick = clearStory) {
                Text(stringResource(R.string.ai_practise_another))
            }
        }
        return
    }
    key(story) { PractiseSession(workspace, application, selectedStory) }
}

@Composable
private fun PractiseSession(workspace: AiWorkspace, application: Application, story: JsonObject?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(workspace.repo) { VoiceApi(workspace.repo) }
    val voice = rememberVoiceSettings(workspace)
    val briefing = workspace.latest("briefing")?.data()
    val recalled =
        workspace.saved
            .filter { it.data().text("kind") == "debrief" }
            .map { it.data().text("question") }
            .filter { it.isNotBlank() }
            .distinct()
    val defaults =
        listOf(
            stringResource(R.string.ai_practise_default_1),
            stringResource(R.string.ai_practise_default_2),
            stringResource(R.string.ai_practise_default_3, application.company),
        )
    val storyTitle = story?.data()?.text("title")
    val storyQuestion = storyTitle?.let { stringResource(R.string.ai_practise_story_question, it) }
    val questions =
        if (storyQuestion != null) listOf(storyQuestion to "simulated")
        else
            (briefing?.texts("practiceQuestions").orEmpty().map { it to "simulated" } +
                    recalled.map { it to "recalled" })
                .ifEmpty { defaults.map { it to "simulated" } }
    val interviewId = upcoming(application)?.text("id")
    val draft =
        practiseDrafts.getOrPut(
            "${application.id}:${interviewId ?: "none"}:${story?.text("id") ?: "general"}"
        ) {
            PractiseDraft()
        }
    var index by remember { mutableIntStateOf(draft.index) }
    val (question, origin) = questions[index.coerceIn(0, questions.lastIndex)]
    var mode by remember {
        mutableStateOf(
            if (workspace.speakNext || story != null) "spoken" else draft.mode ?: "typed"
        )
    }
    LaunchedEffect(Unit) { workspace.speakNext = false }
    var answer by remember(question) { mutableStateOf(if (draft.index == index) draft.answer else "") }
    var spoken by remember(question) {
        mutableStateOf(if (draft.index == index) draft.spoken else null)
    }
    SideEffect {
        draft.index = index
        draft.mode = mode
        draft.answer = answer
        draft.spoken = spoken
    }
    var feedback by remember(question) { mutableStateOf<Pair<String, JsonObject>?>(null) }
    var step by remember { mutableStateOf<Step>(Step.Idle) }
    var audio by remember { mutableStateOf<AudioClip?>(null) }
    var announcement by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var recorder by remember { mutableStateOf<AnswerRecorder?>(null) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var level by remember { mutableFloatStateOf(0f) }

    val deviceDictation = voice.transcribe.providerId == DEVICE
    val recording = step is Step.Recording
    val busy = recording || step == Step.Transcribing
    val showFeedback = feedback?.first == answer
    val ready =
        answer.trim().length >= 10 && (mode == "typed" || spoken != null) && !busy && !showFeedback

    val msgEmpty = stringResource(R.string.ai_voice_empty)
    val msgNothing = stringResource(R.string.ai_voice_nothing_heard)
    val msgNoDictation = stringResource(R.string.ai_voice_no_dictation)
    val msgStart = stringResource(R.string.ai_voice_start_failed)
    val msgLimit = stringResource(R.string.ai_voice_limit)
    val msgLeft = stringResource(R.string.ai_voice_left_app)
    val msgType = stringResource(R.string.ai_voice_file_type)
    val msgStarted = stringResource(R.string.ai_voice_started)
    val msgStopped = stringResource(R.string.ai_voice_stopped)

    fun elapsed() =
        ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt().coerceAtMost(MAX_SECONDS)

    fun transcribe(clip: AudioClip) {
        step = Step.Transcribing
        scope.launch {
            try {
                val result =
                    api.transcribe(
                        voice.transcribe.providerId,
                        voice.transcribe.model,
                        workspace.applicationId,
                        clip,
                    )
                answer = result.text.take(6000)
                spoken = Spoken(result.id, result.text, clip.seconds)
                step = Step.Idle
                if (!voice.keep) audio = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                step = Step.Error(e)
            }
        }
    }

    fun take(clip: AudioClip) {
        audio = clip
        transcribe(clip)
    }

    fun stopRecording(atLimit: Boolean) {
        val current = recorder ?: return
        recorder = null
        val seconds = elapsed()
        announcement = msgStopped.format(clock(seconds))
        if (atLimit) note = msgLimit
        scope.launch {
            val clip = current.stop(seconds)
            if (clip != null) take(clip) else step = Step.Failed(msgEmpty)
        }
    }

    fun cancelRecording() {
        recorder?.cancel()
        recorder = null
        if (step is Step.Recording) step = Step.Idle
    }

    fun startRecorder() {
        val next = AnswerRecorder(context) { stopRecording(atLimit = true) }
        try {
            next.start()
        } catch (_: Exception) {
            step = Step.Failed(msgStart)
            return
        }
        recorder = next
        startedAt = SystemClock.elapsedRealtime()
        note = null
        step = Step.Recording(0)
        announcement = msgStarted
    }

    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startRecorder() else step = Step.Blocked
        }
    val dictation =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            val heard =
                result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.trim()
            if (heard.isNullOrBlank()) step = Step.Failed(msgNothing)
            else {
                answer = heard.take(6000)
                spoken = Spoken(null, heard, null)
                step = Step.Idle
            }
        }
    val chooseFile =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri ?: return@rememberLauncherForActivityResult
            scope.launch {
                val clip = withContext(Dispatchers.IO) { readAudio(context, uri) }
                if (clip != null) take(clip) else step = Step.Failed(msgType)
            }
        }

    fun startRecording() {
        note = null
        if (deviceDictation) {
            try {
                dictation.launch(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                        )
                        .putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE,
                            Locale.getDefault().toLanguageTag(),
                        )
                )
            } catch (_: ActivityNotFoundException) {
                step = Step.Failed(msgNoDictation)
            }
            return
        }
        // Asked only now, on the first tap, never at launch.
        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
            startRecorder()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun chooseMode(next: String) {
        if (next == "typed") cancelRecording()
        mode = next
    }

    // Timer, level meter and the 2-minute stop.
    LaunchedEffect(recorder) {
        val current = recorder ?: return@LaunchedEffect
        while (recorder === current) {
            val seconds = elapsed()
            step = Step.Recording(seconds)
            level = current.level()
            if (seconds >= MAX_SECONDS) {
                stopRecording(atLimit = true)
                break
            }
            delay(100)
        }
        level = 0f
    }
    // Foreground only: leaving the app throws the recording away.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (recorder != null) {
            cancelRecording()
            step = Step.Failed(msgLeft)
        }
    }
    DisposableEffect(Unit) { onDispose { recorder?.cancel() } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        storyTitle?.let { Muted(stringResource(R.string.ai_practise_story, it)) }
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(
                    stringResource(R.string.ai_practise_position, index + 1, questions.size) +
                        " · " +
                        stringResource(
                            if (origin == "recalled") R.string.ai_practise_recalled
                            else R.string.ai_practise_practice
                        )
                )
                Text(question, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HearIt(question, voice, api)
                    if (questions.size > 1)
                        TextButton(onClick = { index = (index + 1) % questions.size }) {
                            Text(stringResource(R.string.ai_practise_next))
                        }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ai_practise_answer),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            SingleChoiceSegmentedButtonRow {
                listOf(
                        "typed" to R.string.ai_voice_type,
                        "spoken" to R.string.ai_voice_speak,
                    )
                    .forEachIndexed { i, (value, label) ->
                        SegmentedButton(
                            selected = mode == value,
                            onClick = { chooseMode(value) },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) {
                            Text(stringResource(label))
                        }
                    }
            }
        }

        val answerField: @Composable () -> Unit = {
            OutlinedTextField(
                answer,
                { answer = it.take(6000) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ai_practise_answer)) },
                placeholder = { Text(stringResource(R.string.ai_practise_hint)) },
                minLines = 5,
            )
        }
        val current = spoken
        when {
            mode == "typed" -> answerField()
            current != null -> {
                Muted(
                    listOfNotNull(
                            stringResource(R.string.ai_voice_transcribed),
                            current.seconds?.let(::clock),
                            stringResource(R.string.ai_voice_check),
                        )
                        .joinToString(" · ")
                )
                answerField()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { answer = writeNumbersAsDigits(answer) }) {
                        Text(stringResource(R.string.ai_voice_digits))
                    }
                    TextButton(
                        onClick = {
                            spoken = null
                            startRecording()
                        }
                    ) {
                        Text(stringResource(R.string.ai_voice_again))
                    }
                }
            }
            step == Step.Transcribing ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.ai_voice_transcribing, voice.transcribe.model))
                }
            step is Step.Error ->
                Notice(
                    (step as Step.Error).error.let {
                        if (it is ApiError && it !is ApiError.Server) aiErrorText(it)
                        else stringResource(R.string.ai_voice_transcribe_failed)
                    }
                ) {
                    FilledTonalButton(
                        onClick = { audio?.let(::transcribe) },
                        enabled = audio != null,
                    ) {
                        Text(stringResource(R.string.retry))
                    }
                    TextButton(onClick = { chooseMode("typed") }) {
                        Text(stringResource(R.string.ai_voice_type_instead))
                    }
                }
            else -> {
                RecordRow(
                    recording = step as? Step.Recording,
                    level = level,
                    device = deviceDictation,
                    onToggle = {
                        if (recording) stopRecording(atLimit = false) else startRecording()
                    },
                    onCancel = { cancelRecording() },
                    onChooseFile = { chooseFile.launch("audio/*") },
                )
                if (step == Step.Blocked)
                    Notice(stringResource(R.string.ai_voice_blocked)) {
                        FilledTonalButton(
                            onClick = {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null),
                                    )
                                )
                            }
                        ) {
                            Text(stringResource(R.string.ai_voice_open_settings))
                        }
                        TextButton(onClick = { chooseMode("typed") }) {
                            Text(stringResource(R.string.ai_voice_type_instead))
                        }
                    }
                (step as? Step.Failed)?.let { Notice(it.message) {} }
            }
        }
        note?.let { Muted(it) }
        // Screen readers hear "Recording started" / "Stopped at 0:47".
        Text(
            announcement,
            Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelSmall,
            color = androidx.compose.ui.graphics.Color.Transparent,
        )
        if (mode == "spoken") {
            Muted(
                if (deviceDictation) stringResource(R.string.ai_voice_privacy_device)
                else stringResource(R.string.ai_voice_privacy_server, voice.transcribe.label)
            )
            VoicePanel(voice, audio, disabled = busy)
        }

        GenerateButton(
            workspace,
            "practice",
            stringResource(R.string.ai_practise_feedback),
            enabled = ready,
        ) {
            val text = answer.trim()
            // Corrections to a transcript are kept with it, so the server's copy matches.
            spoken?.id?.let { id ->
                if (text != spoken?.text)
                    scope.launch { runCatching { api.saveTranscript(id, text) } }
            }
            val asked = answer
            workspace.run(
                buildJsonObject {
                    put("task", "practice")
                    put("interviewId", interviewId?.let(::JsonPrimitive) ?: JsonNull)
                    story?.text("id")?.let { put("storyId", it) }
                    put("question", question.take(500))
                    put("origin", origin)
                    put("mode", if (spoken != null) "spoken" else "typed")
                    put("answer", text)
                }
            ) { result ->
                (result?.get("item") as? JsonObject)
                    ?.data()
                    ?.takeIf { it.text("kind") == "practice" }
                    ?.let { feedback = asked to it }
            }
        }
        Muted(stringResource(R.string.ai_voice_feedback_note))
        feedback
            ?.takeIf { showFeedback }
            ?.second
            ?.let { data ->
                Section(stringResource(R.string.ai_practise_feedback_title)) {
                    Text(
                        stringResource(R.string.ai_practise_works),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(data.text("works"))
                    Text(
                        stringResource(R.string.ai_practise_strengthen),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(data.text("strengthen"))
                    Text(
                        stringResource(R.string.ai_practise_opening),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(data.text("opening"), fontStyle = FontStyle.Italic)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                chooseMode("typed")
                                spoken = null
                                answer = data.text("opening")
                            }
                        ) {
                            Text(stringResource(R.string.ai_practise_try_again))
                        }
                        if (questions.size > 1)
                            TextButton(onClick = { index = (index + 1) % questions.size }) {
                                Text(stringResource(R.string.ai_practise_next))
                            }
                    }
                    Muted(stringResource(R.string.ai_practise_saved))
                    ReportAiButton(
                        ReportSource.Career,
                        listOf(data.text("works"), data.text("strengthen"), data.text("opening"))
                            .joinToString("\n"),
                    )
                }
            }
        val attempts = workspace.saved.filter { it.data().text("kind") == "practice" }
        if (attempts.isNotEmpty())
            Section(stringResource(R.string.ai_practise_attempts)) {
                attempts.forEach { item ->
                    val data = item.data()
                    Text(
                        data.text("title").ifBlank { data.text("question") },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Muted(
                        "${dateLabel(item.text("createdAt"))} · ${stringResource(if (data.text("mode") == "spoken") R.string.ai_practise_spoken else R.string.ai_practise_typed)} · ${data.text("note")}"
                    )
                }
            }
    }
}

@Composable
private fun Notice(message: String, actions: @Composable RowScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
    }
}

@Composable
private fun RecordRow(
    recording: Step.Recording?,
    level: Float,
    device: Boolean,
    onToggle: () -> Unit,
    onCancel: () -> Unit,
    onChooseFile: () -> Unit,
) {
    val stop = stringResource(R.string.ai_voice_stop)
    val record = stringResource(R.string.ai_voice_record)
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (recording != null) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh
            )
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // One button for both, so focus stays on it.
                FilledIconButton(
                    onClick = onToggle,
                    modifier =
                        Modifier.size(56.dp).semantics {
                            contentDescription = if (recording != null) stop else record
                        },
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                ) {
                    Icon(
                        painterResource(
                            if (recording != null) R.drawable.ic_stop else R.drawable.ic_mic
                        ),
                        null,
                    )
                }
                Column(Modifier.weight(1f)) {
                    if (recording != null) {
                        Text(
                            stringResource(R.string.ai_voice_recording, clock(recording.seconds)),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            stringResource(R.string.ai_voice_recording_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(record, style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(
                                if (device) R.string.ai_voice_hint_device
                                else R.string.ai_voice_hint
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (recording != null) {
                val time = clock(recording.seconds)
                LinearProgressIndicator(
                    progress = { recording.seconds / MAX_SECONDS.toFloat() },
                    modifier =
                        Modifier.fillMaxWidth().semantics {
                            progressBarRangeInfo =
                                ProgressBarRangeInfo(
                                    recording.seconds.toFloat(),
                                    0f..MAX_SECONDS.toFloat(),
                                )
                            stateDescription = time
                        },
                )
                // Microphone level, decorative.
                LinearProgressIndicator(
                    progress = { level },
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            } else if (!device) {
                TextButton(onClick = onChooseFile) {
                    Icon(painterResource(R.drawable.ic_upload_file), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ai_voice_choose_file))
                }
            }
        }
    }
}

/** A chosen audio file in a type transcription accepts, or null. */
private fun readAudio(context: Context, uri: Uri): AudioClip? {
    val type = context.contentResolver.getType(uri)
    val bytes =
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() <= MAX_AUDIO_BYTES) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        } ?: return null
    val accepted = acceptAudioType(type, bytes.size.toLong()) ?: return null
    val extension =
        when (accepted) {
            "audio/mp4" -> "m4a"
            "audio/mpeg",
            "audio/mp3" -> "mp3"
            else -> accepted.substringAfter('/')
        }
    return AudioClip(bytes, accepted, "practice-answer.$extension", null)
}

// ---------------------------------------------------------------------------------- Hear it

/** Reads the question aloud with the chosen connection, or the device's own voice. */
@Composable
private fun HearIt(text: String, voice: VoiceSettings, api: VoiceApi) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(text) { mutableStateOf(false) }
    var playing by remember(text) { mutableStateOf(false) }
    var error by remember(text) { mutableStateOf<String?>(null) }
    val tts = remember { mutableStateOf<TextToSpeech?>(null) }
    val player = remember { mutableStateOf<MediaPlayer?>(null) }
    val file = remember { File(context.cacheDir, "question-audio") }
    val failed = stringResource(R.string.ai_voice_speak_failed)
    var request by remember { mutableIntStateOf(0) }

    fun stop() {
        request += 1
        player.value?.release()
        player.value = null
        file.delete()
        tts.value?.stop()
        playing = false
        busy = false
    }
    DisposableEffect(text, voice.speak.providerId, voice.speak.model) { onDispose { stop() } }
    DisposableEffect(Unit) { onDispose { tts.value?.shutdown() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stop() }

    fun speakOnDevice() {
        val speak = { engine: TextToSpeech ->
            engine.language = Locale.getDefault()
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}

                    override fun onDone(id: String?) {
                        playing = false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        playing = false
                    }
                }
            )
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "question")
        }
        playing = true
        tts.value?.let(speak)
            ?: run {
                tts.value =
                    TextToSpeech(context.applicationContext) { status ->
                        if (status == TextToSpeech.SUCCESS) tts.value?.let(speak)
                        else playing = false
                    }
            }
    }

    fun play() {
        if (playing || busy) return stop()
        error = null
        if (voice.speak.providerId == DEVICE) return speakOnDevice()
        val generation = ++request
        busy = true
        scope.launch {
            try {
                val audio = api.speak(voice.speak.providerId, voice.speak.model, text)
                if (generation != request) return@launch
                withContext(Dispatchers.IO) { file.writeBytes(audio.bytes) }
                if (generation != request) return@launch
                player.value =
                    MediaPlayer().apply {
                        setDataSource(file.absolutePath)
                        setOnCompletionListener { stop() }
                        setOnErrorListener { _, _, _ ->
                            stop()
                            true
                        }
                        setOnPreparedListener {
                            it.start()
                            busy = false
                            playing = true
                        }
                        prepareAsync()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != request) return@launch
                stop()
                error =
                    if (e is ApiError && e !is ApiError.Server) aiErrorText(context, e) else failed
            }
        }
    }

    Column {
        TextButton(onClick = ::play) {
            Text(
                stringResource(
                    if (playing || busy) R.string.ai_voice_stop_audio else R.string.ai_practise_hear
                )
            )
        }
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

// --------------------------------------------------------------------------- Voice settings

/** The device's own speech, used when no connection offers a speech model. */
private const val DEVICE = "device"

private data class VoiceChoice(
    val providerId: String,
    val label: String,
    val model: String,
    val models: List<String>,
)

/** Who transcribes answers and who reads questions aloud. Kept on this device (web: browser). */
@Stable
private class VoiceSettings(
    val transcribers: List<JsonObject>,
    val readers: List<JsonObject>,
    val transcribe: VoiceChoice,
    val speak: VoiceChoice,
    val keep: Boolean,
    val update: (Map<String, Any?>) -> Unit,
)

@Composable
private fun rememberVoiceSettings(workspace: AiWorkspace): VoiceSettings {
    val context = LocalContext.current
    // Provider ids belong to an account: keep the choices per server + account (hashed key), as iOS.
    val scope = workspace.repo.owner.storageKey
    val prefs =
        remember(scope) { context.getSharedPreferences("career-voice.$scope", Context.MODE_PRIVATE) }
    var providers by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(workspace.repo) {
        providers =
            runCatching { workspace.repo.providers() }
                .getOrDefault(emptyList())
                .filter {
                    it.flag("managed") || (it.flag("enabled") && it.text("testStatus") == "success")
                }
    }
    val device = stringResource(R.string.ai_voice_device)
    return remember(prefs, providers, version, device) {
        val transcribers = providers.filter {
            VoiceModels.transcription(it.text("provider")).isNotEmpty()
        }
        val readers = providers.filter { VoiceModels.speech(it.text("provider")).isNotEmpty() }
        fun choose(
            list: List<JsonObject>,
            speech: Boolean,
            id: String?,
            model: String?,
        ): VoiceChoice {
            val provider =
                list.firstOrNull { it.text("id") == id }
                    ?: if (id == DEVICE) null else list.firstOrNull()
            provider ?: return VoiceChoice(DEVICE, device, "", emptyList())
            val kind = provider.text("provider")
            val models = if (speech) VoiceModels.speech(kind) else VoiceModels.transcription(kind)
            return VoiceChoice(
                provider.text("id"),
                provider.text("label"),
                models.firstOrNull { it == model } ?: models.firstOrNull().orEmpty(),
                models,
            )
        }
        VoiceSettings(
            transcribers,
            readers,
            choose(
                transcribers,
                false,
                prefs.getString("transcribeWith", null),
                prefs.getString("transcribeModel", null),
            ),
            choose(
                readers,
                true,
                prefs.getString("speakWith", null),
                prefs.getString("speakModel", null),
            ),
            prefs.getBoolean("keep", false),
        ) { patch ->
            prefs.edit {
                patch.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        else -> remove(key)
                    }
                }
            }
            version += 1
        }
    }
}

private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

@Composable
private fun VoicePanel(voice: VoiceSettings, audio: AudioClip?, disabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/*")) { uri
            ->
            val clip = audio
            if (uri == null || clip == null) return@rememberLauncherForActivityResult
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(clip.bytes) }
                }
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { open = !open }) {
            Text(stringResource(R.string.ai_voice_settings))
        }
        if (!open) return@Column
        VoiceSelect(
            stringResource(R.string.ai_voice_transcribe_with),
            voice.transcribe,
            voice.transcribers,
            disabled,
        ) { id, model ->
            voice.update(mapOf("transcribeWith" to id, "transcribeModel" to model))
        }
        VoiceSelect(
            stringResource(R.string.ai_voice_read_with),
            voice.speak,
            voice.readers,
            false,
        ) { id, model ->
            voice.update(mapOf("speakWith" to id, "speakModel" to model))
        }
        if (voice.transcribe.providerId != DEVICE)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(voice.keep, { voice.update(mapOf("keep" to it)) })
                Text(stringResource(R.string.ai_voice_keep), Modifier.weight(1f))
                if (voice.keep && audio != null)
                    TextButton(onClick = { save.launch(audio.filename) }) {
                        Text(stringResource(R.string.ai_voice_save_recording))
                    }
            }
        Muted(stringResource(R.string.ai_voice_settings_note))
    }
}

/** A connection (or the device) for one kind of speech, and its model when it offers several. */
@Composable
private fun VoiceSelect(
    label: String,
    choice: VoiceChoice,
    connections: List<JsonObject>,
    disabled: Boolean,
    onChange: (String, String?) -> Unit,
) {
    var providers by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(false) }
    val device = stringResource(R.string.ai_voice_device)
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                OutlinedButton(onClick = { providers = true }, enabled = !disabled) {
                    Text(choice.label)
                }
                DropdownMenu(providers, { providers = false }) {
                    connections.forEach { provider ->
                        DropdownMenuItem(
                            text = { Text(provider.text("label")) },
                            onClick = {
                                providers = false
                                onChange(provider.text("id"), null)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(device) },
                        onClick = {
                            providers = false
                            onChange(DEVICE, null)
                        },
                    )
                }
            }
            if (choice.models.size > 1)
                Box {
                    OutlinedButton(onClick = { models = true }, enabled = !disabled) {
                        Text(choice.model)
                    }
                    DropdownMenu(models, { models = false }) {
                        choice.models.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model) },
                                onClick = {
                                    models = false
                                    onChange(choice.providerId, model)
                                },
                            )
                        }
                    }
                }
        }
    }
}
