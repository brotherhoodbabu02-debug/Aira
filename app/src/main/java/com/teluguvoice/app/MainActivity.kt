package com.teluguvoice.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

data class ContactMatch(val name: String, val phone: String)

sealed class PendingAction {
    data class MakeCall(val contact: ContactMatch) : PendingAction()
    data class SendWhatsApp(val contact: ContactMatch, val message: String) : PendingAction()
    data class SetAlarm(val hour: Int, val minute: Int) : PendingAction()
    object CallEmergency112 : PendingAction()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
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

    var statusText by remember { mutableStateOf("మాట్లాడటానికి Speak బటన్ నొక్కండి") }
    var heardText by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var isThinkingAi by remember { mutableStateOf(false) }

    var safeModeEnabled by remember { mutableStateOf(true) }
    var onlineAiEnabled by remember { mutableStateOf(false) }
    var showOnlineAiConsent by remember { mutableStateOf(false) }
    var showMicConsent by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var feedbackInput by remember { mutableStateOf("") }

    var pendingAction by remember { mutableStateOf<PendingAction?>(null) }
    var pendingPrompt by remember { mutableStateOf("") }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var isCountingDown by remember { mutableStateOf(false) }
    var disambiguationContacts by remember { mutableStateOf<List<ContactMatch>>(emptyList()) }
    var disambiguationMessage by remember { mutableStateOf<String?>(null) }

    var ttsReady by remember { mutableStateOf(false) }
    var teluguVoices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var voiceIndex by remember { mutableIntStateOf(0) }

    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                engine?.language = Locale("te", "IN")
                val voices = engine?.voices?.filter {
                    it.locale.language == "te"
                }?.sortedBy { it.name } ?: emptyList()
                teluguVoices = voices
                ttsReady = true
            }
        }
        engine
    }

    fun speak(text: String) {
        statusText = text
        if (ttsReady) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "aira_utt")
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
                executePendingAction(context, act, ::speak)
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            statusText = "మైక్ అనుమతి వచ్చింది. ఇప్పుడు Speak నొక్కండి."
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

    fun handleCommand(rawText: String) {
        heardText = rawText
        pendingAction = null
        isCountingDown = false
        disambiguationContacts = emptyList()

        when (val cmd = CommandHelper.parse(rawText)) {
            is VoiceCommand.Emergency112 -> {
                pendingAction = PendingAction.CallEmergency112
                pendingPrompt = "అత్యవసర సహాయం కోసం 112 కి కాల్ చేయాలా?"
                speak(pendingPrompt)
            }

            is VoiceCommand.HealthMoneyGuard -> {
                speak("ఆరోగ్యం లేదా డబ్బు విషయాల్లో నేను సలహా ఇవ్వలేను. దయచేసి డాక్టర్ లేదా కుటుంబ సభ్యులను అడగండి.")
            }

            is VoiceCommand.Torch -> {
                toggleTorch(context, cmd.turnOn, ::speak)
            }

            is VoiceCommand.Alarm -> {
                pendingAction = PendingAction.SetAlarm(cmd.hour, cmd.minute)
                pendingPrompt = "${cmd.hour}:${cmd.minute.toString().padStart(2, '0')} కి అలారం పెట్టాలా?"
                speak(pendingPrompt)
            }

            is VoiceCommand.ReadMessages -> {
                val enabledListeners = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                if (!enabledListeners.contains(context.packageName)) {
                    speak("మెసేజ్‌లు చదవడానికి నోటిఫికేషన్ అనుమతి ఆన్ చేయండి.")
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } else {
                    val msgs = MessageNotificationService.getRecentMessages()
                    if (msgs.isEmpty()) {
                        speak("కొత్త మెసేజ్‌లు ఏమీ లేవు.")
                    } else {
                        speak(msgs.joinToString(". "))
                    }
                }
            }

            is VoiceCommand.Call -> {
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
                if (safeModeEnabled) {
                    speak("సేఫ్ మోడ్ ఆన్ లో ఉంది కాబట్టి పాటలు ఆన్ చేయలేను.")
                } else {
                    val intent = Intent(Intent.ACTION_SEARCH).apply {
                        setPackage("com.google.android.youtube")
                        putExtra("query", cmd.query)
                    }
                    try {
                        context.startActivity(intent)
                        speak("${cmd.query} పెడుతున్నాను.")
                    } catch (e: Exception) {
                        speak("యూట్యూబ్ యాప్ ఓపెన్ కాలేదు.")
                    }
                }
            }

            is VoiceCommand.OpenApp -> {
                openAppSafely(context, cmd.appQuery, safeModeEnabled, ::speak)
            }

            is VoiceCommand.Unknown -> {
                if (!onlineAiEnabled) {
                    speak("ఇది ఫోన్ కమాండ్ కాదు. సాధారణ ప్రశ్నలు అడగాలంటే పైన Online AI ఆన్ చేయండి.")
                } else {
                    isThinkingAi = true
                    statusText = "ఆలోచిస్తున్నాను..."
                    scope.launch {
                        val result = AiChatHelper.askGemini(cmd.rawText)
                        isThinkingAi = false
                        when (result) {
                            is AiResult.Success -> speak(result.reply)
                            is AiResult.Error -> speak(result.message)
                        }
                    }
                }
            }
        }
    }

    val speechRecognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }

    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            showMicConsent = true
            return
        }
        if (ttsReady) tts.stop()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                statusText = "వింటున్నాను... మాట్లాడండి"
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false }
            override fun onError(error: Int) {
                isListening = false
                speak("సరిగ్గా వినిపించలేదు. మళ్ళీ చెప్పండి.")
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull().orEmpty()
                if (best.isNotEmpty()) {
                    handleCommand(best)
                } else {
                    speak("ఏమీ వినిపించలేదు.")
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    DisposableEffect(Unit) {
        onDispose {
            speechRecognizer.destroy()
            tts.shutdown()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Aira", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = {
                if (teluguVoices.isNotEmpty()) {
                    voiceIndex = (voiceIndex + 1) % teluguVoices.size
                    tts.voice = teluguVoices[voiceIndex]
                    speak("కొత్త వాయిస్ సెట్ అయింది.")
                } else {
                    speak("తెలుగు వాయిస్ ఒకటే ఉంది.")
                }
            }) {
                Text("🔊 Voice మార్చు")
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = {
                safeModeEnabled = !safeModeEnabled
                speak(if (safeModeEnabled) "సేఫ్ మోడ్ ఆన్ అయింది." else "సేఫ్ మోడ్ ఆఫ్ అయింది.")
            }) {
                Text(if (safeModeEnabled) "👶 Safe: ON" else "👶 Safe: OFF", fontSize = 13.sp)
            }

            TextButton(onClick = {
                if (!onlineAiEnabled) {
                    showOnlineAiConsent = true
                } else {
                    onlineAiEnabled = false
                    speak("ఆన్‌లైన్ ఏఐ ఆఫ్ అయింది.")
                }
            }) {
                Text(
                    if (onlineAiEnabled) "🤖 Online AI: ON" else "🤖 Online AI: OFF",
                    fontSize = 13.sp
                )
            }

            TextButton(onClick = { showFeedbackDialog = true }) {
                Text("💬 సమస్య", fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(20.dp))

        if (heardText.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = heardText,
                    modifier = Modifier.padding(16.dp),
                    fontSize = 17.sp,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        if (pendingAction != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(pendingPrompt, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(12.dp))
                    if (isCountingDown) {
                        Text(
                            "$countdownSeconds సెకన్లలో జరుగుతుంది...",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            isCountingDown = false
                            pendingAction = null
                            countdownSeconds = 0
                            speak("రద్దు చేశాను.")
                        }) {
                            Text("Cancel (రద్దు)")
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = {
                                pendingAction = null
                                speak("సరే, వద్దు.")
                            }) {
                                Text("Vaddu")
                            }
                            Button(onClick = { isCountingDown = true }) {
                                Text("Sare")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (disambiguationContacts.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("ఎవరికి కాల్/మెసేజ్ చేయాలి?", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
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
                        ) {
                            Text("${contact.name} (****$last4)")
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = statusText,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(Modifier.height(20.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { startListening() },
                enabled = !isListening && !isThinkingAi,
                shape = CircleShape,
                modifier = Modifier.size(110.dp)
            ) {
                Text(
                    text = if (isListening) "Listening..." else "🎤\nSpeak",
                    textAlign = TextAlign.Center
                )
            }

            OutlinedButton(onClick = {
                if (ttsReady) tts.stop()
                statusText = "ఆపాను."
            }) {
                Text("⏹️ ఆపు")
            }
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

private fun executePendingAction(
    context: Context,
    action: PendingAction,
    speak: (String) -> Unit
) {
    when (action) {
        is PendingAction.MakeCall -> {
            val uri = Uri.fromParts("tel", action.contact.phone, null)
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
            context.startActivity(intent)
            speak("${action.contact.name} కి కాల్ చేస్తున్నాను.")
        }
        is PendingAction.SendWhatsApp -> {
            val digits = action.contact.phone.filter { it.isDigit() }
            val formatted = if (digits.length == 10) "91$digits" else digits
            val url = "https://wa.me/$formatted?text=${Uri.encode(action.message)}"
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            speak("వాట్సాప్ ఓపెన్ చేస్తున్నాను. Send నొక్కండి.")
        }
        is PendingAction.SetAlarm -> {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            context.startActivity(intent)
            speak("అలారం సెట్ చేస్తున్నాను.")
        }
        is PendingAction.CallEmergency112 -> {
            val uri = Uri.fromParts("tel", "112", null)
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
            val intent = Intent(if (hasPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
            context.startActivity(intent)
            speak("112 కి కాల్ చేస్తున్నాను.")
        }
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
