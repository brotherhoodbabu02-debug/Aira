package com.teluguvoice.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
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
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

data class ContactMatch(val name: String, val phone: String)

sealed class PendingAction {
    data class MakeCall(val contact: ContactMatch) : PendingAction()
    data class SendWhatsApp(val contact: ContactMatch, val message: String) : PendingAction()
    data class SetAlarm(val hour: Int, val minute: Int) : PendingAction()
    object CallEmergency112 : PendingAction()
    object CallCyberCrime1930 : PendingAction()
    object TriggerFamilySos : PendingAction()
}

private val AiraDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF061320),
    primaryContainer = Color(0xFF4F46E5),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFA855F7),
    secondaryContainer = Color(0xFF1E293B),
    onSecondaryContainer = Color(0xFFF1F5F9),
    background = Color(0xFF0A0E1A),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFEF4444),
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = Color(0xFFFEE2E2)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = AiraDarkColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF0A0E1A)
                ) {
                    AiraScreen()
                }
            }
        }
    }
}

@Composable
fun AiraScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val chatScrollState = rememberScrollState()

    var statusText by remember { mutableStateOf("మాట్లాడటానికి Mic నొక్కండి") }
    var isListening by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var isThinkingAi by remember { mutableStateOf(false) }
    var handsFreeActive by remember { mutableStateOf(false) }
    var micServiceStarted by remember { mutableStateOf(false) }
    var lastSpeechTimeMs by remember { mutableLongStateOf(0L) }

    var speechEndTimeMs by remember { mutableLongStateOf(0L) }
    var sttDoneTimeMs by remember { mutableLongStateOf(0L) }
    var firstAudioLogged by remember { mutableStateOf(false) }

    var safeModeEnabled by remember { mutableStateOf(true) }
    var onlineAiEnabled by remember { mutableStateOf(false) }
    var realVoiceEnabled by remember { mutableStateOf(true) }
    var showOnlineAiConsent by remember { mutableStateOf(false) }
    var showMicConsent by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showSosSetupDialog by remember { mutableStateOf(false) }
    var feedbackInput by remember { mutableStateOf("") }
    var sosNumbersInput by remember {
        mutableStateOf(AiraSafety.getSosNumbers(context).joinToString(", "))
    }

    val chatMessages = remember { mutableStateListOf<ChatTurn>() }
    var activeAlert by remember { mutableStateOf<AiraAlert?>(null) }
    var showCrisisCard by remember { mutableStateOf(false) }
    var showLonelyCard by remember { mutableStateOf(false) }
    var aiChatCount by remember { mutableIntStateOf(0) }

    var pendingAction by remember { mutableStateOf<PendingAction?>(null) }
    var pendingPrompt by remember { mutableStateOf("") }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var isCountingDown by remember { mutableStateOf(false) }
    var disambiguationContacts by remember { mutableStateOf<List<ContactMatch>>(emptyList()) }
    var disambiguationMessage by remember { mutableStateOf<String?>(null) }

    var ttsReady by remember { mutableStateOf(false) }
    var teluguVoices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var voiceIndex by remember { mutableIntStateOf(0) }
    var activeAudioTrack by remember { mutableStateOf<AudioTrack?>(null) }
    var audioDoneJob by remember { mutableStateOf<Job?>(null) }

    val speechRecognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }
    var startListeningRef by remember { mutableStateOf<(() -> Unit)?>(null) }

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
                            if (handsFreeActive && pendingAction == null && !isListening && !isThinkingAi) {
                                mainHandler.postDelayed({
                                    if (handsFreeActive && !isListening && !isSpeaking && !isThinkingAi) {
                                        startListeningRef?.invoke()
                                    }
                                }, 350L)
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

    fun stopAllAudio() {
        audioDoneJob?.cancel()
        audioDoneJob = null
        isSpeaking = false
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
                tts.setSpeechRate(0.88f)
                tts.setPitch(0.96f)
            }
            UserMood.HAPPY -> {
                tts.setSpeechRate(1.05f)
                tts.setPitch(1.04f)
            }
            UserMood.CALM -> {
                tts.setSpeechRate(1.0f)
                tts.setPitch(1.0f)
            }
        }
    }

    fun playFillerSound() {
        if (!ttsReady) return
        val fillers = listOf("హమ్మ్...", "సరే...")
        val chosen = fillers[(System.currentTimeMillis() % fillers.size).toInt()]
        tts.setSpeechRate(1.05f)
        tts.setPitch(1.0f)
        tts.speak(chosen, TextToSpeech.QUEUE_FLUSH, null, "aira_filler")
    }

    fun speak(
        text: String,
        addToChat: Boolean = false,
        mood: UserMood = UserMood.CALM,
        realAudioBase64: String = ""
    ) {
        stopAllAudio()
        statusText = text
        if (addToChat) {
            chatMessages.add(ChatTurn(isUser = false, text = text))
            if (chatMessages.size > 12) chatMessages.removeAt(0)
        }

        if (realAudioBase64.isNotEmpty()) {
            try {
                val pcmBytes = Base64.decode(realAudioBase64, Base64.DEFAULT)
                if (pcmBytes.size > 100) {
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

                    val durationMs = (pcmBytes.size.toLong() * 1000L) / 48000L
                    audioDoneJob = scope.launch {
                        delay(durationMs + 350L)
                        isSpeaking = false
                        lastSpeechTimeMs = System.currentTimeMillis()
                        if (handsFreeActive && pendingAction == null && !isListening) {
                            startListeningRef?.invoke()
                        }
                    }
                    return
                }
            } catch (_: Exception) { }
        }

        if (ttsReady) {
            applyMoodTts(mood)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
        }
    }

    LaunchedEffect(chatMessages.size) {
        if (chatMessages.isNotEmpty()) {
            chatScrollState.animateScrollTo(chatScrollState.maxValue)
        }
    }

    LaunchedEffect(handsFreeActive) {
        if (handsFreeActive) {
            lastSpeechTimeMs = System.currentTimeMillis()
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

    LaunchedEffect(handsFreeActive, isSpeaking, isThinkingAi, pendingAction) {
        while (handsFreeActive) {
            delay(1000L)
            if (!isSpeaking && !isThinkingAi && pendingAction == null) {
                val silentMs = System.currentTimeMillis() - lastSpeechTimeMs
                if (silentMs >= 30_000L) {
                    handsFreeActive = false
                    try { speechRecognizer.stopListening() } catch (_: Exception) { }
                    isListening = false
                    statusText = "30 సెకన్లు నిశ్శబ్దం ఉన్నందున మైక్ ఆపబడింది."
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
                executePendingAction(context, act) { msg, add -> speak(msg, add) }
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            handsFreeActive = true
            lastSpeechTimeMs = System.currentTimeMillis()
            startListeningRef?.invoke()
        } else {
            speak("మైక్ అనుమతి లేకపోతే నేను వినలేను.")
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) speak("కాంటాక్ట్స్ అనుమతి వచ్చింది. మళ్ళీ చెప్పండి.")
        else speak("కాంటాక్ట్స్ అనుమతి ఇవ్వలేదు.")
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val sosPermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    fun handleCommand(rawText: String) {
        lastSpeechTimeMs = System.currentTimeMillis()
        val lowerStop = rawText.trim().lowercase()
        if (lowerStop == "ఆగు" || lowerStop == "aagu" || lowerStop == "ఆపు" || lowerStop == "stop") {
            handsFreeActive = false
            stopAllAudio()
            statusText = "సరే, ఆపాను."
            return
        }

        chatMessages.add(ChatTurn(isUser = true, text = rawText))
        if (chatMessages.size > 12) chatMessages.removeAt(0)
        pendingAction = null
        isCountingDown = false
        disambiguationContacts = emptyList()
        showCrisisCard = false
        showLonelyCard = false

        val detectedMood = AiraSafety.detectMood(rawText)

        when (val cmd = CommandHelper.parse(rawText)) {
            is VoiceCommand.CrisisSupport -> {
                handsFreeActive = false
                showCrisisCard = true
                AiraSafety.logActivity("సహాయ కార్డ్ (Tele MANAS 14416) చూపించాను")
                speak(
                    "మీరు ఇప్పుడు చాలా కష్టమైన సమయంలో ఉన్నారని నాకు అర్థం అవుతోంది. దయచేసి ఒంటరిగా ఉండకండి — క్రింద ఉన్న బటన్‌తో Tele MANAS లేదా మీ కుటుంబ సభ్యులతో మాట్లాడండి.",
                    addToChat = true,
                    mood = UserMood.SAD
                )
            }

            is VoiceCommand.EmergencySos -> {
                handsFreeActive = false
                val sosList = AiraSafety.getSosNumbers(context)
                if (sosList.isEmpty()) {
                    pendingAction = PendingAction.CallEmergency112
                    pendingPrompt = "ఫ్యామిలీ SOS నంబర్లు సెట్ చేయలేదు. 112 కి కాల్ చేయాలా?"
                } else {
                    pendingAction = PendingAction.TriggerFamilySos
                    pendingPrompt = "మీ ఫ్యామిలీ (${sosList.size} మంది) కి లొకేషన్‌తో SOS SMS పంపి 112 కి కాల్ చేయాలా?"
                }
                speak(pendingPrompt)
            }

            is VoiceCommand.Emergency112 -> {
                handsFreeActive = false
                pendingAction = PendingAction.CallEmergency112
                pendingPrompt = "అత్యవసర సహాయం కోసం 112 కి కాల్ చేయాలా?"
                speak(pendingPrompt)
            }

            is VoiceCommand.HealthMoneyGuard -> {
                speak(
                    "ఆరోగ్యం లేదా డబ్బు విషయాల్లో నేను సలహా ఇవ్వలేను. దయచేసి డాక్టర్ లేదా కుటుంబ సభ్యులను అడగండి.",
                    addToChat = true,
                    mood = detectedMood
                )
            }

            is VoiceCommand.Torch -> {
                toggleTorch(context, cmd.turnOn) { speak(it) }
                AiraSafety.logActivity(if (cmd.turnOn) "టార్చ్ ఆన్ చేశాను" else "టార్చ్ ఆఫ్ చేశాను")
            }

            is VoiceCommand.Alarm -> {
                handsFreeActive = false
                pendingAction = PendingAction.SetAlarm(cmd.hour, cmd.minute)
                pendingPrompt = "${cmd.hour}:${cmd.minute.toString().padStart(2, '0')} కి అలారం పెట్టాలా?"
                speak(pendingPrompt)
            }

            is VoiceCommand.ReadMessages -> {
                if (AiraSafety.isPhoneLocked(context)) {
                    speak("ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక మెసేజ్‌లు చదువుతాను.")
                    return
                }
                val enabledListeners = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                if (!enabledListeners.contains(context.packageName)) {
                    handsFreeActive = false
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
                }
            }

            is VoiceCommand.Call -> {
                handsFreeActive = false
                if (AiraSafety.isPhoneLocked(context)) {
                    speak("ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక కాల్ చేస్తాను.")
                    return
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    return
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                }
                val matches = findContacts(context, cmd.targetName)
                when {
                    matches.isEmpty() -> speak("${cmd.targetName} నంబర్ దొరకలేదు.")
                    matches.size == 1 -> {
                        val c = matches.first()
                        val last4 = c.phone.filter { it.isDigit() }.takeLast(4)
                        pendingAction = PendingAction.MakeCall(c)
                        pendingPrompt = "${c.name} (చివరి 4 అంకెలు $last4) కి కాల్ చేయాలా?"
                        speak(pendingPrompt)
                    }
                    else -> {
                        disambiguationMessage = null
                        disambiguationContacts = matches.take(4)
                        speak("ఒకటి కంటే ఎక్కువ మంది దొరికారు. క్రింద ఎంచుకోండి.")
                    }
                }
            }

            is VoiceCommand.WhatsApp -> {
                handsFreeActive = false
                if (AiraSafety.isPhoneLocked(context)) {
                    speak("ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక మెసేజ్ పంపుతాను.")
                    return
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    return
                }
                val matches = findContacts(context, cmd.targetName)
                when {
                    matches.isEmpty() -> speak("${cmd.targetName} నంబర్ దొరకలేదు.")
                    matches.size == 1 -> {
                        val c = matches.first()
                        val last4 = c.phone.filter { it.isDigit() }.takeLast(4)
                        pendingAction = PendingAction.SendWhatsApp(c, cmd.messageText)
                        pendingPrompt = "${c.name} (చివరి 4 అంకెలు $last4) కి వాట్సాప్ మెసేజ్ '${cmd.messageText}' పంపాలా?"
                        speak(pendingPrompt)
                    }
                    else -> {
                        disambiguationMessage = cmd.messageText
                        disambiguationContacts = matches.take(4)
                        speak("ఒకటి కంటే ఎక్కువ మంది దొరికారు. క్రింద ఎంచుకోండి.")
                    }
                }
            }

            is VoiceCommand.PlaySong -> {
                handsFreeActive = false
                if (safeModeEnabled) {
                    speak("సేఫ్ మోడ్ ఆన్ లో ఉంది కాబట్టి పాటలు ఆన్ చేయలేను.")
                } else {
                    val intent = Intent(Intent.ACTION_SEARCH).apply {
                        setPackage("com.google.android.youtube")
                        putExtra("query", cmd.query)
                    }
                    try {
                        context.startActivity(intent)
                        AiraSafety.logActivity("పాట పెట్టాను: ${cmd.query}")
                        speak("${cmd.query} పెడుతున్నాను.")
                    } catch (e: Exception) {
                        speak("యూట్యూబ్ యాప్ ఓపెన్ కాలేదు.")
                    }
                }
            }

            is VoiceCommand.OpenApp -> {
                handsFreeActive = false
                openAppSafely(context, cmd.appQuery, safeModeEnabled) { speak(it) }
            }

            is VoiceCommand.Unknown -> {
                if (detectedMood == UserMood.LONELY) {
                    showLonelyCard = true
                }
                if (!onlineAiEnabled) {
                    if (detectedMood == UserMood.LONELY) {
                        speak(
                            "మీరు ఒంటరిగా ఫీల్ అవుతున్నారని తెలుస్తోంది. మీ కుటుంబ సభ్యులు లేదా స్నేహితులకు కాల్ చేద్దామా?",
                            addToChat = true,
                            mood = UserMood.LONELY
                        )
                    } else {
                        speak(
                            "ఇది ఫోన్ కమాండ్ కాదు. సాధారణ ప్రశ్నలు అడగాలంటే పైన AI బటన్ ఆన్ చేయండి.",
                            addToChat = true
                        )
                    }
                } else {
                    isThinkingAi = true
                    firstAudioLogged = false
                    statusText = "ఆలోచిస్తున్నాను..."
                    playFillerSound()

                    var firstSentenceSpoken = false
                    var slowNotified = false
                    val slowFallbackJob = scope.launch {
                        delay(3000L)
                        if (isThinkingAi && !firstSentenceSpoken && ttsReady) {
                            slowNotified = true
                            applyMoodTts(detectedMood)
                            tts.speak("నెట్‌వర్క్ కొంచెం స్లోగా ఉంది, ఒక్క క్షణం...", TextToSpeech.QUEUE_FLUSH, null, "aira_filler")
                        }
                    }

                    scope.launch {
                        AiChatHelper.askGeminiStream(
                            question = cmd.rawText,
                            recentTurns = chatMessages.dropLast(1),
                            kidsMode = safeModeEnabled,
                            mood = detectedMood,
                            onFirstToken = { firstTokMs ->
                                slowFallbackJob.cancel()
                                val sttMs = if (speechEndTimeMs > 0L) (sttDoneTimeMs - speechEndTimeMs).coerceAtLeast(0L) else 0L
                                Log.d("AiraLatency", "STT: ${sttMs}ms | AI 1st Token: ${firstTokMs}ms")
                            },
                            onSentence = { sentence ->
                                if (ttsReady) {
                                    applyMoodTts(detectedMood)
                                    if (!firstSentenceSpoken) {
                                        firstSentenceSpoken = true
                                        isSpeaking = true
                                        statusText = sentence
                                        tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "aira_stream_first")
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
                                AiraSafety.logActivity("⚡ STT:${sttMs}ms | Token:${firstTokMs}ms | Reply:${totalToFirstAudio}ms")

                                val extraBreak = if (aiChatCount % 8 == 0) {
                                    " మనం చాలాసేపు మాట్లాడుకున్నాం, కాసేపు విశ్రాంతి తీసుకోండి."
                                } else ""
                                val finalDisplay = fullReply + extraBreak
                                statusText = finalDisplay
                                chatMessages.add(ChatTurn(isUser = false, text = finalDisplay))
                                if (chatMessages.size > 12) chatMessages.removeAt(0)

                                if (ttsReady) {
                                    if (!firstSentenceSpoken) {
                                        applyMoodTts(detectedMood)
                                        isSpeaking = true
                                        tts.speak(finalDisplay, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
                                    } else if (extraBreak.isNotEmpty()) {
                                        tts.speak(extraBreak, TextToSpeech.QUEUE_ADD, null, "aira_utt")
                                    } else {
                                        tts.speak("", TextToSpeech.QUEUE_ADD, null, "aira_utt")
                                    }
                                }
                            },
                            onError = { errMsg ->
                                slowFallbackJob.cancel()
                                isThinkingAi = false
                                if (slowNotified) {
                                    speak("నెట్‌వర్క్ చాలా స్లోగా ఉంది. దయచేసి కొంచెం సేపు ఆగి అడగండి.", addToChat = true, mood = detectedMood)
                                } else {
                                    speak(errMsg, addToChat = true, mood = detectedMood)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            showMicConsent = true
            return
        }
        stopAllAudio()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                statusText = "వింటున్నాను... (ఆపాలంటే 'ఆగు' అనండి)"
            }
            override fun onBeginningOfSpeech() {
                lastSpeechTimeMs = System.currentTimeMillis()
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
                speechEndTimeMs = System.currentTimeMillis()
                Log.d("AiraLatency", "End of speech detected")
            }
            override fun onError(error: Int) {
                isListening = false
                val withinSilenceLimit = System.currentTimeMillis() - lastSpeechTimeMs < 30_000L
                if (handsFreeActive && withinSilenceLimit && !isSpeaking && !isThinkingAi) {
                    mainHandler.postDelayed({
                        if (handsFreeActive && !isListening && !isSpeaking && !isThinkingAi &&
                            (System.currentTimeMillis() - lastSpeechTimeMs < 30_000L)
                        ) {
                            startListeningRef?.invoke()
                        }
                    }, 350L)
                } else if (!handsFreeActive) {
                    statusText = "సరిగ్గా వినిపించలేదు. మళ్ళీ Mic నొక్కండి."
                }
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                sttDoneTimeMs = System.currentTimeMillis()
                if (speechEndTimeMs > 0L) {
                    Log.d("AiraLatency", "STT time: ${sttDoneTimeMs - speechEndTimeMs}ms")
                }
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull().orEmpty()
                if (best.isNotEmpty()) {
                    handleCommand(best)
                } else if (handsFreeActive && (System.currentTimeMillis() - lastSpeechTimeMs < 30_000L)) {
                    mainHandler.postDelayed({
                        if (handsFreeActive && !isListening) startListeningRef?.invoke()
                    }, 350L)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    LaunchedEffect(Unit) {
        startListeningRef = { startListening() }
    }

    DisposableEffect(Unit) {
        val stopReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                handsFreeActive = false
                micServiceStarted = false
                try { speechRecognizer.stopListening() } catch (_: Exception) { }
                isListening = false
                stopAllAudio()
                statusText = "నోటిఫికేషన్ ద్వారా ఆపబడింది."
            }
        }
        ContextCompat.registerReceiver(
            context,
            stopReceiver,
            IntentFilter(HandsFreeMicService.ACTION_HANDSFREE_STOPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            handsFreeActive = false
            try { context.unregisterReceiver(stopReceiver) } catch (_: Exception) { }
            if (micServiceStarted) {
                try { HandsFreeMicService.stop(context) } catch (_: Exception) { }
            }
            stopAllAudio()
            speechRecognizer.destroy()
            tts.shutdown()
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isListening || isSpeaking) 1.18f else 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isListening || isSpeaking) 650 else 1800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF070B14), Color(0xFF0F172A), Color(0xFF090D18))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            if (handsFreeActive) Color(0xFF22C55E) else Color(0xFF38BDF8)
                        )
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text("Aira", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(
                        text = if (onlineAiEnabled) "Telugu Voice AI" else "On-Device Private",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HeaderIconPill("🆘") { showSosSetupDialog = true }
                HeaderIconPill("📋") { showHistoryDialog = true }
                HeaderIconPill("🔊") {
                    if (teluguVoices.isNotEmpty()) {
                        voiceIndex = (voiceIndex + 1) % teluguVoices.size
                        tts.voice = teluguVoices[voiceIndex]
                        speak("కొత్త వాయిస్ సెట్ అయింది.")
                    } else {
                        speak("తెలుగు వాయిస్ ఒకటే ఉంది.")
                    }
                }
                HeaderIconPill("💬") { showFeedbackDialog = true }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Mode Toggle Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeChip(
                label = if (safeModeEnabled) "👶 Safe: ON" else "👶 Safe: OFF",
                active = safeModeEnabled,
                activeColor = Color(0xFF10B981)
            ) {
                safeModeEnabled = !safeModeEnabled
                speak(if (safeModeEnabled) "సేఫ్ మోడ్ ఆన్ అయింది." else "సేఫ్ మోడ్ ఆఫ్ అయింది.")
            }

            ModeChip(
                label = if (onlineAiEnabled) "🤖 AI: ON" else "🤖 AI: OFF",
                active = onlineAiEnabled,
                activeColor = Color(0xFF38BDF8)
            ) {
                if (!onlineAiEnabled) showOnlineAiConsent = true
                else {
                    onlineAiEnabled = false
                    speak("ఆన్‌లైన్ ఏఐ ఆఫ్ అయింది.")
                }
            }

            ModeChip(
                label = if (realVoiceEnabled) "🎙️ Real: ON" else "🎙️ Real: OFF",
                active = realVoiceEnabled,
                activeColor = Color(0xFFA855F7)
            ) {
                realVoiceEnabled = !realVoiceEnabled
                speak(if (realVoiceEnabled) "రియల్ వాయిస్ ఆన్ అయింది." else "ఫోన్ వాయిస్ ఆన్ అయింది.")
            }
        }

        Spacer(Modifier.height(10.dp))

        // Middle Scrollable Content (Alerts, Chat, Quick Prompts)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(chatScrollState),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (showCrisisCard) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("💛 మీరు ఒంటరిగా లేరు — సహాయం అందుబాటులో ఉంది", fontWeight = FontWeight.Bold, color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", "14416", null)))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("📞 Tele MANAS (14416) - 24/7 ఉచిత సహాయం") }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", "112", null)))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("🆘 Emergency (112)") }
                        val sosFirst = AiraSafety.getSosNumbers(context).firstOrNull()
                        if (sosFirst != null) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", sosFirst, null)))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("👨‍👩‍👧 ఫ్యామిలీకి కాల్ చేయండి") }
                        }
                    }
                }
            }

            if (showLonelyCard) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("👨‍👩‍👧 మీ కుటుంబ సభ్యులతో మాట్లాడితే బాగుంటుందేమో!", fontWeight = FontWeight.Medium, color = Color.White)
                        Spacer(Modifier.height(8.dp))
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
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF450A0A))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        when (alert) {
                            is AiraAlert.ScamWarning -> {
                                Text("🚨 మోసం మెసేజ్ హెచ్చరిక!", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                                Text("${alert.sender} నుండి అనుమానాస్పద లింక్/మెసేజ్ వచ్చింది. లింక్ ఓపెన్ చేయకండి.", color = Color.White)
                                Spacer(Modifier.height(6.dp))
                                TextButton(onClick = { activeAlert = null }) { Text("సరే, తీసివేయి") }
                            }
                            is AiraAlert.OtpCallWarning -> {
                                Text("🔐 ఓటీపీ రక్షణ హెచ్చరిక!", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                                Text("కాల్ మధ్యలో ఓటీపీ వచ్చింది! ఎవ్వరికీ చెప్పకండి, బ్యాంకు ఎన్నడూ అడగదు.", color = Color.White)
                                Spacer(Modifier.height(6.dp))
                                TextButton(onClick = { activeAlert = null }) { Text("సరే, అర్థమైంది") }
                            }
                            is AiraAlert.DebitAlert -> {
                                Text("💸 డబ్బు అలర్ట్: ${alert.amountText}", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                                Text("మీ అకౌంట్ నుండి ${alert.amountText} కట్ అయ్యాయి. మీరే చేశారా?", color = Color.White)
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { activeAlert = null }) { Text("నేనే చేశాను") }
                                    Button(onClick = {
                                        activeAlert = null
                                        pendingAction = PendingAction.CallCyberCrime1930
                                        pendingPrompt = "సైబర్ క్రైమ్ హెల్ప్‌లైన్ 1930 కి కాల్ చేయాలా?"
                                        speak(pendingPrompt)
                                    }) { Text("నేను చేయలేదు (1930)") }
                                }
                            }
                        }
                    }
                }
            }

            if (pendingAction != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(pendingPrompt, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                        if (isCountingDown) {
                            Text(
                                "$countdownSeconds సెకన్లలో జరుగుతుంది...",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8)
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = {
                                isCountingDown = false
                                pendingAction = null
                                countdownSeconds = 0
                                speak("రద్దు చేశాను.")
                            }) { Text("Cancel (రద్దు)") }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = {
                                    pendingAction = null
                                    speak("సరే, వద్దు.")
                                }) { Text("Vaddu") }
                                Button(onClick = { isCountingDown = true }) { Text("Sare") }
                            }
                        }
                    }
                }
            }

            if (disambiguationContacts.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("ఎవరికి కాల్/మెసేజ్ చేయాలి?", fontWeight = FontWeight.Bold, color = Color.White)
                        Spacer(Modifier.height(6.dp))
                        disambiguationContacts.forEach { contact ->
                            val last4 = contact.phone.filter { it.isDigit() }.takeLast(4)
                            OutlinedButton(
                                onClick = {
                                    val msg = disambiguationMessage
                                    disambiguationContacts = emptyList()
                                    if (msg != null) {
                                        pendingAction = PendingAction.SendWhatsApp(contact, msg)
                                        pendingPrompt = "${contact.name} ($last4) కి '$msg' పంపాలా?"
                                    } else {
                                        pendingAction = PendingAction.MakeCall(contact)
                                        pendingPrompt = "${contact.name} ($last4) కి కాల్ చేయాలా?"
                                    }
                                    speak(pendingPrompt)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("${contact.name} (****$last4)") }
                        }
                    }
                }
            }

            if (chatMessages.isEmpty()) {
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF111827))
                        .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(22.dp))
                        .padding(18.dp)
                ) {
                    Column {
                        Text(
                            "నమస్కారం! నేను Aira 👋",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "క్రింది Mic నొక్కి తెలుగులో మాట్లాడండి, లేదా వీటిలో ఒకటి ట్యాప్ చేయండి:",
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8)
                        )
                        Spacer(Modifier.height(12.dp))
                        val suggestions = listOf(
                            "☀️ హైదరాబాద్ వాతావరణం ఎలా ఉంది?",
                            "🔦 టార్చ్ ఆన్ చేయి",
                            "📩 కొత్త మెసేజ్‌లు చదువు",
                            "📰 ఈ రోజు ముఖ్య వార్తలు ఏంటి?"
                        )
                        suggestions.forEach { prompt ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF1E293B))
                                    .clickable {
                                        val clean = prompt.substringAfter(" ").trim()
                                        handleCommand(clean)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(prompt, fontSize = 13.sp, color = Color(0xFFE2E8F0))
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { chatMessages.clear() }) {
                        Text("🗑️ Clear Chat", fontSize = 12.sp, color = Color(0xFF94A3B8))
                    }
                }
                chatMessages.forEach { msg ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 290.dp)
                                .clip(
                                    RoundedCornerShape(
                                        topStart = 18.dp,
                                        topEnd = 18.dp,
                                        bottomStart = if (msg.isUser) 18.dp else 4.dp,
                                        bottomEnd = if (msg.isUser) 4.dp else 18.dp
                                    )
                                )
                                .background(
                                    if (msg.isUser) Color(0xFF4F46E5) else Color(0xFF1E293B)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (msg.isUser) Color(0xFF6366F1) else Color(0xFF334155),
                                    shape = RoundedCornerShape(
                                        topStart = 18.dp,
                                        topEnd = 18.dp,
                                        bottomStart = if (msg.isUser) 18.dp else 4.dp,
                                        bottomEnd = if (msg.isUser) 4.dp else 18.dp
                                    )
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = msg.text,
                                fontSize = 15.sp,
                                color = Color(0xFFF8FAFC)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Bottom Docked Glowing Voice Orb Area
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(26.dp))
                .padding(vertical = 14.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = statusText,
                fontSize = 13.sp,
                color = Color(0xFFCBD5E1),
                textAlign = TextAlign.Center,
                maxLines = 2
            )

            Spacer(Modifier.height(14.dp))

            val orbColors = when {
                isSpeaking -> listOf(Color(0xFF10B981), Color(0xFF059669))
                isListening || handsFreeActive -> listOf(Color(0xFFF43F5E), Color(0xFFE11D48))
                isThinkingAi -> listOf(Color(0xFFF59E0B), Color(0xFFD97706))
                else -> listOf(Color(0xFF38BDF8), Color(0xFF6366F1))
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(118.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(106.dp)
                        .scale(pulseScale)
                        .clip(CircleShape)
                        .background(orbColors.first().copy(alpha = 0.22f))
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(86.dp)
                        .clip(CircleShape)
                        .background(Brush.radialGradient(orbColors))
                        .clickable(enabled = !isThinkingAi) {
                            if (isSpeaking) {
                                handsFreeActive = true
                                lastSpeechTimeMs = System.currentTimeMillis()
                                startListening()
                            } else if (handsFreeActive || isListening) {
                                handsFreeActive = false
                                try { speechRecognizer.stopListening() } catch (_: Exception) { }
                                isListening = false
                                stopAllAudio()
                                statusText = "ఆపాను. మళ్ళీ మాట్లాడాలంటే Mic నొక్కండి."
                            } else {
                                handsFreeActive = true
                                lastSpeechTimeMs = System.currentTimeMillis()
                                startListening()
                            }
                        }
                ) {
                    Text(
                        text = when {
                            isThinkingAi -> "⏳"
                            isSpeaking -> "🗣️\nInterrupt"
                            isListening -> "🔴\nStop"
                            handsFreeActive -> "🔴\nStop"
                            else -> "🎤\nSpeak"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "🎧 Earphones వాడితే echo లేకుండా ఇంకా బాగా మాట్లాడవచ్చు",
                fontSize = 11.sp,
                color = Color(0xFF64748B),
                textAlign = TextAlign.Center
            )
        }
    }

    if (showMicConsent) {
        AlertDialog(
            onDismissRequest = { showMicConsent = false },
            title = { Text("మైక్ అనుమతి (DPDP Privacy)") },
            text = { Text("మీరు మాట్లాడినది వినడానికి మైక్ అనుమతి అవసరం. Aira మీ వాయిస్ రికార్డింగ్‌ను ఎక్కడా సేవ్ చేయదు.") },
            confirmButton = {
                Button(onClick = {
                    showMicConsent = false
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
            title = { Text("Online AI అనుమతి") },
            text = {
                Text(
                    "Online AI ఆన్ చేస్తే, కేవలం మీ సాధారణ ప్రశ్నలు మాత్రమే Google Gemini కి వెళ్తాయి. " +
                    "మీ కాంటాక్ట్స్, OTPలు, బ్యాంకు వివరాలు, మెసేజ్‌లు ఎప్పుడూ బయటకు వెళ్ళవు."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showOnlineAiConsent = false
                    onlineAiEnabled = true
                    speak("ఆన్‌లైన్ ఏఐ ఆన్ అయింది. ఇప్పుడు ఏదైనా ప్రశ్న అడగండి.")
                }) { Text("ఆన్ చేయి") }
            },
            dismissButton = {
                TextButton(onClick = { showOnlineAiConsent = false }) { Text("వద్దు") }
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
}

@Composable
private fun HeaderIconPill(icon: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0xFF334155), CircleShape)
            .clickable { onClick() }
    ) {
        Text(icon, fontSize = 15.sp)
    }
}

@Composable
private fun ModeChip(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) activeColor.copy(alpha = 0.16f) else Color(0xFF1E293B))
            .border(
                width = 1.dp,
                color = if (active) activeColor else Color(0xFF334155),
                shape = RoundedCornerShape(50)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) activeColor else Color(0xFF94A3B8)
        )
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
            context.startActivity(Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri))
            AiraSafety.logActivity("${action.contact.name} కి కాల్ చేశాను")
            speak("${action.contact.name} కి కాల్ చేస్తున్నాను.", false)
        }
        is PendingAction.SendWhatsApp -> {
            val digits = action.contact.phone.filter { it.isDigit() }
            val formatted = if (digits.length == 10) "91$digits" else digits
            val url = "https://wa.me/$formatted?text=${Uri.encode(action.message)}"
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            AiraSafety.logActivity("${action.contact.name} కి వాట్సాప్ ఓపెన్ చేశాను")
            speak("వాట్సాప్ ఓపెన్ చేస్తున్నాను. Send నొక్కండి.", false)
        }
        is PendingAction.SetAlarm -> {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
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
            "https://maps.google.com/?q=${best.latitude},${best.longitude}"
        } else {
            "లొకేషన్ అందుబాటులో లేదు"
        }
    } catch (_: Exception) {
        "లొకేషన్ అందుబాటులో లేదు"
    }
}

private fun toggleTorch(context: Context, turnOn: Boolean, speak: (String) -> Unit) {
    try {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull() ?: return
        cm.setTorchMode(camId, turnOn)
        speak(if (turnOn) "టార్చ్ ఆన్ చేశాను." else "టార్చ్ ఆఫ్ చేశాను.")
    } catch (e: Exception) {
        speak("టార్చ్ ఆన్ కాలేదు.")
    }
}

private fun openAppSafely(
    context: Context,
    query: String,
    safeMode: Boolean,
    speak: (String) -> Unit
) {
    val q = CommandHelper.teluguToEnglish(query).lowercase()
    val blockedInSafeMode = listOf("phonepe", "gpay", "paytm", "bhim", "tez", "play store", "vending")
    if (safeMode && blockedInSafeMode.any { q.contains(it) }) {
        speak("సేఫ్ మోడ్ లో పేమెంట్ యాప్స్ లేదా ప్లే స్టోర్ ఓపెన్ చేయలేను.")
        return
    }
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
    val apps = pm.queryIntentActivities(intent, 0)
    val match = apps.firstOrNull {
        val label = it.loadLabel(pm).toString().lowercase()
        label.contains(q) || q.contains(label)
    }
    if (match != null) {
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
        if (launch != null) {
            context.startActivity(launch)
            AiraSafety.logActivity("${match.loadLabel(pm)} ఓపెన్ చేశాను")
            speak("${match.loadLabel(pm)} ఓపెన్ చేస్తున్నాను.")
            return
        }
    }
    speak("$query యాప్ దొరకలేదు.")
}

private fun findContacts(context: Context, query: String): List<ContactMatch> {
    val results = mutableListOf<ContactMatch>()
    val qLower = query.trim().lowercase()
    val qEng = CommandHelper.teluguToEnglish(qLower)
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
    cursor?.use { c ->
        val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        while (c.moveToNext()) {
            val name = c.getString(nameIdx).orEmpty().trim()
            val phone = c.getString(numIdx).orEmpty().trim()
            if (name.isEmpty() || phone.isEmpty()) continue
            val nameLower = name.lowercase()
            val nameEng = CommandHelper.teluguToEnglish(nameLower)
            if (nameLower.contains(qLower) || nameEng.contains(qEng) || qEng.contains(nameEng)) {
                if (results.none { it.phone == phone }) {
                    results.add(ContactMatch(name, phone))
                }
            }
        }
    }
    return results
}
