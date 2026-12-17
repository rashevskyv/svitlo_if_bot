package ua.svitlo.widget

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.webkit.WebView
import com.google.firebase.messaging.FirebaseMessaging

/**
 * One screen: the live schedule page from the bot on top (a tap on the widget or a push opens it),
 * the settings under it: paste the "Живий графік у браузері" link, press the button, add the widget.
 */
class MainActivity : Activity() {
    private lateinit var live: WebView
    private lateinit var scroller: ScrollView
    private lateinit var status: TextView
    private lateinit var update: Button
    private lateinit var sched: Switch
    private lateinit var off: Spinner
    private lateinit var on: Spinner

    companion object { private val CHOICES = listOf(0, 5, 10, 15, 30, 60) }

    private fun showUpdate() {
        update.visibility = if (Updater.available(this)) android.view.View.VISIBLE else android.view.View.GONE
        RingWidget.redraw(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()  // Android 15 draws the content under the title bar and it covered the ring
        val prefs = Prefs(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        // The bot's /w page is laid out 370 x 240 CSS px; fit it to the screen width.
        val liveHeight = (resources.displayMetrics.widthPixels - 2 * pad) * 250 / 370
        live = WebView(this).apply {
            settings.javaScriptEnabled = true  // the page draws the ring with its own script
            settings.useWideViewPort = true; settings.loadWithOverviewMode = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            // The ring must be in view when the page is ready, whatever moved the screen meanwhile.
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) { scroller.scrollTo(0, 0) }
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, liveHeight)
        }
        showLive(prefs.link)
        val input = EditText(this).apply { hint = "http://72.56.126.242:8080/w?r=…&q=…"; setText(intent?.dataString ?: prefs.link ?: "") }
        status = TextView(this)
        // Region and queue come from the bot's /w/regions; they build the same link as the pasted one.
        regionSpin = Spinner(this); queueSpin = Spinner(this)
        regionSpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val qs = regions.getOrNull(pos)?.second ?: return
                queueSpin.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, qs)
                queueSpin.setSelection(qs.indexOf(wantQueue).coerceAtLeast(0)); wantQueue = null
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        loadRegions(prefs)
        val save = Button(this).apply { text = "Зберегти"; setOnClickListener {
            val typed = input.text.toString().trim()
            // A link typed or pasted by hand wins; otherwise the pickers decide.
            save(if (typed.isNotEmpty() && typed != prefs.link) typed else pickedLink(prefs) ?: typed)
        } }
        update = Button(this).apply {
            text = "⬆ Оновити застосунок"; visibility = android.view.View.GONE
            setOnClickListener { status.text = Updater.install(this@MainActivity) }
        }
        // Notifications: the bot sends them, so they come even when Telegram notifications are off.
        sched = Switch(this).apply { text = "Сповіщати, коли графік оновився"; isChecked = prefs.notifSched }
        off = minutes(prefs.notifOff); on = minutes(prefs.notifOn)
        scroller = ScrollView(this).apply {
            // The content is drawn edge to edge: keep it clear of the status and navigation bars.
            setOnApplyWindowInsetsListener { v, i -> v.setPadding(0, i.systemWindowInsetTop, 0, i.systemWindowInsetBottom); i }
        }
        setContentView(scroller.apply { addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
            // The screen starts at the top: without this the first focus goes to the link field and the ScrollView jumps down to it.
            isFocusableInTouchMode = true; descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS; requestFocus()
            addView(TextView(this@MainActivity).apply { text = "Світло"; textSize = 22f })
            addView(live)
            addView(TextView(this@MainActivity).apply {
                text = "1. Виберіть область і чергу та натисніть «Зберегти».\n" +
                    "2. Додайте віджет «Світло» на головний екран."
            })
            addView(TextView(this@MainActivity).apply { text = "Область" }); addView(regionSpin)
            addView(TextView(this@MainActivity).apply { text = "Черга" }); addView(queueSpin)
            addView(TextView(this@MainActivity).apply { text = "Вигляд графіка на віджеті" })
            fun picker(items: List<String>, cur: Int, set: (Int) -> Unit) = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
                setSelection(cur)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                        if (pos != cur) { set(pos); RingWidget.redraw(this@MainActivity) }
                    }
                    override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
                }
            }
            val kind = picker(listOf("Доба", "Прогноз (24 год)"), prefs.ringKind) { prefs.ringKind = it }
            kind.visibility = if (prefs.viewType == 0) android.view.View.VISIBLE else android.view.View.GONE
            addView(picker(listOf("Коло", "Лінія", "Список"), prefs.viewType) { prefs.viewType = it
                kind.visibility = if (it == 0) android.view.View.VISIBLE else android.view.View.GONE })
            addView(kind)
            addView(TextView(this@MainActivity).apply { text = "Або вставте посилання «Живий графік у браузері» з бота:" })
            addView(input)
            addView(TextView(this@MainActivity).apply { text = "\nСповіщення"; textSize = 18f })
            addView(sched)
            addView(TextView(this@MainActivity).apply { text = "Перед вимкненням світла" }); addView(off)
            addView(TextView(this@MainActivity).apply { text = "Перед увімкненням світла" }); addView(on)
            addView(save); addView(status); addView(update)
        }) })
        scroller.post { scroller.scrollTo(0, 0) }
        status.text = if (prefs.data != null) "Збережено. Віджет оновлюється сам." else ""
        Thread {
            val v = Updater.latest(prefs.link ?: Prefs.DEFAULT_BASE)
            if (v > 0) prefs.latestVersion = v
            runOnUiThread { showUpdate() }
        }.start()
        if (intent?.dataString != null) save(intent.dataString!!)
    }

    /** The page keeps itself fresh while open; reload when the screen comes back, as a push may have changed the schedule. */
    private var resumed = false
    override fun onResume() { super.onResume(); if (resumed && live.url != null) live.reload(); resumed = true }

    override fun onDestroy() { live.destroy(); super.onDestroy() }

    private fun showLive(link: String?) {
        if (link == null || Prefs.topicFor(link) == null) { live.visibility = android.view.View.GONE; return }
        live.visibility = android.view.View.VISIBLE
        if (live.url != link) live.loadUrl(link)
    }

    private lateinit var regionSpin: Spinner
    private lateinit var queueSpin: Spinner
    private var regions = listOf<Pair<Pair<String, String>, List<String>>>()  // ((id, name), queues)
    private var wantQueue: String? = null

    private fun serverBase(prefs: Prefs) = prefs.link?.let { Uri.parse(it).buildUpon().path("").clearQuery().build().toString() } ?: Prefs.DEFAULT_BASE

    private fun loadRegions(prefs: Prefs) {
        val link = prefs.link
        val uri = link?.let { Uri.parse(it) }
        Thread {
            try {
                val arr = org.json.JSONObject(Prefs.regions(serverBase(prefs))).getJSONArray("regions")
                val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
                    (o.getString("id") to o.getString("name")) to o.getJSONArray("queues").let { a -> (0 until a.length()).map { a.getString(it) } }
                }
                runOnUiThread {
                    regions = list
                    wantQueue = uri?.getQueryParameter("q")
                    regionSpin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, list.map { it.first.second })
                    regionSpin.setSelection(list.indexOfFirst { it.first.first == uri?.getQueryParameter("r") }.coerceAtLeast(0))
                }
            } catch (e: Exception) { runOnUiThread { status.text = "Список областей не завантажено: ${e.message}. Вставте посилання." } }
        }.start()
    }

    private fun pickedLink(prefs: Prefs): String? {
        val r = regions.getOrNull(regionSpin.selectedItemPosition) ?: return null
        val q = queueSpin.selectedItem as? String ?: return null
        return Prefs.linkFor(serverBase(prefs), r.first.first, q)
    }

    private fun minutes(current: Int) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, CHOICES.map { if (it == 0) "Не сповіщати" else "За $it хв" })
        setSelection(CHOICES.indexOf(current).coerceAtLeast(0))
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
                runOnUiThread { showLive(link) }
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
