package com.teluguvoice.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    TeluguVoiceScreen()
                }
            }
        }
    }
}

@Composable
fun TeluguVoiceScreen() {
    val context = LocalContext.current

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasContactsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var hasCallPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var kidsSafeMode by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var feedbackNote by remember { mutableStateOf("") }

    var isListening by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Matladataniki Mic button nokkandi") }
    var spokenText by remember { mutableStateOf("Commands: Torch on, 6 ki alarm, Nanna ki call, WhatsApp pampu, Help (112)") }

    var pendingAction by remember { mutableStateOf<PendingAction?>(null) }
    var delayedAction by remember { mutableStateOf<PendingAction?>(null) }
    var countdownSeconds by remember { mutableIntStateOf(0) }

    var multipleContacts by remember { mutableStateOf<List<ContactMatch>>(emptyList()) }
    var pendingWhatsAppForMultiple by remember { mutableStateOf<String?>(null) }
    var askContactsConsentForName by remember { mutableStateOf<String?>(null) }
    var pendingWhatsAppForConsent by remember { mutableStateOf<String?>(null) }
    var askCallConsentContact by remember { mutableStateOf<ContactMatch?>(null) }
    var askNotificationConsent by remember { mutableStateOf(false) }

    var ttsReady by remember { mutableStateOf(false) }
    var teluguVoices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var currentVoiceIndex by remember { mutableIntStateOf(0) }

    val tts = remember {
        var instance: TextToSpeech? = null
        instance = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                instance?.language = Locale("te", "IN")
                val voices = instance?.voices
                    ?.filter { it.locale.language == "te" }
                    ?.sortedBy { it.name }
                    ?: emptyList()
                teluguVoices = voices
                if (voices.isNotEmpty()) {
                    instance?.voice = voices[0]
                }
                ttsReady = true
            }
        }
        instance
    }

    fun speakTelugu(text: String) {
        if (ttsReady) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tv_reply")
        }
    }

    fun executeNow(action: PendingAction) {
        if (action is PendingAction.Call && !hasCallPermission) {
            askCallConsentContact = action.contact
            statusText = "Direct call cheyadaniki Phone Call permission kavali."
            speakTelugu("డైరెక్ట్ కాల్ చేయడానికి ఫోన్ కాల్ పర్మిషన్ కావాలి.")
            return
        }
        val (displayMsg, speechMsg) = CommandHelper.executeAction(context, action)
        statusText = displayMsg
        speakTelugu(speechMsg)
    }

    // Point 2: 3-second Cancel countdown for Calls and WhatsApp
    LaunchedEffect(delayedAction, countdownSeconds) {
        val actionToRun = delayedAction ?: return@LaunchedEffect
        if (countdownSeconds > 0) {
            delay(1000L)
            countdownSeconds -= 1
        } else {
            delayedAction = null
            executeNow(actionToRun)
        }
    }

    fun confirmAndExecute(action: PendingAction) {
        pendingAction = null
        if (action.needs3SecDelay) {
            delayedAction = action
            countdownSeconds = 3
            statusText = "3 seconds lo chestunnanu... Cancel nokkochu"
            speakTelugu("మూడు సెకన్లలో చేస్తున్నాను, కావాలంటే క్యాన్సిల్ నొక్కండి.")
        } else {
            executeNow(action)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        statusText = if (granted) {
            "Permission vachindi! Ippudu Mic button nokkandi."
        } else {
            "Mic permission lekapothe voice vinadam kudaradu."
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasContactsPermission = granted
        val queryName = askContactsConsentForName
        val waMsg = pendingWhatsAppForConsent
        askContactsConsentForName = null
        pendingWhatsAppForConsent = null
        if (granted && !queryName.isNullOrBlank()) {
            when (val res = CommandHelper.searchContactForCall(context, queryName, waMsg)) {
                is CommandResult.ConfirmAction -> {
                    pendingAction = res.action
                    statusText = res.action.confirmDisplay
                    speakTelugu(res.action.confirmSpeech)
                }
                is CommandResult.MultipleContacts -> {
                    multipleContacts = res.matches
                    pendingWhatsAppForMultiple = res.pendingWhatsAppMsg
                    statusText = "Okati kante ekkuva contacts unnayi. Select cheyandi:"
                    speakTelugu("ఒకటి కంటే ఎక్కువ కాంటాక్ట్స్ ఉన్నాయి, ఎవరికి పంపాలో ఎంచుకోండి.")
                }
                is CommandResult.Error -> {
                    statusText = res.message
                    speakTelugu(res.speakText)
                }
                else -> {}
            }
        } else if (!granted) {
            statusText = "Contacts permission lekapothe peru chudadam kudaradu."
        }
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCallPermission = granted
        val contact = askCallConsentContact
        askCallConsentContact = null
        if (contact != null) {
            val (displayMsg, speechMsg) = CommandHelper.makeCall(context, contact, forceDialer = !granted)
            statusText = displayMsg
            speakTelugu(speechMsg)
        }
    }

    val speechRecognizer = remember {
        SpeechRecognizer.createSpeechRecognizer(context)
    }

    fun handleSpokenAlternatives(alternatives: List<String>) {
        val primary = alternatives.firstOrNull() ?: return
        val currentPending = pendingAction

        if (currentPending != null) {
            if (CommandHelper.isConfirmationYes(primary)) {
                confirmAndExecute(currentPending)
                return
            } else if (CommandHelper.isConfirmationNo(primary)) {
                pendingAction = null
                statusText = "Cancel chesanu."
                speakTelugu("సరే, ఆపేశాను.")
                return
            }
        }

        pendingAction = null
        delayedAction = null
        countdownSeconds = 0
        multipleContacts = emptyList()
        pendingWhatsAppForMultiple = null
        askContactsConsentForName = null
        pendingWhatsAppForConsent = null
        askCallConsentContact = null
        askNotificationConsent = false

        when (val result = CommandHelper.processAlternatives(context, alternatives, hasContactsPermission, kidsSafeMode)) {
            is CommandResult.ConfirmAction -> {
                pendingAction = result.action
                statusText = result.action.confirmDisplay
                speakTelugu(result.action.confirmSpeech)
            }
            is CommandResult.NeedContactsPermission -> {
                askContactsConsentForName = result.queryName
                pendingWhatsAppForConsent = result.pendingWhatsAppMsg
                statusText = "Contacts permission kavali."
                speakTelugu("కాంటాక్ట్స్ పర్మిషన్ కావాలి.")
            }
            is CommandResult.NeedNotificationPermission -> {
                askNotificationConsent = true
                statusText = "Messages chadavadaniki Notification Access kavali."
                speakTelugu("మెసేజ్‌లు చదవడానికి నోటిఫికేషన్ పర్మిషన్ కావాలి.")
            }
            is CommandResult.MultipleContacts -> {
                multipleContacts = result.matches
                pendingWhatsAppForMultiple = result.pendingWhatsAppMsg
                statusText = "Okati kante ekkuva contacts unnayi. Select cheyandi:"
                speakTelugu("ఒకటి కంటే ఎక్కువ కాంటాక్ట్స్ ఉన్నాయి, ఎంచుకోండి.")
            }
            is CommandResult.Error -> {
                statusText = result.message
                speakTelugu(result.speakText)
            }
        }
    }

    DisposableEffect(Unit) {
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                statusText = "Vintunnanu... Telugu lo matladandi"
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                isListening = false
                statusText = "Ardham chesukuntunnanu..."
            }

            override fun onError(error: Int) {
                isListening = false
                statusText = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Sarigga vinapadaledu. Malli try cheyandi."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Meeru emi matladaledu. Malli nokki matladandi."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission kavali."
                    else -> "Chinni error vachindi (code: $error). Malli try cheyandi."
                }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    spokenText = matches[0]
                    handleSpokenAlternatives(matches)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!partial.isNullOrEmpty()) {
                    spokenText = partial[0]
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }

        speechRecognizer.setRecognitionListener(listener)

        onDispose {
            speechRecognizer.destroy()
            tts.stop()
            tts.shutdown()
        }
    }

    fun startListening() {
        tts.stop()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            statusText = "Ee phone lo Speech Recognition available ga ledu."
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        }
        speechRecognizer.startListening(intent)
    }

    // Point 7: "సమస్య చెప్పండి" (Feedback) Dialog
    if (showFeedbackDialog) {
        AlertDialog(
            onDismissRequest = { showFeedbackDialog = false },
            title = { Text("సమస్య చెప్పండి (Report Issue)") },
            text = {
                Column {
                    Text("App lo em problem vachindo ikkada rayandi:", fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = feedbackNote,
                        onValueChange = { feedbackNote = it },
                        placeholder = { Text("Udaharana: Contact dorakaledu...") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "Telugu Voice Issue:\n$feedbackNote")
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Share problem"))
                    showFeedbackDialog = false
                }) {
                    Text("Share Cheyi")
                }
            },
            dismissButton = {
                TextButton(onClick = { showFeedbackDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Telugu Voice",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                TextButton(onClick = {
                    if (teluguVoices.isEmpty()) {
                        speakTelugu("హలో, నేను తెలుగు వాయిస్.")
                    } else {
                        currentVoiceIndex = (currentVoiceIndex + 1) % teluguVoices.size
                        tts.voice = teluguVoices[currentVoiceIndex]
                        statusText = "Voice ${currentVoiceIndex + 1}/${teluguVoices.size} select chesaru"
                        speakTelugu("హలో, నేను తెలుగు వాయిస్. ఈ వాయిస్ బాగుందా?")
                    }
                }) {
                    Text("🔊 Voice మార్చు")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = {
                    kidsSafeMode = !kidsSafeMode
                    statusText = if (kidsSafeMode) "Kids Safe Mode ON chesam" else "Kids Safe Mode OFF"
                }) {
                    Text(if (kidsSafeMode) "👶 Safe Mode: ON" else "👶 Safe Mode: OFF")
                }
                TextButton(onClick = { showFeedbackDialog = true }) {
                    Text("💬 సమస్య చెప్పండి")
                }
            }
        }

        if (!hasMicPermission) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Mic Permission Enduku Kavali?",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Meeru matladina Telugu matalni text ga marchadaniki maatrame Mic vadatamu. Mee voice ekkada store cheyyamu mariyu ye server ki pampamu.",
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    ) {
                        Text("Sare, Permission Ivvandi")
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Text(
                        text = spokenText,
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 3-Second Cancel Countdown Card (Point 2)
                if (delayedAction != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "$countdownSeconds seconds lo action chestunnanu...",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    delayedAction = null
                                    countdownSeconds = 0
                                    statusText = "Cancel chesanu!"
                                    speakTelugu("సరే, ఆపేశాను.")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text("CANCEL (ఆపు)")
                            }
                        }
                    }
                }

                // DPDP Consent Card for Notification Access
                if (askNotificationConsent) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Notification Access Enduku Kavali?",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Kotha WhatsApp / SMS messages chadivi vinipinchadaniki maatrame Notification Access kavali. Active ga unnappudu notification kanipistundi, ye data save/forward cheyyamu.",
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = { askNotificationConsent = false }) {
                                    Text("Vaddu")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = {
                                    askNotificationConsent = false
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                }) {
                                    Text("Settings Open Cheyi")
                                }
                            }
                        }
                    }
                }

                // DPDP Consent Card for Contacts
                if (askContactsConsentForName != null) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Contacts Permission Enduku Kavali?",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Meeru cheppina peru tho phone number kanukkovadaniki maatrame Contacts chustamu. Mee contacts ekkada save/upload cheyyamu.",
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = {
                                    askContactsConsentForName = null
                                    pendingWhatsAppForConsent = null
                                }) {
                                    Text("Vaddu")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = {
                                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                }) {
                                    Text("Permission Ivvandi")
                                }
                            }
                        }
                    }
                }

                // DPDP Consent Card for Direct Call
                askCallConsentContact?.let { contact ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Phone Call Permission Enduku Kavali?",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Meeru 'Sare' annaka direct ga call cheyadaniki maatrame Call permission vadatamu. Mee call history ekkada store cheyyamu.",
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = {
                                    askCallConsentContact = null
                                    val (d, s) = CommandHelper.makeCall(context, contact, forceDialer = true)
                                    statusText = d
                                    speakTelugu(s)
                                }) {
                                    Text("Dialer Open Cheyi")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = {
                                    callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                                }) {
                                    Text("Permission Ivvandi")
                                }
                            }
                        }
                    }
                }

                // Voice + Button Confirmation Card
                pendingAction?.let { action ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = action.confirmDisplay,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row {
                                OutlinedButton(onClick = {
                                    pendingAction = null
                                    statusText = "Cancel chesanu."
                                    speakTelugu("సరే, ఆపేశాను.")
                                }) {
                                    Text("Vaddu")
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Button(onClick = { confirmAndExecute(action) }) {
                                    Text("Sare")
                                }
                            }
                        }
                    }
                }

                // Multiple Contacts Selection Card
                if (multipleContacts.isNotEmpty()) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Evariko select cheyandi:",
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            multipleContacts.forEach { contact ->
                                OutlinedButton(
                                    onClick = {
                                        val waMsg = pendingWhatsAppForMultiple
                                        multipleContacts = emptyList()
                                        pendingWhatsAppForMultiple = null
                                        val nextAction = if (waMsg != null) {
                                            PendingAction.SendWhatsApp(contact, waMsg)
                                        } else {
                                            PendingAction.Call(contact)
                                        }
                                        pendingAction = nextAction
                                        statusText = nextAction.confirmDisplay
                                        speakTelugu(nextAction.confirmSpeech)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                ) {
                                    Text("${contact.name} (Last 4: ${contact.last4Digits()})")
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = statusText,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    if (!hasMicPermission) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else if (isListening) {
                        speechRecognizer.stopListening()
                        isListening = false
                    } else {
                        startListening()
                    }
                },
                shape = CircleShape,
                modifier = Modifier.size(110.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isListening) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            ) {
                Text(
                    text = if (isListening) "Stop" else "🎤\nSpeak",
                    fontSize = 18.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
