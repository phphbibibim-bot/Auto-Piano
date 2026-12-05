package com.example.autopiano

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.*

class Tap(val s: Long, var d: Long, val x: Float, val y: Float, val key: Int)
class Batch(val taps: List<Tap>, val at: Long)

class TapService : AccessibilityService() {
    companion object {
        @Volatile var inst: TapService? = null
        const val CH = "ap_panel"
        const val A_TOGGLE = "com.example.autopiano.TOGGLE"
        const val A_PLAY = "com.example.autopiano.PLAY"
        const val A_CAL = "com.example.autopiano.CAL"
        const val LEAD = 40L
        const val GAP = LEAD + 25L
        const val SPAN = 1500L
    }

    lateinit var wm: WindowManager
    lateinit var bar: LinearLayout
    lateinit var mini: TextView
    lateinit var barLp: WindowManager.LayoutParams
    lateinit var miniLp: WindowManager.LayoutParams
    val hd = Handler(Looper.getMainLooper())
    val token = Any()
    val shown = BooleanArray(2)
    var built = false
    @JvmField var mode = 0
    var px = 0; var py = 0
    var batches: List<Batch> = emptyList()
    var playing = false; var t0 = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() { stop() }

    fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    fun lp(w: Int, ht: Int) = WindowManager.LayoutParams(w, ht, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }

    val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                A_TOGGLE -> if (mode == 2) setMode(0) else setMode(2)
                A_PLAY -> if (playing) stop() else play()
                A_CAL -> calibrate()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        if (built) return
        built = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val sp = getSharedPreferences("ap", 0)
        px = sp.getInt("px", dp(6)); py = sp.getInt("py", dp(6))

        fun cell(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5)); setOnClickListener { f() }
        }
        bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xB0000000.toInt()); gravity = Gravity.CENTER_VERTICAL; alpha = 0.9f }
        val handle = cell("≡") {}
        bar.addView(handle)
        bar.addView(cell("▶") { play() })
        bar.addView(cell("■") { stop() })
        bar.addView(cell("보정") { calibrate() })
        bar.addView(cell("▾") { setMode(1) })
        bar.addView(cell("✕") { setMode(2) })
        barLp = lp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)

        mini = TextView(this).apply {
            text = "♪"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; alpha = 0.85f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCC222222.toInt()) }
        }
        miniLp = lp(dp(40), dp(40))

        drag(handle, null)
        drag(mini) { if (playing) stop() else setMode(0) }

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "오토피아노 패널", NotificationManager.IMPORTANCE_LOW))
        val flt = IntentFilter().apply { addAction(A_TOGGLE); addAction(A_PLAY); addAction(A_CAL) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, flt, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(rx, flt)
        setMode(0)
    }

    override fun onDestroy() {
        stop()
        try { if (built) { sync(bar, barLp, false, 0); sync(mini, miniLp, false, 1); unregisterReceiver(rx) } } catch (e: Exception) {}
        try { getSystemService(NotificationManager::class.java).cancel(1) } catch (e: Exception) {}
        inst = null
        super.onDestroy()
    }

    fun sync(v: View, p: WindowManager.LayoutParams, want: Boolean, i: Int) {
        if (want == shown[i]) return
        try { if (want) wm.addView(v, p) else wm.removeView(v); shown[i] = want } catch (e: Exception) {}
    }
    fun setMode(m: Int) {
        if (!built) return
        mode = m
        barLp.x = px; barLp.y = py; miniLp.x = px; miniLp.y = py
        sync(bar, barLp, m == 0, 0); sync(mini, miniLp, m == 1, 1)
        if (m == 2 && !notifAllowed()) toast("알림 권한이 없어요. 앱을 열어 [패널 다시 보이기]를 누르세요")
        refreshUi()
    }
    fun refreshUi() {
        if (!built) return
        mini.text = if (playing) "■" else "♪"
        refreshNotification()
    }
    fun applyPos() {
        barLp.x = px; barLp.y = py; miniLp.x = px; miniLp.y = py
        try { if (shown[0]) wm.updateViewLayout(bar, barLp); if (shown[1]) wm.updateViewLayout(mini, miniLp) } catch (e: Exception) {}
    }
    fun drag(v: View, onTap: (() -> Unit)?) {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = px; oy = py; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true
                    if (moved) {
                        val dm = resources.displayMetrics
                        px = (ox + dx.toInt()).coerceIn(0, dm.widthPixels - dp(40)); py = (oy + dy.toInt()).coerceIn(0, dm.heightPixels - dp(40))
                        applyPos()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) getSharedPreferences("ap", 0).edit().putInt("px", px).putInt("py", py).apply()
                    else onTap?.invoke()
                }
            }
            true
        }
    }

    fun notifAllowed() = Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun refreshNotification() {
        if (!built) return
        fun act(a: String, title: String, icon: Int, code: Int): Notification.Action {
            val pi = PendingIntent.getBroadcast(this, code, Intent(a).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Action.Builder(Icon.createWithResource(this, icon), title, pi).build()
        }
        try {
            val n = Notification.Builder(this, CH).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("오토피아노").setContentText(if (playing) "연주 중" else "대기 중")
                .setOngoing(true).setOnlyAlertOnce(true)
                .addAction(act(A_TOGGLE, if (mode == 2) "패널 보이기" else "패널 숨기기", android.R.drawable.ic_menu_view, 1))
                .addAction(act(A_PLAY, if (playing) "정지" else "재생", android.R.drawable.ic_media_play, 2))
                .addAction(act(A_CAL, "보정", android.R.drawable.ic_menu_mylocation, 3))
                .build()
            getSystemService(NotificationManager::class.java).notify(1, n)
        } catch (e: Exception) {}
    }

    fun calibrate() {
        stop()
        val msgs = arrayOf("1/3  맨 왼쪽 흰건반의 아래쪽을 탭", "2/3  맨 오른쪽 흰건반의 아래쪽을 탭", "3/3  검은건반 가운데를 탭")
        val tv = TextView(this).apply { textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; text = msgs[0] }
        val fl = FrameLayout(this).apply { setBackgroundColor(0x66000000); addView(tv, FrameLayout.LayoutParams(-1, -1)) }
        var step = 0; val v = FloatArray(4)
        fl.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                when (step) { 0 -> { v[0] = e.rawX; v[1] = e.rawY }; 1 -> v[2] = e.rawX; else -> v[3] = e.rawY }
                step++
                if (step < 3) tv.text = msgs[step] else {
                    getSharedPreferences("ap", 0).edit().putFloat("xl", v[0]).putFloat("yw", v[1]).putFloat("xr", v[2]).putFloat("yb", v[3]).apply()
                    wm.removeView(fl); toast("보정 완료")
                }
            }
            true
        }
        wm.addView(fl, lp(-1, -1))
    }

    fun plan(taps: List<Tap>): List<Batch> {
        val cap = maxOf(1, minOf(10, GestureDescription.getMaxStrokeCount()))
        val ranges = ArrayList<IntArray>()
        var i = 0
        while (i < taps.size) {
            var end = minOf(taps.size, i + cap)
            while (end > i + 1 && taps[end - 1].s - taps[i].s > SPAN) end--
            var cut = -1; var e = end
            while (e > i) {
                val g = if (e >= taps.size) Long.MAX_VALUE else taps[e].s - taps[e - 1].s
                if (g >= GAP) { cut = e; break }
                e--
            }
            if (cut < 0) {
                var bg = -1L; e = end
                while (e > i) { val g = taps[e].s - taps[e - 1].s; if (g > bg) { bg = g; cut = e }; e-- }
            }
            ranges.add(intArrayOf(i, cut)); i = cut
        }
        val out = ArrayList<Batch>()
        for ((k, r) in ranges.withIndex()) {
            val first = taps[r[0]].s
            val at = if (k == 0) first - LEAD else maxOf(first - LEAD, taps[r[0] - 1].s + 15)
            out.add(Batch(taps.subList(r[0], r[1]), at))
            if (k > 0) for (t in out[k - 1].taps) t.d = minOf(t.d, maxOf(20L, at - t.s - 5))
        }
        return out
    }

    fun play() {
        if (playing) return
        val sp = getSharedPreferences("ap", 0); val notes = Song.load(this)
        if (notes.isEmpty()) { toast("MIDI를 먼저 불러오세요"); return }
        val xl = sp.getFloat("xl", -1f); val xr = sp.getFloat("xr", -1f)
        if (xl < 0 || xr <= xl) { toast("먼저 [보정]을 하세요"); return }
        val yw = sp.getFloat("yw", 0f); val yb = sp.getFloat("yb", 0f)
        val lo = sp.getInt("lo", 21); val hi = sp.getInt("hi", 108)
        val spd = sp.getInt("spd", 100).coerceIn(25, 300) / 100.0
        val lat = sp.getInt("lat", 0).coerceIn(-500, 500).toLong()
        val dly = sp.getInt("dly", 3).coerceIn(1, 30) * 1000L
        val pos = sp.getInt("pos", 0).coerceAtLeast(0) * 1000L
        val maxD = when (sp.getInt("dm", 1)) { 0 -> 150L; 2 -> 1500L; else -> 300L }

        val white = setOf(0, 2, 4, 5, 7, 9, 11)
        val wi = IntArray(128); var nW = 0
        for (m in lo..hi) { wi[m] = nW; if (white.contains(m % 12)) nW++ }
        val kw = (xr - xl) / maxOf(1, nW - 1)

        val raw = ArrayList<Tap>()
        for (n in notes) {
            if (n.m !in lo..hi || n.s < pos) continue
            val w = white.contains(n.m % 12)
            val s = ((n.s - pos) / spd).toLong() - lat
            val d = (n.d / spd).toLong().coerceIn(30L, maxD)
            raw.add(Tap(s, d, maxOf(1f, if (w) xl + wi[n.m] * kw else xl + (wi[n.m] - 0.5f) * kw), if (w) yw else yb, n.m))
        }
        raw.sortBy { it.s }
        val last = HashMap<Int, Tap>(); val taps = ArrayList<Tap>()
        for (t in raw) {
            val p = last[t.key]
            if (p != null) { if (t.s - p.s < 20) continue; p.d = minOf(p.d, t.s - p.s - 15) }
            last[t.key] = t; taps.add(t)
        }
        for (t in taps) if (t.d < 20) t.d = 20
        if (taps.isEmpty()) { toast("연주할 음이 없어요 (건반 범위 확인)"); return }

        batches = plan(taps)
        playing = true; t0 = SystemClock.uptimeMillis() + dly
        if (mode == 0) setMode(1)
        refreshUi()
        toast("${dly / 1000}초 뒤 시작")
        schedule(0)
    }

    fun schedule(k: Int) {
        if (!playing) return
        if (k >= batches.size) {
            val lastB = batches.last().taps.last()
            hd.postAtTime(Runnable { finish() }, token, t0 + lastB.s + lastB.d + 300)
            return
        }
        hd.postAtTime(Runnable { fire(k) }, token, t0 + batches[k].at)
    }

    fun fire(k: Int) {
        if (!playing) return
        val now = SystemClock.uptimeMillis()
        val g = GestureDescription.Builder(); var n = 0
        for (t in batches[k].taps) {
            val off = t0 + t.s - now
            if (off < -200) continue
            g.addStroke(StrokeDescription(Path().apply { moveTo(t.x, t.y) }, maxOf(0L, off), t.d)); n++
        }
        if (n > 0) {
            try { dispatchGesture(g.build(), null, null) } catch (e: Exception) { stop(); toast("터치 실패: ${e.message}"); return }
        }
        schedule(k + 1)
    }

    fun stop() {
        playing = false
        hd.removeCallbacksAndMessages(token)
        refreshUi()
    }
    fun finish() { playing = false; toast("끝"); refreshUi() }
}
