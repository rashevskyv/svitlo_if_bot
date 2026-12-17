package ua.svitlo.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime

/** Draws the ring with real Android graphics; the PNGs go to build/ring-*.png to compare with the web page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RingRenderTest {
    @Test fun ringIsTransparentWithGaps() {
        val t = LocalDateTime.parse("2026-11-24T00:00").atZone(Schedule.KYIV).toEpochSecond()
        val s = Schedule(t, "5.2", "111111222222211111111111222222211111222221111111" + "111122222221111111111122222221111111222222211111")
        for (night in listOf(false, true)) {
            val b = RingWidget.ring(s, 2 * 60 + 10, night)
            File("build/ring-${if (night) "dark" else "light"}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(0, b.getPixel(0, 0) ushr 24)  // corner: transparent
            assertEquals(0, b.getPixel(230, 230 - 75 * 460 / 200) ushr 24)  // midnight gap at the top of the face
            assertEquals(0xFF, b.getPixel(437, 242) ushr 24)  // face at 06:15, radius 90: opaque
        }
    }

    /** The ring touches the left, top and bottom edge of its bitmap (Доба). In Прогноз the scale leaves room for the thin outer band, so the face is 8% smaller there. */
    @Test fun ringTouchesTheEdges() {
        val t = LocalDateTime.parse("2026-11-24T00:00").atZone(Schedule.KYIV).toEpochSecond()
        val s = Schedule(t, "5.2", "1".repeat(48) + "2".repeat(48))
        for (dynamic in listOf(false)) for (m in listOf(10, 6 * 60, 18 * 60 + 5)) {
            val b = RingWidget.ring(s, m, false, 460, dynamic)
            fun a(x: Int, y: Int) = b.getPixel(x, y) ushr 24
            val left = (0 until 460).first { x -> (0 until 460).any { a(x, it) > 0 } }
            val top = (0 until 460).first { y -> (0 until 460).any { a(it, y) > 0 } }
            val bottom = (459 downTo 0).first { y -> (0 until 460).any { a(it, y) > 0 } }
            val right = (459 downTo 0).first { x -> (0 until 460).any { a(x, it) > 0 } }
            assertEquals("left dynamic=$dynamic m=$m", true, left <= 1); assertEquals("top", true, top <= 1)
            assertEquals("bottom", true, bottom >= 458); assertEquals("right", true, right >= 458)
        }
    }

    @Test fun lineAndListSkipUnpublishedTomorrow() {
        val t = LocalDateTime.parse("2026-11-24T00:00").atZone(Schedule.KYIV).toEpochSecond()
        val today = "1111112222221111111111112222222111111111111111111".take(48)
        val one = Schedule(t, "5.2", today)
        val two = Schedule(t, "5.2", today + today)
        val unknown = Schedule(t, "5.2", today + "0".repeat(48))
        assertEquals(false, unknown.published(1)); assertEquals(true, two.published(1))
        assertEquals(RingWidget.lineView(one, 130, false).height, RingWidget.lineView(unknown, 130, false).height)
        assert(RingWidget.lineView(two, 130, false).height > RingWidget.lineView(one, 130, false).height)
        assert(RingWidget.listView(two, 130, true).height > RingWidget.listView(unknown, 130, true).height)
    }

    /** The whole widget layout (icons, "до" line, duration) to build/widget-<state>.png, to compare with the web page. */
    @Test fun widgetLayout() {
        val ctx = RuntimeEnvironment.getApplication()
        Prefs(ctx).data = """{"t":${LocalDateTime.parse("2026-11-24T00:00").atZone(Schedule.KYIV).toEpochSecond()},"q":"5.2","s":"1111222222221111111111111111333311111111111111111"}"""
        for ((name, hm) in listOf("on" to "01:10", "off" to "02:44")) {
            val (rv, _) = RingWidget.views(ctx, LocalDateTime.parse("2026-11-24T$hm").atZone(Schedule.KYIV))
            val view = rv.apply(ctx, FrameLayout(ctx))
            val w = 720; val h = 480
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { drawColor(0xFF5B8DB8.toInt()) }.also { view.draw(it) }
            File("build/widget-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(View.VISIBLE, view.findViewById<View>(R.id.afterRow).visibility)
        }
    }
}
