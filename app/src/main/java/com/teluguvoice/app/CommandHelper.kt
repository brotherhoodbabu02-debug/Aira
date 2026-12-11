    fun executeAction(context: Context, action: PendingAction): Pair<String, String> {
        return when (action) {
            is PendingAction.Torch -> setTorch(context, action.turnOn)
            is PendingAction.Alarm -> startAlarm(context, action.hour, action.minute)
            is PendingAction.OpenApp -> launchApp(context, action.label, action.packageName)
            is PendingAction.PlaySong -> startSong(context, action.query)
            is PendingAction.Call -> makeCall(context, action.contact)
        }
    }

    fun makeCall(context: Context, contact: ContactMatch, forceDialer: Boolean = false): Pair<String, String> {
        val cleanNumber = contact.phoneNumber.replace(Regex("[^0-9+]"), "")
        val uri = Uri.fromParts("tel", cleanNumber, null)
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        return if (!forceDialer && hasCallPerm) {
            val intent = Intent(Intent.ACTION_CALL, uri)
            context.startActivity(intent)
            Pair("${contact.name} ki call chestunnanu.", "${contact.name} కి కాల్ చేస్తున్నాను.")
        } else {
            val intent = Intent(Intent.ACTION_DIAL, uri)
            context.startActivity(intent)
            Pair("${contact.name} number dialer lo open chesanu.", "${contact.name} నంబర్ డయలర్ లో ఓపెన్ చేశాను.")
        }
    }
