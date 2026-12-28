package org.telegram.messenger.forkgram

import org.telegram.messenger.DialogObject
import org.telegram.messenger.MessagesController

/**
 * Per-chat auto-translate that only uses the fork's own providers (DuckDuckGo or the
 * offline Translator app). It never sends Telegram's translate requests.
 */
object ForkAutoTranslate {

    private fun key(dialogId: Long) = "fork_auto_translate_$dialogId"

    @JvmStatic
    fun isOn(account: Int, dialogId: Long): Boolean =
        !DialogObject.isEncryptedDialog(dialogId) &&
            MessagesController.getMainSettings(account).getBoolean(key(dialogId), false)

    @JvmStatic
    fun set(account: Int, dialogId: Long, on: Boolean) {
        val editor = MessagesController.getMainSettings(account).edit()
        if (on) editor.putBoolean(key(dialogId), true) else editor.remove(key(dialogId))
        editor.apply()
    }

    @JvmStatic
    fun method(): String =
        if (ForkOfflineTranslate.provider() == ForkOfflineTranslate.PROVIDER_OFFLINE) "offline" else "alternative"
}
