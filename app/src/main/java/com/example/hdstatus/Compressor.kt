package com.example.hdstatus

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class Preset(val name: String, val shortSide: Int, val videoBitrate: Int, val fps: Int)
val PRESETS = listOf(
    Preset("540p 1.0M", 540, 1_000_000, 30),
    Preset("720p 1.2M", 720, 1_200_000, 30),
    Preset("720p 1.8M", 720, 1_800_000, 30),
)
val TEST_PRESETS = listOf(
    Preset("T1_720p_4000k", 720, 4_000_000, 30),
    Preset("T2_720p_2000k", 720, 2_000_000, 30),
    Preset("T3_720p_1000k", 720, 1_000_000, 30),
    Preset("T4_720p_600k", 720, 600_000, 30),
    Preset("T5_540p_800k", 540, 800_000, 30),
    Preset("T6_540p_500k", 540, 500_000, 30),
)
const val SEGMENT_MS = 30_000L
const val IMAGE_MS = 5_000L

@OptIn(UnstableApi::class)
object Compressor {
    fun isImage(ctx: Context, uri: Uri) = ctx.contentResolver.getType(uri)?.startsWith("image/") == true

    fun clearOutput(ctx: Context) { File(ctx.cacheDir, "out").deleteRecursively() }

    private fun durationMs(ctx: Context, uri: Uri): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } finally { r.release() }
    }

    private fun displaySize(ctx: Context, uri: Uri): Pair<Int, Int> {
        if (isImage(ctx, uri)) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            return o.outWidth to o.outHeight
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rot == 90 || rot == 270) h to w else w to h
        } finally { r.release() }
    }

    private fun targetHeight(w: Int, h: Int, p: Preset): Int {
        val wanted = if (h >= w) p.shortSide * 16 / 9 else p.shortSide
        val t = if (h > 0) minOf(wanted, h) else wanted
        return (t - t % 2).coerceAtLeast(2)
    }

    suspend fun process(
        ctx: Context, uri: Uri, p: Preset,
        tag: String = "status", maxSegments: Int = Int.MAX_VALUE,
        onProgress: (Float) -> Unit
    ): List<File> {
        val dir = File(ctx.cacheDir, "out").apply { mkdirs() }
        val (sw, sh) = displaySize(ctx, uri)
        val fx = Effects(
            emptyList(),
            listOf(
                FrameDropEffect.createDefaultFrameDropEffect(p.fps.toFloat()),
                Presentation.createForHeight(targetHeight(sw, sh, p))
            )
        )
        val items = mutableListOf<EditedMediaItem>()
        if (isImage(ctx, uri)) {
            items += EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setDurationUs(IMAGE_MS * 1000).setFrameRate(p.fps).setEffects(fx).build()
        } else {
            val total = durationMs(ctx, uri)
            var s = 0L
            do {
                val e = minOf(s + SEGMENT_MS, total)
                val mi = MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s).setEndPositionMs(e).build()
                ).build()
                items += EditedMediaItem.Builder(mi).setEffects(fx).build()
                s = e
            } while (s < total && items.size < maxSegments)
        }
        return items.mapIndexed { i, item ->
            val out = File(dir, "${tag}_${i + 1}.mp4")
            export(ctx, item, p, out) { onProgress((i + it) / items.size) }
            out
        }
    }

    private suspend fun export(ctx: Context, item: EditedMediaItem, p: Preset, out: File, onP: (Float) -> Unit) =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { cont ->
                val handler = Handler(Looper.getMainLooper())
                val holder = ProgressHolder()
                lateinit var t: Transformer
                val poll = object : Runnable {
                    override fun run() {
                        if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) onP(holder.progress / 100f)
                        handler.postDelayed(this, 300)
                    }
                }
                val enc = DefaultEncoderFactory.Builder(ctx).setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder().setBitrate(p.videoBitrate).build()
                ).build()
                t = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(enc)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(c: Composition, r: ExportResult) {
                            handler.removeCallbacks(poll); cont.resume(Unit)
                        }
                        override fun onError(c: Composition, r: ExportResult, e: ExportException) {
                            handler.removeCallbacks(poll); cont.resumeWithException(e)
                        }
                    }).build()
                t.start(item, out.absolutePath)
                handler.post(poll)
                cont.invokeOnCancellation { handler.removeCallbacks(poll); t.cancel() }
            }
        }
}
