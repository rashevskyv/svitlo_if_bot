package ua.svitlo.widget

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.google.firebase.messaging.FirebaseMessaging
import java.time.ZonedDateTime

/**
 * Three tabs on a dark screen, switched by a tap or by swiping. Графік: the widget itself (same RemoteViews, so it is
 * exactly what the home screen shows, with the Завтра switch) and under it the view buttons (Коло | Лінія | Список, and
 * for Коло Доба | Прогноз); help and the update button at the bottom. Черга: region, queue, link override, save.
 * Сповіщення: the notification settings.
 */
class MainActivity : Activity() {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var graphScroll: ScrollView
    private lateinit var status: TextView
    private lateinit var updateBar: View
    internal val updateBtn by lazy { UpdateButton(this) }
    private lateinit var previewBox: FrameLayout
    private lateinit var input: EditText
    private lateinit var sched: Switch
    private lateinit var off: Spinner
    private lateinit var on: Spinner
    private lateinit var regionSpin: Spinner
    private lateinit var queueSpin: Spinner
    private val pages = ArrayList<View>()
    internal lateinit var pager: SwipeFrame
    private lateinit var indicator: View
    private val tabs = ArrayList<TextView>()
    private var regions = listOf<Pair<Pair<String, String>, List<String>>>()  // ((id, name), queues)
    private var wantQueue: String? = null

    companion object {
        private val CHOICES = listOf(0, 5, 10, 15, 30, 60)
        private const val BG = 0xFF14161B.toInt()
        private const val CARD = 0xFF1F232B.toInt()
        private const val SEG = 0xFF2A2F39.toInt()
        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val MUTED = 0xFF8B93A1.toInt()
        private const val ACCENT = 0xFFFF8A2B.toInt()
        private const val ON_ACCENT = 0xFF1A1206.toInt()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun label(t: String, sp: Float = 13f, color: Int = MUTED, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(CARD, 20); setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        views.forEach { addView(it) }
    }

    private fun style(tv: TextView, selected: Boolean) {
        tv.setTextColor(if (selected) ON_ACCENT else TEXT); tv.background = rounded(if (selected) ACCENT else SEG, 14)
    }

    /** A segmented button row; the selected segment is orange, the others dark. */
    private fun segmented(items: List<String>, cur: Int, sp: Float, padV: Int, onSel: (Int) -> Unit) = LinearLayout(this).apply {
        val row = this
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(-1, -2)
        items.forEachIndexed { i, t ->
            addView(TextView(this@MainActivity).apply {
                text = t; textSize = sp; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(padV), dp(8), dp(padV)); style(this, i == cur)
                setOnClickListener { for (k in 0 until row.childCount) style(row.getChildAt(k) as TextView, k == i); onSel(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i < items.size - 1) marginEnd = dp(8) })
        }
    }

    private fun darkAdapter(items: List<String>) = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
        init { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        private fun paint(v: View, bg: Int) = (v as TextView).apply { setTextColor(TEXT); textSize = 16f; setPadding(dp(14), dp(12), dp(14), dp(12)); setBackgroundColor(bg) }
        override fun getView(p: Int, c: View?, parent: ViewGroup): View = paint(super.getView(p, c, parent), Color.TRANSPARENT)
        override fun getDropDownView(p: Int, c: View?, parent: ViewGroup): View = paint(super.getDropDownView(p, c, parent), CARD)
    }

    private fun dark(s: Spinner) = s.apply {
        background = rounded(SEG, 14); setPopupBackgroundDrawable(rounded(CARD, 14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
    }

    private fun page(vararg views: View) = ScrollView(this).apply {
        isFillViewport = false
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)); views.forEach { addView(it) }
        })
    }

    private fun button(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 16f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
        style(this, true); setPadding(dp(16), dp(14), dp(16), dp(14)); setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }

    private var cur = 0

    private fun legendRow(color: Int, name: String, text: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4))
        addView(View(this@MainActivity).apply { background = rounded(color, 5) }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) })
        addView(TextView(this@MainActivity).apply { this.text = "$name — $text"; textSize = 14f; setTextColor(TEXT) })
    }

    private lateinit var forecastHelp: View

    /** Called for every frame of a swipe or animation: the indicator follows the pager, the nearest tab is lit. */
    private fun onPage(p: Float) {
        val tw = tabs.firstOrNull()?.width ?: 0
        indicator.translationX = p * tw
        val i = Math.round(p); cur = i
        tabs.forEachIndexed { k, t -> t.setTextColor(if (k == i) ACCENT else MUTED); t.typeface = if (k == i) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT }
    }

    internal fun showUpdate() {
        updateBar.visibility = if (Updater.available(this)) View.VISIBLE else View.GONE
        RingWidget.redraw(this)
    }

    /** The widget as it is on the home screen, drawn from the same RemoteViews, on a wallpaper-like tile. */
    private fun refreshPreview() {
        previewBox.removeAllViews()
        try {
            val (rv, _) = RingWidget.views(this, ZonedDateTime.now(Schedule.KYIV))
            val v = rv.apply(this, previewBox)
            v.findViewById<View>(R.id.update)?.visibility = View.GONE  // the fixed update bar says it
            previewBox.addView(v)
            // The Завтра switch works here too: the widget's own click sends a broadcast, so flip it directly.
            v.findViewById<View>(R.id.tomorrow)?.takeIf { it.hasOnClickListeners() }?.setOnClickListener {
                val p = Prefs(this); val today = ZonedDateTime.now(Schedule.KYIV).toLocalDate().toString()
                p.tomorrowOn = if (p.tomorrowOn == today) null else today
                RingWidget.redraw(this); refreshPreview()
            }
        } catch (e: Exception) { /* no preview is better than a crash */ }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()  // Android 15 draws the content under the title bar
        window.statusBarColor = BG; window.navigationBarColor = CARD
        val prefs = Prefs(this)
        status = label("", 13f, MUTED).apply { setPadding(dp(16), dp(6), dp(16), dp(6)) }
        input = EditText(this).apply {
            hint = "http://72.56.126.242:8080/w?r=…&q=…"; setText(intent?.dataString ?: prefs.link ?: "")
            setTextColor(TEXT); setHintTextColor(MUTED); textSize = 14f; background = rounded(SEG, 14); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        regionSpin = dark(Spinner(this)); queueSpin = dark(Spinner(this))
        regionSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val qs = regions.getOrNull(pos)?.second ?: return
                queueSpin.adapter = darkAdapter(qs)
                queueSpin.setSelection(qs.indexOf(wantQueue).coerceAtLeast(0)); wantQueue = null
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        loadRegions(prefs)
        // Fixed bar under the tabs, outside the pager: the same on every tab, only when an update exists.
        updateBar = LinearLayout(this).apply {
            setBackgroundColor(CARD); setPadding(dp(16), 0, dp(16), dp(12))
            addView(updateBtn.apply {
                setOnClickListener { if (!Updater.state.busy) { status.text = Updater.install(this@MainActivity); updateBtn.state = Updater.state } }
            }, LinearLayout.LayoutParams(-1, dp(52)))
            visibility = if (Updater.available(this@MainActivity)) View.VISIBLE else View.GONE
        }
        previewBox = FrameLayout(this).apply {
            background = rounded(0xFF5B8DB8.toInt(), 16); setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, dp(210)).apply { bottomMargin = dp(12) }
        }
        // Notifications: the bot sends them, so they come even when Telegram notifications are off.
        sched = Switch(this).apply {
            text = "Сповіщати, коли графік оновився"; isChecked = prefs.notifSched; setTextColor(TEXT); textSize = 15f
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(ACCENT, MUTED))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0x66FF8A2B, 0x33FFFFFF))
            setPadding(0, dp(6), 0, dp(10))
        }
        off = dark(minutes(prefs.notifOff)); on = dark(minutes(prefs.notifOn))

        // Widget view buttons: apply to the widget at once.
        val kind = segmented(listOf("Доба", "Прогноз"), prefs.ringKind, 14f, 8) { prefs.ringKind = it; forecastHelp.visibility = if (it == 1) View.VISIBLE else View.GONE; RingWidget.redraw(this); refreshPreview() }
            .apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10); visibility = if (prefs.viewType == 0) View.VISIBLE else View.GONE }
        val type = segmented(listOf("Коло", "Лінія", "Список"), prefs.viewType, 16f, 12) {
            prefs.viewType = it; kind.visibility = if (it == 0) View.VISIBLE else View.GONE
            forecastHelp.visibility = if (it == 0 && prefs.ringKind == 1) View.VISIBLE else View.GONE; RingWidget.redraw(this); refreshPreview()
        }
        forecastHelp = card(label("Як читати «Прогноз»", 14f, TEXT, true), label(
            "Кільце показує наступні 24 години від зараз. Синя стрілка — поточний час.\n\n" +
            "• Від стрілки за годинником до 00:00 — залишок сьогоднішнього дня.\n" +
            "• Від 00:00 до стрілки — завтрашній день у ті самі години: видно, що буде завтра на цей час.\n" +
            "• Якщо графіка на завтра ще немає, ця частина сіра.\n" +
            "• Тонка зовнішня смужка за стрілкою — завтрашній стан у ті самі години, коли він відрізняється від сьогоднішнього.", 13f, TEXT)
        ).apply { visibility = if (prefs.viewType == 0 && prefs.ringKind == 1) View.VISIBLE else View.GONE }
        val queueName = Schedule.parse(prefs.data)?.q

        pages += page(
            label("Світло" + (queueName?.let { " · черга $it" } ?: ""), 22f, TEXT, true),
            previewBox,
            card(label("Вигляд"), type, kind).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12) },
            card(label("Що означають кольори", 14f, TEXT, true),
                legendRow(0xFF4CAF50.toInt(), "Зелений", "світло є"),
                legendRow(0xFFD32F2F.toInt(), "Червоний", "світла немає"),
                legendRow(0xFF81D4FA.toInt(), "Блакитний", "можливе відключення"),
                legendRow(0xFF9E9E9E.toInt(), "Сірий", "даних немає (графік не опублікований)")),
            forecastHelp,
            card(label("Як додати віджет", 14f, TEXT, true),
                label("Утримуйте пусте місце на головному екрані, виберіть «Віджети» і перетягніть «Світло». Найкращий розмір 4 × 2.")),
        ).also { graphScroll = it }
        pages += page(
            card(label("Область"), regionSpin, label("Черга"), queueSpin),
            card(label("Або вставте посилання «Живий графік у браузері» з бота"), input),
            button("Зберегти") { saveFromForm(prefs) },
        )
        pages += page(
            card(sched, label("Перед вимкненням світла"), off, label("Перед увімкненням світла"), on),
            button("Зберегти") { saveFromForm(prefs) },
        )
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf("Графік", "Черга", "Сповіщення").forEachIndexed { i, t ->
                addView(TextView(this@MainActivity).apply {
                    text = t; textSize = 13f; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14)); tag = "tab$i"
                    setOnClickListener { pager.goTo(i, true) }
                }.also { tabs += it }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        indicator = View(this).apply { background = rounded(ACCENT, 2) }
        val bar = FrameLayout(this).apply {
            setBackgroundColor(CARD)
            addView(tabRow, FrameLayout.LayoutParams(-1, -2))
            addView(indicator, FrameLayout.LayoutParams(0, dp(3), Gravity.TOP or Gravity.START))
            // The indicator is one tab wide and slides with the pager.
            addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
                val w = (r - l) / 3; if (indicator.layoutParams.width != w) { indicator.layoutParams.width = w; indicator.requestLayout() }
                indicator.post { onPage(pager.pos) }
            }
        }
        pager = SwipeFrame(this) { p -> onPage(p) }.apply { pages.forEach { addView(it) } }
        val body = pager
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            // The content is drawn edge to edge: keep it clear of the status and navigation bars.
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(0, i.systemWindowInsetTop, 0, i.systemWindowInsetBottom); i }
            // The screen starts at the top: without this the first focus goes to a field and the page jumps down to it.
            isFocusableInTouchMode = true; descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS; requestFocus()
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f)); addView(status); addView(bar); addView(updateBar)
        })
        pager.goTo(0, false); refreshPreview()
        status.text = if (prefs.data != null) "Збережено. Віджет оновлюється сам." else ""
        Thread {
            val v = Updater.latest(prefs.link ?: Prefs.DEFAULT_BASE)
            if (v > 0) prefs.latestVersion = v
            runOnUiThread { showUpdate() }
        }.start()
        if (intent?.dataString != null) save(intent.dataString!!)
    }

    /** The graph is redrawn every 30 s and when the screen comes back (a push may have changed the schedule). */
    private val tick = object : Runnable { override fun run() { refreshPreview(); handler.postDelayed(this, 30_000) } }
    private val progress = object : Runnable { override fun run() { updateBtn.state = Updater.state; handler.postDelayed(this, 250) } }
    override fun onResume() { super.onResume(); tick.run(); progress.run() }
    override fun onPause() { handler.removeCallbacks(tick); handler.removeCallbacks(progress); super.onPause() }

    private fun serverBase(prefs: Prefs) = prefs.link?.let { Uri.parse(it).buildUpon().path("").clearQuery().build().toString() } ?: Prefs.DEFAULT_BASE

    private fun loadRegions(prefs: Prefs) {
        Thread {
            try {
                val arr = org.json.JSONObject(Prefs.regions(serverBase(prefs))).getJSONArray("regions")
                val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
                    (o.getString("id") to o.getString("name")) to o.getJSONArray("queues").let { a -> (0 until a.length()).map { a.getString(it) } }
                }
                runOnUiThread { applyRegions(list, prefs.link) }
            } catch (e: Exception) { runOnUiThread { status.text = "Список областей не завантажено: ${e.message}. Вставте посилання." } }
        }.start()
    }

    internal fun applyRegions(list: List<Pair<Pair<String, String>, List<String>>>, link: String?) {
        val uri = link?.let { Uri.parse(it) }
        regions = list
        wantQueue = uri?.getQueryParameter("q")
        regionSpin.adapter = darkAdapter(list.map { it.first.second })
        regionSpin.setSelection(list.indexOfFirst { it.first.first == uri?.getQueryParameter("r") }.coerceAtLeast(0))
    }

    private fun pickedLink(prefs: Prefs): String? {
        val r = regions.getOrNull(regionSpin.selectedItemPosition) ?: return null
        val q = queueSpin.selectedItem as? String ?: return null
        return Prefs.linkFor(serverBase(prefs), r.first.first, q)
    }

    private fun minutes(current: Int) = Spinner(this).apply {
        adapter = darkAdapter(CHOICES.map { if (it == 0) "Не сповіщати" else "За $it хв" })
        setSelection(CHOICES.indexOf(current).coerceAtLeast(0))
    }

    /** One save for the queue and the notification settings: a link typed by hand wins, otherwise the pickers decide. */
    private fun saveFromForm(prefs: Prefs) {
        val typed = input.text.toString().trim()
        val link = if (typed.isNotEmpty() && typed != prefs.link) typed else pickedLink(prefs) ?: typed
        if (link.isEmpty()) { status.text = "Спершу виберіть область і чергу на вкладці «Черга»."; return }
        save(link)
    }

    private fun save(link: String) {
        val topic = Prefs.topicFor(link)
        if (topic == null) { status.text = "Це не посилання на графік з бота."; return }
        status.text = "Підключаю…"
        val prefs = Prefs(this)
        prefs.notifSched = sched.isChecked
        prefs.notifOff = CHOICES[off.selectedItemPosition]; prefs.notifOn = CHOICES[on.selectedItemPosition]
        val wantsNotif = prefs.notifSched || prefs.notifOff > 0 || prefs.notifOn > 0
        if (wantsNotif && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        val old = prefs.topic()
        Thread {
            val msg = try {
                val d = Prefs.subscribe(link)
                if (Schedule.parse(d) == null) throw IllegalStateException("bad data")
                if (old != null && old != topic) FirebaseMessaging.getInstance().unsubscribeFromTopic(old)
                prefs.link = link; prefs.data = d
                RingWidget.redraw(this)
                runOnUiThread { refreshPreview() }
                FirebaseMessaging.getInstance().subscribeToTopic(topic).addOnCompleteListener { t ->
                    status.text = if (t.isSuccessful) "Збережено. Віджет оновлюється сам, коли бот бачить зміну графіка."
                    else "Графік збережено, але push не підключено: ${t.exception?.message}. Спробуйте ще раз."
                }
                // The bot sends notifications to this phone's token; it keeps the settings even when all are off.
                FirebaseMessaging.getInstance().token.addOnCompleteListener { t ->
                    val token = (if (t.isSuccessful) t.result else null) ?: return@addOnCompleteListener
                    Thread {
                        val m = try { prefs.sendNotifPrefs(token); null } catch (e: Exception) { "Сповіщення не збережено: ${e.message}. Спробуйте ще раз." }
                        if (m != null) runOnUiThread { status.text = m }
                    }.start()
                }
                "Збережено. Підключаю push…"
            } catch (e: Exception) { "Помилка: ${e.message}" }
            runOnUiThread { status.text = msg }
        }.start()
    }
}

/**
 * Horizontal pager: the pages sit side by side (translationX), follow the finger while dragging and settle with a
 * 280 ms decelerating animation, like a tap on a tab ([goTo] with animate = true). [onPos] gets the position in pages.
 */
class SwipeFrame(context: android.content.Context, private val onPos: (Float) -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val need = 80 * resources.displayMetrics.density
    private var x0 = 0f; private var y0 = 0f; private var start = 0f; private var dragging = false
    private var tracker: android.view.VelocityTracker? = null
    internal var anim: android.animation.ValueAnimator? = null
    var pos = 0f; private set
    /** True while a settle animation runs (a tap or the end of a swipe used the animated path). */
    val animating get() = anim?.isRunning == true

    fun goTo(page: Int, animate: Boolean) {
        anim?.cancel()
        val t = page.coerceIn(0, maxOf(childCount - 1, 0)).toFloat()
        if (!animate) { set(t); return }
        anim = android.animation.ValueAnimator.ofFloat(pos, t).apply {
            duration = 280; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { set(it.animatedValue as Float) }; start()
        }
    }

    private fun set(p: Float) {
        pos = p
        for (i in 0 until childCount) getChildAt(i).translationX = (i - p) * width
        onPos(p)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); set(pos) }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; dragging = false; anim?.cancel() }
            MotionEvent.ACTION_MOVE -> if (!dragging && Math.abs(e.x - x0) > slop * 2 && Math.abs(e.x - x0) > 2 * Math.abs(e.y - y0)) {
                dragging = true; x0 = e.x; start = pos; tracker = android.view.VelocityTracker.obtain()
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return true
        tracker?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> set((start - (e.x - x0) / maxOf(width, 1)).coerceIn(0f, (childCount - 1).toFloat()))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.computeCurrentVelocity(1000); val vx = tracker?.xVelocity ?: 0f
                tracker?.recycle(); tracker = null; dragging = false
                val dx = e.x - x0; val p0 = Math.round(start)
                goTo(p0 + if (dx < -need || vx < -900) 1 else if (dx > need || vx > 900) -1 else 0, true)
            }
        }
        return true
    }
}
