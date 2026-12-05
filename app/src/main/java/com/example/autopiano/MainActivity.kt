package com.example.autopiano

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*
import java.io.File
import kotlin.math.roundToLong

class Note(val s: Long, val d: Long, val m: Int)

object Song {
    fun save(c: Context, n: List<Note>) = File(c.filesDir, "song.txt").writeText(n.joinToString("\n") { "${it.s} ${it.d} ${it.m}" })
    fun load(c: Context): List<Note> {
        val f = File(c.filesDir, "song.txt"); if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { val p = it.split(" "); if (p.size == 3) Note(p[0].toLong(), p[1].toLong(), p[2].toInt()) else null }
    }
    fun parse(b: ByteArray): List<Note> {
        var p = 0
        fun u8() = b[p++].toInt() and 255
        fun u16() = (u8() shl 8) or u8()
        fun u32() = (u16() shl 16) or u16()
        fun vlq(): Int { var v = 0; while (true) { val c = u8(); v = (v shl 7) or (c and 127); if ((c and 128) == 0) return v } }
        p = 4; val hl = u32(); u16(); val nt = u16(); val div = u16(); p = 8 + hl
        if ((div and 0x8000) != 0) throw Exception("SMPTE 시간 형식 MIDI는 지원하지 않아요")
        val ev = ArrayList<LongArray>(); val tempo = ArrayList<LongArray>()
        for (t in 0 until nt) {
            if (p + 8 > b.size) break
            p += 4; val end = p + u32(); var tick = 0L; var run = 0
            val open = HashMap<Int, Long>()
            while (p < end) {
                tick += vlq()
                val f = b[p].toInt() and 255
                val st = if (f >= 128) { p++; if (f < 0xF0) run = f; f } else run
                if (st == 0xFF) {
                    val ty = u8(); val l = vlq(); val q = p
                    if (ty == 0x51 && l >= 3) { val a = u8(); val b2 = u8(); val c = u8(); tempo.add(longArrayOf(tick, ((a shl 16) or (b2 shl 8) or c).toLong())) }
                    p = q + l
                } else if (st == 0xF0 || st == 0xF7) { p += vlq() }
                else {
                    val ty = st and 0xF0; val ch = st and 0x0F; val a = u8(); val c = if (ty == 0xC0 || ty == 0xD0) 0 else u8()
                    if (ch != 9) { // 채널 10(드럼)은 건반이 아니므로 제외
                        val key = ch * 128 + a
                        if (ty == 0x90 && c > 0) { open[key]?.let { ev.add(longArrayOf(it, tick, a.toLong())) }; open[key] = tick }
                        else if (ty == 0x80 || ty == 0x90) { open.remove(key)?.let { ev.add(longArrayOf(it, tick, a.toLong())) } }
                    }
                }
            }
            for ((k, st0) in open) ev.add(longArrayOf(st0, tick, (k % 128).toLong()))
            p = end
        }
        tempo.sortBy { it[0] }
        fun ms(tk: Long): Long {
            var t = 0.0; var last = 0L; var mpq = 500000.0
            for (x in tempo) { if (x[0] >= tk) break; t += (x[0] - last).toDouble() * mpq / div / 1000.0; last = x[0]; mpq = x[1].toDouble() }
            return (t + (tk - last).toDouble() * mpq / div / 1000.0).roundToLong()
        }
        return ev.map { val s = ms(it[0]); Note(s, maxOf(30L, ms(it[1]) - s), it[2].toInt()) }.sortedBy { it.s }
    }
}

class MainActivity : Activity() {
    lateinit var info: TextView
    val ed = LinkedHashMap<String, EditText>()
    val defs = HashMap<String, Int>()
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val sp = getSharedPreferences("ap", 0)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 60, 40, 40) }
        fun tv(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, 16, 0, 16) }
        fun bt(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
        fun num(label: String, key: String, def: Int, signed: Boolean): EditText {
            val e = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
                setText(sp.getInt(key, def).toString())
            }
            ed[key] = e; defs[key] = def
            col.addView(tv(label)); col.addView(e)
            return e
        }
        fun spin(items: Array<String>, sel: Int, pick: (Int) -> Unit) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
            setSelection(sel)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) { pick(i) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }

        info = tv("1) MIDI 파일 고르기  2) 접근성 켜기  3) 피아노 앱을 열고 떠 있는 [보정]  4) [▶]\n패널은 ▾(작게) / ✕(숨기기)로 줄이고, 알림창 버튼으로 다시 보이거나 재생/정지할 수 있어요.")
        col.addView(info)
        val old = Song.load(this)
        if (old.isNotEmpty()) info.text = info.text.toString() + "\n\n저장된 곡: 음표 ${old.size}개 (${(old.last().s) / 1000}초)"
        col.addView(bt("MIDI 파일 고르기") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 1) })
        col.addView(bt("접근성 설정 열기") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        col.addView(bt("패널 다시 보이기") {
            val svc = TapService.inst
            if (svc == null) Toast.makeText(this, "접근성에서 오토피아노를 먼저 켜주세요", Toast.LENGTH_SHORT).show() else svc.setMode(0)
        })

        col.addView(tv("건반 수 프리셋 (영상/앱마다 달라요)"))
        val presetAt = col.childCount
        val names = arrayOf("직접 입력", "88키 (A0–C8)", "76키 (E1–G7)", "61키 (C2–C7)", "49키 (C2–C6)", "60키 (C1–B5)")
        val pl = intArrayOf(0, 21, 28, 36, 36, 24); val ph = intArrayOf(0, 108, 103, 96, 84, 83)
        val lo = num("화면 맨 왼쪽 흰건반 번호 (A0=21)", "lo", 21, false)
        val hi = num("화면 맨 오른쪽 흰건반 번호 (C8=108)", "hi", 108, false)
        col.addView(spin(names, 0) { i -> if (i > 0) { lo.setText(pl[i].toString()); hi.setText(ph[i].toString()) } }, presetAt)

        col.addView(tv("── 싱크 / 정밀도 ──"))
        num("속도 % (영상이 느리거나 빠르면 조절, 100=원래 속도)", "spd", 100, false)
        num("타이밍 보정 ms (+면 더 일찍 누름, 소리가 늦게 들리면 +, 빠르면 −)", "lat", 0, true)
        num("시작 대기 초 (1~30, 영상 재생 버튼과 맞추는 용도)", "dly", 3, false)
        num("곡 시작 위치 초 (영상 중간부터 맞출 때)", "pos", 0, false)
        col.addView(tv("터치 길이"))
        col.addView(spin(arrayOf("짧게 (최대 150ms)", "보통 (최대 300ms)", "길게 (원래 길이, 최대 1.5초)"), sp.getInt("dm", 1)) { i -> getSharedPreferences("ap", 0).edit().putInt("dm", i).apply() })

        setContentView(ScrollView(this).apply { addView(col) })
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
    }
    override fun onResume() { super.onResume(); TapService.inst?.refreshNotification() }
    override fun onRequestPermissionsResult(rq: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rq, p, r)
        TapService.inst?.refreshNotification()
    }
    override fun onPause() {
        super.onPause()
        val e = getSharedPreferences("ap", 0).edit()
        for ((k, v) in ed) e.putInt(k, v.text.toString().toIntOrNull() ?: defs[k]!!)
        e.apply()
    }
    override fun onActivityResult(rq: Int, rs: Int, d: Intent?) {
        if (rq != 1 || rs != RESULT_OK) return
        val u = d?.data ?: return
        try {
            val b = contentResolver.openInputStream(u)!!.use { it.readBytes() }
            val n = Song.parse(b); Song.save(this, n)
            info.text = "음표 ${n.size}개 불러왔어요 (${(n.lastOrNull()?.s ?: 0) / 1000}초)"
        } catch (e: Exception) { info.text = "MIDI를 읽지 못했어요: ${e.message}" }
    }
}
