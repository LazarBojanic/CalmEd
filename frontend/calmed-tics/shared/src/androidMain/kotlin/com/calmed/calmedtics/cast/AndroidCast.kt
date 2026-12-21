package com.calmed.calmedtics.cast

import android.content.Context
import androidx.annotation.Keep
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.cast.Cast
import androidx.media3.cast.CastParams
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

// CastContext reads this class by name before Media3 is allowed to create UI or a player.
@Keep
class CalmedCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

@OptIn(UnstableApi::class)
internal fun loadCast(context: Context, ready: () -> Unit, failed: (Throwable) -> Unit) {
    val main = ContextCompat.getMainExecutor(context)
    var finished = false
    fun failOnce(error: Throwable) {
        if (finished) return
        finished = true
        failed(error)
    }
    val loader = CastLoadExecutor(Dispatchers.IO.asExecutor()) { error ->
        main.execute { failOnce(error) }
    }
    CastContext.getSharedInstance(context, loader).addOnCompleteListener(main) { task ->
        if (finished) return@addOnCompleteListener
        if (!task.isSuccessful) {
            failOnce(task.exception ?: IllegalStateException("Cast initialization cancelled"))
            return@addOnCompleteListener
        }
        finished = true
        castOperation(failed) {
            val params = CastParams.Builder()
                .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
                .build()
            Cast.getSingletonInstance(context).initialize(params)
            ready()
        }
    }
}
