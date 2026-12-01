package com.swordfish.lemuroid.app.shared.covers

import android.content.Context
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.widget.ImageView
import coil.ImageLoader
import coil.disk.DiskCache
import coil.imageLoader
import coil.load
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.swordfish.lemuroid.common.drawable.TextDrawable
import com.swordfish.lemuroid.common.graphics.ColorUtils
import com.swordfish.lemuroid.lib.library.db.entity.Game
import com.swordfish.lemuroid.lib.library.romm.RomMUris
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient

object CoverUtils {
    // Remote RomM games are desaturated, to distinguish them from the locally available ones.
    private val DESATURATION_FILTER =
        ColorMatrixColorFilter(
            ColorMatrix().apply { setSaturation(0f) },
        )

    // Covers with a clearly portrait aspect ratio (RomM and IGDB ones) are letterboxed instead
    // of center cropped, so that no part of the artwork is lost in the square tiles.
    private const val PORTRAIT_RATIO_THRESHOLD = 0.85f

    fun isPortraitCover(width: Number, height: Number): Boolean =
        width.toFloat() > 0f && height.toFloat() > 0f &&
            width.toFloat() / height.toFloat() < PORTRAIT_RATIO_THRESHOLD

    fun loadCover(
        game: Game,
        imageView: ImageView?,
    ) {
        if (imageView == null) return

        imageView.colorFilter = if (RomMUris.isRemoteUri(game.fileUri)) DESATURATION_FILTER else null
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP

        imageView.load(game.displayCoverUrl(), imageView.context.imageLoader) {
            val fallbackDrawable = getFallbackDrawable(game)
            fallback(fallbackDrawable)
            error(fallbackDrawable)
            listener(
                onSuccess = { _, result ->
                    if (isPortraitCover(result.drawable.intrinsicWidth, result.drawable.intrinsicHeight)) {
                        imageView.scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                },
            )
        }
    }

    fun buildImageLoader(applicationContext: Context): ImageLoader {
        return ImageLoader.Builder(applicationContext)
            .diskCache(
                DiskCache.Builder()
                    .directory(applicationContext.cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.20)
                    .build(),
            )
            .memoryCache {
                MemoryCache.Builder(applicationContext)
                    .maxSizePercent(0.20)
                    .build()
            }
            .okHttpClient {
                OkHttpClient.Builder()
                    .addNetworkInterceptor(ThrottleFailedThumbnailsInterceptor)
                    .build()
            }
            .crossfade(true)
            .interceptorDispatcher(Dispatchers.IO)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .respectCacheHeaders(false)
            .build()
    }

    fun getFallbackDrawable(game: Game) =
        TextDrawable(
            computeTitle(game),
            if (RomMUris.isRemoteUri(game.fileUri)) Color.LTGRAY else computeColor(game),
        )

    fun getFallbackRemoteUrl(game: Game): String {
        val color = Integer.toHexString(computeColor(game)).substring(2)
        val title = computeTitle(game)
        return "https://fakeimg.pl/512x512/$color/fff/?font=bebas&text=$title"
    }

    private fun computeTitle(game: Game): String {
        val sanitizedName =
            game.displayName()
                .replace(Regex("\\(.*\\)"), "")

        return sanitizedName.asSequence()
            .filter { it.isDigit() or it.isUpperCase() or (it == '&') }
            .take(3)
            .joinToString("")
            .ifBlank { game.displayName().first().toString() }
            .capitalize()
    }

    private fun computeColor(game: Game): Int {
        return ColorUtils.randomColor(game.title)
    }
}
