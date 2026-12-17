package ua.svitlo.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.sin

/**
 * Home-screen widget, same design as services/widget.html (check changes there in a browser first).
 * No network here: the data comes by FCM push (PushService) or from MainActivity. The ring is redrawn
 * locally every 10 minutes and at each state change; the countdown is a Chronometer that ticks by itself.
 */
class RingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        redraw(context)
        val pending = goAsync()
        Updater.checkInBackground(context) { redraw(context); pending.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) {
        redraw(context)  // the launcher resized the widget: digits and card follow
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REDRAW) redraw(context)
        if (intent.action == ACTION_TOGGLE) {
            val prefs = Prefs(context)
            val today = ZonedDateTime.now(Schedule.KYIV).toLocalDate().toString()
            prefs.tomorrowOn = if (prefs.tomorrowOn == today) null else today
            redraw(context)
        }
    }

    companion object {
        private const val ACTION_REDRAW = "ua.svitlo.widget.REDRAW"
        private const val ACTION_TOGGLE = "ua.svitlo.widget.TOGGLE_TOMORROW"
        private val NAMES = arrayOf("Немає даних", "Світло є", "Світла немає", "Можливе відключення")
        private val COL = intArrayOf(0xFF9E9E9E.toInt(), 0xFF4CAF50.toInt(), 0xFFD32F2F.toInt(), 0xFF81D4FA.toInt())
        private const val BLUE = 0xFF2196F3.toInt()
        private val HM = DateTimeFormatter.ofPattern("HH:mm")

        fun redraw(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RingWidget::class.java))
            if (ids.isEmpty()) return
            val (v, nextRedraw) = views(context, ZonedDateTime.now(Schedule.KYIV))
            manager.updateAppWidget(ids, v)
            // Inexact alarm: no exact-alarm permission needed; a few minutes late is fine for the hand.
            // ponytail: a light/dark switch shows in the ring centre at the next redraw (≤5 min), not at once.
            val am = context.getSystemService(AlarmManager::class.java)
            am.set(AlarmManager.RTC, nextRedraw.toInstant().toEpochMilli(), PendingIntent.getBroadcast(context, 1,
                Intent(context, RingWidget::class.java).setAction(ACTION_REDRAW), PendingIntent.FLAG_IMMUTABLE))
        }

        /** The widget views for [now] and the time of the next redraw. */
        /** Widget size in dp: from the launcher for the first widget, 4 x 2 cells when unknown. */
        private fun sizeDp(context: Context): Pair<Int, Int> {
            val m = AppWidgetManager.getInstance(context)
            val id = m.getAppWidgetIds(ComponentName(context, RingWidget::class.java)).firstOrNull() ?: return 250 to 110
            val o = m.getAppWidgetOptions(id)
            return o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) to o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
        }

        fun views(context: Context, now: ZonedDateTime, size: Pair<Int, Int> = sizeDp(context)): Pair<RemoteViews, ZonedDateTime> {
            val data = Schedule.parse(Prefs(context).data)
            val v = RemoteViews(context.packageName, R.layout.widget)
            v.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            var nextRedraw = now.plusMinutes(5)
            // Коло: the ring is square and as tall as the widget; the status card takes the rest of the width and its digits
            // grow with it. A narrow widget (3 cells) gets a smaller ring and a card without the countdown; 2 cells: ring only.
            // Лінія and Список fill the whole widget.
            val (w, h) = size
            val ringMode = Prefs(context).viewType == 0
            var ringDp = h; var showCard = ringMode
            if (ringMode && w - h < 110) { if (w >= 160) ringDp = w - 96 else showCard = false }
            val cardW = if (showCard) w - ringDp else 0
            val narrow = cardW < 110
            val padPx = ((h - ringDp).coerceAtLeast(0) / 2f * context.resources.displayMetrics.density).toInt()
            v.setViewPadding(R.id.ring, 0, padPx, 0, padPx)
            v.setViewVisibility(R.id.card, if (showCard) View.VISIBLE else View.GONE)
            val big = minOf((cardW - 24) / 4.2f, (h - 84) / 1.25f).coerceIn(14f, 30f)
            v.setTextViewTextSize(R.id.countdown, android.util.TypedValue.COMPLEX_UNIT_SP, big)
            v.setTextViewTextSize(R.id.next, android.util.TypedValue.COMPLEX_UNIT_SP, if (narrow) 9f else (big * 0.45f).coerceIn(11f, 14f))
            v.setTextViewTextSize(R.id.after, android.util.TypedValue.COMPLEX_UNIT_SP, (big * 0.75f).coerceIn(14f, 22f))
            v.setViewVisibility(R.id.countdown, View.GONE)
            v.setViewVisibility(R.id.afterRow, View.GONE)
            v.setTextViewText(R.id.next, "")
            icon(v, R.id.status, 0)
            if (data == null) {
                v.setTextViewText(R.id.next, "Торкніться і вставте посилання з бота")
            } else {
                val m = data.minutes(now); val i = data.slotIndex(now); val c = data.stateAt(i)
                val j = if (i < 0) -1 else data.nextChange(i)
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                val prefs = Prefs(context)
                val dayNo = Math.floorDiv(m, 1440)
                val today = now.withZoneSameInstant(Schedule.KYIV).toLocalDate().toString()
                // "Завтра" button only on the classic ring and only when tomorrow is published.
                val canTomorrow = data.published(dayNo + 1)
                val tomorrow = canTomorrow && prefs.tomorrowOn == today
                val doba = prefs.viewType == 0 && prefs.ringKind == 0
                // Disabled (grey, no click) until tomorrow is published.
                v.setViewVisibility(R.id.tomorrow, if (doba && showCard) View.VISIBLE else View.GONE)
                v.setTextViewText(R.id.tomorrow, if (narrow) "⇄" else if (tomorrow) "⇄ Сьогодні" else "⇄ Завтра")
                v.setContentDescription(R.id.tomorrow, if (canTomorrow) "Показати " + (if (tomorrow) "сьогодні" else "завтра") else "Графіка на завтра ще немає")
                v.setTextColor(R.id.tomorrow, context.getColor(if (canTomorrow) R.color.fg else R.color.muted))
                if (canTomorrow) v.setOnClickPendingIntent(R.id.tomorrow, PendingIntent.getBroadcast(context, 2,
                    Intent(context, RingWidget::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE))
                v.setImageViewBitmap(R.id.ring, when (prefs.viewType) {
                    1 -> lineView(data, m, night)
                    2 -> listView(data, m, night)
                    else -> ring(data, m, night, dynamic = prefs.ringKind == 1, offset = if (tomorrow && doba) 1 else 0)
                })
                icon(v, R.id.status, c)
                v.setInt(R.id.bar, "setBackgroundColor", COL[c])
                v.setViewVisibility(R.id.old, if (i < 0) View.VISIBLE else View.GONE)
                if (j < 0) {
                    if (i >= 0) v.setTextViewText(R.id.next, "Змін не заплановано")
                } else {
                    val at = data.slotStart(j)
                    val day = if (at.toLocalDate() != now.toLocalDate()) " завтра" else ""
                    // "до" and "завтра" muted and small, the time bold and bright like the countdown (24sp = 2 x 12sp).
                    val t = at.format(HM)
                    v.setTextViewText(R.id.next, SpannableString("до $t$day").apply {
                        val span = listOf(StyleSpan(Typeface.BOLD), RelativeSizeSpan(2f), ForegroundColorSpan(context.getColor(R.color.fg)))
                        for (s in span) setSpan(s, 3, 3 + t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    })
                    val left = at.toInstant().toEpochMilli() - now.toInstant().toEpochMilli()
                    // Chronometer drops the hours under 1 h ("23:51" looks like a time of day): add "0:" as the web page does.
                    v.setChronometer(R.id.countdown, SystemClock.elapsedRealtime() + left, if (left < 3600_000) "0:%s" else null, true)
                    val hourLeft = at.minusHours(1).plusSeconds(1)
                    if (hourLeft.isAfter(now) && hourLeft.isBefore(nextRedraw)) nextRedraw = hourLeft
                    v.setChronometerCountDown(R.id.countdown, true)
                    v.setViewVisibility(R.id.countdown, if (narrow) View.GONE else View.VISIBLE)  // too narrow for H:MM:SS
                    val n = data.runLength(j)
                    icon(v, R.id.afterIcon, data.stateAt(j))
                    v.setTextViewText(R.id.after, "${n / 2}${if (n % 2 == 1) ",5" else ""} год")
                    v.setViewVisibility(R.id.afterRow, View.VISIBLE)
                    if (at.isBefore(nextRedraw)) nextRedraw = at.plusSeconds(1)
                }
            }
            v.setViewVisibility(R.id.update, if (Updater.available(context)) View.VISIBLE else View.GONE)
            return Pair(v, nextRedraw)
        }

        /** State icon: lit bulb for "on", unlit (outline) bulb for anything else, in the state colour. */
        private fun icon(v: RemoteViews, id: Int, c: Int) {
            v.setImageViewResource(id, if (c == 1) R.drawable.bulb_on else R.drawable.bulb_off)
            v.setInt(id, "setColorFilter", COL[c])
            v.setContentDescription(id, NAMES[c])
        }

        private fun hm(x: Int) = "%02d:%02d".format(x / 60, x % 60)

        /** Transparent bitmap with a rounded scrim (same colours as the ring centre) and a text paint. */
        private fun card(w: Int, h: Int, night: Boolean): Triple<Bitmap, Canvas, Paint> {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = if (night) 0xCC202124.toInt() else 0xD9FFFFFF.toInt()
            c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 24f, 24f, p)
            p.textAlign = Paint.Align.LEFT
            p.color = if (night) 0xFFEEEEEE.toInt() else 0xFF222222.toInt()
            return Triple(b, c, p)
        }

        /** "Лінія", as the bot: a bar of 48 half-hour cells for today, a second one only when tomorrow is published. */
        fun lineView(d: Schedule, m: Int, night: Boolean): Bitmap {
            val day = Math.floorDiv(m, 1440)
            val two = d.published(day + 1)
            val (b, c, p) = card(520, if (two) 290 else 170, night)
            val fg = p.color
            fun bar(dn: Int, top: Float, title: String, now: Int?) {
                p.color = fg; p.textSize = 20f; p.style = Paint.Style.FILL; p.typeface = Typeface.DEFAULT_BOLD
                c.drawText(title, 20f, top, p)
                val y = top + 10f
                for (a in d.dayArcs(dn)) for (k in a[0] / 30 until a[1] / 30) {
                    p.color = COL[a[2]]; c.drawRect(20f + k * 10f, y, 20f + k * 10f + 9f, y + 40f, p)
                }
                p.color = fg; p.textSize = 15f; p.typeface = Typeface.DEFAULT; p.textAlign = Paint.Align.CENTER
                for (h in 0..24 step 3) {  // hour ticks every 3 h
                    c.drawRect(20f + h * 20f - 1f, y + 40f, 20f + h * 20f + 1f, y + 48f, p)
                    c.drawText("%02d".format(h), 20f + h * 20f, y + 66f, p)
                }
                p.textAlign = Paint.Align.LEFT
                if (now != null) {
                    val x = 20f + now / 1440f * 480f
                    p.color = BLUE; p.strokeWidth = 4f; p.style = Paint.Style.STROKE; c.drawLine(x, y - 6f, x, y + 46f, p)
                    p.style = Paint.Style.FILL; c.drawCircle(x, y - 6f, 6f, p)
                }
            }
            val date = java.time.Instant.ofEpochSecond(d.t).atZone(Schedule.KYIV).toLocalDate().plusDays(day.toLong())
            val f = DateTimeFormatter.ofPattern("dd.MM.yyyy")
            bar(day, 32f, "Сьогодні • ${date.format(f)}", Math.floorMod(m, 1440))
            if (two) bar(day + 1, 152f, "Завтра • ${date.plusDays(1).format(f)}", null)
            // Legend, as the bot's.
            val ly = (if (two) 290 else 170) - 30f
            p.textSize = 15f; p.typeface = Typeface.DEFAULT
            listOf("Світло" to 1, "Немає" to 2, "Можливо" to 3, "Невідомо" to 0).forEachIndexed { i, (name, st) ->
                p.color = COL[st]; c.drawRect(20f + i * 125f, ly - 14f, 20f + i * 125f + 16f, ly + 2f, p)
                p.color = fg; c.drawText(name, 42f + i * 125f, ly, p)
            }
            return b
        }

        private fun dur(mins: Int) = if (mins >= 60) "${mins / 60} год" + (if (mins % 60 > 0) " ${mins % 60} хв" else "") else "$mins хв"

        /** "Список", as the desktop window: outage intervals per published day, with the total without power. */
        fun listView(d: Schedule, m: Int, night: Boolean): Bitmap {
            val day = Math.floorDiv(m, 1440)
            val date = java.time.Instant.ofEpochSecond(d.t).atZone(Schedule.KYIV).toLocalDate().plusDays(day.toLong())
            val f = DateTimeFormatter.ofPattern("dd.MM.yyyy")
            val rows = ArrayList<Pair<String, Int>>()  // text, colour (0 = plain text)
            fun add(dn: Int, title: String) {
                val iv = d.outages(dn)
                val off = iv.filter { it[2] == 2 }.sumOf { it[1] - it[0] }
                rows.add("$title ${date.plusDays((dn - day).toLong()).format(f)}" + (if (off > 0) " · без світла ${dur(off)}" else "") to 0)
                if (!d.published(dn)) rows.add("Дані графіка відсутні" to 1)
                else if (iv.isEmpty()) rows.add("Відключень не заплановано" to (if (night) 0xFF81C784.toInt() else 0xFF2E7D32.toInt()))
                for (x in iv) rows.add("${hm(x[0])} — ${hm(x[1] % 1440)}   ${dur(x[1] - x[0])}" + (if (x[2] == 3) "  (можливо)" else "") to
                    if (x[2] == 3) (if (night) 0xFF4FC3F7.toInt() else 0xFF0288D1.toInt()) else (if (night) 0xFFF06292.toInt() else 0xFFC2185B.toInt()))
            }
            add(day, "Сьогодні")
            if (d.published(day + 1)) add(day + 1, "Завтра")
            val shown = if (rows.size > 14) rows.take(13) + ("…" to 1) else rows  // ponytail: cap keeps the text readable
            val (b, c, p) = card(440, 20 + shown.size * 32, night)
            val fg = p.color
            shown.forEachIndexed { i, (text, col) ->
                p.style = Paint.Style.FILL; p.textSize = 22f
                p.color = if (col == 0 || col == 1) fg else col
                p.typeface = if (col == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                                c.drawText(text, 20f, 36f + i * 32f, p)
            }
            return b
        }

        /** The ring of services/widget.html on a transparent bitmap; 1.0 of the bot image = 100 units. */
        fun ring(d: Schedule, m: Int, night: Boolean, px: Int = 460, dynamic: Boolean = false, offset: Int = 0): Bitmap {
            val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.translate(px / 2f, px / 2f); c.scale(px / 224f, px / 224f)  // ring + hand dot reach r = 110.5: almost to the bitmap edge
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            // Scrim disk under the centre text (same colours as res/values*/colors.xml "scrim").
            p.color = if (night) 0xCC202124.toInt() else 0xD9FFFFFF.toInt(); c.drawCircle(0f, 0f, 60f, p)
            fun arc(x: Int, y: Int, r1: Float, r2: Float, color: Int) {
                val r = (r1 + r2) / 2
                p.style = Paint.Style.STROKE; p.strokeWidth = r2 - r1; p.strokeCap = Paint.Cap.BUTT; p.color = color
                c.drawArc(RectF(-r, -r, r, r), x / 4f - 90, (y - x) / 4f, false, p)
            }
            fun pt(x: Float, r: Float): Pair<Float, Float> { val a = x / 720.0 * Math.PI; return Pair((sin(a) * r).toFloat(), (-cos(a) * r).toFloat()) }
            fun line(x: Float, r1: Float, r2: Float, w: Float) {
                val (x1, y1) = pt(x, r1); val (x2, y2) = pt(x, r2)
                p.style = Paint.Style.STROKE; p.strokeWidth = w; p.strokeCap = Paint.Cap.ROUND
                c.drawLine(x1, y1, x2, y2, p)
            }
            val dayNo = Math.floorDiv(m, 1440)
            if (dynamic) {
                // Прогноз: before the hand = tomorrow (grey while unpublished), after it = rest of today, thin outer overlay.
                for (a in d.faceArcs(m)) arc(a[0], a[1], 60f, 100f, COL[a[2]])
                for (a in d.overlayArcs(m)) arc(a[0], a[1], 102f, 108f, COL[a[2]])
            } else {
                for (a in d.dayArcs(dayNo + offset)) arc(a[0], a[1], 60f, 100f, COL[a[2]])  // Доба: one day
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
            text.color = Color.WHITE; text.textSize = 10f
            // Hour dividers and the midnight bar are gaps: cut them out so the home screen shows through.
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            for (i in 0 until 24) { line(i * 60f, 60f, 100f, .8f); line(i * 60f + 30f, 60f, 100f, .4f) }  // hour gaps all equal, half-hour gaps thinner
            line(0f, 55f, 105f, 4f)
            p.xfermode = null
            // digits after the gaps are cut, so a half-hour gap never strikes through a number
            for (i in 0 until 24) { val (x, y) = pt(i * 60f + 30, 80f); c.drawText("%02d".format(i), x, y + 4f, text) }
            val cm = Math.floorMod(m, 1440).toFloat()
            if (offset == 0) {  // no hand on tomorrow's ring
                p.color = BLUE; line(cm, 55f, 105f, 4f)
                val (ex, ey) = pt(cm, 105f)
                p.style = Paint.Style.FILL; c.drawCircle(ex, ey, 4.5f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.WHITE; c.drawCircle(ex, ey, 4.5f, p)
            }
            val fg = if (night) 0xFFEEEEEE.toInt() else 0xFF222222.toInt()
            val muted = if (night) 0xFFAAAAAA.toInt() else 0xFF555555.toInt()
            text.color = fg; text.textSize = 18f; c.drawText(d.q, 0f, -8f, text)
            text.color = muted; text.textSize = 11f; c.drawText(if (dynamic) "Прогноз (24 год)" else if (offset == 1) "Завтра" else "Сьогодні", 0f, 12f, text)
            val day = java.time.Instant.ofEpochSecond(d.t).atZone(Schedule.KYIV).toLocalDate().plusDays((Math.floorDiv(m, 1440) + offset).toLong())
            text.textSize = 8f; text.typeface = Typeface.DEFAULT
            c.drawText(day.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")), 0f, 26f, text)
            return b
        }
    }
}
