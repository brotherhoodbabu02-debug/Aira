package com.teluguvoice.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.telephony.SmsManager
import android.util.Base64
import android.util.Log
import java.util.Calendar
import java.util.TimeZone
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class ContactMatch(val name: String, val phone: String)

data class VoiceOption(val id: String, val label: String, val tag: String)

data class ChatTurn(val isUser: Boolean, val text: String)

enum class OrbState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

sealed class PendingAction {
    data class MakeCall(val contact: ContactMatch) : PendingAction()
    data class SendWhatsApp(val contact: ContactMatch, val message: String) : PendingAction()
    data class SendSms(val contact: ContactMatch, val message: String) : PendingAction()
    data class SetAlarm(val hour: Int, val minute: Int) : PendingAction()
    object CallEmergency112 : PendingAction()
    object CallCyberCrime1930 : PendingAction()
    object TriggerFamilySos : PendingAction()
    object DisableKidsMode : PendingAction()
}

private val AiraLightColors = lightColorScheme(
    primary = Color(0xFF7AA7C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3EDF4),
    onPrimaryContainer = Color(0xFF242C35),
    secondary = Color(0xFF9AC2DE),
    secondaryContainer = Color(0xFFEAF2F8),
    onSecondaryContainer = Color(0xFF242C35),
    background = Color(0xFFF4F6F8),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9EFF4),
    onBackground = Color(0xFF242C35),
    onSurface = Color(0xFF242C35),
    onSurfaceVariant = Color(0xFF64748B),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
)

private val AIRA_VOICE_OPTIONS = listOf(
    VoiceOption("Despina", "Despina (Female - Default)", "Warm & Caring Friend"),
    VoiceOption("Aoede", "Aoede (Female)", "Sweet & Breezy"),
    VoiceOption("Leda", "Leda (Female)", "Soft & Gentle"),
    VoiceOption("Puck", "Puck (Male)", "Cheerful & Friendly"),
    VoiceOption("Charon", "Charon (Male)", "Calm & Smooth")
)

private fun buildLiveToolsJson(): JSONArray {
    fun strProp(desc: String) = JSONObject().put("type", "STRING").put("description", desc)
    fun intProp(desc: String) = JSONObject().put("type", "INTEGER").put("description", desc)
    fun boolProp(desc: String) = JSONObject().put("type", "BOOLEAN").put("description", desc)

    return JSONArray().apply {
        put(JSONObject()
            .put("name", "call_contact")
            .put("description", "Request a phone call to a contact name. App resolves number locally and asks user confirmation.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject().put("contact_name", strProp("Person name to call")))
                .put("required", JSONArray().put("contact_name"))
            )
        )
        put(JSONObject()
            .put("name", "set_alarm")
            .put("description", "Request setting an alarm for a specific hour (0-23) and minute (0-59).")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject()
                    .put("hour", intProp("Hour in 24h format 0-23"))
                    .put("minute", intProp("Minute 0-59"))
                )
                .put("required", JSONArray().put("hour").put("minute"))
            )
        )
        put(JSONObject()
            .put("name", "toggle_torch")
            .put("description", "Turn the phone flashlight/torch on or off.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject().put("turn_on", boolProp("true to turn on, false to turn off")))
                .put("required", JSONArray().put("turn_on"))
            )
        )
        put(JSONObject()
            .put("name", "open_app")
            .put("description", "Open an installed app by name like WhatsApp, YouTube, Maps, Camera, Settings.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject().put("app_name", strProp("Name of app to open")))
                .put("required", JSONArray().put("app_name"))
            )
        )
        put(JSONObject()
            .put("name", "play_music")
            .put("description", "Play a song or music on YouTube.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject().put("song_query", strProp("Song or artist name")))
                .put("required", JSONArray().put("song_query"))
            )
        )
        put(JSONObject()
            .put("name", "send_whatsapp")
            .put("description", "Prepare a WhatsApp message to a contact name. App resolves number locally and asks user confirmation.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject()
                    .put("contact_name", strProp("Recipient name"))
                    .put("message", strProp("Message text"))
                )
                .put("required", JSONArray().put("contact_name").put("message"))
            )
        )
        put(JSONObject()
            .put("name", "open_whatsapp_chat")
            .put("description", "Open a specific contact's WhatsApp chat directly using local phone contacts.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject()
                    .put("contact_name", strProp("Contact name"))
                )
                .put("required", JSONArray().put("contact_name"))
            )
        )
        put(JSONObject()
            .put("name", "screen_action")
            .put("description", "Full on-device Android screen agent (0 extra cost): read_screen (returns numbered UI map of EVERY clickable BTN/INPUT/ROW/TOGGLE plus visible text on ANY app, even newly installed apps); tap_element (target='<id>' from read_screen); find_and_tap (auto-scrolls up to 5 times to find and tap target text on long pages/menus/settings); wait (waits 1.2s when an app/page is still loading and returns fresh screen_map); tap_item (target='1'/'2'/'3' for 1st/2nd/3rd list row or grid card); tap (button/search bar label); type (exact Telugu Unicode or English); type_and_enter (1-step turbo combo: taps search bar, types query, and submits Enter in one call); press_enter (submit search/enter after typing); backspace (delete 1 or target='<count>' chars on keyboard/text box); delete_word (remove last word); clear_text (delete all text in active input box); append_text (add text without erasing existing text); newline; select_all; copy_text; paste_text; hide_keyboard; screenshot; notifications; quick_settings; lock_screen; split_screen; power_dialog; long_press (target label/ID); double_tap (like post or zoom); zoom_in; zoom_out; scroll_top; scroll_bottom; open_settings (target='wifi'/'bluetooth'/'brightness'/'sound'/'battery'/'hotspot'/'airplane'/'location'); ringer_silent; ringer_vibrate; ringer_normal; take_photo (camera shutter); switch_camera (selfie/front or rear camera); open_last_photo (view latest photo taken in camera); media_pause; media_play; media_next; media_prev; volume_up; volume_down; volume_mute (instant control for Spotify, YouTube Music, YouTube, etc.); scroll_down/up/left/right; show_numbers; hide_numbers; tap_number; back; home; recents; hide_pill. Banking/UPI/payment screens are blocked.")
            .put("parameters", JSONObject()
                .put("type", "OBJECT")
                .put("properties", JSONObject()
                    .put("action", strProp("Screen action name"))
                    .put("target", strProp("Optional target label, element ID, item index, or text to type"))
                )
                .put("required", JSONArray().put("action"))
            )
        )
    }
}

class MainActivity : ComponentActivity() {
    private val triggerSeqState = mutableIntStateOf(0)

    private fun isVoiceTriggerIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val act = intent.action.orEmpty()
        return intent.getBooleanExtra("from_wake_word", false) ||
            act == "com.teluguvoice.app.ACTION_TRIGGER_VOICE" ||
            act == Intent.ACTION_ASSIST
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isVoiceTriggerIntent(intent)) {
            triggerSeqState.intValue = 1
        }
        setContent {
            MaterialTheme(colorScheme = AiraLightColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFFF4F6F8)
                ) {
                    AiraScreen(triggerVoiceSeq = triggerSeqState.intValue)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isVoiceTriggerIntent(intent)) {
            triggerSeqState.intValue = triggerSeqState.intValue + 1
        }
    }
}

@Composable
fun AiraScreen(triggerVoiceSeq: Int = 0) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember { context.getSharedPreferences("aira_prefs", Context.MODE_PRIVATE) }

    var selectedVoiceName by remember {
        mutableStateOf(UsageQuotaManager.getSelectedVoice(context))
    }
    var safeModeEnabled by remember {
        mutableStateOf(prefs.getBoolean("kids_safe_mode", false))
    }
    var onlineAiConsentGiven by remember {
        mutableStateOf(prefs.getBoolean("online_ai_consent", false))
    }
    var alwaysListeningEnabled by remember {
        mutableStateOf(prefs.getBoolean("always_listening_wake", false))
    }
    var mediaButtonEnabled by remember {
        mutableStateOf(prefs.getBoolean("media_button_trigger_enabled", false))
    }
    var floatingMicModeEnabled by remember {
        mutableStateOf(prefs.getBoolean("floating_mic_mode", false))
    }
    var autoStartLiveOnOpen by remember {
        mutableStateOf(prefs.getBoolean("auto_start_live_on_open", false))
    }
    var userGeminiApiKeyInput by remember {
        val savedKey = AiraByokPrefs.getUserApiKey(context)
        AiChatHelper.directApiKey = savedKey
        mutableStateOf(savedKey)
    }
    var byokStatusNote by remember {
        mutableStateOf(
            if (AiraByokPrefs.hasUserApiKey(context)) "Direct Mode ON (No Cloudflare)"
            else "Default Worker Mode"
        )
    }
    var didAutoStartLive by remember { mutableStateOf(false) }

    var statusText by remember { mutableStateOf("మాట్లాడటానికి గోళం నొక్కండి") }
    var offlineModeEnabled by remember { mutableStateOf(prefs.getBoolean("offline_speech_mode", false)) }
    var lastPartialText by remember { mutableStateOf("") }
    var lastPartialTimeMs by remember { mutableLongStateOf(0L) }
    var lastActionLatencyMs by remember { mutableLongStateOf(-1L) }
    var earlyExecutedThisTurn by remember { mutableStateOf(false) }
    var earlyExecRunnable by remember { mutableStateOf<Runnable?>(null) }
    var isListening by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var isThinkingAi by remember { mutableStateOf(false) }
    var liveVoiceActive by remember { mutableStateOf(false) }
    var handsFreeActive by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var micServiceStarted by remember { mutableStateOf(false) }
    var lastSpeechTimeMs by remember { mutableLongStateOf(0L) }
    var emptyListenRetries by remember { mutableIntStateOf(0) }
    var voiceRmsLevel by remember { mutableFloatStateOf(0f) }
    var currentMood by remember { mutableStateOf(UserMood.CALM) }

    var speechEndTimeMs by remember { mutableLongStateOf(0L) }
    var sttDoneTimeMs by remember { mutableLongStateOf(0L) }
    var firstAudioLogged by remember { mutableStateOf(false) }

    var realVoiceEnabled by remember { mutableStateOf(true) }
    var subtitlesEnabled by remember { mutableStateOf(true) }

    var titleTapCount by remember { mutableIntStateOf(0) }
    var showVoiceTestScreen by remember { mutableStateOf(false) }
    var showVoiceSettingsDialog by remember { mutableStateOf(false) }
    var voicePreviewStatus by remember { mutableStateOf("") }
    var voiceTestStatus by remember { mutableStateOf("ఏదైనా ఒక వాయిస్ నొక్కి వినండి") }
    var voiceTestLoading by remember { mutableStateOf(false) }

    var showMenuDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var setupRefreshTick by remember { mutableStateOf(0) }
    var showStartupSetupDialog by remember { mutableStateOf(false) }
    var showQuickActionsDialog by remember { mutableStateOf(false) }
    var showOnlineAiConsent by remember { mutableStateOf(false) }
    var pendingAiQuestion by remember { mutableStateOf("") }
    var pendingStartLiveAfterConsent by remember { mutableStateOf(false) }
    var showMicConsent by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showSosSetupDialog by remember { mutableStateOf(false) }

    var textInput by remember { mutableStateOf("") }
    var showTypeBar by remember { mutableStateOf(false) }
    var turboCommandMode by remember {
        mutableStateOf(false)
    }
    var turboMissionRunning by remember { mutableStateOf(false) }
    var feedbackInput by remember { mutableStateOf("") }
    var sosNumbersInput by remember {
        mutableStateOf(AiraSafety.getSosNumbers(context).joinToString(", "))
    }

    val chatMessages = remember { mutableStateListOf<ChatTurn>() }
    val localConvContext = remember { LocalConversationContext() }
    val commandQueue = remember { mutableStateListOf<ParsedCommand>() }
    var shortConvSummary by remember { mutableStateOf("") }

    var activeAlert by remember { mutableStateOf<AiraAlert?>(null) }
    var showCrisisCard by remember { mutableStateOf(false) }
    var showLonelyCard by remember { mutableStateOf(false) }
    var aiChatCount by remember { mutableIntStateOf(0) }
    val sessionStartMs = remember { System.currentTimeMillis() }
    val lastReplyOpenings = remember { mutableStateListOf<String>() }
    var showMemoryScreenDialog by remember { mutableStateOf(false) }
    var showMemoryConsentDialog by remember { mutableStateOf(false) }
    var showForgetAllConfirm by remember { mutableStateOf(false) }
    var memoryConsentGranted by remember { mutableStateOf(UserMemoryManager.hasConsent(context)) }
    var savedMemories by remember { mutableStateOf(UserMemoryManager.getAllMemories(context)) }

    fun recordReplyOpening(reply: String) {
        val opening = reply.trim().split(Regex("\\s+")).take(4).joinToString(" ").trim()
        if (opening.isEmpty()) return
        lastReplyOpenings.removeAll { it.equals(opening, ignoreCase = true) }
        lastReplyOpenings.add(opening)
        while (lastReplyOpenings.size > 5) {
            lastReplyOpenings.removeAt(0)
        }
    }

    fun getIstTimeOfDay(): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"))
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return when {
            h in 5..11 -> "morning ($h:00 IST)"
            h in 12..16 -> "afternoon ($h:00 IST)"
            h in 17..20 -> "evening ($h:00 IST)"
            else -> "late night ($h:00 IST)"
        }
    }

    fun getConversationMinutes(): Int {
        return ((System.currentTimeMillis() - sessionStartMs) / 60_000L).toInt().coerceAtLeast(0)
    }

    fun isFactualOrCommandQuestion(q: String): Boolean {
        val lower = q.lowercase(Locale.ROOT)
        val hints = listOf(
            "weather", "వాతావరణం", "news", "వార్తలు", "time", "సమయం", "date", "తేదీ",
            "call", "కాల్", "alarm", "అలారం", "torch", "టార్చ్", "whatsapp", "వాట్సాప్",
            "tablet", "medicine", "doctor", "loan", "bank", "otp", "112", "1930", "sos",
            "ఎవరు", "ఎక్కడ", "ఎంత", "ఎప్పుడు", "what is", "who is", "how many"
        )
        return hints.any { lower.contains(it) }
    }

    var pendingAction by remember { mutableStateOf<PendingAction?>(null) }
    var pendingPrompt by remember { mutableStateOf("") }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var isCountingDown by remember { mutableStateOf(false) }
    var disambiguationContacts by remember { mutableStateOf<List<ContactMatch>>(emptyList()) }
    var disambiguationCommand by remember { mutableStateOf<ParsedCommand?>(null) }
    var disambiguationLiveType by remember { mutableStateOf<AllowedCommand?>(null) }
    var disambiguationLiveMsg by remember { mutableStateOf("") }
    var activeWhatsAppContact by remember { mutableStateOf<ContactMatch?>(null) }
    var waitingForWhatsAppContact by remember { mutableStateOf(false) }
    var waitingForWhatsAppMessage by remember { mutableStateOf(false) }
    var waFlowUpdatedAtMs by remember { mutableLongStateOf(0L) }
    var lastLiveToolKey by remember { mutableStateOf("") }
    var lastLiveToolTimeMs by remember { mutableLongStateOf(0L) }

    var ttsReady by remember { mutableStateOf(false) }
    var teluguVoices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var activeAudioTrack by remember { mutableStateOf<AudioTrack?>(null) }
    var audioDoneJob by remember { mutableStateOf<Job?>(null) }
    var ttsFetchJob by remember { mutableStateOf<Job?>(null) }

    val liveManager = remember { GeminiLiveManager(context) }
    val silentVadEngine = remember { SilentVoiceVadEngine(context) }
    val silentFastSpeech = remember { SilentFastSpeechListener(context) }
    val speechRecognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }
    var startListeningRef by remember { mutableStateOf<(() -> Unit)?>(null) }
    var processNextQueueRef by remember { mutableStateOf<(() -> Unit)?>(null) }
    var startLiveCallRef by remember { mutableStateOf<(() -> Unit)?>(null) }
    var activeLiveQuestion by remember { mutableStateOf("") }
    var activeLiveMood by remember { mutableStateOf(UserMood.CALM) }

    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale("te", "IN")
                val voices = engine?.voices?.filter {
                    it.locale.language == "te"
                }?.sortedByDescending { it.quality } ?: emptyList()
                teluguVoices = voices
                if (voices.isNotEmpty()) {
                    engine?.voice = voices.first()
                }
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId == "aira_stream_first" && !firstAudioLogged && speechEndTimeMs > 0L) {
                                firstAudioLogged = true
                                val firstAudioMs = System.currentTimeMillis() - speechEndTimeMs
                                Log.d("AiraLatency", "First audio started: ${firstAudioMs}ms after speech end")
                            }
                            if (utteranceId != "aira_filler") {
                                isSpeaking = true
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId == "aira_filler") return@post
                            if (utteranceId == "aira_stream_chunk") return@post
                            isSpeaking = false
                            lastSpeechTimeMs = System.currentTimeMillis()
                            if (silentFastSpeech.isRunning() || silentVadEngine.isRunning()) {
                                mainHandler.postDelayed({
                                    if (!isSpeaking && !turboMissionRunning && handsFreeActive && !isMuted) {
                                        if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
                                        if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
                                        statusText = "Listening..."
                                        isListening = true
                                    }
                                }, 120L)
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post { isSpeaking = false }
                    }
                })
                ttsReady = true
            }
        }
        engine
    }

    LaunchedEffect(Unit) {
        LocalVoiceCache.warmOneMissingPhraseInBackground(context, selectedVoiceName)
        if (alwaysListeningEnabled && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            try { WakeWordService.start(context) } catch (_: Exception) { }
        }
        if (mediaButtonEnabled) {
            AiraMediaButtonManager.start(context) {
                mainHandler.post { startLiveCallRef?.invoke() }
            }
        }
    }

    LaunchedEffect(triggerVoiceSeq) {
        if (triggerVoiceSeq > 0) {
            delay(350L)
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                showMicConsent = true
            } else if (realVoiceEnabled && onlineAiConsentGiven && isNetworkAvailable(context)) {
                startLiveCallRef?.invoke()
            } else {
                handsFreeActive = true
                isMuted = false
                lastSpeechTimeMs = System.currentTimeMillis()
                startListeningRef?.invoke()
            }
        }
    }

    fun stopAllAudio() {
        ttsFetchJob?.cancel()
        ttsFetchJob = null
        audioDoneJob?.cancel()
        audioDoneJob = null
        isSpeaking = false
        liveManager.stopPlayback()
        if (ttsReady) {
            try { tts.stop() } catch (_: Exception) { }
        }
        try {
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        } catch (_: Exception) { }
        activeAudioTrack = null
    }

    fun applyMoodTts(mood: UserMood) {
        if (!ttsReady) return
        when (mood) {
            UserMood.SAD, UserMood.LONELY -> {
                tts.setSpeechRate(0.85f)
                tts.setPitch(1.04f)
            }
            UserMood.HAPPY -> {
                tts.setSpeechRate(0.98f)
                tts.setPitch(1.14f)
            }
            UserMood.CALM -> {
                tts.setSpeechRate(0.93f)
                tts.setPitch(1.10f)
            }
        }
    }

    fun playPcmBytes(pcmBytes: ByteArray) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(24000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcmBytes.size.coerceAtLeast(4096))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(pcmBytes, 0, pcmBytes.size)
        track.play()
        activeAudioTrack = track
        isSpeaking = true
        if (!AiraLatencyTracker.firstTtsLogged && AiraLatencyTracker.speechEndMs > 0L) {
            AiraLatencyTracker.firstTtsLogged = true
            val ttsMs = AiraLatencyTracker.mark("7_first_tts_audio", "pcm=${pcmBytes.size}B")
            if (!AiraLatencyTracker.firstActionLogged) lastActionLatencyMs = ttsMs
        }

        val durationMs = (pcmBytes.size.toLong() * 1000L) / 48000L
        audioDoneJob = scope.launch {
            delay(durationMs + 380L)
            isSpeaking = false
            lastSpeechTimeMs = System.currentTimeMillis()
            if (silentFastSpeech.isRunning() || silentVadEngine.isRunning()) {
                if (handsFreeActive && !isMuted && !isCountingDown) {
                    statusText = "Listening..."
                    isListening = true
                    if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
                    if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
                }
            } else if (handsFreeActive && !liveVoiceActive && !isMuted && !isCountingDown && !isListening) {
                startListeningRef?.invoke()
            }
        }
    }

    fun speak(
        text: String,
        addToChat: Boolean = false,
        mood: UserMood = UserMood.CALM,
        realAudioBase64: String = "",
        allowCloudTts: Boolean = true
    ) {
        stopAllAudio()
        statusText = text
        if (addToChat) {
            chatMessages.add(ChatTurn(isUser = false, text = text))
            if (chatMessages.size > 12) chatMessages.removeAt(0)
        }

        if (realAudioBase64.isEmpty()) {
            val cachedBytes = LocalVoiceCache.getCachedPcmBytes(context, text)
            if (cachedBytes != null) {
                try {
                    playPcmBytes(cachedBytes)
                    return
                } catch (_: Exception) { }
            }
        }

        if (realAudioBase64.isNotEmpty()) {
            try {
                val pcmBytes = Base64.decode(realAudioBase64, Base64.DEFAULT)
                if (pcmBytes.size > 100) {
                    LocalVoiceCache.savePcmBytes(context, text, pcmBytes)
                    playPcmBytes(pcmBytes)
                    return
                }
            } catch (_: Exception) { }
        }

        val canTryDespinaTts = allowCloudTts &&
            realVoiceEnabled &&
            !liveVoiceActive &&
            text.length <= 300 &&
            isNetworkAvailable(context) &&
            !UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = false)

        if (canTryDespinaTts) {
            isSpeaking = true
            ttsFetchJob = scope.launch {
                UsageQuotaManager.recordTtsRequest(context)
                var streamedOk = false
                var hitRateLimit = false
                var totalPcmWritten = 0L
                var playStartMs = 0L
                var streamTrack: AudioTrack? = null

                withContext(Dispatchers.IO) {
                    AiChatHelper.streamVoicePcm(
                        text = text,
                        voiceName = selectedVoiceName,
                        onChunk = { chunk ->
                            try {
                                if (streamTrack == null) {
                                    val minStreamBuf = AudioTrack.getMinBufferSize(
                                        24000,
                                        AudioFormat.CHANNEL_OUT_MONO,
                                        AudioFormat.ENCODING_PCM_16BIT
                                    ).coerceAtLeast(4096)
                                    val tr = AudioTrack.Builder()
                                        .setAudioAttributes(
                                            AudioAttributes.Builder()
                                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                                .build()
                                        )
                                        .setAudioFormat(
                                            AudioFormat.Builder()
                                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                                .setSampleRate(24000)
                                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                                .build()
                                        )
                                        .setBufferSizeInBytes(minStreamBuf * 2)
                                        .setTransferMode(AudioTrack.MODE_STREAM)
                                        .build()
                                    tr.play()
                                    streamTrack = tr
                                    activeAudioTrack = tr
                                    playStartMs = System.currentTimeMillis()
                                    if (!AiraLatencyTracker.firstTtsLogged && AiraLatencyTracker.speechEndMs > 0L) {
                                        AiraLatencyTracker.firstTtsLogged = true
                                        val ttsMs = AiraLatencyTracker.mark("7_first_tts_audio", "stream_chunk=${chunk.size}B")
                                        if (!AiraLatencyTracker.firstActionLogged) {
                                            mainHandler.post { lastActionLatencyMs = ttsMs }
                                        }
                                    }
                                }
                                streamTrack?.write(chunk, 0, chunk.size)
                                totalPcmWritten += chunk.size.toLong()
                                streamedOk = true
                            } catch (_: Throwable) { }
                        },
                        onDone = { fullPcm, isRl, _ ->
                            hitRateLimit = isRl
                            if (fullPcm != null && fullPcm.size > 100) {
                                LocalVoiceCache.savePcmBytes(context, text, fullPcm)
                            }
                        }
                    )
                }

                if (streamedOk && totalPcmWritten > 0L) {
                    val totalAudioMs = (totalPcmWritten * 1000L) / 48000L
                    val elapsedMs = if (playStartMs > 0L) (System.currentTimeMillis() - playStartMs) else 0L
                    val remainMs = (totalAudioMs - elapsedMs).coerceAtLeast(0L)
                    delay(remainMs + 380L)
                    try {
                        streamTrack?.stop()
                        streamTrack?.release()
                    } catch (_: Throwable) { }
                    if (activeAudioTrack == streamTrack) activeAudioTrack = null
                    isSpeaking = false
                    lastSpeechTimeMs = System.currentTimeMillis()
                    if (silentFastSpeech.isRunning() || silentVadEngine.isRunning()) {
                        if (handsFreeActive && !isMuted && !isCountingDown) {
                            statusText = "Listening..."
                            isListening = true
                            if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
                            if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
                        }
                    } else if (handsFreeActive && !liveVoiceActive && !isMuted && !isCountingDown && !isListening) {
                        startListeningRef?.invoke()
                    }
                    return@launch
                }

                if (!hitRateLimit) {
                    val retryRes = withContext(Dispatchers.IO) {
                        AiChatHelper.previewVoice(text, selectedVoiceName, mood.name)
                    }
                    if (retryRes is AiResult.Success && retryRes.audioBase64.isNotEmpty()) {
                        try {
                            val pcmBytes = Base64.decode(retryRes.audioBase64, Base64.DEFAULT)
                            if (pcmBytes.size > 100) {
                                LocalVoiceCache.savePcmBytes(context, text, pcmBytes)
                                playPcmBytes(pcmBytes)
                                return@launch
                            }
                        } catch (_: Exception) { }
                    } else if (retryRes is AiResult.Error && retryRes.isRateLimit) {
                        hitRateLimit = true
                    }
                }
                if (hitRateLimit) {
                    UsageQuotaManager.report429RateLimit()
                }
                isSpeaking = false
                if (ttsReady) {
                    applyMoodTts(mood)
                    tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
                } else if (handsFreeActive && !isMuted && silentVadEngine.isRunning()) {
                    lastSpeechTimeMs = System.currentTimeMillis()
                    statusText = "Listening..."
                    isListening = true
                    silentVadEngine.setPaused(false)
                }
            }
            return
        }

        if (ttsReady) {
            applyMoodTts(mood)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
        } else if (handsFreeActive && !isMuted && silentVadEngine.isRunning()) {
            lastSpeechTimeMs = System.currentTimeMillis()
            statusText = "Listening..."
            isListening = true
            silentVadEngine.setPaused(false)
        }
    }

    fun updateCompactSummary(userQ: String, aiReply: String) {
        val shortQ = userQ.take(55)
        val shortA = aiReply.take(75)
        shortConvSummary = "పాత మాట: $shortQ -$shortA"
    }

    fun buildCompactQuestion(userQ: String): String {
        return if (shortConvSummary.isEmpty()) {
            userQ
        } else {
            "[$shortConvSummary] Current question:$userQ"
        }
    }

    fun runStreamingFallbackQuery(safeUserQuestion: String, detectedMood: UserMood) {
        UsageQuotaManager.recordChatRequest(context)
        val quotaNotice = UsageQuotaManager.consumeFallbackNoticeIfNeeded(context, isLiveApiActive = false)
        if (quotaNotice != null) {
            AiraSafety.logActivity("ఫ్రీ కోటా దగ్గరలో ఉంది - Android TTS కి మారాను")
        }

        isThinkingAi = true
        firstAudioLogged = false
        statusText = "ఆలోచిస్తున్నాను..."

        var firstSentenceSpoken = false
        var slowNotified = false
        val slowFallbackJob = scope.launch {
            delay(3000L)
            if (isThinkingAi && !firstSentenceSpoken) {
                slowNotified = true
                statusText = "నెట్‌వర్క్ కొంచెం స్లోగా ఉంది, ఒక్క క్షణం..."
            }
        }

        if (UserMemoryManager.extractAndSaveFromUserText(context, safeUserQuestion)) {
            savedMemories = UserMemoryManager.getAllMemories(context)
            if (!UserMemoryManager.wasConsentAsked(context)) {
                showMemoryConsentDialog = true
            }
        }
        val compactPayload = buildCompactQuestion(safeUserQuestion)
        val memCtx = UserMemoryManager.buildShortAiContext(context)
        scope.launch {
            AiChatHelper.directApiKey = AiraByokPrefs.getUserApiKey(context)
            AiChatHelper.askGeminiStream(
                question = compactPayload,
                mood = detectedMood.name,
                voiceName = selectedVoiceName,
                avoidOpenings = lastReplyOpenings.toList(),
                isFactualOrCommand = isFactualOrCommandQuestion(safeUserQuestion),
                timeOfDay = getIstTimeOfDay(),
                conversationMinutes = getConversationMinutes(),
                turnCount = aiChatCount,
                memoryContext = memCtx,
                onFirstToken = { firstTokMs ->
                    slowFallbackJob.cancel()
                    val sttMs = if (speechEndTimeMs > 0L) (sttDoneTimeMs - speechEndTimeMs).coerceAtLeast(0L) else 0L
                    Log.d("AiraLatency", "STT: ${sttMs}ms - AI 1st Token:${firstTokMs}ms")
                },
                onSentence = { sentence ->
                    isThinkingAi = false
                    val preferDespinaCloudTts = realVoiceEnabled &&
                        isNetworkAvailable(context) &&
                        !UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = false)
                    if (!preferDespinaCloudTts && ttsReady) {
                        applyMoodTts(detectedMood)
                        if (!firstSentenceSpoken) {
                            firstSentenceSpoken = true
                            isSpeaking = true
                            statusText = sentence
                            if (quotaNotice != null) {
                                tts.speak(quotaNotice, TextToSpeech.QUEUE_FLUSH, null, "aira_stream_chunk")
                                tts.speak(sentence, TextToSpeech.QUEUE_ADD, null, "aira_stream_first")
                            } else {
                                tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "aira_stream_first")
                            }
                        } else {
                            tts.speak(sentence, TextToSpeech.QUEUE_ADD, null, "aira_stream_chunk")
                        }
                    }
                },
                onComplete = { fullReply, firstTokMs ->
                    slowFallbackJob.cancel()
                    isThinkingAi = false
                    aiChatCount++

                    val sttMs = if (speechEndTimeMs > 0L) (sttDoneTimeMs - speechEndTimeMs).coerceAtLeast(0L) else 0L
                    val totalToFirstAudio = if (speechEndTimeMs > 0L) System.currentTimeMillis() - speechEndTimeMs else firstTokMs
                    AiraSafety.logActivity("⚡ STT:${sttMs}ms - Token:${firstTokMs}ms - Reply:${totalToFirstAudio}ms")

                    val trimmedReply = fullReply.trimStart()
                    if (trimmedReply.startsWith("{") || trimmedReply.startsWith("```")) {
                        when (val parsed = VoiceRouter.parseAndValidateAiResponse(
                            rawAiText = fullReply,
                            fromDirectUserVoice = true,
                            context = localConvContext
                        )) {
                            is AiParsedResult.ActionCommands -> {
                                commandQueue.clear()
                                commandQueue.addAll(parsed.commands)
                                processNextQueueRef?.invoke()
                            }
                            is AiParsedResult.ChatReply -> {
                                recordReplyOpening(parsed.replyText)
                                localConvContext.addTurn(safeUserQuestion, parsed.replyText)
                                updateCompactSummary(safeUserQuestion, parsed.replyText)
                                speak(parsed.replyText, addToChat = true, mood = detectedMood, allowCloudTts = false)
                            }
                        }
                    } else {
                        val parsedEmotion = AiChatHelper.parseEmotionReply(fullReply)
                        val cleanReply = parsedEmotion.reply.ifEmpty { fullReply }
                        recordReplyOpening(cleanReply)
                        localConvContext.addTurn(safeUserQuestion, cleanReply)
                        updateCompactSummary(safeUserQuestion, cleanReply)
                        val extraBreak = if (aiChatCount % 8 == 0) {
                            " మనం చాలాసేపు మాట్లాడుకున్నాం, కాసేపు విశ్రాంతి తీసుకోండి."
                        } else ""
                        val finalDisplay = cleanReply + extraBreak
                        val preferDespinaCloudTts = realVoiceEnabled &&
                            isNetworkAvailable(context) &&
                            !UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = false)
                        if (preferDespinaCloudTts && !firstSentenceSpoken) {
                            speak(finalDisplay, addToChat = true, mood = detectedMood, allowCloudTts = true)
                        } else {
                            statusText = finalDisplay
                            chatMessages.add(ChatTurn(isUser = false, text = finalDisplay))
                            if (chatMessages.size > 12) chatMessages.removeAt(0)

                            if (ttsReady) {
                                if (!firstSentenceSpoken) {
                                    applyMoodTts(detectedMood)
                                    isSpeaking = true
                                    val spokenText = if (quotaNotice != null) "$quotaNotice $finalDisplay" else finalDisplay
                                    tts.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
                                } else if (extraBreak.isNotEmpty()) {
                                    tts.speak(extraBreak, TextToSpeech.QUEUE_ADD, null, "aira_utt")
                                } else {
                                    tts.speak("", TextToSpeech.QUEUE_ADD, null, "aira_utt")
                                }
                            }
                        }
                    }
                },
                onError = { errMsg ->
                    slowFallbackJob.cancel()
                    isThinkingAi = false
                    if (slowNotified) {
                        speak("నెట్‌వర్క్ చాలా స్లోగా ఉంది. దయచేసి కొంచెం సేపు ఆగి అడగండి.", addToChat = true, mood = detectedMood, allowCloudTts = false)
                    } else {
                        speak(errMsg, addToChat = true, mood = detectedMood, allowCloudTts = false)
                    }
                },
                onRateLimit = {
                    slowFallbackJob.cancel()
                    isThinkingAi = false
                    UsageQuotaManager.report429RateLimit()
                    val msg = UsageQuotaManager.consumeFallbackNoticeIfNeeded(context, isLiveApiActive = false)
                        ?: "ఇప్పుడు ఫ్రీ కోటా నిండిపోయింది అండీ, కాసేపు Android సాఫ్ట్ వాయిస్ లో మాట్లాడుతాను. కోటా రాగానే మళ్ళీ డెస్పినా వాయిస్ కి మారుతాను."
                    AiraSafety.logActivity("429 కోటా పరిమితి - Android TTS కి మారాను")
                    speak(msg, addToChat = true, mood = detectedMood, allowCloudTts = false)
                }
            )
        }
    }

    LaunchedEffect(Unit) {
        liveManager.setListener(object : GeminiLiveManager.Listener {
            override fun onFirstAudio(latencyMs: Long) {
                isThinkingAi = false
                isSpeaking = true
                AiraSafety.logActivity("🎙️ Live $selectedVoiceName: ${latencyMs}ms")
            }

            override fun onTranscriptChunk(text: String) {
                if (text.isNotEmpty()) {
                    statusText = text
                }
            }

            override fun onTurnCompleted(fullText: String) {
                isThinkingAi = false
                isSpeaking = false
                aiChatCount++
                val display = if (fullText.isNotEmpty()) fullText else "సరే అండీ."
                recordReplyOpening(display)
                statusText = display
                chatMessages.add(ChatTurn(isUser = false, text = display))
                if (chatMessages.size > 12) chatMessages.removeAt(0)
                localConvContext.addTurn(activeLiveQuestion, display)
                updateCompactSummary(activeLiveQuestion, display)

                lastSpeechTimeMs = System.currentTimeMillis()
                if (handsFreeActive && !liveVoiceActive && !isMuted && !isCountingDown && !isListening) {
                    mainHandler.postDelayed({
                        if (handsFreeActive && !liveVoiceActive && !isMuted && !isCountingDown && !isListening && !isSpeaking && !isThinkingAi) {
                            startListeningRef?.invoke()
                        }
                    }, 700L)
                }
            }

            override fun onFallbackNeeded(reason: String, isRateLimit: Boolean) {
                isThinkingAi = false
                isSpeaking = false
                AiraSafety.logActivity("Live Fallback -> Stream ($reason)")
                runStreamingFallbackQuery(activeLiveQuestion, activeLiveMood)
            }
        })
    }

    fun runAiQuery(safeUserQuestion: String, detectedMood: UserMood) {
        val useLive = realVoiceEnabled &&
            !UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = true) &&
            !safeUserQuestion.lowercase().let {
                it.contains("వాతావరణం") || it.contains("weather") || it.contains("ఈరోజు") || it.contains("వార్తలు")
            }

        if (useLive) {
            isThinkingAi = true
            statusText = "డెస్పినా ఆలోచిస్తోంది..."
            activeLiveQuestion = safeUserQuestion
            activeLiveMood = detectedMood
            liveManager.sendTextTurn(
                promptText = buildCompactQuestion(safeUserQuestion),
                voiceName = selectedVoiceName,
                mood = detectedMood.name
            )
        } else {
            runStreamingFallbackQuery(safeUserQuestion, detectedMood)
        }
    }

    LaunchedEffect(handsFreeActive) {
        if (handsFreeActive) {
            lastSpeechTimeMs = System.currentTimeMillis()
            emptyListenRetries = 0
            try {
                HandsFreeMicService.start(context)
                micServiceStarted = true
            } catch (_: Exception) { }
        } else if (micServiceStarted) {
            try {
                HandsFreeMicService.stop(context)
            } catch (_: Exception) { }
            micServiceStarted = false
        }
    }

    LaunchedEffect(handsFreeActive, liveVoiceActive, isMuted, isSpeaking, isThinkingAi, pendingAction) {
        while (handsFreeActive && !liveVoiceActive) {
            delay(1000L)
            if (!isMuted && !isSpeaking && !isThinkingAi && !turboMissionRunning && pendingAction == null && lastSpeechTimeMs > 0L) {
                val silentMs = System.currentTimeMillis() - lastSpeechTimeMs
                if (silentMs >= 120_000L) {
                    silentFastSpeech.stop()
                    silentVadEngine.stop()
                    handsFreeActive = false
                    turboMissionRunning = false
                    isMuted = false
                    voiceRmsLevel = 0f
                    try { speechRecognizer.stopListening() } catch (_: Exception) { }
                    isListening = false
                    AiraPointerService.instance?.hideStatusPill()
                    statusText = "2 నిమిషాలు నిశ్శబ్దం ఉన్నందున మైక్ ఆపబడింది."
                    break
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        AiraSafety.alerts.collect { alert ->
            activeAlert = alert
        }
    }

    LaunchedEffect(isCountingDown, pendingAction) {
        if (isCountingDown && pendingAction != null) {
            for (sec in 3 downTo 1) {
                countdownSeconds = sec
                delay(1000L)
                if (!isCountingDown) return@LaunchedEffect
            }
            val act = pendingAction
            isCountingDown = false
            countdownSeconds = 0
            pendingAction = null
            if (act != null) {
                if (act is PendingAction.DisableKidsMode) {
                    safeModeEnabled = false
                    prefs.edit().putBoolean("kids_safe_mode", false).apply()
                    AiraSafety.logActivity("కిడ్స్ సేఫ్ మోడ్ ఆఫ్ చేశాను")
                    speak("కిడ్స్ సేఫ్ మోడ్ ఆఫ్ చేశాను.", addToChat = true)
                } else {
                    if (act is PendingAction.MakeCall || act is PendingAction.CallEmergency112 || act is PendingAction.CallCyberCrime1930) {
                        liveVoiceActive = false
                        handsFreeActive = false
                        isListening = false
                        try { liveManager.disconnect() } catch (_: Exception) { }
                    }
                    executePendingAction(context, act) { msg, add -> speak(msg, add) }
                }
                if (commandQueue.isNotEmpty()) {
                    delay(1200L)
                    processNextQueueRef?.invoke()
                }
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (alwaysListeningEnabled) {
                try { WakeWordService.start(context) } catch (_: Exception) { }
            }
            handsFreeActive = true
            isMuted = false
            emptyListenRetries = 0
            lastSpeechTimeMs = System.currentTimeMillis()
            if (realVoiceEnabled && onlineAiConsentGiven && isNetworkAvailable(context)) {
                startLiveCallRef?.invoke()
            } else {
                startListeningRef?.invoke()
            }
        } else {
            alwaysListeningEnabled = false
            prefs.edit().putBoolean("always_listening_wake", false).apply()
            speak("మైక్ అనుమతి లేకపోతే నేను వినలేను.")
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AiraDeviceCache.refreshContactsAsync(context)
            speak("కాంటాక్ట్స్ అనుమతి వచ్చింది. మళ్ళీ చెప్పండి.")
        } else speak("కాంటాక్ట్స్ అనుమతి ఇవ్వలేదు.")
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val sosPermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    val allCorePermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        setupRefreshTick++
        if (results[Manifest.permission.READ_CONTACTS] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        ) {
            AiraDeviceCache.refreshContactsAsync(context)
        }
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            speak("అవసరమైన permissions అన్నీ తీసుకున్నాను. ఇప్పుడు ఏదైనా చెప్పండి!", addToChat = true)
        } else {
            speak("మైక్ అనుమతి లేకపోతే నేను వినలేను.", addToChat = true)
        }
    }

    fun requestAllCorePermissionsUpfront() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            allCorePermissionsLauncher.launch(missing.toTypedArray())
        } else {
            speak("అన్ని core permissions ఇప్పటికే ఆన్‌లో ఉన్నాయి.", addToChat = true)
        }
    }

    fun resetWaFlowState() {
        activeWhatsAppContact = null
        waitingForWhatsAppContact = false
        waitingForWhatsAppMessage = false
        waFlowUpdatedAtMs = 0L
    }

    fun resetWaFlowIfExpired() {
        if (waFlowUpdatedAtMs > 0L && (System.currentTimeMillis() - waFlowUpdatedAtMs) > 60_000L) {
            resetWaFlowState()
        }
    }

    fun endConversation() {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        liveVoiceActive = false
        handsFreeActive = false
        isMuted = false
        emptyListenRetries = 0
        voiceRmsLevel = 0f
        commandQueue.clear()
        pendingAction = null
        isCountingDown = false
        resetWaFlowState()
        try { speechRecognizer.stopListening() } catch (_: Exception) { }
        try { speechRecognizer.cancel() } catch (_: Exception) { }
        isListening = false
        stopAllAudio()
        turboMissionRunning = false
        AiChatHelper.cancelActiveStream()
        silentFastSpeech.stop()
        silentVadEngine.stop()
        liveManager.disconnect()
        AiraPointerService.instance?.hideStatusPill()
        if (alwaysListeningEnabled) {
            try { WakeWordService.resumeAfterLive(context) } catch (_: Exception) { }
        }
        statusText = "సంభాషణ ఆపబడింది. మళ్ళీ ప్రారంభించడానికి గోళం నొక్కండి."
    }

    fun prepareParsedCommand(cmd: ParsedCommand) {
        when (cmd.command) {
            AllowedCommand.KIDS_MODE_ON -> {
                safeModeEnabled = true
                prefs.edit().putBoolean("kids_safe_mode", true).apply()
                AiraSafety.logActivity("కిడ్స్ సేఫ్ మోడ్ ఆన్ చేశాను")
                speak("కిడ్స్ సేఫ్ మోడ్ ఆన్ చేశాను. ఇప్పుడు పిల్లల కోసం సురక్షితంగా ఉంటుంది.", addToChat = true)
                if (commandQueue.isNotEmpty()) {
                    mainHandler.postDelayed({ processNextQueueRef?.invoke() }, 1200L)
                }
            }

            AllowedCommand.KIDS_MODE_OFF -> {
                pendingAction = PendingAction.DisableKidsMode
                pendingPrompt = "కిడ్స్ సేఫ్ మోడ్ ఆఫ్ చేయాలా? సరే అని చెప్పండి."
                speak(pendingPrompt, addToChat = true)
            }

            AllowedCommand.TORCH_ON -> {
                toggleTorch(context, true) { speak(it, addToChat = true) }
                AiraSafety.logActivity("టార్చ్ ఆన్ చేశాను")
                if (commandQueue.isNotEmpty()) {
                    mainHandler.postDelayed({ processNextQueueRef?.invoke() }, 1000L)
                }
            }

            AllowedCommand.TORCH_OFF -> {
                toggleTorch(context, false) { speak(it, addToChat = true) }
                AiraSafety.logActivity("టార్చ్ ఆఫ్ చేశాను")
                if (commandQueue.isNotEmpty()) {
                    mainHandler.postDelayed({ processNextQueueRef?.invoke() }, 1000L)
                }
            }

            AllowedCommand.READ_NOTIFICATIONS -> {
                if (AiraSafety.isPhoneLocked(context)) {
                    speak("ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక మెసేజ్‌లు చదువుతాను.")
                    commandQueue.clear()
                    return
                }
                val enabledListeners = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                if (!enabledListeners.contains(context.packageName)) {
                    commandQueue.clear()
                    speak("మెసేజ్‌లు చదవడానికి నోటిఫికేషన్ అనుమతి ఆన్ చేయండి.")
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } else {
                    val msgs = MessageNotificationService.getRecentMessages()
                    if (msgs.isEmpty()) {
                        speak("కొత్త మెసేజ్‌లు ఏమీ లేవు.", addToChat = true)
                    } else {
                        AiraSafety.logActivity("కొత్త మెసేజ్‌లు చదివాను")
                        speak(msgs.joinToString(". "), addToChat = true)
                    }
                    if (commandQueue.isNotEmpty()) {
                        mainHandler.postDelayed({ processNextQueueRef?.invoke() }, 1500L)
                    }
                }
            }

            AllowedCommand.SET_ALARM -> {
                val hr = if (cmd.hour in 0..23) cmd.hour else 7
                val min = cmd.minute.coerceIn(0, 59)
                pendingAction = PendingAction.SetAlarm(hr, min)
                pendingPrompt = AiraPhrases.alarmConfirm(hr, min)
                speak(pendingPrompt, addToChat = true)
            }

            AllowedCommand.OPEN_SOS -> {
                val sosList = AiraSafety.getSosNumbers(context)
                if (sosList.isEmpty()) {
                    pendingAction = PendingAction.CallEmergency112
                    pendingPrompt = "ఫ్యామిలీ SOS నంబర్లు సెట్ చేయలేదు. 112 కి కాల్ చేయాలా? సరే అని చెప్పండి."
                } else {
                    pendingAction = PendingAction.TriggerFamilySos
                    pendingPrompt = "మీ ఫ్యామిలీ (${sosList.size} మంది) కి లొకేషన్‌తో SOS SMS పంపి 112 కి కాల్ చేయాలా? సరే అని చెప్పండి."
                }
                speak(pendingPrompt, addToChat = true)
            }

            AllowedCommand.CALL_CONTACT,
            AllowedCommand.SEND_WHATSAPP,
            AllowedCommand.SEND_SMS -> {
                if (AiraSafety.isPhoneLocked(context)) {
                    speak("ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక చేస్తాను.")
                    commandQueue.clear()
                    return
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    commandQueue.clear()
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    return
                }
                if (cmd.command == AllowedCommand.CALL_CONTACT &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                }

                val target = cmd.contactName.trim()
                if (target.isEmpty()) {
                    speak(AiraPhrases.askContactName(), addToChat = true)
                    commandQueue.clear()
                    return
                }

                val matches = findContacts(context, target)
                when {
                    matches.isEmpty() -> {
                        speak(AiraPhrases.contactNotFound(target), addToChat = true)
                        if (commandQueue.isNotEmpty()) {
                            mainHandler.postDelayed({ processNextQueueRef?.invoke() }, 1200L)
                        }
                    }
                    matches.size == 1 -> {
                        val c = matches.first()
                        localConvContext.updateContact(c.name)
                        val last4 = c.phone.filter { it.isDigit() }.takeLast(4)
                        when (cmd.command) {
                            AllowedCommand.CALL_CONTACT -> {
                                pendingAction = PendingAction.MakeCall(c)
                                pendingPrompt = AiraPhrases.callConfirm(c.name, last4)
                            }
                            AllowedCommand.SEND_WHATSAPP -> {
                                val msg = cmd.message.ifEmpty { "హాయ్" }
                                pendingAction = PendingAction.SendWhatsApp(c, msg)
                                pendingPrompt = AiraPhrases.whatsappConfirm(c.name, last4, msg)
                            }
                            AllowedCommand.SEND_SMS -> {
                                val msg = cmd.message.ifEmpty { "హాయ్" }
                                pendingAction = PendingAction.SendSms(c, msg)
                                pendingPrompt = AiraPhrases.smsConfirm(c.name, last4, msg)
                            }
                            else -> Unit
                        }
                        speak(pendingPrompt, addToChat = true)
                    }
                    else -> {
                        disambiguationCommand = cmd
                        disambiguationLiveType = null
                        disambiguationLiveMsg = ""
                        disambiguationContacts = matches.take(4)
                        speak("ఒకటి కంటే ఎక్కువ మంది దొరికారు. క్రింద ఎంచుకోండి.", addToChat = true)
                    }
                }
            }

            AllowedCommand.NONE -> {
                if (commandQueue.isNotEmpty()) processNextQueueRef?.invoke()
            }
        }
    }

    fun processNextQueuedCommand() {
        if (commandQueue.isEmpty()) return
        val next = commandQueue.removeAt(0)
        prepareParsedCommand(next)
    }

    LaunchedEffect(Unit) {
        processNextQueueRef = { processNextQueuedCommand() }
        AiraPointerService.onStopAgentClicked = {
            mainHandler.post {
                silentFastSpeech.stop()
        silentVadEngine.stop()
            liveManager.disconnect()
                AiraPointerService.instance?.hideStatusPill()
            }
        }
    }

    fun handleLiveToolCall(callId: String, name: String, args: JSONObject) {
        mainHandler.post {
        val dedupeKey = "$name:${args.toString()}"
        val nowMs = System.currentTimeMillis()
        val dedupeWindowMs = if (name == "screen_action") 900L else 2_500L
        if (name in listOf("open_app", "screen_action", "open_whatsapp_chat") &&
            dedupeKey == lastLiveToolKey &&
            (nowMs - lastLiveToolTimeMs) < dedupeWindowMs
        ) {
            liveManager.sendToolResponse(callId, name, JSONObject().put("status", "already_executed_recently"))
            return@post
        }
        lastLiveToolKey = dedupeKey
        lastLiveToolTimeMs = nowMs

        when (name) {
            "toggle_torch" -> {
                val turnOn = args.optBoolean("turn_on", true)
                toggleTorch(context, turnOn) { }
                AiraSafety.logActivity(if (turnOn) "టార్చ్ ఆన్ చేశాను (Live)" else "టార్చ్ ఆఫ్ చేశాను (Live)")
                liveManager.sendToolResponse(callId, name, JSONObject().put("status", "ok").put("torch_on", turnOn))
            }
            "open_app" -> {
                val appName = args.optString("app_name", "").trim()
                val blocked = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending")
                if (blocked.any { appName.lowercase().contains(it) }) {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "blocked").put("reason", "Payment apps require manual tap"))
                    return@post
                }
                val (opened, msg) = openAppSafely(context, appName, safeModeEnabled) { }
                if (opened) {
                    val svcNow = AiraPointerService.instance
                    svcNow?.showStatusPill("Opened $appName", android.graphics.Color.parseColor("#34D399"))
                    Thread {
                        val snap = svcNow?.captureQuickScreenSnapshot(settleMs = 220L, maxChars = 850).orEmpty()
                        val resp = JSONObject()
                            .put("status", "ok")
                            .put("message", msg)
                        if (snap.isNotEmpty()) {
                            resp.put("screen_map", snap)
                        }
                        liveManager.sendToolResponse(callId, name, resp)
                    }.start()
                } else {
                    liveManager.sendToolResponse(
                        callId,
                        name,
                        JSONObject()
                            .put("status", "not_found")
                            .put("message", msg)
                            .put("instruction", "Tell the user honestly that you could not open '$appName' right now. NEVER claim it was opened.")
                    )
                }
            }
            "play_music" -> {
                val query = args.optString("song_query", "").trim()
                if (safeModeEnabled || query.isEmpty()) {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "blocked"))
                    return@post
                }
                val intent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra("query", query)
                }
                try {
                    context.startActivity(intent)
                    AiraSafety.logActivity("పాట పెట్టాను: $query")
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "ok"))
                } catch (_: Exception) {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "error"))
                }
            }
            "set_alarm" -> {
                val hr = args.optInt("hour", 7).coerceIn(0, 23)
                val min = args.optInt("minute", 0).coerceIn(0, 59)
                pendingAction = PendingAction.SetAlarm(hr, min)
                pendingPrompt = "${hr}:${min.toString().padStart(2, '0')} కి అలారం పెట్టాలా? సరే అని చెప్పండి."
                liveManager.sendToolResponse(callId, name, JSONObject().put("status", "awaiting_user_voice_confirmation"))
            }
            "call_contact" -> {
                val target = args.optString("contact_name", "").trim()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "permission_needed"))
                    return@post
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                }
                val matches = findContacts(context, target)
                if (matches.size == 1) {
                    val c = matches.first()
                    val last4 = c.phone.filter { it.isDigit() }.takeLast(4)
                    pendingAction = PendingAction.MakeCall(c)
                    pendingPrompt = AiraPhrases.callConfirm(c.name, last4)
                    liveManager.sendToolResponse(
                        callId,
                        name,
                        JSONObject()
                            .put("status", "awaiting_user_voice_confirmation")
                            .put("speak_exact", pendingPrompt)
                            .put("instruction", "Immediately ask the user in Telugu: '$pendingPrompt'. Do NOT say the call is placed yet.")
                    )
                } else if (matches.size > 1) {
                    disambiguationCommand = null
                    disambiguationLiveType = AllowedCommand.CALL_CONTACT
                    disambiguationLiveMsg = ""
                    disambiguationContacts = matches.take(4)
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "multiple_contacts_found_on_screen"))
                } else {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "contact_not_found"))
                }
            }
            "open_whatsapp_chat" -> {
                val target = args.optString("contact_name", "").trim()
                if (AiraSafety.isPhoneLocked(context)) {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "phone_locked"))
                    return@post
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "permission_needed"))
                    return@post
                }
                val matches = findContacts(context, target)
                when {
                    matches.size == 1 -> {
                        val c = matches.first()
                        activeWhatsAppContact = c
                        waitingForWhatsAppContact = false
                        waitingForWhatsAppMessage = true
                        waFlowUpdatedAtMs = System.currentTimeMillis()
                        val digits = c.phone.filter { it.isDigit() }
                        val formatted = if (digits.length == 10) "91$digits" else digits
                        val waUrl = "https:" + "//" + "wa.me/$formatted"
                        openWhatsAppUri(context, waUrl)
                        AiraSafety.logActivity("${c.name} వాట్సాప్ చాట్ ఓపెన్ చేశాను")
                        liveManager.sendToolResponse(
                            callId,
                            name,
                            JSONObject()
                                .put("status", "opened_whatsapp_chat")
                                .put("contact_name", c.name)
                                .put("instruction", "Tell user in Telugu: '${c.name} వాట్సాప్ చాట్ ఓపెన్ చేశాను. ఏం మెసేజ్ పెట్టాలో చెప్పండి.'")
                        )
                    }
                    matches.size > 1 -> {
                        disambiguationCommand = null
                        disambiguationLiveType = AllowedCommand.SEND_WHATSAPP
                        disambiguationLiveMsg = ""
                        disambiguationContacts = matches.take(4)
                        waFlowUpdatedAtMs = System.currentTimeMillis()
                        liveManager.sendToolResponse(
                            callId,
                            name,
                            JSONObject()
                                .put("status", "multiple_contacts_found_on_screen")
                                .put("instruction", "Multiple contacts matched. Ask user to pick one from the screen.")
                        )
                    }
                    else -> {
                        liveManager.sendToolResponse(callId, name, JSONObject().put("status", "contact_not_found"))
                    }
                }
            }
            "send_whatsapp" -> {
                val target = args.optString("contact_name", "").trim()
                val msg = args.optString("message", "హాయ్").trim()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "permission_needed"))
                    return@post
                }
                val matches = findContacts(context, target)
                if (matches.size == 1) {
                    val c = matches.first()
                    val last4 = c.phone.filter { it.isDigit() }.takeLast(4)
                    pendingAction = PendingAction.SendWhatsApp(c, msg)
                    pendingPrompt = "${c.name} ($last4) కి వాట్సాప్‌లో '$msg' పెట్టాలా? సరే అని చెప్పండి."
                    liveManager.sendToolResponse(
                        callId,
                        name,
                        JSONObject()
                            .put("status", "awaiting_user_voice_confirmation")
                            .put("speak_exact", pendingPrompt)
                            .put("instruction", "Ask user in Telugu: '$pendingPrompt'. App will prefill only and user taps Send.")
                    )
                } else if (matches.size > 1) {
                    disambiguationCommand = null
                    disambiguationLiveType = AllowedCommand.SEND_WHATSAPP
                    disambiguationLiveMsg = msg
                    disambiguationContacts = matches.take(4)
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "multiple_contacts_found_on_screen"))
                } else {
                    liveManager.sendToolResponse(callId, name, JSONObject().put("status", "contact_not_found"))
                }
            }
            "screen_action" -> {
                val action = args.optString("action", "").trim()
                val target = args.optString("target", "").trim()
                val svc = AiraPointerService.instance
                if (svc == null) {
                    liveManager.sendToolResponse(
                        callId,
                        name,
                        JSONObject()
                            .put("status", "accessibility_disabled")
                            .put("instruction", "Tell user in Telugu: 'దయచేసి Settings లో Aira Screen Control (Accessibility) ఆన్ చేయండి.'")
                    )
                } else {
                    val actLow = action.lowercase()
                    when (actLow) {
                        "tap", "tap_item", "tap_number", "tap_element", "tap_id", "click_id" -> svc.showStatusPill("Tapping...", android.graphics.Color.parseColor("#60A5FA"))
                        "type" -> svc.showStatusPill("Typing...", android.graphics.Color.parseColor("#A78BFA"))
                        "scroll_down", "scroll_up", "scroll_left", "scroll_right" -> svc.showStatusPill("Scrolling...", android.graphics.Color.parseColor("#38BDF8"))
                        "read_screen", "read", "scan_screen", "screen_text" -> svc.showStatusPill("Scanning screen...", android.graphics.Color.parseColor("#FBBF24"))
                        "press_enter", "enter", "submit" -> svc.showStatusPill("Searching...", android.graphics.Color.parseColor("#34D399"))
                        "backspace", "delete", "delete_char", "del", "erase" -> svc.showStatusPill("Deleting...", android.graphics.Color.parseColor("#F87171"))
                        "delete_word", "erase_word" -> svc.showStatusPill("Deleting word...", android.graphics.Color.parseColor("#F87171"))
                        "clear_text", "delete_all", "erase_all", "clear" -> svc.showStatusPill("Clearing text...", android.graphics.Color.parseColor("#F87171"))
                        "take_photo", "shutter", "capture_photo" -> svc.showStatusPill("Taking photo...", android.graphics.Color.parseColor("#34D399"))
                        "switch_camera", "selfie_camera", "front_camera", "flip_camera" -> svc.showStatusPill("Switching camera...", android.graphics.Color.parseColor("#60A5FA"))
                        "open_last_photo", "open_photo", "view_photo", "latest_photo" -> svc.showStatusPill("Opening photo...", android.graphics.Color.parseColor("#34D399"))
                    }
                    Thread {
                        val sigBefore = svc.getScreenSignature()
                        val (ok, replyMsg) = svc.executeAction(action, target)
                        if (ok) {
                            AiraSafety.logActivity("Pointer: $action $target".trim())
                            if (actLow != "read_screen" && actLow != "read" && actLow != "scan_screen" && actLow != "screen_text") {
                                svc.showStatusPill("Done", android.graphics.Color.parseColor("#34D399"))
                            }
                        } else {
                            AiraSafety.logActivity("Pointer FAIL ($action): $replyMsg")
                            val isSafetyPause = replyMsg.contains("safety", ignoreCase = true) || replyMsg.contains("blocked", ignoreCase = true)
                            if (isSafetyPause) {
                                svc.showStatusPill("Your turn", android.graphics.Color.parseColor("#F59E0B"))
                            }
                        }
                        val respObj = JSONObject()
                            .put("status", if (ok) "ok" else "failed")
                        if (actLow == "read_screen" || actLow == "read" || actLow == "scan_screen" || actLow == "screen_text") {
                            respObj.put("screen_text", replyMsg)
                        } else if (ok) {
                            respObj.put("result", replyMsg)
                            val needsAutoSnap = actLow in setOf(
                                "tap", "tap_element", "tap_id", "click_id", "tap_item", "tap_number",
                                "find_and_tap", "scroll_and_tap", "find_tap", "wait", "wait_loading", "pause_step",
                                "press_enter", "enter", "submit", "type_and_enter", "search_for", "search_query",
                                "scroll_down", "scroll_up", "scroll_left", "scroll_right", "back"
                            )
                            if (needsAutoSnap) {
                                val settle = if (actLow in setOf("wait", "wait_loading", "pause_step")) 60L else 120L
                                val snap = svc.captureQuickScreenSnapshot(settleMs = settle, maxChars = 850)
                                if (snap.isNotEmpty()) {
                                    respObj.put("screen_map", snap)
                                    val sigAfter = svc.getScreenSignature()
                                    if (sigBefore.isNotEmpty() && sigAfter.isNotEmpty()) {
                                        respObj.put("screen_changed", sigAfter != sigBefore)
                                    }
                                }
                            }
                        } else {
                            respObj.put("result", replyMsg)
                            respObj.put("instruction", "Briefly tell the user this step failed: '$replyMsg'")
                        }
                        liveManager.sendToolResponse(callId, name, respObj)
                    }.start()
                }
            }
            else -> {
                liveManager.sendToolResponse(callId, name, JSONObject().put("status", "rejected_untrusted_function"))
            }
        }
        }
    }

    fun startLiveVoiceCall() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showMicConsent = true
            return
        }
        if (!onlineAiConsentGiven) {
            pendingStartLiveAfterConsent = true
            showOnlineAiConsent = true
            speak("సాధారణ ప్రశ్నలకు సమాధానం చెప్పడానికి ఒక్కసారి అనుమతి ఇవ్వండి అండీ.")
            return
        }
        if (!isNetworkAvailable(context)) {
            speak("ఇంటర్నెట్ లేదు అండీ. ఆఫ్‌లైన్ లో టార్చ్, కాల్, అలారం పని చేస్తాయి.", addToChat = true, allowCloudTts = false)
            return
        }
        if (UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = true)) {
            speak("ఫ్రీ కోటా పరిమితి దగ్గరలో ఉంది, కాసేపు సాధారణ వాయిస్ లో మాట్లాడుదాం.", addToChat = true, allowCloudTts = false)
            handsFreeActive = true
            startListeningRef?.invoke()
            return
        }

        if (alwaysListeningEnabled) {
            try { WakeWordService.pauseForLive(context) } catch (_: Exception) { }
        }
        stopAllAudio()
        try { speechRecognizer.stopListening() } catch (_: Exception) { }
        isListening = false
        liveVoiceActive = true
        handsFreeActive = true
        isThinkingAi = true
        statusText = "డెస్పినా కనెక్ట్ అవుతోంది..."

        liveManager.startLiveConversation(
            voiceName = selectedVoiceName,
            kidsMode = safeModeEnabled,
            toolsDeclarations = buildLiveToolsJson(),
            listener = object : GeminiLiveManager.LiveVoiceListener {
                override fun onConnected() {
                    isThinkingAi = false
                    isListening = true
                    statusText = "డెస్పినా వింటోంది... సహజంగా మాట్లాడండి"
                    AiraSafety.logActivity("🎙️ Live Voice Call ($selectedVoiceName) ప్రారంభమైంది")
                }

                override fun onUserTranscript(text: String) {
                    mainHandler.post {
                    val clean = text.trim()
                    if (clean.isEmpty()) return@post
                    val lower = clean.lowercase(Locale.ROOT).replace(Regex("[.,!?]+$"), "").trim()
                    if (chatMessages.isNotEmpty() && chatMessages.last().isUser && clean.startsWith(chatMessages.last().text, ignoreCase = true)) {
                        chatMessages[chatMessages.lastIndex] = ChatTurn(isUser = true, text = clean)
                    } else {
                        chatMessages.add(ChatTurn(isUser = true, text = clean))
                    }

                    // Stage 26 Hybrid Fast-Path (~30ms instant execution on exact short commands;
                    // everything else flows straight to Gemini Live + Universal UI Map!).
                    val fastSvc = AiraPointerService.instance
                    if (fastSvc != null && lower.length <= 36) {
                        val fastAct: Pair<String, String>? = when {
                            // Instant Media Controls (~5ms — works on Spotify, YouTube Music, YouTube, JioSaavn, etc.)
                            lower in listOf("pause", "pause song", "pause music", "pause the song", "pause it", "stop song", "stop music", "stop the song", "పాజ్", "పాట ఆపు", "ఆపు") -> "media_pause" to ""
                            lower in listOf("resume", "resume song", "resume music", "continue song", "play song", "unpause", "మళ్ళీ ప్లే చేయి") -> "media_play" to ""
                            lower in listOf("next song", "skip song", "skip", "next track", "నెక్స్ట్ సాంగ్", "తర్వాత పాట") -> "media_next" to ""
                            lower in listOf("previous song", "prev song", "last song", "previous track", "ముందు పాట") -> "media_prev" to ""
                            lower in listOf("volume up", "increase volume", "louder", "సౌండ్ పెంచు") -> "volume_up" to ""
                            lower in listOf("volume down", "decrease volume", "quieter", "lower volume", "సౌండ్ తగ్గించు") -> "volume_down" to ""
                            lower in listOf("mute", "unmute", "మ్యూట్") -> "volume_mute" to ""
                            // Instant Scroll / Navigation (~30ms)
                            lower in listOf("scroll", "scroll down", "swipe up", "next reel", "next video", "scroll again", "scroll more", "again", "కిందికి స్క్రోల్", "కిందికి") -> "scroll_down" to ""
                            lower in listOf("scroll up", "swipe down", "previous reel", "పైకి స్క్రోల్", "పైకి") -> "scroll_up" to ""
                            lower in listOf("scroll left", "swipe left") -> "scroll_left" to ""
                            lower in listOf("scroll right", "swipe right") -> "scroll_right" to ""
                            lower in listOf("go home", "home", "home screen", "go to home screen", "go to my home screen", "హోమ్") -> "home" to ""
                            lower in listOf("go back", "back", "వెనక్కి") -> "back" to ""
                            // Instant Keyboard Backspace / Delete / Clear (~5ms)
                            lower in listOf("backspace", "press backspace", "tap backspace", "delete", "delete letter", "delete last letter", "delete character", "remove letter", "erase", "బ్యాక్‌స్పెస్", "బ్యాక్ స్పేస్", "డిలీట్", "అక్షరం తీసేయి") -> "backspace" to "1"
                            lower in listOf("delete word", "delete last word", "remove word", "erase word", "పదం తీసేయి") -> "delete_word" to ""
                            lower in listOf("clear text", "delete all", "delete everything", "clear all", "erase all", "మొత్తం తీసేయి", "అంతా డిలీట్") -> "clear_text" to ""
                            lower in listOf("select all", "అంతా సెలెక్ట్") -> "select_all" to ""
                            lower in listOf("copy", "copy text", "copy it", "కాపీ చేయి", "కాపీ") -> "copy_text" to ""
                            lower in listOf("paste", "paste text", "paste it", "పేస్ట్ చేయి", "పేస్ట్") -> "paste_text" to ""
                            lower in listOf("hide keyboard", "close keyboard", "కీబోర్డ్ మూసేయి") -> "hide_keyboard" to ""
                            lower in listOf("new line", "next line", "నెక్స్ట్ లైన్") -> "newline" to ""
                            // Instant System & Gestures (~5-30ms)
                            lower in listOf("screenshot", "take screenshot", "take a screenshot", "స్క్రీన్‌షాట్", "స్క్రీన్ షాట్", "స్క్రీన్‌షాట్ తీయి") -> "screenshot" to ""
                            lower in listOf("notifications", "open notifications", "show notifications", "నోటిఫికేషన్లు") -> "notifications" to ""
                            lower in listOf("quick settings", "control center", "క్విక్ సెట్టింగ్స్") -> "quick_settings" to ""
                            lower in listOf("lock phone", "lock screen", "lock my phone", "ఫోన్ లాక్ చేయి", "లాక్ చేయి") -> "lock_screen" to ""
                            lower in listOf("close app", "close this app", "close it", "exit app", "app close chey", "యాప్ మూసేయి", "మూసేయి") -> "close_app" to ""
                            lower in listOf("split screen", "స్ప్లిట్ స్క్రీన్") -> "split_screen" to ""
                            lower in listOf("double tap", "like post", "like this", "లైక్ కొట్టు") -> "double_tap" to ""
                            lower in listOf("zoom in", "జూమ్ ఇన్") -> "zoom_in" to ""
                            lower in listOf("zoom out", "జూమ్ అవుట్") -> "zoom_out" to ""
                            lower in listOf("scroll to top", "go to top", "పైకి వెళ్ళు") -> "scroll_top" to ""
                            lower in listOf("scroll to bottom", "go to bottom", "కిందికి వెళ్ళు") -> "scroll_bottom" to ""
                            lower in listOf("silent mode", "put phone on silent", "సైలెంట్ మోడ్") -> "ringer_silent" to ""
                            lower in listOf("vibrate mode", "వైబ్రేట్ మోడ్") -> "ringer_vibrate" to ""
                            lower in listOf("normal mode", "ring mode", "నార్మల్ మోడ్") -> "ringer_normal" to ""
                            lower in listOf("wifi settings", "open wifi", "వైఫై సెట్టింగ్స్") -> "open_settings" to "wifi"
                            lower in listOf("bluetooth settings", "open bluetooth", "బ్లూటూత్ సెట్టింగ్స్") -> "open_settings" to "bluetooth"
                            lower in listOf("brightness settings", "display settings", "బ్రైట్‌నెస్") -> "open_settings" to "brightness"
                            // Instant Camera (~30ms + smart shutter geometry)
                            listOf("click photo", "take photo", "take a photo", "take picture", "take a picture", "capture", "capture photo", "click picture", "photo teeyi", "photo tiyyi", "ఫోటో తీయి", "ఫోటో తియ్యి", "క్లిక్").any { lower == it || lower.contains(it) } && lower.length <= 32 -> "take_photo" to ""
                            lower in listOf("open the photo", "open photo", "view photo", "show photo", "last photo", "ఫోటో చూపించు") -> "open_last_photo" to ""
                            listOf("switch camera", "flip camera", "selfie camera", "selfie mode", "front camera", "back camera", "సెల్ఫీ కెమెరా").any { lower == it } -> "switch_camera" to ""
                            else -> null
                        }
                        if (fastAct != null) {
                            val nowFast = System.currentTimeMillis()
                            if (fastAct.first != lastLiveToolKey || (nowFast - lastLiveToolTimeMs) > 600L) {
                                lastLiveToolKey = "screen_action:${fastAct.first}"
                                lastLiveToolTimeMs = nowFast
                                Thread {
                                    fastSvc.executeAction(fastAct.first, fastAct.second)
                                }.start()
                                AiraSafety.logActivity("FastPath: ${fastAct.first}")
                            }
                        }
                    }

                    // Stage 32 SpaceJump-style Zero-LLM Fast-Path (~25ms) for plain "Open <App>" & "Search <Query> on <App>"
                    // (English + Telugu/Tenglish). Complex multi-step sentences flow straight to Gemini Live!
                    if (fastSvc != null && lower.length in 5..64) {
                        val multiStepGuards = listOf(
                            " and ", " then ", " after ", " send ", " message ", " call ", " tell ",
                            " book ", " buy ", " pay ", " order ", " tarvata ", " pampu ", " తర్వాత ", " పంపు "
                        )
                        val paddedLower = " $lower "
                        val isSingleSimpleGoal = multiStepGuards.none { paddedLower.contains(it) }
                        if (isSingleSimpleGoal) {
                            val blockedApps = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending", "bank", "upi")
                            // 1) Plain "open <app>" / "<app> open chey" / "<app> ఓపెన్ చేయి" (zero regex pipes)
                            var cleanedCmd = lower
                            for (pfx in listOf("please ", "hey aira ", "aira ", "ok ", "okay ")) {
                                if (cleanedCmd.startsWith(pfx)) cleanedCmd = cleanedCmd.removePrefix(pfx).trim()
                            }
                            val openPrefixes = listOf("open ", "launch ", "start ")
                            val openSuffixes = listOf(" open chey", " open cheyyi", " open cheyandi", " teruvu", " teravandi", " ఓపెన్ చేయి", " ఓపెన్ చెయ్యి")
                            val fastOpenApp: String? = run {
                                val byPfx = openPrefixes.firstOrNull { cleanedCmd.startsWith(it) }?.let { cleanedCmd.removePrefix(it).trim() }
                                val bySfx = if (byPfx == null) openSuffixes.firstOrNull { cleanedCmd.endsWith(it) }?.let { cleanedCmd.removeSuffix(it).trim() } else null
                                val candidate = (byPfx ?: bySfx)?.removeSuffix(" app")?.trim()
                                if (candidate != null && candidate.length in 2..24 && candidate.split(" ").size <= 3) candidate else null
                            }

                            // 2) Plain "search <query> on/in <app>" or "<app> lo <query> search chey"
                            val fastSearchPair: Pair<String, String>? = if (fastOpenApp == null) {
                                var found: Pair<String, String>? = null
                                val searchPrefixes = listOf("search for ", "search ", "find ")
                                val matchedPfx = searchPrefixes.firstOrNull { cleanedCmd.startsWith(it) }
                                if (matchedPfx != null) {
                                    val rest = cleanedCmd.removePrefix(matchedPfx).trim()
                                    val sep = listOf(" on ", " in ").firstOrNull { rest.contains(it) }
                                    if (sep != null) {
                                        val idx = rest.lastIndexOf(sep)
                                        val q = rest.substring(0, idx).trim()
                                        val a = rest.substring(idx + sep.length).removeSuffix(" app").trim()
                                        if (q.length in 2..34 && a.length in 2..20 && a.split(" ").size <= 2) {
                                            found = a to q
                                        }
                                    }
                                } else {
                                    val teSearchSfx = listOf(" search chey", " search cheyyi", " search cheyandi", " vetuku", " సెర్చ్ చేయి", " సెర్చ్ చెయ్యి")
                                    val matchedSfx = teSearchSfx.firstOrNull { cleanedCmd.endsWith(it) }
                                    if (matchedSfx != null) {
                                        val body = cleanedCmd.removeSuffix(matchedSfx).trim()
                                        val loSep = listOf(" lo ", " లో ").firstOrNull { body.contains(it) }
                                        if (loSep != null) {
                                            val idx = body.indexOf(loSep)
                                            val a = body.substring(0, idx).trim()
                                            val q = body.substring(idx + loSep.length).trim()
                                            if (a.length in 2..20 && q.length in 2..34 && a.split(" ").size <= 2) {
                                                found = a to q
                                            }
                                        }
                                    }
                                }
                                found
                            } else null

                            val notRealApp = setOf("this", "that", "it", "here", "the", "photo", "notifications", "settings", "wifi", "bluetooth")
                            if (fastOpenApp != null && fastOpenApp !in notRealApp && blockedApps.none { fastOpenApp.contains(it) }) {
                                val nowF = System.currentTimeMillis()
                                val key = "open_app:$fastOpenApp"
                                if (key != lastLiveToolKey || (nowF - lastLiveToolTimeMs) > 2500L) {
                                    lastLiveToolKey = key
                                    lastLiveToolTimeMs = nowF
                                    Thread {
                                        val (opened, _) = openAppSafely(context, fastOpenApp, safeModeEnabled) { }
                                        if (opened) {
                                            fastSvc.showStatusPill("Opened $fastOpenApp", android.graphics.Color.parseColor("#34D399"))
                                            AiraSafety.logActivity("FastPath Open: $fastOpenApp")
                                        }
                                    }.start()
                                }
                            } else if (fastSearchPair != null && fastSearchPair.first !in notRealApp && blockedApps.none { fastSearchPair.first.contains(it) }) {
                                val (appTarget, queryText) = fastSearchPair
                                val nowF = System.currentTimeMillis()
                                val key = "fast_search:$appTarget:$queryText"
                                if (key != lastLiveToolKey || (nowF - lastLiveToolTimeMs) > 2500L) {
                                    lastLiveToolKey = key
                                    lastLiveToolTimeMs = nowF
                                    Thread {
                                        val (opened, _) = openAppSafely(context, appTarget, safeModeEnabled) { }
                                        if (opened) {
                                            try { Thread.sleep(650L) } catch (_: InterruptedException) {}
                                            fastSvc.executeAction("type_and_enter", queryText)
                                            AiraSafety.logActivity("FastPath Search: $appTarget -> $queryText")
                                        }
                                    }.start()
                                }
                            }
                        }
                    }
                    if (chatMessages.size > 12) chatMessages.removeAt(0)
                    if (UserMemoryManager.extractAndSaveFromUserText(context, clean)) {
                        savedMemories = UserMemoryManager.getAllMemories(context)
                        if (!UserMemoryManager.wasConsentAsked(context)) {
                            showMemoryConsentDialog = true
                        }
                    }

                    if (lower == "ఆగు" || lower == "ఆపు" || lower == "stop" || lower == "bye") {
                        endConversation()
                        return@post
                    }

                    val isConfirm = listOf("సరే", "అవును", "చేయి", "yes", "ok", "sare").any { lower.contains(it) }
                    val isCancel = listOf("వద్దు", "రద్దు", "కాదు", "cancel", "no", "vaddu").any { lower.contains(it) }
                    if (pendingAction != null) {
                        if (isConfirm && !isCountingDown) {
                            isCountingDown = true
                        } else if (isCancel) {
                            isCountingDown = false
                            pendingAction = null
                            countdownSeconds = 0
                        }
                    }
                    }
                }

                override fun onAiTranscript(text: String) {
                    val clean = text.trim()
                    if (clean.isNotEmpty()) {
                        statusText = clean
                        val last = chatMessages.lastOrNull()
                        if (last != null && !last.isUser) {
                            chatMessages[chatMessages.lastIndex] = ChatTurn(isUser = false, text = last.text + " " + clean)
                        } else {
                            chatMessages.add(ChatTurn(isUser = false, text = clean))
                            if (chatMessages.size > 12) chatMessages.removeAt(0)
                        }
                    }
                }

                override fun onAiSpeakingState(speaking: Boolean) {
                    isSpeaking = speaking
                    isListening = !speaking && liveVoiceActive
                }

                override fun onToolCall(callId: String, name: String, args: JSONObject) {
                    handleLiveToolCall(callId, name, args)
                }

                override fun onTurnComplete() {
                    isSpeaking = false
                    isListening = liveVoiceActive
                }

                override fun onError(reason: String, isRateLimit: Boolean) {
                    liveVoiceActive = false
                    isThinkingAi = false
                    isSpeaking = false
                    isListening = false
                    if (alwaysListeningEnabled) {
                        try { WakeWordService.resumeAfterLive(context) } catch (_: Exception) { }
                    }
                    if (isRateLimit) {
                        UsageQuotaManager.report429RateLimit()
                        speak("ఫ్రీ కోటా నిండిపోయింది అండీ, కాసేపు Android వాయిస్ లో మాట్లాడుతాను.", addToChat = true, allowCloudTts = false)
                    } else {
                        AiraSafety.logActivity("Live Fallback -> Standard Voice ($reason)")
                        handsFreeActive = true
                        isMuted = false
                        lastSpeechTimeMs = System.currentTimeMillis()
                        statusText = "వింటున్నాను... మాట్లాడండి"
                        mainHandler.post { startListeningRef?.invoke() }
                    }
                }

                override fun onClosed() {
                    liveVoiceActive = false
                    isSpeaking = false
                    isListening = false
                    if (alwaysListeningEnabled) {
                        try { WakeWordService.resumeAfterLive(context) } catch (_: Exception) { }
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        startLiveCallRef = { startLiveVoiceCall() }
        if (autoStartLiveOnOpen && !didAutoStartLive && !liveVoiceActive && !showStartupSetupDialog) {
            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (hasMic && !AiraSafety.isPhoneLocked(context)) {
                didAutoStartLive = true
                delay(200L)
                startLiveVoiceCall()
            }
        }
    }

    fun handleCommand(rawText: String) {
        lastSpeechTimeMs = System.currentTimeMillis()
        emptyListenRetries = 0
        val lower = rawText.trim().lowercase(Locale.ROOT)
        resetWaFlowIfExpired()

        if (lower == "ఆగు" || lower == "aagu" || lower == "ఆపు" || lower == "stop") {
            endConversation()
            return
        }

        val isConfirmVoice = listOf("సరే", "అవును", "చేయి", "చెయ్యి", "yes", "ok", "okay", "sare", "avunu")
            .any { lower == it || lower.contains(it) }
        val isCancelVoice = listOf("వద్దు", "రద్దు", "కాదు", "cancel", "no", "vaddu", "raddu")
            .any { lower == it || lower.contains(it) }

        if (isCountingDown && isCancelVoice) {
            isCountingDown = false
            pendingAction = null
            countdownSeconds = 0
            speak(AiraPhrases.actionCancelled(), addToChat = true)
            if (commandQueue.isNotEmpty()) {
                mainHandler.postDelayed({ processNextQueuedCommand() }, 1000L)
            }
            return
        }

        if (pendingAction != null && !isCountingDown) {
            if (isConfirmVoice) {
                isCountingDown = true
                return
            }
            if (isCancelVoice) {
                pendingAction = null
                speak("సరే, వద్దు.", addToChat = true)
                if (commandQueue.isNotEmpty()) {
                    mainHandler.postDelayed({ processNextQueuedCommand() }, 1000L)
                }
                return
            }
        }

        chatMessages.add(ChatTurn(isUser = true, text = rawText))
        if (chatMessages.size > 12) chatMessages.removeAt(0)
        pendingAction = null
        isCountingDown = false
        showCrisisCard = false
        showLonelyCard = false

        val detectedMood = AiraSafety.detectMood(rawText)
        currentMood = detectedMood

        // Voice disambiguation if multiple contacts matched
        if (disambiguationContacts.isNotEmpty()) {
            val pickIdx = when {
                lower.contains("1") || lower.contains("మొదటి") || lower.contains("ఒకటి") || lower.contains("first") -> 0
                lower.contains("2") || lower.contains("రెండో") || lower.contains("రెండు") || lower.contains("second") -> 1
                lower.contains("3") || lower.contains("మూడో") || lower.contains("మూడు") || lower.contains("third") -> 2
                lower.contains("4") || lower.contains("నాలుగో") || lower.contains("నాలుగు") || lower.contains("fourth") -> 3
                else -> disambiguationContacts.indexOfFirst { it.name.lowercase().contains(lower) || lower.contains(it.name.lowercase()) }
            }
            if (pickIdx in disambiguationContacts.indices) {
                val chosen = disambiguationContacts[pickIdx]
                val liveType = disambiguationLiveType
                val cmd = disambiguationCommand
                val msg = cmd?.message?.ifEmpty { disambiguationLiveMsg } ?: disambiguationLiveMsg
                disambiguationContacts = emptyList()
                disambiguationCommand = null
                disambiguationLiveType = null
                disambiguationLiveMsg = ""

                val digits = chosen.phone.filter { it.isDigit() }
                val formatted = if (digits.length == 10) "91$digits" else digits
                val last4 = digits.takeLast(4)
                val effectiveCmd = cmd?.command ?: liveType
                if (effectiveCmd == AllowedCommand.SEND_WHATSAPP && msg.isNotEmpty()) {
                    pendingAction = PendingAction.SendWhatsApp(chosen, msg)
                    pendingPrompt = AiraPhrases.whatsappAskToSend(chosen.name, msg)
                    speak(pendingPrompt, addToChat = true)
                } else if (effectiveCmd == AllowedCommand.CALL_CONTACT) {
                    pendingAction = PendingAction.MakeCall(chosen)
                    pendingPrompt = AiraPhrases.callConfirm(chosen.name, last4)
                    speak(pendingPrompt, addToChat = true)
                } else {
                    activeWhatsAppContact = chosen
                    waitingForWhatsAppContact = false
                    waitingForWhatsAppMessage = true
                    waFlowUpdatedAtMs = System.currentTimeMillis()
                    val waUrl = "https:" + "//" + "wa.me/$formatted"
                    openWhatsAppUri(context, waUrl)
                    speak("${chosen.name} చాట్ ఓపెన్ చేశాను. ఏం మెసేజ్ పెట్టాలో చెప్పండి.", addToChat = true)
                }
                return
            }
        }
        disambiguationContacts = emptyList()

        val activePointer = AiraPointerService.instance
        val spokenNum = AiraPointerService.parseSpokenNumber(lower)
        val wantsTapNumber = spokenNum != null && (
            activePointer?.isNumbersVisible() == true ||
                listOf("tap ", "press ", "click ", "నొక్కు", "nokku", "number ").any { lower.contains(it) }
            ) && lower.length <= 22

        val localScreenPair: Pair<String, String>? = when {
            listOf("show numbers", "numbers chupinchu", "నంబర్లు చూపించు", "నంబర్స్ చూపించు", "show grid").any { lower.contains(it) } -> "show_numbers" to ""
            listOf("hide numbers", "clear numbers", "numbers teesesey", "నంబర్లు తీసేయ్", "నంబర్లు ఆపు", "stop numbers").any { lower.contains(it) } -> "hide_numbers" to ""
            wantsTapNumber -> "tap_number" to spokenNum.toString()
            listOf("scroll down", "కిందికి స్క్రోల్", "కిందకి స్క్రోల్", "కిందకు స్క్రోల్", "కిందికి").any { lower.contains(it) } && lower.length <= 28 -> "scroll_down" to ""
            listOf("scroll up", "పైకి స్క్రోల్", "పైకు స్క్రోల్").any { lower.contains(it) } -> "scroll_up" to ""
            listOf("scroll left", "ఎడమవైపు స్క్రోల్").any { lower.contains(it) } -> "scroll_left" to ""
            listOf("scroll right", "కుడివైపు స్క్రోల్").any { lower.contains(it) } -> "scroll_right" to ""
            listOf("go back", "వెనక్కి వెళ్ళు", "బ్యాక్ వెళ్ళు").any { lower.contains(it) } -> "back" to ""
            else -> null
        }
        if (localScreenPair != null) {
            if (activePointer == null) {
                speak("Please turn on Aira Screen Control in Settings first.", addToChat = true)
            } else {
                val (_, replyMsg) = activePointer.executeAction(localScreenPair.first, localScreenPair.second)
                speak(replyMsg, addToChat = true)
            }
            return
        }

        val hasOpenWord = listOf("open", "ఓపెన్", "తెరువు", "launch", "స్టార్ట్").any { lower.contains(it) }
        val waAppVariants = listOf(
            "whatsapp", "వాట్సాప్", "వాట్సప్", "వాట్స్అప్", "వాట్సఅప్",
            "వాట్స్ యాప్", "వాట్స్\u200cయాప్", "vatsap", "watsapp"
        )
        val knownAppKeywords = waAppVariants + listOf(
            "youtube", "యూట్యూబ్", "chrome", "క్రోమ్",
            "camera", "కెమెరా", "maps", "మ్యాప్స్", "settings", "సెట్టింగ్స్",
            "instagram", "facebook", "telegram", "phonepe", "gpay", "paytm"
        )
        val matchedApp = knownAppKeywords.firstOrNull { lower.contains(it) }
        val hasSendOrChatWord = listOf("పంపు", "మెసేజ్", "send", "message", "msg", "కాల్", "call", "chat", "చాట్").any { lower.contains(it) }
        if (hasOpenWord && matchedApp != null && !hasSendOrChatWord) {
            val isWa = waAppVariants.contains(matchedApp)
            if (isWa) {
                if (AiraSafety.isPhoneLocked(context)) {
                    return
                }
                waitingForWhatsAppContact = true
                waitingForWhatsAppMessage = false
                waFlowUpdatedAtMs = System.currentTimeMillis()
            }
            openAppSafely(context, if (isWa) "whatsapp" else matchedApp, safeModeEnabled) { speak(it, addToChat = true) }
            return
        }

        fun openWhatsAppChatForQuery(targetName: String) {
            if (AiraSafety.isPhoneLocked(context)) {
                return
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                return
            }
            val matches = findContacts(context, targetName)
            when {
                matches.isEmpty() -> {
                    waFlowUpdatedAtMs = System.currentTimeMillis()
                    speak(AiraPhrases.contactNotFound(targetName), addToChat = true)
                }
                matches.size == 1 -> {
                    val c = matches.first()
                    activeWhatsAppContact = c
                    waitingForWhatsAppContact = false
                    waitingForWhatsAppMessage = true
                    waFlowUpdatedAtMs = System.currentTimeMillis()
                    val digits = c.phone.filter { it.isDigit() }
                    val formatted = if (digits.length == 10) "91$digits" else digits
                    val waUrl = "https:" + "//" + "wa.me/$formatted"
                    openWhatsAppUri(context, waUrl)
                    AiraSafety.logActivity("${c.name} వాట్సాప్ చాట్ ఓపెన్ చేశాను")
                    speak("${c.name} వాట్సాప్ చాట్ ఓపెన్ చేశాను. ఏం మెసేజ్ పెట్టాలో చెప్పండి.", addToChat = true)
                }
                else -> {
                    disambiguationCommand = null
                    disambiguationLiveType = null
                    disambiguationLiveMsg = ""
                    disambiguationContacts = matches.take(4)
                    waFlowUpdatedAtMs = System.currentTimeMillis()
                    val namesList = disambiguationContacts.mapIndexed { idx, cm -> "${idx + 1}. ${cm.name}" }.joinToString(", ")
                    speak("ఒకటి కంటే ఎక్కువ మంది దొరికారు: $namesList. ఎవరి చాట్ ఓపెన్ చేయాలో నంబర్ చెప్పండి.", addToChat = true)
                }
            }
        }

        fun prefillWhatsAppChatMessage(msg: String) {
            if (AiraSafety.isPhoneLocked(context)) {
                return
            }
            val c = activeWhatsAppContact
            if (c == null) {
                waitingForWhatsAppContact = true
                waFlowUpdatedAtMs = System.currentTimeMillis()
                speak("ముందు ఎవరి చాట్ ఓపెన్ చేయాలో పేరు చెప్పండి అండీ.", addToChat = true)
                return
            }
            val cleanMsg = msg.trim()
            if (cleanMsg.isEmpty()) return
            val digits = c.phone.filter { it.isDigit() }
            val formatted = if (digits.length == 10) "91$digits" else digits
            val waUrl = "https:" + "//" + "wa.me/$formatted?text=${Uri.encode(cleanMsg)}"
            openWhatsAppUri(context, waUrl)
            waitingForWhatsAppMessage = false
            waFlowUpdatedAtMs = System.currentTimeMillis()
            AiraSafety.logActivity("${c.name} వాట్సాప్ మెసేజ్ సిద్ధం చేశాను")
            speak("మెసేజ్ రెడీ, మీరు సెండ్ నొక్కండి.", addToChat = true)
        }

        when (val localGuard = CommandHelper.parse(rawText)) {
            is VoiceCommand.OpenWhatsAppChat -> {
                openWhatsAppChatForQuery(localGuard.targetName)
                return
            }
            is VoiceCommand.PrefillWhatsAppMessage -> {
                prefillWhatsAppChatMessage(localGuard.messageText)
                return
            }
            is VoiceCommand.CrisisSupport -> {
                handsFreeActive = false
                showCrisisCard = true
                AiraSafety.logActivity("సహాయ కార్డ్ (Tele MANAS 14416) చూపించాను")
                speak(
                    "మీరు ఇప్పుడు చాలా కష్టమైన సమయంలో ఉన్నారని నాకు అర్థం అవుతోంది. దయచేసి ఒంటరిగా ఉండకండి — క్రింద ఉన్న బటన్‌తో Tele MANAS లేదా మీ కుటుంబ సభ్యులతో మాట్లాడండి.",
                    addToChat = true,
                    mood = UserMood.SAD,
                    allowCloudTts = false
                )
                return
            }
            is VoiceCommand.HealthMoneyGuard -> {
                speak(
                    "ఆరోగ్యం లేదా డబ్బు విషయాల్లో నేను సలహా ఇవ్వలేను. దయచేసి డాక్టర్ లేదా కుటుంబ సభ్యులను అడగండి.",
                    addToChat = true,
                    mood = detectedMood
                )
                return
            }
            is VoiceCommand.PlaySong -> {
                if (safeModeEnabled) {
                    speak("కిడ్స్ సేఫ్ మోడ్ ఆన్ లో ఉంది కాబట్టి పాటలు ఆన్ చేయలేను.", addToChat = true)
                } else {
                    val intent = Intent(Intent.ACTION_SEARCH).apply {
                        setPackage("com.google.android.youtube")
                        putExtra("query", localGuard.query)
                    }
                    try {
                        context.startActivity(intent)
                        AiraSafety.logActivity("పాట పెట్టాను: ${localGuard.query}")
                        speak("${localGuard.query} పెడుతున్నాను.", addToChat = true)
                    } catch (_: Exception) {
                        speak("యూట్యూబ్ యాప్ ఓపెన్ కాలేదు.")
                    }
                }
                return
            }
            is VoiceCommand.OpenApp -> {
                val appQ = localGuard.appQuery.lowercase(Locale.ROOT)
                if (appQ.contains("whatsapp") || appQ.contains("వాట్సాప్") || appQ.contains("వాట్సప్") || appQ.contains("వాట్స్అప్")) {
                    if (AiraSafety.isPhoneLocked(context)) {
                        return
                    }
                    waitingForWhatsAppContact = true
                    waitingForWhatsAppMessage = false
                    waFlowUpdatedAtMs = System.currentTimeMillis()
                }
                openAppSafely(context, localGuard.appQuery, safeModeEnabled) { speak(it, addToChat = true) }
                return
            }
            else -> {
                val trimmed = rawText.trim()
                val looksLikeQuestion = listOf("ఏమిటి", "ఎలా", "ఎప్పుడు", "ఎందుకు", "ఎవరు", "what", "how", "why", "when", "who", "?").any { lower.contains(it) }
                if (waitingForWhatsAppContact && !looksLikeQuestion && trimmed.split(Regex("\\s+")).size <= 4) {
                    openWhatsAppChatForQuery(trimmed)
                    return
                }
                if (waitingForWhatsAppMessage && activeWhatsAppContact != null && !looksLikeQuestion) {
                    prefillWhatsAppChatMessage(trimmed)
                    return
                }
            }
        }

        val online = isNetworkAvailable(context)
        when (val route = VoiceRouter.routeUserSpeech(rawText, isOnline = online, context = localConvContext)) {
            is RouteResult.LocalCommands -> {
                commandQueue.clear()
                commandQueue.addAll(route.commands)
                processNextQueuedCommand()
            }

            is RouteResult.OfflineChatUnavailable -> {
                speak(route.politeTeluguReply, addToChat = true, mood = detectedMood, allowCloudTts = false)
            }

            is RouteResult.NeedsAi -> {
                if (detectedMood == UserMood.LONELY) {
                    showLonelyCard = true
                }
                if (!onlineAiConsentGiven) {
                    pendingAiQuestion = route.userSentence
                    showOnlineAiConsent = true
                    speak("సాధారణ ప్రశ్నలకు సమాధానం చెప్పడానికి ఒక్కసారి అనుమతి ఇవ్వండి అండీ.")
                    return
                }
                runAiQuery(route.userSentence, detectedMood)
            }
        }
    }

    fun tryInstantPartialQuickCommand(rawPartial: String): Boolean {
        val svc = AiraPointerService.instance ?: return false
        val lower = rawPartial.trim().lowercase(Locale.ROOT).replace(Regex("[.,!?]+$"), "").trim()
        if (lower.isEmpty() || lower.length > 26) return false
        val quickAct: Pair<String, String>? = when (lower) {
            "go back", "back", "venakki", "back vellu", "వెనక్కి" -> "back" to ""
            "go home", "home screen", "home ki vellu", "హోమ్" -> "home" to ""
            "scroll down", "swipe up", "next reel", "next video", "kindiki", "kindiki scroll", "కిందికి" -> "scroll_down" to ""
            "scroll up", "swipe down", "previous reel", "paiki", "paiki scroll", "పైకి" -> "scroll_up" to ""
            "pause", "pause music", "pause song", "stop music", "pata aapu", "పాజ్" -> "media_pause" to ""
            "next song", "skip song", "next track" -> "media_next" to ""
            "previous song", "prev song" -> "media_prev" to ""
            "volume up", "louder", "sound penchu", "volume penchu" -> "volume_up" to ""
            "volume down", "quieter", "lower volume", "sound tagginchu", "volume tagginchu" -> "volume_down" to ""
            "close app", "close this app", "app close chey", "idi close chey" -> "close_app" to ""
            "take screenshot", "screenshot", "screenshot teeyi" -> "screenshot" to ""
            else -> null
        }
        if (quickAct != null) {
            Thread { svc.executeAction(quickAct.first, quickAct.second) }.start()
            svc.showStatusPill("Done", android.graphics.Color.parseColor("#34D399"))
            AiraSafety.logActivity("⚡ Instant Partial: ${quickAct.first}")
            return true
        }
        return false
    }

    fun tryLocalTurboFastPath(rawText: String): Boolean {
        if (AiraSafety.isPhoneLocked(context)) return false
        val svc = AiraPointerService.instance ?: return false
        val lower = rawText.trim().lowercase(Locale.ROOT).replace(Regex("[.,!?]+$"), "").trim()
        if (lower.isEmpty()) return false

        // 0. Zero-LLM Torch on/off (uses cached camera ID)
        if (lower in setOf("torch on", "turn on torch", "flashlight on", "light on", "టార్చ్ ఆన్", "టార్చ్ ఆన్ చేయి", "లైట్ ఆన్")) {
            AiChatHelper.cancelActiveStream()
            toggleTorch(context, true) { }
            svc.showStatusPill("Torch ON", android.graphics.Color.parseColor("#34D399"))
            return true
        }
        if (lower in setOf("torch off", "turn off torch", "flashlight off", "light off", "టార్చ్ ఆఫ్", "టార్చ్ ఆఫ్ చేయి", "లైట్ ఆఫ్")) {
            AiChatHelper.cancelActiveStream()
            toggleTorch(context, false) { }
            svc.showStatusPill("Torch OFF", android.graphics.Color.parseColor("#34D399"))
            return true
        }

        // 0b. Zero-LLM Call (ALWAYS asks confirmation via pendingAction!)
        val callTarget = when {
            lower.startsWith("call ") && lower.length <= 36 -> lower.removePrefix("call ").trim()
            lower.endsWith(" ki call chey") -> lower.removeSuffix(" ki call chey").trim()
            lower.endsWith(" ki call cheyyi") -> lower.removeSuffix(" ki call cheyyi").trim()
            lower.endsWith(" కి కాల్ చేయి") -> lower.removeSuffix(" కి కాల్ చేయి").trim()
            else -> null
        }
        if (!callTarget.isNullOrBlank() && !callTarget.contains("112") && !callTarget.contains("emergency")) {
            val matches = findContacts(context, callTarget)
            if (matches.size == 1) {
                AiChatHelper.cancelActiveStream()
                val c = matches[0]
                pendingAction = PendingAction.MakeCall(c)
                speak("${c.name} ki call cheyamantara? Sare leda vaddu ani cheppandi.", addToChat = true, allowCloudTts = true)
                return true
            }
        }

        // 0c. Zero-LLM "WhatsApp lo <name> chat open chey"
        val waPfx = listOf("whatsapp lo ", "వాట్సాప్ లో ").firstOrNull { lower.startsWith(it) }
        val waSfx = listOf(" chat open chey", " chat open cheyyi", " chat open", " open chey", " open cheyyi", " ఓపెన్ చేయి").firstOrNull { lower.endsWith(it) }
        if (waPfx != null && waSfx != null && lower.length > waPfx.length + waSfx.length) {
            val person = lower.removePrefix(waPfx).removeSuffix(waSfx).trim()
            if (person.length in 2..28) {
                val matches = findContacts(context, person)
                if (matches.size == 1) {
                    AiChatHelper.cancelActiveStream()
                    val c = matches[0]
                    val digits = c.phone.filter { it.isDigit() }.let { if (it.length == 10) "91$it" else it }
                    val waLink = "https:" + "//" + "wa.me/" + digits
                    Thread { openWhatsAppUri(context, waLink) }.start()
                    svc.showStatusPill("WhatsApp: ${c.name}", android.graphics.Color.parseColor("#34D399"))
                    return true
                }
            }
        }

        // 0d. Zero-LLM "<name> ki <msg> message pettu" (opens chat with text pre-filled ONLY — user taps Send!)
        val msgSfx = listOf(" ani message pettu", " message pettu", " ani message pampu", " message pampu", " మెసేజ్ పెట్టు").firstOrNull { lower.endsWith(it) }
        if (msgSfx != null) {
            val beforeSfx = lower.removeSuffix(msgSfx).trim()
            val kiSep = listOf(" ki ", " కి ").firstOrNull { beforeSfx.contains(it) }
            if (kiSep != null) {
                val idx = beforeSfx.indexOf(kiSep)
                val person = beforeSfx.substring(0, idx).trim()
                val body = beforeSfx.substring(idx + kiSep.length).trim()
                if (person.length in 2..28 && body.isNotEmpty()) {
                    val matches = findContacts(context, person)
                    if (matches.size == 1) {
                        AiChatHelper.cancelActiveStream()
                        val c = matches[0]
                        val digits = c.phone.filter { it.isDigit() }.let { if (it.length == 10) "91$it" else it }
                        val enc = Uri.encode(body)
                        val waLink = "https:" + "//" + "wa.me/" + digits + "?text=" + enc
                        Thread { openWhatsAppUri(context, waLink) }.start()
                        svc.showStatusPill("Typed for ${c.name} (tap Send)", android.graphics.Color.parseColor("#34D399"))
                        return true
                    }
                }
            }
        }

        // 0e. Zero-LLM YouTube direct search ("youtube lo <query> search chey / pettu")
        val ytPfx = listOf("youtube lo ", "యూట్యూబ్ లో ", "search youtube for ", "youtube search ").firstOrNull { lower.startsWith(it) }
        if (ytPfx != null && lower.length > ytPfx.length + 2) {
            var q = lower.removePrefix(ytPfx).trim()
            for (sfx in listOf(" search chey", " search cheyyi", " pettu", " play chey", " play cheyyi", " chupinchu", " సెర్చ్ చేయి", " పెట్టు", " ప్లే చేయి")) {
                if (q.endsWith(sfx)) { q = q.removeSuffix(sfx).trim(); break }
            }
            if (q.isNotBlank() && q !in setOf("manchi movie", "good song", "manchi pata", "good movie", "manchi video")) {
                AiChatHelper.cancelActiveStream()
                val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra("query", q)
                }
                val launched = svc.launchIntentSafely(ytIntent) || svc.launchIntentSafely(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https:" + "//" + "www.youtube.com/results?search_query=" + Uri.encode(q)))
                )
                if (launched) {
                    svc.showStatusPill("YouTube: $q", android.graphics.Color.parseColor("#34D399"))
                    return true
                }
            }
        }

        // 0f. Zero-LLM Google Maps direct search ("maps lo <place> chupinchu")
        val mapPfx = listOf("maps lo ", "google maps lo ", "మ్యాప్స్ లో ", "navigate to ").firstOrNull { lower.startsWith(it) }
        if (mapPfx != null && lower.length > mapPfx.length + 2) {
            var place = lower.removePrefix(mapPfx).trim()
            for (sfx in listOf(" chupinchu", " search chey", " search cheyyi", " pettu", " open chey", " చూపించు", " సెర్చ్ చేయి")) {
                if (place.endsWith(sfx)) { place = place.removeSuffix(sfx).trim(); break }
            }
            if (place.isNotBlank()) {
                AiChatHelper.cancelActiveStream()
                val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))).apply {
                    setPackage("com.google.android.apps.maps")
                }
                val launched = svc.launchIntentSafely(mapIntent) || svc.launchIntentSafely(
                    Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))
                )
                if (launched) {
                    svc.showStatusPill("Maps: $place", android.graphics.Color.parseColor("#34D399"))
                    return true
                }
            }
        }

        val directAct: Pair<String, String>? = when {
            lower in listOf("pause", "pause song", "pause music", "pause the song", "pause it", "stop song", "stop music", "pata aapu", "పాజ్", "పాట ఆపు") -> "media_pause" to ""
            lower in listOf("resume", "resume song", "resume music", "continue song", "play song", "unpause", "malli play chey", "మళ్ళీ ప్లే చేయి") -> "media_play" to ""
            lower in listOf("next song", "skip song", "skip", "next track", "next pata", "నెక్స్ట్ సాంగ్", "తర్వాత పాట") -> "media_next" to ""
            lower in listOf("previous song", "prev song", "last song", "previous track", "ముందు పాట") -> "media_prev" to ""
            lower in listOf("volume up", "increase volume", "louder", "sound penchu", "volume penchu", "సౌండ్ పెంచు") -> "volume_up" to ""
            lower in listOf("volume down", "decrease volume", "quieter", "lower volume", "sound tagginchu", "volume tagginchu", "సౌండ్ తగ్గించు") -> "volume_down" to ""
            lower in listOf("mute", "unmute", "మ్యూట్") -> "volume_mute" to ""
            lower in listOf("scroll", "scroll down", "down", "swipe up", "next reel", "next video", "scroll again", "kindiki", "kindiki scroll", "kindiki scroll chey", "కిందికి స్క్రోల్", "కిందికి") -> "scroll_down" to ""
            lower in listOf("scroll up", "up", "swipe down", "previous reel", "paiki", "paiki scroll", "paiki scroll chey", "పైకి స్క్రోల్", "పైకి") -> "scroll_up" to ""
            lower in listOf("scroll left", "swipe left") -> "scroll_left" to ""
            lower in listOf("scroll right", "swipe right") -> "scroll_right" to ""
            lower in listOf("go home", "home", "home screen", "home ki vellu", "హోమ్") -> "home" to ""
            lower in listOf("go back", "back", "venakki", "back vellu", "back po", "వెనక్కి") -> "back" to ""
            lower in listOf("backspace", "press backspace", "delete", "delete letter", "erase", "బ్యాక్‌స్పెస్", "డిలీట్") -> "backspace" to "1"
            lower in listOf("delete word", "delete last word", "పదం తీసేయి") -> "delete_word" to ""
            lower in listOf("clear text", "delete all", "clear all", "మొత్తం తీసేయి") -> "clear_text" to ""
            lower in listOf("copy", "copy text", "కాపీ") -> "copy_text" to ""
            lower in listOf("paste", "paste text", "పేస్ట్") -> "paste_text" to ""
            lower in listOf("hide keyboard", "close keyboard", "కీబోర్డ్ మూసేయి") -> "hide_keyboard" to ""
            lower in listOf("screenshot", "take screenshot", "take a screenshot", "screenshot teeyi", "స్క్రీన్‌షాట్", "స్క్రీన్‌షాట్ తీయి") -> "screenshot" to ""
            lower in listOf("notifications", "open notifications", "నోటిఫికేషన్లు") -> "notifications" to ""
            lower in listOf("quick settings", "control center", "క్విక్ సెట్టింగ్స్") -> "quick_settings" to ""
            lower in listOf("lock phone", "lock screen", "phone lock chey", "ఫోన్ లాక్ చేయి") -> "lock_screen" to ""
            lower in listOf("close app", "close this app", "close it", "exit", "exit app", "app close chey", "idi close chey", "మూసేయి") -> "close_app" to ""
            lower in listOf("double tap", "like post", "like this", "like kottu", "లైక్ కొట్టు") -> "double_tap" to ""
            lower in listOf("zoom in", "జూమ్ ఇన్") -> "zoom_in" to ""
            lower in listOf("zoom out", "జూమ్ అవుట్") -> "zoom_out" to ""
            lower in listOf("silent mode", "సైలెంట్ మోడ్") -> "ringer_silent" to ""
            lower in listOf("vibrate mode", "వైబ్రేట్ మోడ్") -> "ringer_vibrate" to ""
            lower in listOf("normal mode", "నార్మల్ మోడ్") -> "ringer_normal" to ""
            listOf("click photo", "take photo", "take a photo", "take picture", "capture", "photo teeyi", "ఫోటో తీయి").any { lower == it || lower.contains(it) } && lower.length <= 30 -> "take_photo" to ""
            lower in listOf("open photo", "view photo", "last photo", "ఫోటో చూపించు") -> "open_last_photo" to ""
            listOf("switch camera", "flip camera", "selfie camera", "front camera", "సెల్ఫీ కెమెరా").any { lower == it } -> "switch_camera" to ""
            else -> null
        }
        if (directAct != null) {
            Thread { svc.executeAction(directAct.first, directAct.second) }.start()
            AiraSafety.logActivity("⚡ Turbo FastPath: ${directAct.first}")
            return true
        }

        // Plain "open <app>" or "search <query> on <app>" (~20ms, zero LLM!)
        val guards = listOf(" and ", " then ", " after ", " send ", " message ", " call ", " tell ", " book ", " buy ", " pay ", " order ", " tarvata ", " pampu ")
        val padded = " $lower "
        if (lower.length in 5..64 && guards.none { padded.contains(it) }) {
            var cleaned = lower
            for (pfx in listOf("please ", "hey aira ", "aira ", "ok ", "okay ")) {
                if (cleaned.startsWith(pfx)) cleaned = cleaned.removePrefix(pfx).trim()
            }
            val blocked = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending", "bank", "upi")
            val notApp = setOf("this", "that", "it", "here", "the", "photo", "notifications", "settings")
            val openPfx = listOf("open ", "launch ", "start ")
            val openSfx = listOf(" open chey", " open cheyyi", " open cheyandi", " open cheyu", " open chesey", " open cheseyi", " teruvu", " teravu", " ఓపెన్ చేయి", " ఓపెన్ చెయ్యి")
            val appName = (openPfx.firstOrNull { cleaned.startsWith(it) }?.let { cleaned.removePrefix(it).trim() }
                ?: openSfx.firstOrNull { cleaned.endsWith(it) }?.let { cleaned.removeSuffix(it).trim() })
                ?.removeSuffix(" app")?.trim()
            if (appName != null && appName.length in 2..24 && appName.split(" ").size <= 3 && appName !in notApp && blocked.none { appName.contains(it) }) {
                Thread {
                    val (opened, _) = openAppSafely(context, appName, safeModeEnabled) { }
                    if (opened) svc.showStatusPill("Opened $appName", android.graphics.Color.parseColor("#34D399"))
                }.start()
                AiraSafety.logActivity("⚡ Turbo Open: $appName")
                return true
            }
            val searchPfx = listOf("search for ", "search ", "find ")
            val mPfx = searchPfx.firstOrNull { cleaned.startsWith(it) }
            var appAndQuery: Pair<String, String>? = null
            if (mPfx != null) {
                val rest = cleaned.removePrefix(mPfx).trim()
                val sep = listOf(" on ", " in ").firstOrNull { rest.contains(it) }
                if (sep != null) {
                    val idx = rest.lastIndexOf(sep)
                    val q = rest.substring(0, idx).trim()
                    val a = rest.substring(idx + sep.length).removeSuffix(" app").trim()
                    if (q.length in 2..34 && a.length in 2..20 && a !in notApp && blocked.none { a.contains(it) }) {
                        appAndQuery = a to q
                    }
                }
            } else {
                val teSfx = listOf(" search chey", " search cheyyi", " search cheyandi", " search cheyu", " pettu", " chudu", " vetuku", " సెర్చ్ చేయి", " సెర్చ్ చెయ్యి")
                val mSfx = teSfx.firstOrNull { cleaned.endsWith(it) }
                if (mSfx != null) {
                    val body = cleaned.removeSuffix(mSfx).trim()
                    val loSep = listOf(" lo ", " లో ").firstOrNull { body.contains(it) }
                    if (loSep != null) {
                        val idx = body.indexOf(loSep)
                        val a = body.substring(0, idx).trim()
                        val q = body.substring(idx + loSep.length).trim()
                        if (a.length in 2..20 && q.length in 2..34 && a !in notApp && blocked.none { a.contains(it) }) {
                            appAndQuery = a to q
                        }
                    }
                }
            }
            if (appAndQuery != null) {
                val (appT, qT) = appAndQuery
                val vagueQueries = listOf("manchi movie", "good movie", "best movie", "manchi song", "good song", "best song", "nice movie", "nice song")
                if (vagueQueries.any { qT.contains(it) }) return false
                Thread {
                    val (opened, _) = openAppSafely(context, appT, safeModeEnabled) { }
                    if (opened) {
                        try { Thread.sleep(580L) } catch (_: InterruptedException) {}
                        svc.executeAction("type_and_enter", qT)
                    }
                }.start()
                AiraSafety.logActivity("⚡ Turbo Search: $appT -> $qT")
                return true
            }
        }
        return false
    }

    fun runUnifiedMission(wavBytes: ByteArray?, textGoal: String?) {
        val svc = AiraPointerService.instance
        if (svc == null) {
            speak("Please turn on Aira Screen Control in Accessibility settings.", addToChat = true, allowCloudTts = false)
            if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
            if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
            return
        }
        val keyNow = AiraByokPrefs.getUserApiKey(context).trim()
        if (keyNow.length < 10) {
            speak("Please paste your free Gemini API key in Settings.", addToChat = true, allowCloudTts = false)
            if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
            if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
            return
        }
        AiChatHelper.directApiKey = keyNow

        // SpaceJump-speed 20ms zero-LLM local Fast-Path (works for BOTH voice text & typed text!)
        if (wavBytes == null && !textGoal.isNullOrBlank()) {
            chatMessages.add(ChatTurn(isUser = true, text = textGoal.trim()))
            if (tryLocalTurboFastPath(textGoal.trim())) {
                AiChatHelper.cancelActiveStream()
                statusText = "Done"
                return
            }
        }

        silentFastSpeech.setPaused(true)
        silentVadEngine.setPaused(true)
        isListening = false
        turboMissionRunning = true
        isThinkingAi = true
        statusText = "Thinking..."
        svc.showStatusPill("Working...", android.graphics.Color.parseColor("#60A5FA"))

        Thread {
            val history = mutableListOf<String>()
            var resolvedGoal = textGoal?.trim().orEmpty()
            var spokenReply: String? = null
            var alreadySpokeInStream = false
            var didAnyPhoneAction = false
            var pendingLookJpeg: ByteArray? = null
            try {
                for (round in 1..12) {
                    if (!turboMissionRunning) break
                    val settle = if (round == 1) 0L else 110L
                    val screenMap = svc.captureQuickScreenSnapshot(settleMs = settle, maxChars = 2200)
                    val roundJpeg = pendingLookJpeg
                    pendingLookJpeg = null
                    var roundNeedsNext = false
                    var roundErr: String? = null
                    var movesInRound = 0
                    var didSearchEnter = false
                    var didSimpleOpen = false

                    val chatCtxSnapshot = chatMessages.takeLast(4).joinToString("\n") { turn ->
                        (if (turn.isUser) "User: " else "Aira: ") + turn.text.take(90)
                    }
                    AiChatHelper.streamAudioOrTextPlan(
                        wavBytes = if (round == 1) wavBytes else null,
                        textGoal = if (round == 1 && wavBytes != null) null else resolvedGoal.ifBlank { "Continue the user's request" },
                        screenMap = screenMap,
                        historySteps = history,
                        screenshotJpeg = roundJpeg,
                        recentChatContext = chatCtxSnapshot,
                        onMove = { act, tgt ->
                            if (!turboMissionRunning) return@streamAudioOrTextPlan
                            if (act == "heard") {
                                AiraLatencyTracker.mark("4_heard_transcript", tgt)
                                if (tgt.isNotBlank()) {
                                    resolvedGoal = tgt
                                    mainHandler.post {
                                        chatMessages.add(ChatTurn(isUser = true, text = tgt))
                                    }
                                }
                                return@streamAudioOrTextPlan
                            }
                            movesInRound++
                            if (round == 1 && movesInRound == 1) {
                                AiraLatencyTracker.mark("5_first_move", "$act:$tgt")
                            }
                            when (act) {
                                "open_app" -> {
                                    didAnyPhoneAction = true
                                    val blocked = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending")
                                    if (blocked.any { tgt.lowercase().contains(it) }) {
                                        spokenReply = "Banking and payment apps require manual tap."
                                        history.add("open_app($tgt)=blocked")
                                    } else {
                                        val beforeOpenMs = System.currentTimeMillis()
                                        val (opened, _) = openAppSafely(context, tgt, safeModeEnabled) { }
                                        if (opened) {
                                            didSimpleOpen = true
                                            if (!AiraLatencyTracker.firstActionLogged) {
                                                AiraLatencyTracker.firstActionLogged = true
                                                val totalMs = AiraLatencyTracker.mark("6_first_action_executed", "open_app:$tgt")
                                                mainHandler.post { lastActionLatencyMs = totalMs }
                                                svc.showStatusPill("Opened $tgt ⚡${totalMs}ms", android.graphics.Color.parseColor("#34D399"))
                                            } else {
                                                svc.showStatusPill("Opened $tgt", android.graphics.Color.parseColor("#34D399"))
                                            }
                                            svc.waitForScreenChange(sinceMs = beforeOpenMs, minWaitMs = 90L, maxWaitMs = 750L)
                                        }
                                        history.add("open_app($tgt)=${if (opened) "ok" else "fail"}")
                                    }
                                }
                                "look" -> {
                                    pendingLookJpeg = svc.captureSafeScreenJpeg()
                                    if (pendingLookJpeg != null) {
                                        roundNeedsNext = true
                                        history.add("look=ok")
                                    } else {
                                        history.add("look=unavailable")
                                    }
                                }
                                "say" -> {
                                    val cleanSay = tgt.trim()
                                    val isFiller = cleanSay.lowercase().replace(".", "") in setOf("done", "ok", "okay", "completed")
                                    if (cleanSay.isNotBlank() && !isFiller) {
                                        spokenReply = cleanSay
                                        if (!alreadySpokeInStream) {
                                            alreadySpokeInStream = true
                                            mainHandler.post {
                                                statusText = cleanSay
                                                speak(cleanSay, addToChat = true, allowCloudTts = true)
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    didAnyPhoneAction = true
                                    val beforeActMs = System.currentTimeMillis()
                                    val (ok, _) = svc.executeAction(act, tgt)
                                    history.add("$act($tgt)=${if (ok) "ok" else "fail"}")
                                    if (ok) {
                                        if (!AiraLatencyTracker.firstActionLogged) {
                                            AiraLatencyTracker.firstActionLogged = true
                                            val totalMs = AiraLatencyTracker.mark("6_first_action_executed", "$act:$tgt")
                                            mainHandler.post { lastActionLatencyMs = totalMs }
                                            svc.showStatusPill("⚡ ${totalMs}ms", android.graphics.Color.parseColor("#34D399"))
                                        }
                                        if (act == "type_and_enter") didSearchEnter = true
                                        svc.waitForScreenChange(sinceMs = beforeActMs, minWaitMs = 45L, maxWaitMs = 420L)
                                    } else if (pendingLookJpeg == null && act in setOf("tap_element", "tap_xy", "long_press", "long_press_xy", "type_and_enter")) {
                                        // Skydive-style Auto-Vision Fallback: when a blind tap fails, safely capture screen so next round sees exact coordinates
                                        pendingLookJpeg = svc.captureSafeScreenJpeg()
                                        if (pendingLookJpeg != null) {
                                            roundNeedsNext = true
                                            history.add("auto_look_after_fail=ok")
                                        }
                                    }
                                }
                            }
                        },
                        onComplete = { needsNext, err ->
                            roundNeedsNext = needsNext
                            roundErr = err
                        }
                    )
                    if (roundErr != null) {
                        spokenReply = roundErr
                        break
                    }
                    // SpaceJump Early-Stop: stop right away once search results appear or a single open completes
                    val goalLower = resolvedGoal.lowercase()
                    val needsFollowUpTap = listOf("play", "tap", "click", "open first", "first", "second", "send", "message", "buy", "order", "book", "download", "add").any { goalLower.contains(it) }
                    if (didSearchEnter && !needsFollowUpTap) break
                    if (didSimpleOpen && movesInRound == 1 && goalLower.isNotBlank() && goalLower.split(" ").size <= 4 && !needsFollowUpTap && !goalLower.contains("search") && !goalLower.contains("lo ") && !goalLower.contains("and") && !goalLower.contains("then")) break
                    if (!roundNeedsNext || movesInRound == 0) break
                }
            } finally {
                mainHandler.post {
                    turboMissionRunning = false
                    isThinkingAi = false
                    lastSpeechTimeMs = System.currentTimeMillis()
                    if (didAnyPhoneAction) {
                        svc.showStatusPill("Done", android.graphics.Color.parseColor("#34D399"))
                    }
                    val cleanReply = spokenReply?.trim()
                    val isFillerDone = cleanReply != null && cleanReply.lowercase().replace(".", "") in setOf("done", "ok", "okay", "completed")
                    val finalSay = if (isFillerDone) null else cleanReply
                    if (!finalSay.isNullOrBlank() && !alreadySpokeInStream) {
                        statusText = finalSay
                        speak(finalSay, addToChat = true, allowCloudTts = true)
                    } else if (!alreadySpokeInStream && (silentFastSpeech.isRunning() || silentVadEngine.isRunning())) {
                        statusText = "Listening..."
                        isListening = true
                        if (silentFastSpeech.isRunning()) silentFastSpeech.setPaused(false)
                        if (silentVadEngine.isRunning()) silentVadEngine.setPaused(false)
                    }
                }
            }
        }.start()
    }

    fun startSilentVoiceAgent() {
        val keyNow = AiraByokPrefs.getUserApiKey(context).trim()
        if (keyNow.length < 10) {
            showStartupSetupDialog = true
            return
        }
        AiChatHelper.directApiKey = keyNow
        AiChatHelper.warmConnection()
        if (LocalVoiceCache.getCachedPcmBytes(context, "Done") == null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val res = AiChatHelper.previewVoice("Done", selectedVoiceName, "CALM")
                    if (res is AiResult.Success && res.audioBase64.isNotEmpty()) {
                        val pcm = Base64.decode(res.audioBase64, Base64.DEFAULT)
                        if (pcm.size > 100) LocalVoiceCache.savePcmBytes(context, "Done", pcm)
                    }
                } catch (_: Exception) { }
            }
        }
        stopAllAudio()
        liveManager.disconnect()
        lastSpeechTimeMs = System.currentTimeMillis()
        handsFreeActive = true
        isMuted = false
        isListening = true
        statusText = "Listening..."
        try {
            HandsFreeMicService.start(context)
            micServiceStarted = true
        } catch (_: Exception) { }
        AiraPointerService.onStopAgentClicked = {
            mainHandler.post { endConversation() }
        }
        AiraPointerService.instance?.showStatusPill("Listening", android.graphics.Color.parseColor("#60A5FA"))
        silentFastSpeech.stop()
        // 100% beep-free AudioRecord VAD (same zero-beep foundation as SpaceJump Build 139 MicFrames + GeminiEar)
        silentVadEngine.start(
            onRmsLevel = { lvl -> voiceRmsLevel = lvl },
            onSpeechStart = {
                lastSpeechTimeMs = System.currentTimeMillis()
                isListening = true
                statusText = "Hearing you..."
                AiChatHelper.warmConnection()
            },
            onSpeechClipReady = { wavBytes ->
                lastSpeechTimeMs = System.currentTimeMillis()
                runUnifiedMission(wavBytes = wavBytes, textGoal = null)
            },
            onError = { errMsg ->
                isListening = false
                handsFreeActive = false
                statusText = errMsg
            }
        )
    }

    fun runTurboMission(goalText: String) {
        val cleanGoal = goalText.trim()
        if (cleanGoal.isEmpty()) return
        chatMessages.add(ChatTurn(isUser = true, text = cleanGoal))

        if (cleanGoal.lowercase(Locale.ROOT) in listOf("stop", "cancel", "ఆగు", "ఆపు", "stop it")) {
            endConversation()
            return
        }

        // 1. Instant 15ms Zero-LLM Fast-Path
        if (tryLocalTurboFastPath(cleanGoal)) {
            statusText = "Done"
            if (handsFreeActive && !isMuted) {
                mainHandler.postDelayed({
                    if (handsFreeActive && !isMuted && !isListening && !turboMissionRunning) {
                        startListeningRef?.invoke()
                    }
                }, 420L)
            }
            return
        }

        // 2. Streaming Multi-Move Turbo Planner (SpaceJump-style, 100% Free Gemini Flash-Lite)
        val svc = AiraPointerService.instance
        if (svc == null) {
            speak("Please turn on Aira Screen Control in Accessibility settings.", addToChat = true)
            return
        }
        AiChatHelper.directApiKey = AiraByokPrefs.getUserApiKey(context)
        turboMissionRunning = true
        isThinkingAi = true
        statusText = "Working..."
        svc.showStatusPill("⚡ Working...", android.graphics.Color.parseColor("#60A5FA"))

        Thread {
            val history = mutableListOf<String>()
            var spokenReply: String? = null
            try {
                for (round in 1..6) {
                    if (!turboMissionRunning) break
                    val settle = if (round == 1) 0L else 240L
                    val screenMap = svc.captureQuickScreenSnapshot(settleMs = settle, maxChars = 950)
                    var roundNeedsNext = false
                    var roundErr: String? = null
                    var movesInRound = 0

                    AiChatHelper.streamTurboPlan(
                        goal = cleanGoal,
                        screenMap = screenMap,
                        historySteps = history,
                        onMove = { act, tgt ->
                            if (!turboMissionRunning) return@streamTurboPlan
                            movesInRound++
                            when (act) {
                                "open_app" -> {
                                    val blocked = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending")
                                    if (blocked.any { tgt.lowercase().contains(it) }) {
                                        spokenReply = "Payment apps require manual tap."
                                        history.add("open_app($tgt)=blocked")
                                    } else {
                                        val (opened, _) = openAppSafely(context, tgt, safeModeEnabled) { }
                                        if (opened) {
                                            svc.showStatusPill("Opened $tgt", android.graphics.Color.parseColor("#34D399"))
                                            try { Thread.sleep(360L) } catch (_: InterruptedException) {}
                                        }
                                        history.add("open_app($tgt)=${if (opened) "ok" else "fail"}")
                                    }
                                }
                                "say" -> {
                                    if (tgt.isNotBlank()) spokenReply = tgt
                                }
                                else -> {
                                    val (ok, _) = svc.executeAction(act, tgt)
                                    history.add("$act($tgt)=${if (ok) "ok" else "fail"}")
                                    if (ok) {
                                        try { Thread.sleep(140L) } catch (_: InterruptedException) {}
                                    }
                                }
                            }
                        },
                        onComplete = { needsNext, err ->
                            roundNeedsNext = needsNext
                            roundErr = err
                        }
                    )
                    if (roundErr != null) {
                        spokenReply = "Network issue: $roundErr"
                        break
                    }
                    if (!roundNeedsNext || movesInRound == 0) break
                }
            } finally {
                mainHandler.post {
                    turboMissionRunning = false
                    isThinkingAi = false
                    svc.showStatusPill("Done", android.graphics.Color.parseColor("#34D399"))
                    val replyToSpeak = spokenReply
                    if (!replyToSpeak.isNullOrBlank()) {
                        statusText = replyToSpeak
                        speak(replyToSpeak, addToChat = true, allowCloudTts = false)
                    } else {
                        statusText = "Done"
                        if (handsFreeActive && !isMuted) {
                            mainHandler.postDelayed({
                                if (handsFreeActive && !isMuted && !isListening && !turboMissionRunning) {
                                    startListeningRef?.invoke()
                                }
                            }, 500L)
                        }
                    }
                }
            }
        }.start()
    }

    fun matchSafeEarlyPartial(rawText: String): Pair<String, String>? {
        if (pendingAction != null || AiraSafety.isPhoneLocked(context)) return null
        val lower = rawText.trim().lowercase(Locale.ROOT).replace(Regex("[.,!?]+$"), "").trim()
        if (lower.length < 4 || lower.length > 42) return null
        val forbidden = listOf("call", "alarm", "message", "sms", "whatsapp", "send", "pay", "buy", "order", "upi", "bank", "transfer", "కాల్", "అలారం", "మెసేజ్", "పంపు", "పే")
        val padded = " $lower "
        if (forbidden.any { padded.contains(" $it ") || lower.startsWith("$it ") }) return null

        val torchOn = setOf("torch on", "turn on torch", "flashlight on", "turn on flashlight", "light on", "టార్చ్ ఆన్", "టార్చ్ ఆన్ చేయి", "లైట్ ఆన్")
        val torchOff = setOf("torch off", "turn off torch", "flashlight off", "turn off flashlight", "light off", "టార్చ్ ఆఫ్", "టార్చ్ ఆఫ్ చేయి", "లైట్ ఆఫ్")
        if (lower in torchOn) return "torch_on" to ""
        if (lower in torchOff) return "torch_off" to ""

        val openPfx = listOf("open ", "launch ")
        val openSfx = listOf(" open chey", " open cheyyi", " open cheyandi", " ఓపెన్ చేయి", " ఓపెన్ చెయ్యి")
        val candidateRaw = openPfx.firstOrNull { lower.startsWith(it) }?.let { lower.removePrefix(it).trim() }
            ?: openSfx.firstOrNull { lower.endsWith(it) }?.let { lower.removeSuffix(it).trim() }
            ?: return null
        val cand = CommandHelper.teluguToEnglish(candidateRaw).lowercase(Locale.ROOT).removeSuffix(" app").trim()
        val blockedApps = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "bank", "upi")
        if (cand.isEmpty() || blockedApps.any { cand.contains(it) }) return null
        val exactApp = AiraDeviceCache.apps.firstOrNull { it.labelLow == cand }
        if (exactApp != null) return "open_app" to exactApp.label
        return null
    }

    fun startListening() {
        if (isMuted || liveVoiceActive) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            showMicConsent = true
            return
        }
        stopAllAudio()
        earlyExecRunnable?.let { mainHandler.removeCallbacks(it) }
        earlyExecRunnable = null
        earlyExecutedThisTurn = false
        lastPartialText = ""
        lastPartialTimeMs = 0L

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (turboCommandMode) "en-IN" else "te-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            if (offlineModeEnabled) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                voiceRmsLevel = 0.08f
                statusText = if (pendingAction != null) "సరే లేదా వద్దు అని చెప్పండి..." else "వింటున్నాను... మాట్లాడండి"
            }
            override fun onBeginningOfSpeech() {
                lastSpeechTimeMs = System.currentTimeMillis()
                emptyListenRetries = 0
            }
            override fun onRmsChanged(rmsdB: Float) {
                voiceRmsLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
                voiceRmsLevel = 0f
                speechEndTimeMs = System.currentTimeMillis()
                Log.d("AiraLatency", "End of speech detected")
            }
            override fun onError(error: Int) {
                earlyExecRunnable?.let { mainHandler.removeCallbacks(it) }
                earlyExecRunnable = null
                isListening = false
                voiceRmsLevel = 0f
                if ((error == 12 || error == 13) && offlineModeEnabled) {
                    offlineModeEnabled = false
                    prefs.edit().putBoolean("offline_speech_mode", false).apply()
                    speak("Telugu offline pack ledu. Offline mode off chesanu — Settings lo Telugu offline speech pack download cheyyandi.", addToChat = true, allowCloudTts = false)
                    return
                }
                emptyListenRetries++
                val canRetry = handsFreeActive && !liveVoiceActive && !isMuted && !isSpeaking && !isThinkingAi && emptyListenRetries <= 2
                if (canRetry) {
                    mainHandler.postDelayed({
                        if (handsFreeActive && !liveVoiceActive && !isMuted && !isListening && !isSpeaking && !isThinkingAi) {
                            startListeningRef?.invoke()
                        }
                    }, 1000L)
                } else {
                    handsFreeActive = false
                    statusText = "మాట్లాడటానికి గోళం నొక్కండి"
                }
            }
            override fun onResults(results: Bundle?) {
                earlyExecRunnable?.let { mainHandler.removeCallbacks(it) }
                earlyExecRunnable = null
                isListening = false
                voiceRmsLevel = 0f
                if (earlyExecutedThisTurn) {
                    earlyExecutedThisTurn = false
                    return
                }
                emptyListenRetries = 0
                sttDoneTimeMs = System.currentTimeMillis()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull().orEmpty()
                if (best.isNotEmpty()) {
                    if (lastPartialTimeMs > 0L) {
                        lastActionLatencyMs = (System.currentTimeMillis() - lastPartialTimeMs).coerceAtLeast(0L)
                    }
                    if (turboCommandMode) {
                        runTurboMission(best)
                    } else {
                        handleCommand(best)
                    }
                } else {
                    handsFreeActive = false
                    statusText = "మాట్లాడటానికి గోళం నొక్కండి"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (partial.isEmpty() || earlyExecutedThisTurn) return
                val now = System.currentTimeMillis()
                lastPartialTimeMs = now
                if (partial != lastPartialText) {
                    lastPartialText = partial
                    earlyExecRunnable?.let { mainHandler.removeCallbacks(it) }
                    earlyExecRunnable = null
                    val safeMatch = matchSafeEarlyPartial(partial)
                    if (safeMatch != null) {
                        val captured = partial
                        val task = Runnable {
                            if (!earlyExecutedThisTurn && lastPartialText == captured) {
                                earlyExecutedThisTurn = true
                                isListening = false
                                voiceRmsLevel = 0f
                                try { speechRecognizer.cancel() } catch (_: Exception) { }
                                lastActionLatencyMs = (System.currentTimeMillis() - lastPartialTimeMs).coerceAtLeast(0L)
                                when (safeMatch.first) {
                                    "torch_on" -> toggleTorch(context, true) { speak(it, addToChat = true) }
                                    "torch_off" -> toggleTorch(context, false) { speak(it, addToChat = true) }
                                    "open_app" -> openAppSafely(context, safeMatch.second, safeModeEnabled) { speak(it, addToChat = true) }
                                }
                            }
                        }
                        earlyExecRunnable = task
                        mainHandler.postDelayed(task, 350L)
                    }
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    LaunchedEffect(Unit) {
        AiraDeviceCache.warmAllAsync(context)
        startListeningRef = { startListening() }
    }

    DisposableEffect(Unit) {
        val stopReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                liveVoiceActive = false
                handsFreeActive = false
                isMuted = false
                emptyListenRetries = 0
                voiceRmsLevel = 0f
                micServiceStarted = false
                try { speechRecognizer.stopListening() } catch (_: Exception) { }
                isListening = false
                stopAllAudio()
                liveManager.disconnect()
                statusText = "నోటిఫికేషన్ ద్వారా ఆపబడింది."
            }
        }
        val wakeDetectedReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (!liveVoiceActive) {
                    startLiveCallRef?.invoke()
                }
            }
        }
        val wakeStoppedReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                alwaysListeningEnabled = false
                prefs.edit().putBoolean("always_listening_wake", false).apply()
            }
        }
        val floatingMicStoppedReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                floatingMicModeEnabled = false
                prefs.edit().putBoolean("floating_mic_mode", false).apply()
            }
        }
        ContextCompat.registerReceiver(
            context,
            stopReceiver,
            IntentFilter(HandsFreeMicService.ACTION_HANDSFREE_STOPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            wakeDetectedReceiver,
            IntentFilter(WakeWordService.ACTION_WAKE_WORD_DETECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            wakeStoppedReceiver,
            IntentFilter(WakeWordService.ACTION_WAKE_SERVICE_STOPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            floatingMicStoppedReceiver,
            IntentFilter(FloatingMicService.ACTION_FLOATING_MIC_STOPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val lifecycleOwner = context as? LifecycleOwner
        val resumeObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                setupRefreshTick++
            }
            if (event == Lifecycle.Event.ON_RESUME && floatingMicModeEnabled) {
                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                val hasOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
                if (hasMic && hasOverlay) {
                    try { FloatingMicService.start(context) } catch (_: Exception) { }
                }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(resumeObserver)
        onDispose {
            silentFastSpeech.stop()
            silentVadEngine.stop()
            liveVoiceActive = false
            handsFreeActive = false
            try { context.unregisterReceiver(stopReceiver) } catch (_: Exception) { }
            try { context.unregisterReceiver(wakeDetectedReceiver) } catch (_: Exception) { }
            try { context.unregisterReceiver(wakeStoppedReceiver) } catch (_: Exception) { }
            try { context.unregisterReceiver(floatingMicStoppedReceiver) } catch (_: Exception) { }
            try { lifecycleOwner?.lifecycle?.removeObserver(resumeObserver) } catch (_: Exception) { }
            if (micServiceStarted) {
                try { HandsFreeMicService.stop(context) } catch (_: Exception) { }
            }
            stopAllAudio()
            liveManager.disconnect()
            speechRecognizer.destroy()
            tts.shutdown()
        }
    }

    BackHandler(enabled = liveVoiceActive || handsFreeActive) {
        (context as? ComponentActivity)?.moveTaskToBack(true)
    }

    val orbState = when {
        isThinkingAi -> OrbState.THINKING
        isSpeaking -> OrbState.SPEAKING
        isListening -> OrbState.LISTENING
        else -> OrbState.IDLE
    }

    // Stage 34: Google Voice Access-style Mandatory Full-Screen Permission Gate
    val _gateTick = setupRefreshTick
    val gateMicOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val gateContactsOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    val gateCallOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val gateNotifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true
    val gateCoreOk = gateMicOk && gateContactsOk && gateCallOk && gateNotifOk
    val gateAccOk = AiraPointerService.instance != null && _gateTick >= 0
    val gateOverlayOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
    val gateKeyOk = AiraByokPrefs.hasUserApiKey(context) && _gateTick >= 0
    val allPermissionsReady = gateCoreOk && gateAccOk && gateOverlayOk && gateKeyOk

    if (!allPermissionsReady || showStartupSetupDialog) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFDF9F6),
                            Color(0xFFFAF2EE),
                            Color(0xFFF6ECE8)
                        )
                    )
                )
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Aira",
                fontSize = 42.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.5.sp,
                color = Color(0xFF1D2623)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "PERMISSIONS SETUP",
                fontSize = 10.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 2.4.sp,
                color = Color(0xFF565F5B)
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.width(26.dp).height(0.8.dp).background(Color(0xFFCDBCB2)))
                Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(Color(0xFFECA98B)))
                Box(modifier = Modifier.width(26.dp).height(0.8.dp).background(Color(0xFFCDBCB2)))
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Aira పని చేయడానికి క్రింది పర్మిషన్స్ అన్నీ ఆన్ చేయండి. అన్నీ ఆన్ అయిన వెంటనే యాప్ ఓపెన్ అవుతుంది.",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = Color(0xFF565F5B),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(0.92f)
            )
            Spacer(Modifier.height(20.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Step 1: Core Android Permissions
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (gateCoreOk) Color(0xE6ECFDF5) else Color(0xE6FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (gateCoreOk) Color(0xFFA7F3D0) else Color(0xFFEAD9CE),
                            RoundedCornerShape(20.dp)
                        )
                        .clickable(enabled = !gateCoreOk) { requestAllCorePermissionsUpfront() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "1. Mic, Contacts, Calls & Alerts",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF1D2623)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (gateCoreOk) "Allowed" else "వాయిస్, కాల్స్ & నోటిఫికేషన్ల కోసం అవసరం",
                                fontSize = 12.sp,
                                color = if (gateCoreOk) Color(0xFF059669) else Color(0xFF6B7280)
                            )
                        }
                        Text(
                            text = if (gateCoreOk) "✓" else "Allow",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (gateCoreOk) Color(0xFF059669) else Color(0xFFC26D4A)
                        )
                    }
                }

                // Step 2: Accessibility Screen Control (Voice Access style)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (gateAccOk) Color(0xE6ECFDF5) else Color(0xE6FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (gateAccOk) Color(0xFFA7F3D0) else Color(0xFFEAD9CE),
                            RoundedCornerShape(20.dp)
                        )
                        .clickable(enabled = !gateAccOk) {
                            try {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Exception) { }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "2. Screen Control (Accessibility)",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF1D2623)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (gateAccOk) "Active" else "Downloaded apps → Aira Screen Control ఆన్ చేయండి",
                                fontSize = 12.sp,
                                color = if (gateAccOk) Color(0xFF059669) else Color(0xFF6B7280)
                            )
                        }
                        Text(
                            text = if (gateAccOk) "✓" else "Turn On",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (gateAccOk) Color(0xFF059669) else Color(0xFFC26D4A)
                        )
                    }
                }

                // Step 3: Display Over Other Apps (Overlay)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (gateOverlayOk) Color(0xE6ECFDF5) else Color(0xE6FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (gateOverlayOk) Color(0xFFA7F3D0) else Color(0xFFEAD9CE),
                            RoundedCornerShape(20.dp)
                        )
                        .clickable(enabled = !gateOverlayOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            try {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            } catch (_: Exception) { }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "3. Display Over Other Apps",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF1D2623)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (gateOverlayOk) "Allowed" else "ఇతర యాప్స్ పై పని చేయడానికి Overlay ఆన్ చేయండి",
                                fontSize = 12.sp,
                                color = if (gateOverlayOk) Color(0xFF059669) else Color(0xFF6B7280)
                            )
                        }
                        Text(
                            text = if (gateOverlayOk) "✓" else "Turn On",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (gateOverlayOk) Color(0xFF059669) else Color(0xFFC26D4A)
                        )
                    }
                }

                // Step 4: Free Gemini API Key (Direct Mode — No Cloudflare Worker)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (gateKeyOk) Color(0xE6ECFDF5) else Color(0xE6FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            1.dp,
                            if (gateKeyOk) Color(0xFFA7F3D0) else Color(0xFFEAD9CE),
                            RoundedCornerShape(20.dp)
                        )
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "4. Free Gemini API Key",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF1D2623)
                            )
                            Text(
                                text = if (gateKeyOk) "✓ Saved" else "Required",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (gateKeyOk) Color(0xFF059669) else Color(0xFFC26D4A)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "మీ ఫ్రీ Gemini API key ఇక్కడ paste చేయండి (Cloudflare Worker అవసరం లేదు).",
                            fontSize = 11.sp,
                            color = Color(0xFF6B7280)
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = userGeminiApiKeyInput,
                            onValueChange = { userGeminiApiKeyInput = it },
                            placeholder = { Text("Paste AIza... key", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                val aiUrl = "https:" + "//" + "aistudio.google.com/apikey"
                                startIntentViaServiceOrContext(context, Intent(Intent.ACTION_VIEW, Uri.parse(aiUrl)))
                            }) {
                                Text("Get Free Key", fontSize = 12.sp, color = Color(0xFFC26D4A))
                            }
                            TextButton(onClick = {
                                val cleanK = userGeminiApiKeyInput.trim()
                                AiraByokPrefs.setUserApiKey(context, cleanK)
                                AiChatHelper.directApiKey = cleanK
                                setupRefreshTick++
                            }) {
                                Text("Save Key", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF059669))
                            }
                        }
                    }
                }

                // Optional: Background & Battery info
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0x99FFFFFF),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color(0xFFEFE4DC), RoundedCornerShape(20.dp))
                        .clickable {
                            try {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            } catch (_: Exception) { }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Optional: Battery & Autostart",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF4A524E)
                            )
                            Text(
                                text = "No restrictions & Autostart ఆన్ చేస్తే బ్యాక్‌గ్రౌండ్‌లో ఆగదు",
                                fontSize = 11.sp,
                                color = Color(0xFF78716C)
                            )
                        }
                        Text(
                            text = "Open",
                            fontSize = 12.sp,
                            color = Color(0xFF78716C)
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Smart Guided Primary Peach Pill Button (guides to next missing permission automatically)
            val nextButtonLabel = when {
                !gateCoreOk -> "Allow Core Permissions"
                !gateAccOk -> "Turn On Screen Control"
                !gateOverlayOk -> "Turn On Display Overlay"
                !gateKeyOk -> "Save Gemini API Key Above"
                else -> "Open Aira"
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .height(54.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFFFAD7C0))
                    .clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        when {
                            !gateCoreOk -> requestAllCorePermissionsUpfront()
                            !gateAccOk -> {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: Exception) { }
                            }
                            !gateOverlayOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                                try {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    context.startActivity(intent)
                                } catch (_: Exception) { }
                            }
                            else -> {
                                showStartupSetupDialog = false
                            }
                        }
                    }
            ) {
                Text(
                    text = nextButtonLabel,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF1F2623)
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFFFDF9F6),
                        Color(0xFFFAF2EE),
                        Color(0xFFF6ECE8)
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Minimal translucent top bar (Menu & Settings quietly tucked in corners)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    showMenuDialog = true
                },
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0x66FFFFFF))
            ) {
                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = Color(0xFF3A403D), modifier = Modifier.size(20.dp))
            }

            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    showSettingsDialog = true
                },
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0x66FFFFFF))
            ) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color(0xFF3A403D), modifier = Modifier.size(20.dp))
            }
        }

        Spacer(Modifier.height(10.dp))

        // Editorial minimal brand header (Lumi-inspired)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.clickable {
                titleTapCount++
                if (titleTapCount >= 5) {
                    titleTapCount = 0
                    showVoiceTestScreen = true
                }
            }
        ) {
            Text(
                text = "Aira",
                fontSize = 46.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.5.sp,
                color = Color(0xFF1D2623)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    isMuted -> "MIC MUTED"
                    isThinkingAi -> "THINKING"
                    isSpeaking -> "SPEAKING"
                    isListening || liveVoiceActive -> "LISTENING"
                    safeModeEnabled -> "KIDS SAFE MODE"
                    else -> "EXPERIENCE EFFORTLESS CALM"
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 2.4.sp,
                color = Color(0xFF565F5B)
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(26.dp)
                        .height(0.8.dp)
                        .background(Color(0xFFCDBCB2))
                )
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(
                            if (liveVoiceActive || isListening) Color(0xFF4ADE80)
                            else Color(0xFFECA98B)
                        )
                )
                Box(
                    modifier = Modifier
                        .width(26.dp)
                        .height(0.8.dp)
                        .background(Color(0xFFCDBCB2))
                )
            }
        }

        if (showCrisisCard || showLonelyCard || activeAlert != null || pendingAction != null || disambiguationContacts.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 210.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showCrisisCard) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFEF3C7))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("💛 మీరు ఒంటరిగా లేరు — సహాయం ఉంది", fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", "14416", null)))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("📞 Tele MANAS (14416)") }
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", "112", null)))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("🆘 Emergency (112)") }
                        }
                    }
                }

                if (showLonelyCard) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("👨‍👩‍👧 మీ కుటుంబ సభ్యులకు కాల్ చేద్దామా?", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(6.dp))
                            val sosFirst = AiraSafety.getSosNumbers(context).firstOrNull()
                            Button(onClick = {
                                showLonelyCard = false
                                val intent = if (sosFirst != null) {
                                    Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", sosFirst, null))
                                } else {
                                    Intent(Intent.ACTION_DIAL)
                                }
                                context.startActivity(intent)
                            }) { Text("📞 ఫ్యామిలీకి కాల్ చేయి") }
                        }
                    }
                }

                val alert = activeAlert
                if (alert != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFEE2E2))
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            when (alert) {
                                is AiraAlert.ScamWarning -> {
                                    Text("🚨 మోసం మెసేజ్ హెచ్చరిక!", fontWeight = FontWeight.Bold)
                                    Text("${alert.sender} నుండి అనుమానాస్పద మెసేజ్ వచ్చింది.")
                                    TextButton(onClick = { activeAlert = null }) { Text("సరే, తీసివేయి") }
                                }
                                is AiraAlert.OtpCallWarning -> {
                                    Text("🔐 ఓటీపీ రక్షణ హెచ్చరిక!", fontWeight = FontWeight.Bold)
                                    Text("కాల్ మధ్యలో ఓటీపీ వచ్చింది! ఎవ్వరికీ చెప్పకండి.")
                                    TextButton(onClick = { activeAlert = null }) { Text("సరే") }
                                }
                                is AiraAlert.DebitAlert -> {
                                    Text("💸 డబ్బు అలర్ట్: ${alert.amountText}", fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { activeAlert = null }) { Text("నేనే చేశాను") }
                                        Button(onClick = {
                                            activeAlert = null
                                            pendingAction = PendingAction.CallCyberCrime1930
                                            pendingPrompt = "1930 సైబర్ క్రైమ్‌కు కాల్ చేయాలా?"
                                            speak(pendingPrompt)
                                        }) { Text("1930 కాల్") }
                                    }
                                }
                            }
                        }
                    }
                }

                if (pendingAction != null) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(pendingPrompt, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(8.dp))
                            if (isCountingDown) {
                                Text("$countdownSeconds సెకన్లలో జరుగుతుంది...", fontWeight = FontWeight.Bold)
                                Button(onClick = {
                                    isCountingDown = false
                                    pendingAction = null
                                    countdownSeconds = 0
                                    speak(AiraPhrases.actionCancelled())
                                    if (commandQueue.isNotEmpty()) {
                                        mainHandler.postDelayed({ processNextQueuedCommand() }, 1000L)
                                    }
                                }) { Text("Cancel (రద్దు)") }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    OutlinedButton(onClick = {
                                        pendingAction = null
                                        speak(AiraPhrases.actionDeclined())
                                        if (commandQueue.isNotEmpty()) {
                                            mainHandler.postDelayed({ processNextQueuedCommand() }, 1000L)
                                        }
                                    }) { Text("Vaddu") }
                                    Button(onClick = { isCountingDown = true }) { Text("Sare") }
                                }
                            }
                        }
                    }
                }

                if (disambiguationContacts.isNotEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("ఎవరికి?", fontWeight = FontWeight.Bold)
                            disambiguationContacts.forEach { contact ->
                                val last4 = contact.phone.filter { it.isDigit() }.takeLast(4)
                                OutlinedButton(
                                    onClick = {
                                        val cmd = disambiguationCommand
                                        val liveType = disambiguationLiveType
                                        val liveMsg = disambiguationLiveMsg
                                        disambiguationContacts = emptyList()
                                        disambiguationCommand = null
                                        disambiguationLiveType = null
                                        disambiguationLiveMsg = ""
                                        localConvContext.updateContact(contact.name)
                                        val effectiveCmd = cmd?.command ?: liveType
                                        val effectiveMsg = cmd?.message ?: liveMsg
                                        when (effectiveCmd) {
                                            AllowedCommand.SEND_WHATSAPP -> {
                                                val msg = effectiveMsg.ifEmpty { "హాయ్" }
                                                pendingAction = PendingAction.SendWhatsApp(contact, msg)
                                                pendingPrompt = "${contact.name} ($last4) కి వాట్సాప్‌లో '$msg' పంపాలా?"
                                            }
                                            AllowedCommand.SEND_SMS -> {
                                                val msg = effectiveMsg.ifEmpty { "హాయ్" }
                                                pendingAction = PendingAction.SendSms(contact, msg)
                                                pendingPrompt = "${contact.name} ($last4) కి SMS '$msg' పంపాలా?"
                                            }
                                            else -> {
                                                pendingAction = PendingAction.MakeCall(contact)
                                                pendingPrompt = "${contact.name} ($last4) కి కాల్ చేయాలా?"
                                            }
                                        }
                                        speak(pendingPrompt)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("${contact.name} (****$last4)") }
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedAiraOrb(
                    state = orbState,
                    mood = currentMood,
                    rmsLevel = voiceRmsLevel,
                    enabled = !isThinkingAi,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (silentFastSpeech.isRunning() || silentVadEngine.isRunning() || handsFreeActive || liveVoiceActive) {
                            endConversation()
                        } else {
                            startSilentVoiceAgent()
                        }
                    }
                )

                val lastUserText = chatMessages.lastOrNull { it.isUser }?.text
                val lastAiText = if (subtitlesEnabled) chatMessages.lastOrNull { !it.isUser }?.text else null
                val liveStateLabel = when {
                    isThinkingAi -> "Thinking..."
                    isSpeaking -> "Speaking..."
                    isListening && statusText == "Hearing you..." -> "Hearing you..."
                    isListening || handsFreeActive || liveVoiceActive -> "Listening..."
                    else -> ""
                }
                if (liveStateLabel.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = liveStateLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFFB86B4B),
                        textAlign = TextAlign.Center
                    )
                }
                if (!lastUserText.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "You: $lastUserText",
                        fontSize = 12.sp,
                        color = Color(0xFF7B8580),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth(0.86f)
                    )
                }
                if (!lastAiText.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = lastAiText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 21.sp,
                        color = Color(0xFF1F2623),
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(0.88f)
                    )
                }
                if (lastActionLatencyMs >= 0L) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "⚡ ${lastActionLatencyMs} ms",
                        fontSize = 11.sp,
                        color = Color(0xFF7B8580)
                    )
                }
            }
        }

        // Collapsible clean text bar (hidden by default so screen stays spotless)
        if (showTypeBar) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .padding(bottom = 12.dp)
                    .height(50.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(Color(0xD9FFFFFF))
                    .border(1.dp, Color(0xFFEAD9CE), RoundedCornerShape(25.dp))
                    .padding(horizontal = 6.dp)
            ) {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        showQuickActionsDialog = true
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Quick Actions", tint = Color(0xFF565F5B), modifier = Modifier.size(20.dp))
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (textInput.isEmpty()) {
                        Text(
                            text = "Ask Aira anything...",
                            fontSize = 14.sp,
                            color = Color(0xFF9C948E)
                        )
                    }
                    BasicTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 14.sp, color = Color(0xFF1D2623)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (textInput.isNotBlank()) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            val q = textInput.trim()
                            textInput = ""
                            runUnifiedMission(wavBytes = null, textGoal = q)
                        },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(Icons.Default.Send, contentDescription = "Send", tint = Color(0xFFD98A6C), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        // Primary soft-peach pill button (Lumi-style)
        val isSessionRunning = silentFastSpeech.isRunning() || silentVadEngine.isRunning() || liveVoiceActive || handsFreeActive || isListening || turboMissionRunning
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .height(54.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(
                    if (isSessionRunning) Color(0xFFF6C4C4)
                    else Color(0xFFFAD7C0)
                )
                .clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isSessionRunning) {
                        endConversation()
                    } else {
                        startSilentVoiceAgent()
                    }
                }
        ) {
            Text(
                text = if (isSessionRunning) "Stop" else "Start Talking",
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.4.sp,
                color = Color(0xFF1F2623)
            )
        }

        Spacer(Modifier.height(14.dp))

        // Minimal secondary action link
        Text(
            text = if (showTypeBar) "Hide keyboard bar" else "Type a message",
            fontSize = 13.sp,
            fontWeight = FontWeight.Normal,
            color = Color(0xFF4A524E),
            modifier = Modifier
                .clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    showTypeBar = !showTypeBar
                }
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        Spacer(Modifier.height(8.dp))
    }

    if (showVoiceSettingsDialog) {
        val sampleLine = "నమస్కారం అండీ! నేను మీ ఐరాని, ఈ రోజు మీకు ఎలా సహాయం చేయగలను?"
        AlertDialog(
            onDismissRequest = {
                stopAllAudio()
                showVoiceSettingsDialog = false
            },
            title = { Text("🎙️ వాయిస్ సెట్టింగ్స్") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (voicePreviewStatus.isNotEmpty()) {
                        Text(voicePreviewStatus, fontSize = 12.sp, color = Color(0xFF7AA7C7))
                    }
                    AIRA_VOICE_OPTIONS.forEach { opt ->
                        val isSelected = selectedVoiceName == opt.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSelected) Color(0xFFE3EDF4) else Color(0xFFF3EFEA))
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) Color(0xFF7AA7C7) else Color(0xFFE2E9EF),
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedVoiceName = opt.id
                                    UsageQuotaManager.setSelectedVoice(context, opt.id)
                                    prefs.edit().putString("selected_gemini_voice", opt.id).apply()
                                    voicePreviewStatus = "${opt.label} సేవ్ అయింది"
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isSelected) "✓ ${opt.label}" else opt.label,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(opt.tag, fontSize = 11.sp, color = Color(0xFF78716C))
                            }
                            TextButton(
                                onClick = {
                                    if (!voiceTestLoading) {
                                        if (UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = false)) {
                                            voicePreviewStatus = "కోటా పరిమితి వల్ల Phone Soft Voice వినిపిస్తోంది"
                                            speak(sampleLine, addToChat = false, mood = UserMood.CALM, allowCloudTts = false)
                                        } else {
                                            voiceTestLoading = true
                                            voicePreviewStatus = "${opt.id} లోడ్ అవుతోంది..."
                                            scope.launch {
                                                UsageQuotaManager.recordTtsRequest(context)
                                                val res = withContext(Dispatchers.IO) {
                                                    AiChatHelper.previewVoice(sampleLine, opt.id)
                                                }
                                                voiceTestLoading = false
                                                when (res) {
                                                    is AiResult.Success -> {
                                                        voicePreviewStatus = "వినిపిస్తోంది: ${opt.label}"
                                                        speak(sampleLine, addToChat = false, realAudioBase64 = res.audioBase64)
                                                    }
                                                    is AiResult.Error -> {
                                                        if (res.isRateLimit) {
                                                            UsageQuotaManager.report429RateLimit()
                                                        }
                                                        voicePreviewStatus = "Phone TTS తో వినిపిస్తోంది (${res.message})"
                                                        speak(sampleLine, addToChat = false, mood = UserMood.CALM, allowCloudTts = false)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            ) {
                                Text("▶ Listen", fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    stopAllAudio()
                    showVoiceSettingsDialog = false
                }) { Text("సరే") }
            }
        )
    }

    if (showVoiceTestScreen) {
        val sampleSentences = listOf(
            "నమస్కారం అండీ! నేను మీ ఐరాని, ఈ రోజు మీకు ఎలా సహాయం చేయగలను?",
            "మీరు అస్సలు బాధపడకండి, నేను ఉన్నాను కదా, అన్నీ సర్దుకుంటాయి.",
            "హైదరాబాద్‌లో ఈ రోజు వాతావరణం చాలా చల్లగా, ప్రశాంతంగా ఉంది.",
            "భోజనం చేశారా అండీ? కాసేపు విశ్రాంతి తీసుకోండి, ఆరోగ్యం జాగ్రత్త.",
            "అద్భుతం! మీ పని పూర్తయింది, ఇంకేమైనా సహాయం కావాలా?"
        )
        val combinedSample = sampleSentences.joinToString(" ... ")

        AlertDialog(
            onDismissRequest = {
                stopAllAudio()
                showVoiceTestScreen = false
            },
            title = { Text("🎙️ Family Voice Test (5 Samples)") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(voiceTestStatus, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFF7AA7C7))
                    Text("ఈ 5 వాక్యాలు ప్రతి వాయిస్‌లో వినిపించబడతాయి:", fontSize = 12.sp, color = Color(0xFF78716C))
                    sampleSentences.forEachIndexed { idx, s ->
                        Text("${idx + 1}. $s", fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    AIRA_VOICE_OPTIONS.forEach { opt ->
                        Button(
                            onClick = {
                                if (!voiceTestLoading) {
                                    voiceTestLoading = true
                                    voiceTestStatus = "${opt.label} లోడ్ అవుతోంది..."
                                    scope.launch {
                                        UsageQuotaManager.recordTtsRequest(context)
                                        val res = withContext(Dispatchers.IO) {
                                            AiChatHelper.previewVoice(combinedSample, opt.id)
                                        }
                                        voiceTestLoading = false
                                        when (res) {
                                            is AiResult.Success -> {
                                                voiceTestStatus = "ఇప్పుడు వినిపిస్తోంది: ${opt.label}"
                                                speak(combinedSample, addToChat = false, realAudioBase64 = res.audioBase64)
                                            }
                                            is AiResult.Error -> {
                                                if (res.isRateLimit) UsageQuotaManager.report429RateLimit()
                                                voiceTestStatus = "${opt.label}: ${res.message}"
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = !voiceTestLoading,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("▶ ${opt.label} - ${opt.tag}") }
                    }
                    OutlinedButton(
                        onClick = {
                            voiceTestStatus = "Phone Android TTS (1.1x pitch) వినిపిస్తోంది..."
                            speak(combinedSample, addToChat = false, mood = UserMood.CALM, allowCloudTts = false)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("📱 Phone TTS (Offline Fallback)") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    stopAllAudio()
                    showVoiceTestScreen = false
                }) { Text("మూయి") }
            }
        )
    }

    if (showMenuDialog) {
        AlertDialog(
            onDismissRequest = { showMenuDialog = false },
            title = { Text("Aira మెనూ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showMenuDialog = false; showVoiceSettingsDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("🎙️ వాయిస్ సెట్టింగ్స్ ($selectedVoiceName)") }
                    OutlinedButton(
                        onClick = { showMenuDialog = false; showSosSetupDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("🆘 ఫ్యామిలీ SOS సెటప్") }
                    OutlinedButton(
                        onClick = { showMenuDialog = false; showHistoryDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("📋 చరిత్ర & స్పీడ్ లాగ్స్") }
                    OutlinedButton(
                        onClick = { showMenuDialog = false; showFeedbackDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("💬 సమస్య చెప్పండి") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMenuDialog = false }) { Text("మూయి") }
            }
        )
    }

    if (showSettingsDialog) {
        val usage = UsageQuotaManager.getUsageSummary(context, isLiveApiActive = realVoiceEnabled)
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("⚙️ సెట్టింగ్స్") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🎙️ Live Real Voice (Despina)")
                        Switch(checked = realVoiceEnabled, onCheckedChange = { realVoiceEnabled = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("📶 Offline mode")
                        Switch(
                            checked = offlineModeEnabled,
                            onCheckedChange = { enabled ->
                                offlineModeEnabled = enabled
                                prefs.edit().putBoolean("offline_speech_mode", enabled).apply()
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("👂 \"హే ఐరా\" Always-Listening")
                        Switch(
                            checked = alwaysListeningEnabled,
                            onCheckedChange = { enable ->
                                if (enable) {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                        showSettingsDialog = false
                                        alwaysListeningEnabled = true
                                        prefs.edit().putBoolean("always_listening_wake", true).apply()
                                        showMicConsent = true
                                    } else {
                                        alwaysListeningEnabled = true
                                        prefs.edit().putBoolean("always_listening_wake", true).apply()
                                        try { WakeWordService.start(context) } catch (_: Exception) { }
                                    }
                                } else {
                                    alwaysListeningEnabled = false
                                    prefs.edit().putBoolean("always_listening_wake", false).apply()
                                    try { WakeWordService.stop(context) } catch (_: Exception) { }
                                }
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🎙️ WhatsApp ఫ్లోటింగ్ మైక్ (Optional)")
                        Switch(
                            checked = floatingMicModeEnabled,
                            onCheckedChange = { enable ->
                                if (enable) {
                                    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (!hasMic) {
                                        showSettingsDialog = false
                                        floatingMicModeEnabled = true
                                        prefs.edit().putBoolean("floating_mic_mode", true).apply()
                                        showMicConsent = true
                                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                                        floatingMicModeEnabled = true
                                        prefs.edit().putBoolean("floating_mic_mode", true).apply()
                                        showSettingsDialog = false
                                        speak("దయచేసి Display over other apps అనుమతి ఇవ్వండి.", addToChat = true)
                                        try {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                    Uri.parse("package:${context.packageName}")
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        } catch (_: Exception) { }
                                    } else {
                                        floatingMicModeEnabled = true
                                        prefs.edit().putBoolean("floating_mic_mode", true).apply()
                                        try { FloatingMicService.start(context) } catch (_: Exception) { }
                                    }
                                } else {
                                    floatingMicModeEnabled = false
                                    prefs.edit().putBoolean("floating_mic_mode", false).apply()
                                    FloatingMicService.stop(context)
                                }
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("⚡ Auto-start Live Call on open")
                        Switch(
                            checked = autoStartLiveOnOpen,
                            onCheckedChange = { enable ->
                                autoStartLiveOnOpen = enable
                                prefs.edit().putBoolean("auto_start_live_on_open", enable).apply()
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "🔑 Own Gemini API Key (No Cloudflare)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1F2937)
                    )
                    Text(
                        byokStatusNote,
                        fontSize = 11.sp,
                        color = if (AiraByokPrefs.hasUserApiKey(context)) Color(0xFF059669) else Color(0xFF6B7280)
                    )
                    OutlinedTextField(
                        value = userGeminiApiKeyInput,
                        onValueChange = { userGeminiApiKeyInput = it },
                        singleLine = true,
                        placeholder = { Text("Paste free Gemini API key (AIza...)", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TextButton(
                            onClick = {
                                val aiUrl = "https:" + "//" + "aistudio.google.com/apikey"
                                startIntentViaServiceOrContext(context, Intent(Intent.ACTION_VIEW, Uri.parse(aiUrl)))
                            }
                        ) {
                            Text("Get Free Key", fontSize = 11.sp)
                        }
                        TextButton(
                            onClick = {
                                val cleanKey = userGeminiApiKeyInput.trim()
                                AiraByokPrefs.setUserApiKey(context, cleanKey)
                                AiChatHelper.directApiKey = cleanKey
                                byokStatusNote = if (cleanKey.length >= 10) "Direct Mode ON (No Cloudflare)" else "Key too short (using Worker)"
                            }
                        ) {
                            Text("Save", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = {
                                userGeminiApiKeyInput = ""
                                AiraByokPrefs.setUserApiKey(context, "")
                                AiChatHelper.directApiKey = ""
                                byokStatusNote = "Default Worker Mode"
                            }
                        ) {
                            Text("Clear", fontSize = 11.sp, color = Color(0xFFDC2626))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("💬 తెలుగు Subtitles")
                        Switch(checked = subtitlesEnabled, onCheckedChange = { subtitlesEnabled = it })
                    }
                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            showVoiceSettingsDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("🎵 వాయిస్ ఎంచుకోండి ($selectedVoiceName)") }

                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            try {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Exception) { }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val onOff = if (AiraPointerService.instance != null) "ON" else "OFF"
                        Text("👆 స్క్రీన్ కంట్రోల్ పాయింటర్ ($onOff)")
                    }

                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            requestAllCorePermissionsUpfront()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🔐 అన్ని Permissions ఒకేసారి ఇవ్వండి")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🧠 AI కి నా చిన్న మెమరీలు పంపు")
                        Switch(
                            checked = memoryConsentGranted,
                            onCheckedChange = { granted ->
                                memoryConsentGranted = granted
                                UserMemoryManager.setConsent(context, granted)
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            savedMemories = UserMemoryManager.getAllMemories(context)
                            showSettingsDialog = false
                            showMemoryScreenDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("🧠 నా మెమరీలు చూడండి / తొలగించండి (${savedMemories.size})") }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🎧 Bluetooth / Headset బటన్")
                        Switch(
                            checked = mediaButtonEnabled,
                            onCheckedChange = { enable ->
                                mediaButtonEnabled = enable
                                prefs.edit().putBoolean("media_button_trigger_enabled", enable).apply()
                                if (enable) {
                                    AiraMediaButtonManager.start(context) {
                                        mainHandler.post { startLiveCallRef?.invoke() }
                                    }
                                } else {
                                    AiraMediaButtonManager.stop()
                                }
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            try {
                                context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                                } catch (_: Exception) { }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("🎙️ Default Assistant గా Set Cheyyi") }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFF3EFEA),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("📊 ఈ రోజు వాడకం (Usage Today)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("• Live Voice Sessions: ${usage.liveSessionsToday}", fontSize = 12.sp)
                            Text("• Chat (ఈ నిమిషం): ${usage.chatRpmUsed} / ${usage.chatRpmLimit}", fontSize = 12.sp)
                            Text("• Chat (ఈ రోజు): ${usage.chatRpdUsed}", fontSize = 12.sp)
                            Text("• TTS Preview (ఈ రోజు): ${usage.ttsRpdUsed} / ${usage.ttsRpdLimit}", fontSize = 12.sp)
                            Text(
                                text = if (usage.isInFallbackMode) {
                                    "• స్థితి: Android Soft Voice (${usage.cooldownSecondsLeft}s లో మళ్ళీ Despina)"
                                } else {
                                    "• స్థితి: $selectedVoiceName Live Active"
                                },
                                fontSize = 12.sp,
                                color = if (usage.isInFallbackMode) Color(0xFFD97706) else Color(0xFF16A34A)
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            showStartupSetupDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🚀 All Setup Permissions Check")
                    }

                    Text(
                        text = "💡 \"కిడ్స్ మోడ్ ఆన్ చేయి\" అని వాయిస్‌తో చెప్పవచ్చు.",
                        fontSize = 12.sp,
                        color = Color(0xFF78716C)
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showSettingsDialog = false }) { Text("సరే") }
            }
        )
    }

    if (showQuickActionsDialog) {
        AlertDialog(
            onDismissRequest = { showQuickActionsDialog = false },
            title = { Text("⚡ త్వరగా అడగండి") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "హైదరాబాద్ వాతావరణం ఎలా ఉంది?",
                        "టార్చ్ ఆన్ చేయి",
                        "కొత్త మెసేజ్‌లు చదువు",
                        if (safeModeEnabled) "కిడ్స్ మోడ్ ఆఫ్ చేయి" else "కిడ్స్ మోడ్ ఆన్ చేయి"
                    ).forEach { q ->
                        OutlinedButton(
                            onClick = {
                                showQuickActionsDialog = false
                                handleCommand(q)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(q) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showQuickActionsDialog = false }) { Text("మూయి") }
            }
        )
    }

    if (showMicConsent) {
        AlertDialog(
            onDismissRequest = { showMicConsent = false },
            title = { Text("మైక్ అనుమతి (DPDP Privacy)") },
            text = { Text("మీరు మాట్లాడినది వినడానికి మైక్ అనుమతి అవసరం. Aira మీ వాయిస్ రికార్డింగ్‌ను ఎక్కడా సేవ్ చేయదు.") },
            confirmButton = {
                Button(onClick = {
                    showMicConsent = false
                    requestAllCorePermissionsUpfront()
                }) { Text("సరే") }
            },
            dismissButton = {
                TextButton(onClick = { showMicConsent = false }) { Text("వద్దు") }
            }
        )
    }

    if (showOnlineAiConsent) {
        AlertDialog(
            onDismissRequest = { showOnlineAiConsent = false },
            title = { Text("AI సమాధానాల అనుమతి") },
            text = {
                Text(
                    "ఇంటర్నెట్ ఉన్నప్పుడు మీ సాధారణ ప్రశ్నలకు సమాధానం ఇవ్వడానికి కేవలం మీరు అడిగిన ప్రశ్న మాత్రమే Google Gemini కి వెళ్తుంది. " +
                    "మీ కాంటాక్ట్స్, OTPలు, బ్యాంకు వివరాలు, మెసేజ్‌లు ఎప్పుడూ బయటకు వెళ్ళవు."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showOnlineAiConsent = false
                    onlineAiConsentGiven = true
                    prefs.edit().putBoolean("online_ai_consent", true).apply()
                    val startLive = pendingStartLiveAfterConsent
                    pendingStartLiveAfterConsent = false
                    val q = pendingAiQuestion
                    pendingAiQuestion = ""
                    if (startLive) {
                        startLiveVoiceCall()
                    } else if (q.isNotEmpty()) {
                        runAiQuery(q, currentMood)
                    } else {
                        speak("సరే అండీ, ఇప్పుడు ఏదైనా అడగండి.")
                    }
                }) { Text("సరే") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showOnlineAiConsent = false
                    pendingStartLiveAfterConsent = false
                    pendingAiQuestion = ""
                }) { Text("వద్దు") }
            }
        )
    }

    if (showSosSetupDialog) {
        AlertDialog(
            onDismissRequest = { showSosSetupDialog = false },
            title = { Text("🆘 ఫ్యామిలీ SOS సెటప్") },
            text = {
                Column {
                    Text(
                        "ఆపదలో 'Help' అని 3 సార్లు అంటే, మీ లొకేషన్‌తో ఈ నంబర్లకు SMS వెళ్తుంది (కామాతో వేరు చేసి 2-3 నంబర్లు రాయండి):",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = sosNumbersInput,
                        onValueChange = { sosNumbersInput = it },
                        label = { Text("ఉదా: 9876543210, 9123456789") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    AiraSafety.saveSosNumbers(context, sosNumbersInput)
                    showSosSetupDialog = false
                    sosPermissionsLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.SEND_SMS,
                            Manifest.permission.CALL_PHONE
                        )
                    )
                    speak("ఫ్యామిలీ SOS నంబర్లు సేవ్ అయ్యాయి.")
                }) { Text("సేవ్ చేయి") }
            },
            dismissButton = {
                TextButton(onClick = { showSosSetupDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("ఈ రోజు Aira చేసినవి") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (AiraSafety.activityHistory.isEmpty()) {
                        Text("ఇంకా ఏమీ చేయలేదు.")
                    } else {
                        AiraSafety.activityHistory.forEach { item ->
                            Text("• $item", fontSize = 14.sp, modifier = Modifier.padding(vertical = 3.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    AiraSafety.clearHistory()
                    showHistoryDialog = false
                }) { Text("🗑️ Clear History") }
            },
            dismissButton = {
                TextButton(onClick = { showHistoryDialog = false }) { Text("మూయి") }
            }
        )
    }

    if (showFeedbackDialog) {
        AlertDialog(
            onDismissRequest = { showFeedbackDialog = false },
            title = { Text("సమస్య చెప్పండి") },
            text = {
                OutlinedTextField(
                    value = feedbackInput,
                    onValueChange = { feedbackInput = it },
                    label = { Text("మీ సమస్య ఇక్కడ రాయండి") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val msg = feedbackInput.trim()
                    showFeedbackDialog = false
                    if (msg.isNotEmpty()) {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, "Aira Feedback: $msg")
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "పంపండి"))
                        feedbackInput = ""
                    }
                }) { Text("పంపు") }
            },
            dismissButton = {
                TextButton(onClick = { showFeedbackDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showMemoryConsentDialog) {
        AlertDialog(
            onDismissRequest = { showMemoryConsentDialog = false },
            title = { Text("🧠 చిన్న విషయాలు గుర్తుంచుకోవాలా?") },
            text = {
                Text(
                    "మీ ఇష్టాలు, రాబోయే ఈవెంట్లు వంటి చిన్న విషయాలు మీ ఫోన్‌లోనే సేవ్ అవుతాయి. " +
                    "అవసరమైనప్పుడు సహజంగా మాట్లాడటానికి వాటిని చిన్న context గా మాత్రమే AI కి పంపమంటారా? " +
                    "(వేరే ఎక్కడా పంపము, మీరు ఎప్పుడైనా సెట్టింగ్స్‌లో ఆపవచ్చు లేదా డిలీట్ చేయవచ్చు.)"
                )
            },
            confirmButton = {
                Button(onClick = {
                    memoryConsentGranted = true
                    UserMemoryManager.setConsent(context, true)
                    showMemoryConsentDialog = false
                }) { Text("సరే, అనుమతి") }
            },
            dismissButton = {
                TextButton(onClick = {
                    memoryConsentGranted = false
                    UserMemoryManager.setConsent(context, false)
                    showMemoryConsentDialog = false
                }) { Text("వద్దు, ఫోన్‌లోనే ఉంచు") }
            }
        )
    }

    if (showMemoryScreenDialog) {
        AlertDialog(
            onDismissRequest = { showMemoryScreenDialog = false },
            title = { Text("🧠 నా మెమరీలు (On-Device)") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (memoryConsentGranted) "AI context: ఆన్ (మీ అనుమతితో)" else "AI context: ఆఫ్ (ఫోన్‌లోనే ఉంటాయి)",
                        fontSize = 12.sp,
                        color = Color(0xFF78716C)
                    )
                    if (savedMemories.isEmpty()) {
                        Text("ఇంకా ఏ మెమరీలు సేవ్ కాలేదు.", fontSize = 14.sp)
                    } else {
                        savedMemories.forEach { item ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFF3EFEA),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (item.category == "event") "📅 ఈవెంట్" else "⭐ ఇష్టం",
                                            fontSize = 11.sp,
                                            color = Color(0xFF78716C)
                                        )
                                        Text(item.text, fontSize = 13.sp)
                                    }
                                    TextButton(onClick = {
                                        UserMemoryManager.deleteMemory(context, item.id)
                                        savedMemories = UserMemoryManager.getAllMemories(context)
                                    }) { Text("🗑️") }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showMemoryScreenDialog = false }) { Text("మూయి") }
            },
            dismissButton = {
                if (savedMemories.isNotEmpty()) {
                    TextButton(onClick = { showForgetAllConfirm = true }) {
                        Text("అన్నీ మర్చిపో", color = Color(0xFFDC2626))
                    }
                }
            }
        )
    }

    if (showForgetAllConfirm) {
        AlertDialog(
            onDismissRequest = { showForgetAllConfirm = false },
            title = { Text("⚠️ అన్నీ మర్చిపోవాలా?") },
            text = { Text("మీ ఫోన్‌లో సేవ్ అయిన అన్ని మెమరీలు శాశ్వతంగా డిలీట్ అవుతాయి.") },
            confirmButton = {
                Button(onClick = {
                    UserMemoryManager.forgetEverything(context)
                    savedMemories = emptyList()
                    showForgetAllConfirm = false
                    speak("సరే అండీ, అన్నీ మర్చిపోయాను.")
                }) { Text("అవును, డిలీట్ చేయి") }
            },
            dismissButton = {
                TextButton(onClick = { showForgetAllConfirm = false }) { Text("వద్దు") }
            }
        )
    }
}

@Composable
private fun AnimatedAiraOrb(
    state: OrbState,
    mood: UserMood,
    rmsLevel: Float,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "airaPearlOrb")

    val breathe by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathe"
    )

    val ringDrift by infinite.animateFloat(
        initialValue = -6f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringDrift"
    )

    val sparklePulse by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sparkle"
    )

    val smoothRms by animateFloatAsState(
        targetValue = rmsLevel.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 90, easing = LinearEasing),
        label = "rms"
    )

    val speakPulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 340, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "speak"
    )

    val activeScale = when (state) {
        OrbState.LISTENING -> 1f + 0.045f * breathe + 0.08f * smoothRms
        OrbState.SPEAKING -> 1f + 0.055f * speakPulse + 0.03f * breathe
        OrbState.THINKING -> 1f + 0.04f * breathe
        OrbState.IDLE -> 1f + 0.025f * breathe
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(290.dp)
            .clickable(enabled = enabled) { onClick() }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val orbR = w * 0.305f * activeScale

            // 1. Soft ambient prism aura behind the orb
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color(0x55FFD8B4),
                        0.45f to Color(0x33E9D5FF),
                        0.75f to Color(0x1CFBCFE8),
                        1.0f to Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = orbR * 1.65f
                ),
                radius = orbR * 1.65f,
                center = Offset(cx, cy)
            )

            // 2. Back half of delicate tilted orbital rings (warm rose-gold & pearl lavender)
            withTransform({
                rotate(degrees = -26f + ringDrift * 0.45f, pivot = Offset(cx, cy))
            }) {
                drawOval(
                    color = Color(0x78E5B398),
                    topLeft = Offset(cx - orbR * 1.46f, cy - orbR * 0.56f),
                    size = Size(orbR * 2.92f, orbR * 1.12f),
                    style = Stroke(width = 1.6f)
                )
            }
            withTransform({
                rotate(degrees = 34f - ringDrift * 0.35f, pivot = Offset(cx, cy))
            }) {
                drawOval(
                    color = Color(0x66D6CCF0),
                    topLeft = Offset(cx - orbR * 1.38f, cy - orbR * 0.48f),
                    size = Size(orbR * 2.76f, orbR * 0.96f),
                    style = Stroke(width = 1.3f)
                )
            }

            // 3. Iridescent outer pearl-glass sphere base (lavender -> blush -> pearl cream)
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFD9C6FA),
                        Color(0xFFF6D5E5),
                        Color(0xFFFFE4C9),
                        Color(0xFFFFF6EC)
                    ),
                    start = Offset(cx - orbR, cy - orbR),
                    end = Offset(cx + orbR, cy + orbR)
                ),
                radius = orbR,
                center = Offset(cx, cy)
            )

            // 4. Holographic pastel sky-violet crescent tint on upper-left rim
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color(0x88C7D2FE),
                        0.55f to Color(0x55E9D5FF),
                        1.0f to Color.Transparent
                    ),
                    center = Offset(cx - orbR * 0.38f, cy - orbR * 0.42f),
                    radius = orbR * 1.05f
                ),
                radius = orbR,
                center = Offset(cx, cy)
            )

            // 5. Radiant golden-peach luminous inner sun core
            val coreRadius = orbR * (0.76f + 0.08f * breathe)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to Color(0xFFFFFFFF),
                        0.22f to Color(0xFFFFF4DF),
                        0.55f to Color(0xCCFFD2A3),
                        0.82f to Color(0x55F9B8C6),
                        1.0f to Color.Transparent
                    ),
                    center = Offset(cx + orbR * 0.04f, cy + orbR * 0.02f),
                    radius = coreRadius
                ),
                radius = orbR,
                center = Offset(cx, cy)
            )

            // 6. Soft translucent glass rim highlight
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xCCFFFFFF),
                        Color(0x22FFFFFF),
                        Color(0x99FFF7EE)
                    ),
                    start = Offset(cx - orbR * 0.7f, cy - orbR * 0.7f),
                    end = Offset(cx + orbR * 0.7f, cy + orbR * 0.7f)
                ),
                radius = orbR - 1.2f,
                center = Offset(cx, cy),
                style = Stroke(width = 2.4f)
            )

            // 7. Delicate twinkling 4-point sparkles
            val starCoords = listOf(
                Triple(cx - orbR * 1.12f, cy - orbR * 0.72f, 6.5f * sparklePulse),
                Triple(cx + orbR * 1.24f, cy + orbR * 0.06f, 8.0f * (1.25f - sparklePulse * 0.4f)),
                Triple(cx - orbR * 0.68f, cy + orbR * 1.12f, 5.0f * sparklePulse)
            )
            for ((sx, sy, sr) in starCoords) {
                drawLine(
                    color = Color(0xD9FFF4D6),
                    start = Offset(sx - sr, sy),
                    end = Offset(sx + sr, sy),
                    strokeWidth = 1.6f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = Color(0xD9FFF4D6),
                    start = Offset(sx, sy - sr),
                    end = Offset(sx, sy + sr),
                    strokeWidth = 1.6f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = Color(0xE6FFFFFF),
                    radius = sr * 0.25f,
                    center = Offset(sx, sy)
                )
            }
        }
    }
}

@Composable
private fun MicIcon(muted: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.1f

        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.14f),
            size = Size(w * 0.32f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f)
        )

        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, h * 0.28f),
            size = Size(w * 0.56f, h * 0.44f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )

        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.72f),
            end = Offset(w * 0.5f, h * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )

        drawLine(
            color = tint,
            start = Offset(w * 0.33f, h * 0.88f),
            end = Offset(w * 0.67f, h * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )

        if (muted) {
            drawLine(
                color = tint,
                start = Offset(w * 0.16f, h * 0.16f),
                end = Offset(w * 0.84f, h * 0.84f),
                strokeWidth = stroke * 1.15f,
                cap = StrokeCap.Round
            )
        }
    }
}

private fun isNetworkAvailable(context: Context): Boolean {
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: SecurityException) {
        true
    } catch (_: Exception) {
        true
    }
}

private fun executePendingAction(
    context: Context,
    action: PendingAction,
    speak: (String, Boolean) -> Unit
) {
    when (action) {
        is PendingAction.MakeCall -> {
            val uri = Uri.fromParts("tel", action.contact.phone, null)
            val hasPerm = ContextCompat.checkSelfPermission(
                context, Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            val callIntent = Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(callIntent)
            } catch (_: Exception) {
                context.startActivity(Intent(Intent.ACTION_DIAL, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            }
            AiraSafety.logActivity("${action.contact.name} కి కాల్ చేశాను")
            speak(AiraPhrases.callingNow(action.contact.name), false)
        }
        is PendingAction.SendWhatsApp -> {
            if (AiraSafety.isPhoneLocked(context)) {
                return
            }
            val digits = action.contact.phone.filter { it.isDigit() }
            val formatted = if (digits.length == 10) "91$digits" else digits
            val url = "https:" + "//" + "wa.me/$formatted?text=${Uri.encode(action.message)}"
            openWhatsAppUri(context, url)
            AiraSafety.logActivity("${action.contact.name} వాట్సాప్ మెసేజ్ సిద్ధం చేశాను")
            speak("మెసేజ్ రెడీ, మీరు సెండ్ నొక్కండి.", false)
        }
        is PendingAction.SendSms -> {
            val smsUri = Uri.parse("smsto:${action.contact.phone}")
            val smsIntent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
                putExtra("sms_body", action.message)
            }
            context.startActivity(smsIntent)
            AiraSafety.logActivity("${action.contact.name} కి SMS ఓపెన్ చేశాను")
            speak("SMS యాప్ ఓపెన్ చేస్తున్నాను. Send నొక్కండి.", false)
        }
        is PendingAction.SetAlarm -> {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            }
            context.startActivity(intent)
            AiraSafety.logActivity("${action.hour}:${action.minute} కి అలారం పెట్టాను")
            speak("అలారం సెట్ చేస్తున్నాను.", false)
        }
        is PendingAction.CallEmergency112 -> {
            val uri = Uri.fromParts("tel", "112", null)
            val hasPerm = ContextCompat.checkSelfPermission(
                context, Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            context.startActivity(Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri))
            AiraSafety.logActivity("112 ఎమర్జెన్సీ కాల్ చేశాను")
            speak("112 కి కాల్ చేస్తున్నాను.", false)
        }
        is PendingAction.CallCyberCrime1930 -> {
            val uri = Uri.fromParts("tel", "1930", null)
            context.startActivity(Intent(Intent.ACTION_DIAL, uri))
            AiraSafety.logActivity("1930 సైబర్ క్రైమ్ హెల్ప్‌లైన్ ఓపెన్ చేశాను")
            speak("1930 సైబర్ క్రైమ్ నంబర్ ఓపెన్ చేస్తున్నాను.", false)
        }
        is PendingAction.TriggerFamilySos -> {
            val sosNumbers = AiraSafety.getSosNumbers(context)
            val locText = getBestLocationLink(context)
            val sosMessage = "SOS! నేను ఆపదలో ఉన్నాను, దయచేసి సహాయం చేయండి. నా లొకేషన్: $locText"

            val hasSmsPerm = ContextCompat.checkSelfPermission(
                context, Manifest.permission.SEND_SMS
            ) == PackageManager.PERMISSION_GRANTED

            if (hasSmsPerm && sosNumbers.isNotEmpty()) {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                sosNumbers.forEach { num ->
                    try {
                        smsManager?.sendTextMessage(num, null, sosMessage, null, null)
                    } catch (_: Exception) { }
                }
                AiraSafety.logActivity("ఫ్యామిలీకి SOS SMS పంపాను")
            } else if (sosNumbers.isNotEmpty()) {
                val smsUri = Uri.parse("smsto:${sosNumbers.joinToString(",")}")
                val smsIntent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
                    putExtra("sms_body", sosMessage)
                }
                context.startActivity(smsIntent)
                AiraSafety.logActivity("ఫ్యామిలీ SOS SMS ఓపెన్ చేశాను")
            }

            val uri = Uri.fromParts("tel", "112", null)
            context.startActivity(Intent(Intent.ACTION_DIAL, uri))
            speak("ఫ్యామిలీకి SOS మెసేజ్ పంపి 112 డయల్ చేస్తున్నాను.", false)
        }
        is PendingAction.DisableKidsMode -> Unit
    }
}

private fun getBestLocationLink(context: Context): String {
    val hasLoc = ContextCompat.checkSelfPermission(
        context, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
        context, Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasLoc) return "లొకేషన్ అనుమతి లేదు"

    return try {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        val net = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        val best = gps ?: net
        if (best != null) {
            "https:" + "//" + "maps.google.com/?q=" + best.latitude + "," + best.longitude
        } else {
            "లొకేషన్ అందుబాటులో లేదు"
        }
    } catch (_: Exception) {
        "లొకేషన్ అందుబాటులో లేదు"
    }
}

private object AiraDeviceCache {
    data class CachedApp(val label: String, val labelLow: String, val labelCompact: String, val pkg: String)

    @Volatile var apps: List<CachedApp> = emptyList()
    @Volatile var contacts: List<ContactMatch> = emptyList()
    @Volatile var torchCameraId: String? = null
    @Volatile private var appsLoaded = false
    @Volatile private var contactsLoaded = false

    fun warmAllAsync(context: Context) {
        val appCtx = context.applicationContext
        Thread {
            loadTorchIdSync(appCtx)
            loadAppsSync(appCtx)
            loadContactsSync(appCtx)
        }.start()
    }

    fun refreshContactsAsync(context: Context) {
        val appCtx = context.applicationContext
        Thread {
            contactsLoaded = false
            loadContactsSync(appCtx)
        }.start()
    }

    fun loadTorchIdSync(context: Context): String? {
        torchCameraId?.let { return it }
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: cm.cameraIdList.firstOrNull()
            torchCameraId = id
            id
        } catch (_: Exception) { null }
    }

    fun loadAppsSync(context: Context): List<CachedApp> {
        if (appsLoaded && apps.isNotEmpty()) return apps
        return try {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            val list = pm.queryIntentActivities(launcherIntent, 0).mapNotNull { ri ->
                val labelRaw = ri.loadLabel(pm).toString().trim()
                val labelLow = labelRaw.lowercase(Locale.ROOT)
                val labelCompact = labelLow.replace(Regex("[^a-z0-9]"), "")
                if (labelCompact.isEmpty()) null
                else CachedApp(labelRaw, labelLow, labelCompact, ri.activityInfo.packageName)
            }
            apps = list
            appsLoaded = true
            list
        } catch (_: Exception) { apps }
    }

    fun loadContactsSync(context: Context): List<ContactMatch> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        if (contactsLoaded && contacts.isNotEmpty()) return contacts
        val list = mutableListOf<ContactMatch>()
        try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )
            cursor?.use { cur ->
                val nameIdx = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cur.moveToNext()) {
                    val name = cur.getString(nameIdx).orEmpty().trim()
                    val phone = cur.getString(numIdx).orEmpty().trim()
                    if (name.isNotEmpty() && phone.isNotEmpty()) {
                        list.add(ContactMatch(name, phone))
                    }
                }
            }
            contacts = list
            contactsLoaded = true
        } catch (_: Exception) { }
        return contacts
    }
}

private fun toggleTorch(context: Context, turnOn: Boolean, speak: (String) -> Unit) {
    try {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = AiraDeviceCache.torchCameraId ?: AiraDeviceCache.loadTorchIdSync(context) ?: return
        cm.setTorchMode(camId, turnOn)
        speak(AiraPhrases.torchToggled(turnOn))
    } catch (_: Exception) {
        speak("టార్చ్ ఆన్ కాలేదు.")
    }
}

private fun startIntentViaServiceOrContext(context: Context, intent: Intent): Boolean {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val svc = AiraPointerService.instance
    if (svc != null && svc.launchIntentSafely(intent)) {
        return true
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

private fun openWhatsAppUri(context: Context, waUrl: String): Boolean {
    val uri = Uri.parse(waUrl)
    val packages = listOf("com.whatsapp", "com.whatsapp.w4b")
    for (pkg in packages) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startIntentViaServiceOrContext(context, intent)) {
            return true
        }
    }
    val fallback = Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    val ok = startIntentViaServiceOrContext(context, fallback)
    if (!ok) {
        AiraSafety.logActivity("WhatsApp చాట్ లింక్ ఓపెన్ కాలేదు")
    }
    return ok
}

private fun openAppSafely(
    context: Context,
    query: String,
    safeMode: Boolean,
    speak: (String) -> Unit
): Pair<Boolean, String> {
    val rawQ = query.trim().lowercase()
    val mappedQ = if (listOf("వాట్సాప్", "వాట్సప్", "వాట్స్అప్", "వాట్సఅప్", "వాట్స్ యాప్", "vatsap", "watsapp", "vaatsap", "waatsap").any { rawQ.contains(it) }) {
        "whatsapp"
    } else {
        CommandHelper.teluguToEnglish(query).lowercase()
    }
    val qRaw = if (listOf("vaatsap", "vatsap", "waatsap", "watsap").any { mappedQ.contains(it) }) "whatsapp" else mappedQ
    val fillerWords = setOf("app", "application", "open", "launch", "start", "the", "my", "యాప్", "ఓపెన్")
    val qTokens = qRaw.split(Regex("[\\s,._-]+")).filter { it.isNotEmpty() && it !in fillerWords }
    val q = if (qTokens.isNotEmpty()) qTokens.joinToString(" ") else qRaw.trim()
    val qCompact = q.replace(Regex("[^a-z0-9]"), "")

    val blockedInSafeMode = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending")
    if (safeMode && blockedInSafeMode.any { q.contains(it) }) {
        val msg = "కిడ్స్ సేఫ్ మోడ్ లో పేమెంట్ యాప్స్ లేదా ప్లే స్టోర్ ఓపెన్ చేయలేను."
        speak(msg)
        return false to msg
    }

    fun launchWithFeedback(intent: Intent, displayName: String): Pair<Boolean, String>? {
        val launched = startIntentViaServiceOrContext(context, intent)
        if (launched) {
            AiraSafety.logActivity("$displayName ఓపెన్ చేశాను")
            speak("$displayName ఓపెన్ చేస్తున్నాను.")
            return true to "Opened $displayName."
        }
        return null
    }

    // 1. Direct Android system actions (always launched via AccessibilityService fallback for background reliability)
    if (q.contains("setting")) {
        launchWithFeedback(Intent(Settings.ACTION_SETTINGS), "Settings")?.let { return it }
    }
    if (q.contains("camera") || q.contains("selfie") || rawQ.contains("కెమెరా") || rawQ.contains("సెల్ఫీ")) {
        val wantsFront = listOf("selfie", "front", "సెల్ఫీ", "ఫ్రంట్", "ముందు").any { q.contains(it) || rawQ.contains(it) }
        val camIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            if (wantsFront) {
                putExtra("android.intent.extras.CAMERA_FACING", android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT)
                putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
            }
        }
        launchWithFeedback(camIntent, if (wantsFront) "Selfie Camera" else "Camera")?.let { return it }
    }
    if (listOf("phone", "dialer", "phone call", "calls", "ఫోన్", "కాల్").any { q == it || q.contains(it) || rawQ.contains(it) } &&
        !q.contains("phonepe") && !q.contains("speaker") && !q.contains("headphone")
    ) {
        val pm = context.packageManager
        val dialerPkgs = listOf("com.google.android.dialer", "com.android.contacts", "com.android.dialer", "com.samsung.android.dialer")
        for (pkg in dialerPkgs) {
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                launchWithFeedback(intent, "Phone")?.let { return it }
            }
        }
        launchWithFeedback(Intent(Intent.ACTION_DIAL), "Phone")?.let { return it }
    }
    if (listOf("messag", "sms", "text", "మెసేజ", "మ్యాసేజ").any { q.contains(it) || rawQ.contains(it) }) {
        val pm = context.packageManager
        val smsPkgs = listOf(
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.miui.mms"
        )
        for (pkg in smsPkgs) {
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                launchWithFeedback(intent, "Messages")?.let { return it }
            }
        }
        try {
            val smsSelector = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
            launchWithFeedback(smsSelector, "Messages")?.let { return it }
        } catch (_: Exception) { }
    }

    // 2. Comprehensive known packages & aliases (Xiaomi/Redmi MIUI + Google + popular Indian apps)
    val knownAliases: List<Pair<List<String>, List<String>>> = listOf(
        listOf("whatsapp", "wa") to listOf("com.whatsapp", "com.whatsapp.w4b"),
        listOf("youtube music", "yt music") to listOf("com.google.android.apps.youtube.music"),
        listOf("youtube", "yt", "యూట్యూబ్") to listOf("com.google.android.youtube"),
        listOf("chrome", "browser", "క్రోమ్") to listOf("com.android.chrome", "com.mi.globalbrowser", "com.android.browser"),
        listOf("maps", "google maps", "మ్యాప్స్") to listOf("com.google.android.apps.maps"),
        listOf("instagram", "insta", "ఇన్‌స్టా") to listOf("com.instagram.android"),
        listOf("facebook", "fb", "ఫేస్‌బుక్") to listOf("com.facebook.katana", "com.facebook.lite"),
        listOf("telegram", "టెలిగ్రామ్") to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        listOf("gmail", "email", "mail", "జీమెయిల్") to listOf("com.google.android.gm"),
        listOf("contacts", "contact", "కాంటాక్ట్స్") to listOf("com.google.android.contacts", "com.android.contacts"),
        listOf("gallery", "photos", "photo", "గ్యాలరీ", "ఫోటోస్") to listOf("com.miui.gallery", "com.google.android.apps.photos"),
        listOf("files", "file manager", "my files", "ఫైల్స్") to listOf("com.mi.android.globalFileexplorer", "com.google.android.apps.nbu.files", "com.android.documentsui"),
        listOf("calculator", "calc", "కాలిక్యులేటర్") to listOf("com.miui.calculator", "com.google.android.calculator", "com.android.calculator2"),
        listOf("clock", "alarm", "timer", "క్లాక్") to listOf("com.android.deskclock", "com.google.android.deskclock"),
        listOf("calendar", "క్యాలెండర్") to listOf("com.google.android.calendar", "com.xiaomi.calendar"),
        listOf("notes", "note", "keep", "నోట్స్") to listOf("com.miui.notes", "com.google.android.keep"),
        listOf("spotify") to listOf("com.spotify.music"),
        listOf("music", "మ్యూజిక్") to listOf("com.miui.player", "com.google.android.apps.youtube.music", "com.spotify.music"),
        listOf("amazon") to listOf("in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping"),
        listOf("flipkart") to listOf("com.flipkart.android"),
        listOf("meesho") to listOf("com.meesho.supply"),
        listOf("myntra") to listOf("com.myntra.android"),
        listOf("swiggy") to listOf("in.swiggy.android"),
        listOf("zomato") to listOf("com.application.zomato"),
        listOf("snapchat", "snap") to listOf("com.snapchat.android"),
        listOf("truecaller") to listOf("com.truecaller"),
        listOf("uber") to listOf("com.ubercab"),
        listOf("ola") to listOf("com.olacabs.customer"),
        listOf("rapido") to listOf("com.rapido.passenger"),
        listOf("netflix") to listOf("com.netflix.mediaclient"),
        listOf("hotstar", "jiohotstar") to listOf("in.startv.hotstar"),
        listOf("prime video", "prime") to listOf("com.amazon.avod.thirdpartyclient"),
        listOf("twitter", "x") to listOf("com.twitter.android"),
        listOf("linkedin") to listOf("com.linkedin.android"),
        listOf("zoom") to listOf("us.zoom.videomeetings"),
        listOf("weather", "వాతావరణం") to listOf("com.miui.weather2", "com.google.android.googlequicksearchbox"),
        listOf("recorder", "voice recorder") to listOf("com.android.soundrecorder"),
        listOf("phonepe") to listOf("com.phonepe.app"),
        listOf("gpay") to listOf("com.google.android.apps.nbu.paisa.user"),
        listOf("paytm") to listOf("net.one97.paytm")
    )

    val pm = context.packageManager
    for ((keys, pkgs) in knownAliases) {
        val matchedKey = keys.firstOrNull { k ->
            if (k.length <= 2) q == k else (q.contains(k) || rawQ.contains(k))
        }
        if (matchedKey != null) {
            for (pkg in pkgs) {
                val direct = pm.getLaunchIntentForPackage(pkg)
                if (direct != null) {
                    launchWithFeedback(direct, matchedKey)?.let { return it }
                }
                val fallbackIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(pkg)
                }
                val resolved = pm.resolveActivity(fallbackIntent, 0)
                if (resolved != null) {
                    launchWithFeedback(fallbackIntent, matchedKey)?.let { return it }
                }
            }
        }
    }

    // 3. Universal Launcher App Search using cached apps list
    val apps = AiraDeviceCache.apps.ifEmpty { AiraDeviceCache.loadAppsSync(context) }
    data class AppCandidate(val score: Int, val label: String, val pkg: String)
    val scored = mutableListOf<AppCandidate>()
    for (app in apps) {
        val labelRaw = app.label
        val labelLow = app.labelLow
        val labelCompact = app.labelCompact
        if (labelCompact.isEmpty() || qCompact.isEmpty()) continue
        val score = when {
            labelLow == q || labelCompact == qCompact -> 100
            labelLow.startsWith(q) || labelCompact.startsWith(qCompact) -> 90
            labelLow.contains(q) || (labelCompact.length >= 3 && qCompact.contains(labelCompact)) -> 80
            qCompact.length >= 4 && labelCompact.length >= 4 &&
                qCompact.take(4) == labelCompact.take(4) -> 70
            qCompact.length >= 4 && labelCompact.length >= 4 &&
                levenshteinDistance(qCompact, labelCompact) <= 2 -> 60
            else -> 0
        }
        if (score > 0) {
            scored.add(AppCandidate(score, labelRaw, app.pkg))
        }
    }

    val best = scored.maxByOrNull { it.score }
    if (best != null) {
        val launch = pm.getLaunchIntentForPackage(best.pkg)
        if (launch != null) {
            launchWithFeedback(launch, best.label)?.let { return it }
        }
    }

    val notFoundMsg = "$query యాప్ దొరకలేదు."
    AiraSafety.logActivity("App not found: $query")
    speak(notFoundMsg)
    return false to "Could not find or open '$query'."
}

private fun normalizeContactKey(s: String): String {
    return CommandHelper.teluguToEnglish(s.trim().lowercase())
        .replace(Regex("[^a-z0-9]"), "")
}

private fun expandContactAliases(qKey: String): List<String> {
    val groups = listOf(
        listOf("nanna", "naanna", "nana", "dad", "daddy", "father", "appa", "papa"),
        listOf("amma", "aamma", "mom", "mommy", "mother", "mummy"),
        listOf("anna", "annaya", "annayya", "brother", "bro"),
        listOf("akka", "akkaya", "akkayya", "sister", "sis"),
        listOf("thammudu", "tammudu"),
        listOf("chelli", "chellelu"),
        listOf("thatha", "tata", "grandpa", "grandfather"),
        listOf("bamma", "nayanamma", "ammamma", "grandma", "grandmother")
    )
    val matched = groups.firstOrNull { g -> g.any { qKey == it || qKey.contains(it) } }
    return if (matched != null) (listOf(qKey) + matched).distinct() else listOf(qKey)
}

private fun phoneticIndianKey(raw: String): String {
    if (raw.isEmpty()) return ""
    var s = raw.lowercase()
        .replace("ksh", "ks")
        .replace("x", "ks")
        .replace("ph", "f")
        .replace("bh", "b")
        .replace("dh", "d")
        .replace("th", "t")
        .replace("kh", "k")
        .replace("gh", "g")
        .replace("sh", "s")
        .replace("ch", "c")
        .replace("zh", "j")
        .replace("z", "j")
        .replace("w", "v")
        .replace("ee", "i")
        .replace("oo", "u")
        .replace("aa", "a")
        .replace("y", "i")
    // Collapse consecutive duplicate characters (e.g., nanna -> nana, amma -> ama)
    val sb = StringBuilder()
    var prev = 0.toChar()
    for (ch in s) {
        if (ch != prev) {
            sb.append(ch)
            prev = ch
        }
    }
    return sb.toString()
}

private fun levenshteinDistance(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
        curr[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            curr[j] = minOf(
                prev[j] + 1,
                curr[j - 1] + 1,
                prev[j - 1] + cost
            )
        }
        val tmp = prev
        prev = curr
        curr = tmp
    }
    return prev[b.length]
}

private fun findContacts(context: Context, query: String): List<ContactMatch> {
    val exactMatches = mutableListOf<ContactMatch>()
    val wordMatches = mutableListOf<ContactMatch>()
    val phoneticMatches = mutableListOf<ContactMatch>()
    val partialMatches = mutableListOf<ContactMatch>()
    val fuzzyMatches = mutableListOf<Pair<Int, ContactMatch>>()

    val qLower = query.trim().lowercase()
    val qKey = normalizeContactKey(qLower)
    if (qKey.isEmpty()) return emptyList()
    val aliases = expandContactAliases(qKey)
    val phoneticAliases = aliases.map { phoneticIndianKey(it) }.filter { it.length >= 2 }.distinct()

    val cachedContacts = AiraDeviceCache.contacts.ifEmpty { AiraDeviceCache.loadContactsSync(context) }
    for (entry in cachedContacts) {
        val name = entry.name
        val phone = entry.phone
        if (name.isEmpty() || phone.isEmpty()) continue
            val nameLower = name.lowercase()
            val nameKey = normalizeContactKey(nameLower)
            val wordKeys = nameLower.split(Regex("[\\s._-]+")).map { normalizeContactKey(it) }.filter { it.isNotEmpty() }
            val namePhonetic = phoneticIndianKey(nameKey)
            val wordPhonetics = wordKeys.map { phoneticIndianKey(it) }.filter { it.isNotEmpty() }

            val isExact = nameLower == qLower || nameKey == qKey || aliases.any { it == nameKey }
            val isWord = !isExact && wordKeys.any { wk -> aliases.any { it == wk } }
            val isPhonetic = !isExact && !isWord && phoneticAliases.any { pa ->
                pa == namePhonetic || wordPhonetics.any { it == pa }
            }
            val isPartial = !isExact && !isWord && !isPhonetic && (
                nameLower.contains(qLower) ||
                    aliases.any { alias ->
                        nameKey.contains(alias) || (alias.length >= 3 && alias.contains(nameKey) && nameKey.length >= 3)
                    } ||
                    phoneticAliases.any { pa ->
                        pa.length >= 3 && (namePhonetic.contains(pa) || (namePhonetic.length >= 3 && pa.contains(namePhonetic)))
                    }
                )

            val phoneDigitsKey = phone.filter { it.isDigit() }.takeLast(10)
            fun hasSamePhone(list: List<ContactMatch>): Boolean =
                list.any { it.phone.filter { ch -> ch.isDigit() }.takeLast(10) == phoneDigitsKey }

            when {
                isExact -> if (!hasSamePhone(exactMatches)) exactMatches.add(ContactMatch(name, phone))
                isWord -> if (!hasSamePhone(wordMatches)) wordMatches.add(ContactMatch(name, phone))
                isPhonetic -> if (!hasSamePhone(phoneticMatches)) phoneticMatches.add(ContactMatch(name, phone))
                isPartial -> if (!hasSamePhone(partialMatches)) partialMatches.add(ContactMatch(name, phone))
                else -> {
                    // Fuzzy fallback for small spelling/STT mistakes (e.g., Ramesh vs Ramish, Kiran vs Kiron)
                    var bestDist = Int.MAX_VALUE
                    for (pa in phoneticAliases) {
                        if (pa.length < 3) continue
                        val maxAllowed = if (pa.length <= 5) 1 else 2
                        val candidates = listOf(namePhonetic) + wordPhonetics
                        for (cand in candidates) {
                            if (cand.length < 3) continue
                            if (kotlin.math.abs(cand.length - pa.length) > maxAllowed) continue
                            val d = levenshteinDistance(pa, cand)
                            if (d <= maxAllowed && d < bestDist) {
                                bestDist = d
                            }
                        }
                    }
                    if (bestDist != Int.MAX_VALUE && fuzzyMatches.none { it.second.phone.filter { ch -> ch.isDigit() }.takeLast(10) == phoneDigitsKey }) {
                        fuzzyMatches.add(bestDist to ContactMatch(name, phone))
                    }
                }
            }
    }
    return when {
        exactMatches.isNotEmpty() -> exactMatches
        wordMatches.isNotEmpty() -> wordMatches
        phoneticMatches.isNotEmpty() -> phoneticMatches
        partialMatches.isNotEmpty() -> partialMatches
        else -> fuzzyMatches.sortedBy { it.first }.map { it.second }
    }
}
