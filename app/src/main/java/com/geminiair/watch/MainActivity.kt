package com.geminiair.watch

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Card
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Switch
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val question: String,
    val answer: String
)

private val sharedHttpClient = OkHttpClient.Builder()
    .followRedirects(true)
    .followSslRedirects(true)
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(35, TimeUnit.SECONDS)
    .writeTimeout(20, TimeUnit.SECONDS)
    .build()

class MainActivity : ComponentActivity() {
    // Wird von der Oberfläche gesetzt: Taste drücken = Vorlesen stoppen oder neue Frage
    var onStemButton: (() -> Unit)? = null

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val isStem = keyCode == KeyEvent.KEYCODE_STEM_1 ||
            keyCode == KeyEvent.KEYCODE_STEM_2 ||
            keyCode == KeyEvent.KEYCODE_STEM_3
        val handler = onStemButton
        if (isStem && handler != null) {
            if (event?.repeatCount == 0) handler()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                GeminiAirScreen()
            }
        }
    }
}

@Composable
fun GeminiAirScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val history = remember { mutableStateListOf<ChatMessage>() }
    var isLoading by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var autoSpeak by remember { mutableStateOf(true) }
    var isSpeaking by remember { mutableStateOf(false) }
    var ttsReady by remember { mutableStateOf(false) }

    val tts = remember {
        var instance: TextToSpeech? = null
        instance = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val langRes = instance?.setLanguage(Locale.GERMAN)
                if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    instance?.setLanguage(Locale.getDefault())
                }
                ttsReady = true
            }
        }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    mainHandler.post { isSpeaking = true }
                }

                override fun onDone(utteranceId: String?) {
                    mainHandler.post { isSpeaking = false }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { isSpeaking = false }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    mainHandler.post { isSpeaking = false }
                }
            })
        }
        instance
    }

    DisposableEffect(Unit) {
        onDispose {
            tts.stop()
            tts.shutdown()
        }
    }

    fun stopSpeaking() {
        tts.stop()
        isSpeaking = false
    }

    fun speakText(text: String) {
        if (!ttsReady || text.isBlank()) return
        val cleanText = cleanForSpeech(text)
        if (cleanText.isBlank()) return
        tts.setSpeechRate(1.05f)
        tts.setPitch(0.98f)
        tts.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, "gemini_${System.currentTimeMillis()}")
    }

    fun vibrateDone() {
        try {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator?.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spokenText = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()

            if (!spokenText.isNullOrEmpty()) {
                if (BuildConfig.APPS_SCRIPT_URL.isBlank()) {
                    statusBanner = "Fehlt: APPS_SCRIPT_URL in GitHub Secrets."
                    return@rememberLauncherForActivityResult
                }

                stopSpeaking()
                isLoading = true
                statusBanner = "Frage: \"$spokenText\""

                val contextTurns = history.take(4).reversed().toList()

                scope.launch {
                    val reply = sendToAppsScript(
                        endpoint = BuildConfig.APPS_SCRIPT_URL,
                        token = BuildConfig.APP_SECRET_TOKEN,
                        prompt = spokenText,
                        recentHistory = contextTurns
                    )

                    history.add(0, ChatMessage(question = spokenText, answer = reply))
                    if (history.size > 10) {
                        history.removeAt(history.lastIndex)
                    }

                    isLoading = false
                    statusBanner = null
                    vibrateDone()
                    listState.animateScrollToItem(0)

                    if (autoSpeak) {
                        speakText(reply)
                    }
                }
            }
        }
    }

    fun startVoiceInput() {
        stopSpeaking()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Gemini Air hört zu...")
        }
        try {
            speechLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            statusBanner = "Kein Sprachdienst auf der Uhr aktiv."
        } catch (e: Exception) {
            statusBanner = "Mikrofon-Fehler: ${e.localizedMessage ?: "Unbekannt"}"
        }
    }

    val activity = context as? MainActivity
    SideEffect {
        activity?.onStemButton = {
            if (isSpeaking) {
                stopSpeaking()
            } else if (!isLoading) {
                startVoiceInput()
            }
        }
    }
    DisposableEffect(activity) {
        onDispose { activity?.onStemButton = null }
    }

    // Bildschirm anlassen, solange die App denkt oder vorliest
    val keepScreenOn = isLoading || isSpeaking
    DisposableEffect(keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Beim Start direkt zuhören
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(400)
        if (BuildConfig.APPS_SCRIPT_URL.isNotBlank()) {
            startVoiceInput()
        }
    }

    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            rotaryScrollableBehavior = RotaryScrollableDefaults.behavior(listState),
            contentPadding = PaddingValues(
                top = 28.dp,
                bottom = 36.dp,
                start = 14.dp,
                end = 14.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            autoCentering = AutoCenteringParams(itemIndex = 0)
        ) {
            item {
                Text(
                    text = "Gemini Air",
                    style = MaterialTheme.typography.title3,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }

            if (isSpeaking) {
                item {
                    Chip(
                        onClick = { stopSpeaking() },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ChipDefaults.chipColors(
                            backgroundColor = Color(0xFFB3261E),
                            contentColor = Color.White
                        ),
                        label = {
                            Text(
                                text = "■ Vorlesen stoppen",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            item {
                Chip(
                    onClick = { if (!isLoading) startVoiceInput() },
                    enabled = !isLoading,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ChipDefaults.primaryChipColors(),
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    indicatorColor = MaterialTheme.colors.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Denke nach...")
                            } else {
                                Text(
                                    text = "🎙  Frage sprechen",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                )
            }

            if (!statusBanner.isNullOrBlank()) {
                item {
                    Text(
                        text = statusBanner ?: "",
                        style = MaterialTheme.typography.caption1,
                        textAlign = TextAlign.Center,
                        color = Color(0xFFA8C7FA)
                    )
                }
            }

            if (history.isEmpty() && !isLoading) {
                item {
                    Text(
                        text = "Tippe auf den Button oder drücke die Taste.\nAntworten werden automatisch in Google Docs gespeichert.",
                        style = MaterialTheme.typography.caption2,
                        textAlign = TextAlign.Center,
                        color = Color.LightGray
                    )
                }
            } else {
                items(history, key = { it.id }) { entry ->
                    Card(
                        onClick = {
                            if (isSpeaking) stopSpeaking() else speakText(entry.answer)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Du: ${entry.question}",
                            style = MaterialTheme.typography.caption2,
                            color = Color(0xFFA8C7FA),
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = entry.answer,
                            style = MaterialTheme.typography.body2
                        )
                    }
                }
            }

            item {
                ToggleChip(
                    checked = autoSpeak,
                    onCheckedChange = { enabled ->
                        autoSpeak = enabled
                        if (!enabled) stopSpeaking()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            text = "Vorlesen",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    toggleControl = {
                        Switch(
                            checked = autoSpeak,
                            modifier = Modifier.semantics {
                                contentDescription = if (autoSpeak) "An" else "Aus"
                            }
                        )
                    }
                )
            }

            if (history.isNotEmpty()) {
                item {
                    CompactChip(
                        onClick = {
                            stopSpeaking()
                            history.clear()
                            statusBanner = "Neuer Chat gestartet."
                        },
                        label = { Text("Neuer Chat") }
                    )
                }
            }
        }
    }
}

suspend fun sendToAppsScript(
    endpoint: String,
    token: String,
    prompt: String,
    recentHistory: List<ChatMessage>
): String = withContext(Dispatchers.IO) {
    try {
        val historyArray = JSONArray()
        recentHistory.forEach { msg ->
            historyArray.put(JSONObject().put("role", "user").put("text", msg.question))
            historyArray.put(JSONObject().put("role", "model").put("text", msg.answer))
        }

        val payload = JSONObject()
            .put("token", token)
            .put("prompt", prompt)
            .put("history", historyArray)
            .toString()

        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        sharedHttpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@withContext "Verbindungsfehler (HTTP ${response.code})."
            }
            if (!rawBody.trimStart().startsWith("{")) {
                return@withContext "Unerwartete Antwort vom Apps Script (prüfe Deployment-Zugriff: Jeder)."
            }
            JSONObject(rawBody).optString("reply", "Keine Antwort erhalten.")
        }
    } catch (e: Exception) {
        "Netzwerkfehler: ${e.localizedMessage ?: "Keine Verbindung"}"
    }
}

/** Bereitet Antworttext fürs Vorlesen auf: ohne Markdown, Links, Emojis und Klammerzusätze. */
fun cleanForSpeech(raw: String): String {
    var t = raw
    t = Regex("https?://\\S+").replace(t, "")
    t = Regex("\\([^)]*\\)").replace(t, "")
    t = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]").replace(t, "")
    t = Regex("(?m)^\\s*[-•]\\s+").replace(t, "")
    t = Regex("[*#_`~>|]").replace(t, "")
    t = Regex("\\s+").replace(t, " ")
    return t.trim()
}
