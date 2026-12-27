package kr.kopatcher.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.widget.RemoteViews
import kr.kopatcher.app.MainActivity
import kr.kopatcher.app.R

/** The worker and debug preview share the same SystemUI templates and artwork. */
internal class PatchNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val backdrop by lazy { auroraBackdrop() }

    init {
        manager.createNotificationChannels(listOf(
            NotificationChannel(PROGRESS, "한글패치 진행 상태", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(RESULT, "한글패치 완료 알림", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun build(notice: PatchNotice, previewTarget: Intent? = null): Notification {
        val preview = previewTarget != null
        val open = PendingIntent.getActivity(context, if (preview) 1 else 0,
            previewTarget ?: Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, if (notice.ongoing) PROGRESS else RESULT)
            .setSmallIcon(R.drawable.ic_stat_patch)
            .setColor(when (notice.kind) {
                NoticeKind.READY -> MINT
                NoticeKind.ERROR -> CORAL
                else -> BLUE
            })
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setContentIntent(open)
            .setOnlyAlertOnce(notice.ongoing || preview)
            .setOngoing(notice.ongoing && !preview)
            .setAutoCancel(!notice.ongoing || preview)
            .setCategory(if (notice.ongoing) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
        if (preview) builder.setSubText("미리보기").setTimeoutAfter(120_000L)

        val avatar = portrait(notice)
        fun content(layout: Int) = RemoteViews(context.packageName, layout).apply {
            setImageViewBitmap(R.id.notice_portrait, avatar)
            setTextViewText(R.id.notice_title, notice.title)
            setTextViewText(R.id.notice_text, if (layout == R.layout.patch_notification) notice.compactText else notice.text)
        }
        return builder.setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(content(R.layout.patch_notification))
            .setCustomBigContentView(content(R.layout.patch_notification_expanded).apply {
                setImageViewBitmap(R.id.notice_sky, backdrop)
            }).build()
    }

    fun post(notice: PatchNotice, result: Job? = null) {
        try {
            if (notice.ongoing) {
                manager.notify(PROGRESS_ID, build(notice))
            } else {
                val job = requireNotNull(result)
                manager.notify(resultTag(job.game, job.id), RESULT_ID, build(notice))
            }
        } catch (_: SecurityException) {
            // Job status remains available in the app without notification permission.
        } catch (e: RuntimeException) {
            // A SystemUI failure must not turn an already verified APK into a failed job.
            android.util.Log.w("KoPatcher", "Unable to publish patch status", e)
        }
    }

    private fun sample(id: Int, scale: Int) = BitmapFactory.decodeResource(
        context.resources, id, BitmapFactory.Options().apply { inSampleSize = scale; inScaled = false }
    )

    // RemoteViews transports only these small, bounded bitmaps. Text remains native.
    private fun auroraBackdrop(): Bitmap {
        val sky = sample(R.drawable.kp_forest_night, 4)
        val image = Bitmap.createBitmap(480, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.clipPath(Path().apply { addRoundRect(0f, 0f, 480f, 160f, 24f, 24f, Path.Direction.CW) })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(sky, Rect(0, 0, sky.width, sky.width / 3), RectF(0f, 0f, 480f, 160f), paint)
        paint.shader = LinearGradient(0f, 0f, 350f, 65f, 0x300C1032, 0xE410173A.toInt(), Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        return image
    }

    private fun portrait(notice: PatchNotice): Bitmap {
        val id = when (notice.kind) {
            NoticeKind.WORK -> R.drawable.kp_mascot_work
            NoticeKind.DOWNLOAD -> R.drawable.kp_mascot_download
            NoticeKind.READY -> R.drawable.kp_mascot_install
            NoticeKind.ERROR -> R.drawable.kp_mascot_error
        }
        val sprite = sample(id, 2)
        val image = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.clipPath(Path().apply { addCircle(112f, 112f, 99f, Path.Direction.CW) })
        canvas.drawColor(0xFF252A60.toInt())
        canvas.drawBitmap(sprite, null, RectF(-14f, 12f, 238f, 264f), paint)
        canvas.restore()

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 11f
        val ring = RectF(7f, 7f, 217f, 217f)
        if (notice.ongoing) {
            // A continuous blue outline marks preparation before the first numbered step.
            if (notice.step == 0) {
                paint.color = BLUE
                canvas.drawOval(ring, paint)
            } else {
                val segment = 360f / PatchStep.TOTAL
                val light = LinearGradient(30f, 10f, 170f, 205f,
                    intArrayOf(MINT, BLUE, 0xFFC19EFF.toInt()), null, Shader.TileMode.CLAMP)
                repeat(PatchStep.TOTAL) { index ->
                    paint.shader = if (index < notice.step) light else null
                    paint.color = 0xFF42486E.toInt()
                    canvas.drawArc(ring, -90f + segment * index + 2f, segment - 4f, false, paint)
                }
            }
        } else {
            val ready = notice.kind == NoticeKind.READY
            paint.color = if (ready) MINT else CORAL
            canvas.drawOval(ring, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(186f, 186f, 35f, paint)
            paint.color = 0xFF111932.toInt()
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = 9f
            paint.style = Paint.Style.STROKE
            if (ready) {
                canvas.drawPath(Path().apply {
                    moveTo(169f, 186f); lineTo(181f, 198f); lineTo(203f, 174f)
                }, paint)
            } else {
                canvas.drawLine(186f, 168f, 186f, 187f, paint)
                canvas.drawPoint(186f, 201f, paint)
            }
        }
        return image
    }

    companion object {
        private const val PROGRESS = "kopatcher_progress"
        private const val RESULT = "kopatcher_result"
        const val PROGRESS_ID = 1001
        private const val RESULT_ID = 1002

        fun dismissResult(context: Context, job: Job) {
            try {
                context.getSystemService(NotificationManager::class.java)
                    .cancel(resultTag(job.game, job.id), RESULT_ID)
            } catch (e: RuntimeException) {
                android.util.Log.w("KoPatcher", "Unable to dismiss patch status", e)
            }
        }
        private val BLUE = 0xFF78A8FF.toInt()
        private val MINT = 0xFF74F4D1.toInt()
        private val CORAL = 0xFFFF939D.toInt()
    }
}
