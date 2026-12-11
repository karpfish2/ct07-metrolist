package com.metrolist.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.metrolist.android.key.KeyActivity
import com.metrolist.android.playback.MusicService

/**
 * CT07 fork: the ct07 build has no Compose UI. This stub keeps the launcher entry, the activity aliases and every
 * `Intent(context, MainActivity::class.java)` in the engine working, and forwards them to the Key interface.
 * The constants mirror src/fullUi/.../MainActivity.kt.
 */
class MainActivity : Activity() {
    companion object {
        const val ACTION_SEARCH = "com.metrolist.music.action.SEARCH"
        const val ACTION_PLAYLIST_IMPORT = "com.metrolist.music.action.PLAYLIST_IMPORT"
        const val EXTRA_IMPORT_RESULT_MESSAGE = "import_result_message"
        const val ACTION_DOWNLOADS = "com.metrolist.music.action.DOWNLOADS"
        const val ACTION_LISTEN_TOGETHER = "com.metrolist.music.action.LISTEN_TOGETHER"
        const val ACTION_LIBRARY = "com.metrolist.music.action.LIBRARY"
        const val ACTION_UPDATES = "com.metrolist.music.action.UPDATES"
        const val EXTRA_UPDATE_INSTALL_ERROR = "update_install_error"
        const val EXTRA_UPDATE_INSTALL_ATTEMPT = "update_install_attempt"
        const val ACTION_LOGIN = "com.metrolist.music.action.LOGIN"
        const val ACTION_BACKUP_RESTORE = "com.metrolist.music.action.BACKUP_RESTORE"
        const val ACTION_RECOGNITION = "com.metrolist.music.action.RECOGNITION"
        const val ACTION_LASTFM = "com.metrolist.music.action.LASTFM"
        const val ACTION_OPEN_WIDGET_TARGET = "com.metrolist.music.action.OPEN_WIDGET_TARGET"
        const val EXTRA_WIDGET_TARGET_TYPE = "widget_target_type"
        const val EXTRA_WIDGET_TARGET_ID = "widget_target_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Sign-in lives in the Key menu; ACTION_LOGIN is only sent by the full UI's onboarding, which ct07 lacks.
        startActivity(
            Intent(this, KeyActivity::class.java)
                .putExtra(KeyActivity.EXTRA_PLAYER, intent?.action == MusicService.ACTION_OPEN_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
