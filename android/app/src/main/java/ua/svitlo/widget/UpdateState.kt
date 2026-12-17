package ua.svitlo.widget

import android.app.DownloadManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** What the update button shows. Kept in [Updater], so a tab switch or a rotation does not lose it. */
sealed class UpdateState {
    object Idle : UpdateState()
    /** [total] <= 0: the server sent no Content-Length, the bar is indeterminate. */
    data class Downloading(val done: Long, val total: Long) : UpdateState() {
        val percent get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
    }
    object Installing : UpdateState()
    object Error : UpdateState()

    val busy get() = this is Downloading || this is Installing
    val label get() = when (this) {
        Idle -> "⬆ Оновити застосунок"
        is Downloading -> if (percent >= 0) "Завантаження… $percent%" else "Завантаження…"
        Installing -> "Встановлення…"
        Error -> "Помилка завантаження. Спробувати ще"
    }
    /** 0..1, or -1 for the indeterminate bar. Idle and Error have no fill. */
    val fill get() = when (this) { Idle, Error -> 0f; is Downloading -> if (total > 0) percent / 100f else -1f; Installing -> 1f }

    companion object {
        /** One DownloadManager poll (status, bytes so far, total bytes) -> the next state. */
        fun fromDownload(status: Int, done: Long, total: Long): UpdateState = when (status) {
            DownloadManager.STATUS_SUCCESSFUL -> Installing
            DownloadManager.STATUS_FAILED -> Error
            else -> Downloading(done.coerceAtLeast(0), total)
        }
    }
}

/** Orange bar button: the darker track fills left to right with the real progress. */
class UpdateButton(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var state: UpdateState = UpdateState.Idle
        set(v) { if (v != field) { field = v; isEnabled = !v.busy; invalidate() } }
    private val density = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = 14 * density
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }
        c.save(); c.clipPath(clip)
        val busy = state.busy
        p.color = if (state == UpdateState.Error) 0xFFB3261E.toInt() else if (busy) 0xFF9A4E12.toInt() else 0xFFFF8A2B.toInt()
        c.drawRect(0f, 0f, w, h, p)
        if (busy) {
            p.color = 0xFFFF8A2B.toInt()
            val f = state.fill
            if (f >= 0) c.drawRect(0f, 0f, w * f, h, p)
            else {  // indeterminate: a segment runs across the track
                val t = (System.currentTimeMillis() % 1200) / 1200f
                c.drawRect(w * (t * 1.4f - 0.4f), 0f, w * (t * 1.4f - 0.4f) + w * 0.4f, h, p)
                postInvalidateOnAnimation()
            }
        }
        c.restore()
        p.color = if (state == UpdateState.Error) 0xFFFFFFFF.toInt() else 0xFF14161B.toInt()
        p.textSize = 17 * density; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
        val room = w - 24 * density; val need = p.measureText(state.label)
        if (need > room) p.textSize *= room / need
        c.drawText(state.label, w / 2, h / 2 - (p.ascent() + p.descent()) / 2, p)
    }
}
