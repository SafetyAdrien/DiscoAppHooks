package app.discoapphooks

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache

class DiscoApp : Application(), ImageLoaderFactory {
    /**
     * Process-wide Rust engine: it outlives the screen, so the bot's Gateway
     * connection (kept by [BotPresenceService]) survives the activity.
     */
    val engine: uniffi.discohook_core.Engine by lazy { uniffi.discohook_core.Engine(filesDir.absolutePath) }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                // Animated emojis / GIF avatars on every Android version
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(64L * 1024 * 1024).build() }
            .crossfade(true)
            .build()
}
