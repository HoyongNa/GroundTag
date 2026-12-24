package ai.groundstudio.tag

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * 찾아줘 (GroundTag v1.0.0) — Ultra-Simple Senior-Friendly Anti-Loss App
 * - 1-Touch NFC Sticker Registration (or 1-Tap Nearby BLE Tag Pick)
 * - Automatic Departure Voice & Vibration Alert ("우산을 놓고 가고 계세요!")
 * - 2 Giant Buttons per Item: [🔊 소리 · 찾기] (Buzzer + Green Proximity Radar) & [📍 어디 뒀지?] (VWorld/OSM Map)
 */
class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    companion object {
        private const val REQ_PERMS = 8801
        private const val CH_ALERT = "groundtag_depart_v1"
        private const val GTAG_PREFIX = "GTAG:"
    }

    private val PRESETS = listOf(
        Pair("☂", "내 우산"),
        Pair("🦯", "내 지팡이"),
        Pair("👛", "내 지갑"),
        Pair("🔑", "집 열쇠"),
        Pair("👓", "내 안경"),
        Pair("🎒", "내 가방")
    )

    private lateinit var rootFrame: FrameLayout
    private lateinit var itemListBox: LinearLayout
    private lateinit var statusSubText: TextView
    private lateinit var voiceBtn: TextView
    private lateinit var toastView: TextView

    // Overlays: Add Item Sheet, Radar Sheet, Map Sheet
    private lateinit var addOverlay: FrameLayout
    private lateinit var addBleListBox: LinearLayout
    private lateinit var addPresetRow: LinearLayout
    private lateinit var radarOverlay: FrameLayout
    private lateinit var radarCircle: TextView
    private lateinit var radarTitle: TextView
    private lateinit var radarDistText: TextView
    private lateinit var mapOverlay: FrameLayout
    private lateinit var mapView: TagMapView
    private lateinit var mapTitle: TextView
    private lateinit var mapNavBtn: TextView

    private lateinit var engine: TagBleEngine
    private var nfcAdapter: NfcAdapter? = null
    private var tts: TextToSpeech? = null
    private var voiceEnabled = true

    private var selectedPresetIdx = 0
    private var activeRadarMac: String = ""
    private var activeMapItem: TagItem? = null
    private var pendingNfcWriteItem: TagItem? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pill(bg: Int, stroke: Int = 0, strokeDp: Int = 0, rDp: Int = 18): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(rDp).toFloat()
            setColor(bg)
            if (strokeDp > 0 && stroke != 0) setStroke(dp(strokeDp), stroke)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        }

        ensureNotificationChannel()
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try { tts?.language = Locale.KOREAN } catch (_: Throwable) {}
            }
        }

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Top Swiss-White Senior-Friendly Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(18), dp(14), dp(16), dp(14))
        }
        val titleTxt = TextView(this).apply {
            text = "찾아줘"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTypeface(null, Typeface.BOLD)
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        voiceBtn = TextView(this).apply {
            text = "🔊 음성 켜짐"
            setTextColor(Color.parseColor("#065F46"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = pill(Color.parseColor("#ECFDF5"), Color.parseColor("#A7F3D0"), 1, 999)
            setOnClickListener {
                voiceEnabled = !voiceEnabled
                text = if (voiceEnabled) "🔊 음성 켜짐" else "🔇 음성 꺼짐"
                setTextColor(if (voiceEnabled) Color.parseColor("#065F46") else Color.parseColor("#64748B"))
                background = pill(
                    if (voiceEnabled) Color.parseColor("#ECFDF5") else Color.parseColor("#F1F5F9"),
                    if (voiceEnabled) Color.parseColor("#A7F3D0") else Color.parseColor("#CBD5E1"),
                    1,
                    999
                )
            }
        }
        val addBtn = TextView(this).apply {
            text = "+ 물건 추가"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = pill(Color.parseColor("#059669"), 0, 0, 999)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
            setOnClickListener { openAddSheet() }
        }
        header.addView(titleTxt)
        header.addView(spacer)
        header.addView(voiceBtn)
        header.addView(addBtn)
        mainCol.addView(header)

        // Subtle Status Bar
        statusSubText = TextView(this).apply {
            text = "NFC 스티커를 폰 뒤에 대거나 [+ 물건 추가]를 눌러주세요"
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#EFF6FF"))
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        mainCol.addView(statusSubText)

        // Scrollable Giant Item Cards
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        itemListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }
        scroll.addView(itemListBox)
        mainCol.addView(scroll)
        rootFrame.addView(mainCol)

        // Build Overlays
        buildAddOverlay()
        buildRadarOverlay()
        buildMapOverlay()
        rootFrame.addView(addOverlay)
        rootFrame.addView(radarOverlay)
        rootFrame.addView(mapOverlay)

        // Floating Toast Banner
        toastView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = pill(Color.parseColor("#E60F172A"), 0, 0, 999)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            ).apply { bottomMargin = dp(28) }
        }
        rootFrame.addView(toastView)

        rootFrame.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars())
                top = sys.top
                bottom = sys.bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            v.setPadding(0, top, 0, bottom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WindowInsets.CONSUMED
            else @Suppress("DEPRECATION") insets.consumeSystemWindowInsets()
        }

        setContentView(rootFrame)

        engine = TagBleEngine(
            context = applicationContext,
            onItemsUpdated = { list -> renderItems(list) },
            onDepartureAlert = { item -> handleDepartureAlert(item) },
            onRingStatus = { msg -> showToast(msg, 2800L) }
        )

        renderItems(engine.getItemsSnapshot())
        requestPermsIfNeeded()
    }

    private fun renderItems(list: List<TagItem>) {
        if (list.isEmpty()) {
            statusSubText.text = "NFC 스티커를 폰 뒤에 대면 3초 만에 등록됩니다"
        } else {
            val safeCnt = list.count { it.zone != TagNative.ZONE_LOST }
            statusSubText.text = "● 물건 ${list.size}개 지켜보는 중 (안전 ${safeCnt}개)"
        }

        itemListBox.removeAllViews()
        if (list.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(36), dp(22), dp(36))
                background = pill(Color.WHITE, Color.parseColor("#E2E8F0"), 1, 24)
            }
            val emo = TextView(this).apply {
                text = "☂  🦯  👛  🔑"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
                gravity = Gravity.CENTER
            }
            val desc = TextView(this).apply {
                text = "우산·지갑·열쇠에 태그를 붙이고\n한 번만 등록해 두세요.\n\n두고 나오면 폰이 바로 알려줍니다!"
                setTextColor(Color.parseColor("#334155"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(22))
            }
            val bigAdd = TextView(this).apply {
                text = "+ 내 물건 추가하기"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(26), dp(15), dp(26), dp(15))
                background = pill(Color.parseColor("#059669"), 0, 0, 18)
                setOnClickListener { openAddSheet() }
            }
            emptyCard.addView(emo)
            emptyCard.addView(desc)
            emptyCard.addView(bigAdd)
            itemListBox.addView(emptyCard)
            return
        }

        for (item in list) {
            itemListBox.addView(buildItemCard(item))
            if (activeRadarMac.equals(item.mac, ignoreCase = true) && radarOverlay.visibility == View.VISIBLE) {
                updateRadarUi(item)
            }
        }
    }

    private fun buildItemCard(item: TagItem): View {
        val isLost = (item.zone == TagNative.ZONE_LOST)
        val isImmediate = (item.zone == TagNative.ZONE_IMMEDIATE)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            background = pill(
                Color.WHITE,
                if (isLost) Color.parseColor("#F97316") else Color.parseColor("#E2E8F0"),
                if (isLost) 2 else 1,
                22
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val emojiView = TextView(this).apply {
            text = item.emoji
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setPadding(0, 0, dp(14), 0)
        }
        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameTxt = TextView(this).apply {
            text = item.name
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTypeface(null, Typeface.BOLD)
        }
        val statusText = when {
            isLost -> "⚠ 놓고 오셨어요! (${fmtAgo(item.lastSeenAt)})"
            isImmediate -> "● 바로 옆에 있어요 (${String.format(Locale.KOREA, "%.1f", item.distM)}m)"
            item.zone == TagNative.ZONE_NEAR -> "● 가까이 있어요 (${String.format(Locale.KOREA, "%.1f", item.distM)}m)"
            else -> "● 근처에 있어요 (${String.format(Locale.KOREA, "%.1f", item.distM)}m)"
        }
        val badge = TextView(this).apply {
            text = statusText
            setTextColor(
                when {
                    isLost -> Color.parseColor("#C2410C")
                    isImmediate -> Color.parseColor("#047857")
                    else -> Color.parseColor("#1D4ED8")
                }
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(4), 0, 0)
        }
        infoCol.addView(nameTxt)
        infoCol.addView(badge)

        val nfcWriteBtn = TextView(this).apply {
            text = "NFC"
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = pill(Color.parseColor("#F1F5F9"), Color.parseColor("#CBD5E1"), 1, 10)
            setOnClickListener {
                pendingNfcWriteItem = item
                showToast("빈 NFC 스티커를 폰 뒷면에 대면 '${item.name}' 정보가 저장됩니다", 4500L)
            }
        }

        val delBtn = TextView(this).apply {
            text = "삭제"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            setOnClickListener {
                engine.removeItem(item.mac)
                showToast("'${item.name}' 삭제됨")
            }
        }

        topRow.addView(emojiView)
        topRow.addView(infoCol)
        topRow.addView(nfcWriteBtn)
        topRow.addView(delBtn)
        card.addView(topRow)

        // 2 Giant Senior-Friendly Action Buttons: [🔊 소리 · 찾기] & [📍 어디 뒀지?]
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val ringFindBtn = TextView(this).apply {
            text = "🔊 소리 · 찾기"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = pill(Color.parseColor("#059669"), 0, 0, 16)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                openRadar(item)
                engine.ringTagBuzzer(item.mac)
            }
        }
        val mapBtn = TextView(this).apply {
            text = "📍 어디 뒀지?"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = pill(Color.parseColor("#EFF6FF"), Color.parseColor("#BFDBFE"), 1, 16)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                openMap(item)
            }
        }
        btnRow.addView(ringFindBtn)
        btnRow.addView(mapBtn)
        card.addView(btnRow)
        return card
    }

    private fun buildAddOverlay() {
        addOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F8FAFC"))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "물건 추가하기"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val close = TextView(this).apply {
            text = "닫기"
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = pill(Color.parseColor("#E2E8F0"), 0, 0, 14)
            setOnClickListener { closeAddSheet() }
        }
        top.addView(title)
        top.addView(close)
        col.addView(top)

        val step1 = TextView(this).apply {
            text = "1. 어떤 물건인가요?"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(16), 0, dp(10))
        }
        col.addView(step1)

        addPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        renderPresetButtons()
        col.addView(addPresetRow)

        val step2 = TextView(this).apply {
            text = "2. 가까이 있는 태그(또는 블루투스 기기)를 누르세요"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(18), 0, dp(8))
        }
        col.addView(step2)

        val sc = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        addBleListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sc.addView(addBleListBox)
        col.addView(sc)
        addOverlay.addView(col)
    }

    private fun renderPresetButtons() {
        addPresetRow.removeAllViews()
        for (rowIdx in 0..1) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            for (c in 0..2) {
                val idx = rowIdx * 3 + c
                val (emo, lbl) = PRESETS[idx]
                val sel = (idx == selectedPresetIdx)
                val btn = TextView(this).apply {
                    text = "$emo $lbl"
                    gravity = Gravity.CENTER
                    setTextColor(if (sel) Color.WHITE else Color.parseColor("#1E293B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(6), dp(12), dp(6), dp(12))
                    background = pill(
                        if (sel) Color.parseColor("#059669") else Color.WHITE,
                        if (sel) 0 else Color.parseColor("#CBD5E1"),
                        if (sel) 0 else 1,
                        14
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4), 0, dp(4), 0)
                    }
                    setOnClickListener {
                        selectedPresetIdx = idx
                        renderPresetButtons()
                    }
                }
                row.addView(btn)
            }
            addPresetRow.addView(row)
        }
    }

    private val refreshDiscoverRunnable = object : Runnable {
        override fun run() {
            if (addOverlay.visibility != View.VISIBLE) return
            renderDiscoveredBleList()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private fun openAddSheet() {
        addOverlay.visibility = View.VISIBLE
        engine.startScan(highPower = true)
        renderDiscoveredBleList()
        mainHandler.removeCallbacks(refreshDiscoverRunnable)
        mainHandler.postDelayed(refreshDiscoverRunnable, 800L)
    }

    private fun closeAddSheet() {
        addOverlay.visibility = View.GONE
        mainHandler.removeCallbacks(refreshDiscoverRunnable)
        engine.startScan(highPower = false)
    }

    private fun renderDiscoveredBleList() {
        addBleListBox.removeAllViews()
        val found = engine.getDiscoveredDevices()
        if (found.isEmpty()) {
            val hint = TextView(this).apply {
                text = "주변 BLE 태그를 찾고 있어요...\n(태그 전원을 켜거나 휴대폰 가까이 대주세요)"
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(28), dp(16), dp(28))
            }
            addBleListBox.addView(hint)
            return
        }
        val (emo, lbl) = PRESETS[selectedPresetIdx]
        for (d in found) {
            val proxTxt = if (d.rssi >= -62) "바로 옆 (${d.rssi}dBm)" else if (d.rssi >= -76) "가까움 (${d.rssi}dBm)" else "근처 (${d.rssi}dBm)"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = pill(Color.WHITE, Color.parseColor("#CBD5E1"), 1, 16)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    engine.upsertItem(d.mac, lbl, emo)
                    closeAddSheet()
                    speakText("${lbl}이 등록되었습니다")
                    showToast("$emo '$lbl' 등록 완료! 이제 두고 나오면 알려드려요", 3200L)
                }
            }
            val txtCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val n = TextView(this).apply {
                text = d.name
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                setTypeface(null, Typeface.BOLD)
            }
            val sub = TextView(this).apply {
                text = "$proxTxt · ${d.mac}"
                setTextColor(if (d.rssi >= -65) Color.parseColor("#059669") else Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            val pick = TextView(this).apply {
                text = "선택"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = pill(Color.parseColor("#2563EB"), 0, 0, 12)
            }
            txtCol.addView(n)
            txtCol.addView(sub)
            row.addView(txtCol)
            row.addView(pick)
            addBleListBox.addView(row)
        }
    }

    private fun buildRadarOverlay() {
        radarOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#064E3B"))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(36), dp(20), dp(28))
        }
        radarTitle = TextView(this).apply {
            text = "☂ 내 우산 찾는 중"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTypeface(null, Typeface.BOLD)
        }
        radarDistText = TextView(this).apply {
            text = "신호를 찾는 중..."
            setTextColor(Color.parseColor("#D1FAE5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(28))
        }
        radarCircle = TextView(this).apply {
            text = "0%"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 38f)
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
                setStroke(dp(6), Color.parseColor("#A7F3D0"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(210))
        }
        val sp = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val ringAgain = TextView(this).apply {
            text = "🔊 소리 다시 울리기"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(16), dp(12), dp(16))
            background = pill(Color.parseColor("#FBBF24"), 0, 0, 18)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                rightMargin = dp(8)
            }
            setOnClickListener {
                if (activeRadarMac.isNotEmpty()) engine.ringTagBuzzer(activeRadarMac)
            }
        }
        val closeRadar = TextView(this).apply {
            text = "찾았어요"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(16), dp(12), dp(16))
            background = pill(Color.parseColor("#33FFFFFF"), Color.WHITE, 1, 18)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                radarOverlay.visibility = View.GONE
                activeRadarMac = ""
                engine.startScan(highPower = false)
            }
        }
        btnRow.addView(ringAgain)
        btnRow.addView(closeRadar)

        col.addView(radarTitle)
        col.addView(radarDistText)
        col.addView(radarCircle)
        col.addView(sp)
        col.addView(btnRow)
        radarOverlay.addView(col)
    }

    private fun openRadar(item: TagItem) {
        activeRadarMac = item.mac
        radarOverlay.visibility = View.VISIBLE
        engine.startScan(highPower = true)
        updateRadarUi(item)
    }

    private fun updateRadarUi(item: TagItem) {
        radarTitle.text = "${item.emoji} ${item.name} 찾기"
        val bgCol = when {
            item.zone == TagNative.ZONE_IMMEDIATE -> Color.parseColor("#059669")
            item.zone == TagNative.ZONE_NEAR -> Color.parseColor("#0284C7")
            item.zone == TagNative.ZONE_ROOM -> Color.parseColor("#1E3A8A")
            else -> Color.parseColor("#334155")
        }
        radarOverlay.setBackgroundColor(bgCol)
        if (item.zone == TagNative.ZONE_LOST) {
            radarDistText.text = "신호가 멀어요 · 지도에서 마지막 위치를 확인해 보세요"
            radarCircle.text = "멀음"
        } else {
            val msg = when (item.zone) {
                TagNative.ZONE_IMMEDIATE -> "바로 옆에 있어요!"
                TagNative.ZONE_NEAR -> "아주 가까워지고 있어요!"
                else -> "이 근처에 있어요"
            }
            radarDistText.text = "$msg (약 ${String.format(Locale.KOREA, "%.1f", item.distM)}m)"
            radarCircle.text = "${item.proxPct}%"
            if (item.zone == TagNative.ZONE_IMMEDIATE) {
                radarCircle.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
    }

    private fun buildMapOverlay() {
        mapOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        mapTitle = TextView(this).apply {
            text = "마지막 위치"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeMap = TextView(this).apply {
            text = "닫기"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = pill(Color.parseColor("#F1F5F9"), 0, 0, 14)
            setOnClickListener { mapOverlay.visibility = View.GONE }
        }
        bar.addView(mapTitle)
        bar.addView(closeMap)
        col.addView(bar)

        val mapWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        mapView = TagMapView(this)
        mapWrap.addView(mapView)

        val zoomCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply { setMargins(0, 0, dp(16), dp(18)) }
        }
        val zIn = TextView(this).apply {
            text = "+"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(null, Typeface.BOLD)
            background = pill(Color.WHITE, Color.parseColor("#CBD5E1"), 1, 14)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { bottomMargin = dp(8) }
            setOnClickListener { mapView.zoomBy(0.8) }
        }
        val zOut = TextView(this).apply {
            text = "−"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(null, Typeface.BOLD)
            background = pill(Color.WHITE, Color.parseColor("#CBD5E1"), 1, 14)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { mapView.zoomBy(-0.8) }
        }
        zoomCol.addView(zIn)
        zoomCol.addView(zOut)
        mapWrap.addView(zoomCol)
        col.addView(mapWrap)

        mapNavBtn = TextView(this).apply {
            text = "🧭 지도 앱으로 길찾기"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = pill(Color.parseColor("#2563EB"), 0, 0, 16)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(12), dp(16), dp(16)) }
            setOnClickListener {
                val it = activeMapItem ?: return@setOnClickListener
                if (it.lastLat != 0.0 || it.lastLon != 0.0) {
                    val uri = Uri.parse("geo:${it.lastLat},${it.lastLon}?q=${it.lastLat},${it.lastLon}(${Uri.encode(it.name)})")
                    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Throwable) {}
                }
            }
        }
        col.addView(mapNavBtn)
        mapOverlay.addView(col)
    }

    private fun openMap(item: TagItem) {
        activeMapItem = item
        val (uLat, uLon) = engine.getMyLocation()
        val lat = if (item.lastLat != 0.0) item.lastLat else uLat
        val lon = if (item.lastLon != 0.0) item.lastLon else uLon
        mapTitle.text = "${item.emoji} ${item.name} · ${fmtAgo(item.lastSeenAt)}"
        mapView.setLocations(lat, lon, "${item.emoji} ${item.name}", uLat, uLon)
        mapOverlay.visibility = View.VISIBLE
    }

    private fun handleDepartureAlert(item: TagItem) {
        vibrateStrong()
        val msg = "${item.name}을 놓고 가고 계세요!"
        speakText("어르신, $msg")
        showToast("⚠ ${item.emoji} $msg", 5000L)
        showDepartureNotification(item.name, msg)
    }

    private fun speakText(text: String) {
        if (!voiceEnabled) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "gtag_${System.currentTimeMillis()}")
        } catch (_: Throwable) {}
    }

    private fun vibrateStrong() {
        try {
            val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 260, 120, 260, 120, 320), -1))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(longArrayOf(0, 260, 120, 260), -1)
            }
        } catch (_: Throwable) {}
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CH_ALERT) != null) return
        val ch = NotificationChannel(CH_ALERT, "물건 놓고 감 알림", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 260, 120, 260)
        }
        nm.createNotificationChannel(ch)
    }

    private fun showDepartureNotification(title: String, body: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CH_ALERT)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH)
            }
            b.setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("찾아줘 · $title")
                .setContentText(body)
                .setAutoCancel(true)
            nm.notify(title.hashCode() and 0x7FFF, b.build())
        } catch (_: Throwable) {}
    }

    /* ── NFC 1-Touch Instant Register (Read) & NTAG215 Sticker Burn (Write) ── */
    override fun onTagDiscovered(tag: Tag?) {
        if (tag == null) return
        val toWrite = pendingNfcWriteItem
        if (toWrite != null) {
            pendingNfcWriteItem = null
            val ok = writeGtagNdef(tag, "$GTAG_PREFIX${toWrite.mac}|${toWrite.emoji}|${toWrite.name}")
            runOnUiThread {
                if (ok) {
                    vibrateStrong()
                    showToast("✓ NFC 스티커에 '${toWrite.name}' 저장 완료! 이제 톡 대면 바로 등록됩니다", 4000L)
                } else {
                    showToast("NFC 스티커 쓰기 실패 · 스티커를 다시 대주세요")
                }
            }
            return
        }
        val payload = readGtagNdef(tag) ?: return
        if (payload.startsWith(GTAG_PREFIX)) {
            val parts = payload.removePrefix(GTAG_PREFIX).split("|")
            if (parts.size >= 3 && parts[0].length >= 11) {
                val mac = parts[0]
                val emo = parts[1]
                val name = parts[2]
                runOnUiThread {
                    vibrateStrong()
                    engine.upsertItem(mac, name, emo)
                    speakText("${name}이 바로 등록되었습니다")
                    showToast("✓ NFC 1터치로 '$emo $name' 등록 완료!", 3500L)
                }
            }
        }
    }

    private fun readGtagNdef(tag: Tag): String? {
        return try {
            val ndef = Ndef.get(tag) ?: return null
            ndef.connect()
            val msg = ndef.ndefMessage ?: ndef.cachedNdefMessage
            ndef.close()
            for (rec in msg?.records ?: emptyArray()) {
                val raw = String(rec.payload, Charsets.UTF_8)
                val idx = raw.indexOf(GTAG_PREFIX)
                if (idx >= 0) return raw.substring(idx)
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeGtagNdef(tag: Tag, text: String): Boolean {
        val msg = NdefMessage(arrayOf(NdefRecord.createTextRecord("ko", text)))
        return try {
            val ndef = Ndef.get(tag)
            if (ndef != null) {
                ndef.connect()
                ndef.writeNdefMessage(msg)
                ndef.close()
                true
            } else {
                val fmt = NdefFormatable.get(tag) ?: return false
                fmt.connect()
                fmt.format(msg)
                fmt.close()
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun fmtAgo(ts: Long): String {
        if (ts <= 0L) return "기록 없음"
        val sec = ((System.currentTimeMillis() - ts) / 1000L).coerceAtLeast(0L)
        return when {
            sec < 60L -> "방금 전"
            sec < 3600L -> "${sec / 60L}분 전"
            else -> "${sec / 3600L}시간 전"
        }
    }

    private val hideToast = Runnable { toastView.visibility = View.GONE }
    private fun showToast(msg: String, ms: Long = 2600L) {
        toastView.removeCallbacks(hideToast)
        toastView.text = msg
        toastView.visibility = View.VISIBLE
        toastView.postDelayed(hideToast, ms)
    }

    private fun requestPermsIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val needed = engine.requiredPermissions().filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) engine.startScan(highPower = false)
    }

    override fun onResume() {
        super.onResume()
        engine.startScan(highPower = radarOverlay.visibility == View.VISIBLE || addOverlay.visibility == View.VISIBLE)
        try {
            nfcAdapter?.enableReaderMode(
                this,
                this,
                NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_V,
                null
            )
        } catch (_: Throwable) {}
    }

    override fun onPause() {
        try { nfcAdapter?.disableReaderMode(this) } catch (_: Throwable) {}
        super.onPause()
    }

    override fun onDestroy() {
        engine.stopAll()
        try { tts?.shutdown() } catch (_: Throwable) {}
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            radarOverlay.visibility == View.VISIBLE -> {
                radarOverlay.visibility = View.GONE
                activeRadarMac = ""
                engine.startScan(highPower = false)
            }
            mapOverlay.visibility == View.VISIBLE -> mapOverlay.visibility = View.GONE
            addOverlay.visibility == View.VISIBLE -> closeAddSheet()
            else -> super.onBackPressed()
        }
    }
}
