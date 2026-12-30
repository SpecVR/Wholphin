package com.github.damontecres.wholphin.home

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.view.Surface
import timber.log.Timber

/** The surface the film is playing on. Every change gets a new number. */
object Picture {
    class Now(
        val surface: Surface?,
        val width: Int,
        val number: Int,
    )

    @Volatile
    var now = Now(null, 0, 0)
        private set

    @Synchronized
    fun on(
        surface: Surface?,
        width: Int,
    ) {
        if (now.surface !== surface) now = Now(surface, width, now.number + 1)
    }

    /** That one is finished with, unless another has started since. */
    @Synchronized
    fun off(surface: Surface?) {
        if (surface != null && now.surface === surface) on(null, 0)
    }
}

/**
 * Lets our home screen see the film, for the lights on the wall: it reads a small copy of the picture for its colours.
 * Asked with the number it has, this answers only if there's a newer one. Nobody else gets an answer.
 */
class PictureService : Service() {
    private val messenger =
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                if (message.what == GIVE) give(message)
                true
            },
        )

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun give(message: Message) {
        val to = message.replyTo ?: return
        val now = Picture.now
        if (now.number == message.arg1) return
        if (packageManager.getPackagesForUid(message.sendingUid)?.contains(HOME) != true) return
        val answer = Message.obtain(null, GIVE, now.number, now.width)
        answer.data = Bundle().apply { putParcelable("surface", now.surface?.takeIf { it.isValid }) }
        try {
            to.send(answer)
        } catch (ex: RemoteException) {
            Timber.w(ex, "The home screen has gone")
        }
    }

    companion object {
        const val GIVE = 3
        const val HOME = "com.mihir.tvnext"
    }
}
