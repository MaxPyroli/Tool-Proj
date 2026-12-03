package fr.panamedev.pochettes

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File
import java.util.concurrent.Executors

/**
 * Clavier AZERTY avec un bouton « Pochettes » : il lit le texte tapé (seulement quand le panneau est ouvert),
 * cherche des albums / singles qui portent ce titre, et envoie la pochette choisie comme une image.
 */
class PochettesService : InputMethodService() {

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    private lateinit var root: LinearLayout
    private lateinit var queryLabel: TextView
    private lateinit var coverBtn: TextView
    private lateinit var panel: FrameLayout
    private lateinit var strip: LinearLayout
    private lateinit var scroller: HorizontalScrollView
    private lateinit var status: TextView
    private lateinit var keys: LinearLayout

    private val letters = mutableListOf<Pair<TextView, String>>()
    private var shiftFrame: FrameLayout? = null
    private var shiftIcon: ImageView? = null
    private var shift = 0           // 0 = minuscules, 1 = une majuscule, 2 = verrouillé
    private var lastShiftTap = 0L
    private var symbols = false
    private var coversOpen = false
    private var secureField = false
    private var generation = 0
    private var lastQuery = ""
    private var queryRawLen = 0

    private val searchRunnable = Runnable { if (coversOpen) runSearch(false) }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun col(id: Int) = getColor(id)

    // ------------------------------------------------------------------ cycle de vie

    override fun onCreate() {
        super.onCreate()
        // on ne garde pas les images plus d'un jour
        io.execute {
            val dir = File(cacheDir, "covers")
            dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 24L * 3600 * 1000) it.delete() }
        }
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.kb_bg))
        }
        buildTopBar()
        buildPanel()
        keys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(keys, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        buildKeys()
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(0, 0, 0, b)
            insets
        }
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!::root.isInitialized) return
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        secureField = when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
        val wantSymbols = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
        if (wantSymbols != symbols) { symbols = wantSymbols; buildKeys() }
        closeCovers()
        // jamais de recherche dans un champ de mot de passe, le bouton disparaît
        coverBtn.visibility = if (secureField || cls != InputType.TYPE_CLASS_TEXT) View.GONE else View.VISIBLE
        queryLabel.visibility = View.GONE
        autoShift()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        closeCovers()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        autoShift()
        if (coversOpen) {
            ui.removeCallbacks(searchRunnable)
            ui.postDelayed(searchRunnable, 650)
        }
    }

    // ------------------------------------------------------------------ barre du haut et panneau de pochettes

    private fun pill(active: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(col(if (active) R.color.accent else R.color.key_special))
        cornerRadius = dp(18).toFloat()
    }

    private fun buildTopBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(2))
        }
        coverBtn = TextView(this).apply {
            text = "Pochettes"
            textSize = 15f
            setTextColor(col(R.color.key_text))
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(6)
            val d = getDrawable(R.drawable.ic_disc)!!.mutate()
            d.setBounds(0, 0, dp(18), dp(18))
            d.setColorFilter(col(R.color.accent), PorterDuff.Mode.SRC_IN)
            setCompoundDrawablesRelative(d, null, null, null)
            setPadding(dp(14), 0, dp(16), 0)
            background = pill(false)
            setOnClickListener { haptic(it); toggleCovers() }
        }
        bar.addView(coverBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
        queryLabel = TextView(this).apply {
            textSize = 14f
            setTextColor(col(R.color.mute))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), 0, 0, 0)
            visibility = View.GONE
        }
        bar.addView(queryLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
    }

    private fun buildPanel() {
        panel = FrameLayout(this).apply {
            setBackgroundColor(col(R.color.strip_bg))
            visibility = View.GONE
        }
        scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        scroller.addView(strip)
        panel.addView(scroller, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(col(R.color.mute))
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
        }
        panel.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))
    }

    private fun setStatus(msg: String?) {
        status.text = msg ?: ""
        status.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    private fun toggleCovers() { if (coversOpen) closeCovers() else openCovers() }

    private fun openCovers() {
        if (secureField) return
        coversOpen = true
        panel.visibility = View.VISIBLE
        coverBtn.text = "Fermer"
        coverBtn.background = pill(true)
        coverBtn.setTextColor(col(R.color.on_accent))
        queryLabel.visibility = View.VISIBLE
        lastQuery = ""
        runSearch(true)
    }

    private fun closeCovers() {
        coversOpen = false
        generation++
        ui.removeCallbacks(searchRunnable)
        if (!::panel.isInitialized) return
        panel.visibility = View.GONE
        strip.removeAllViews()
        coverBtn.text = "Pochettes"
        coverBtn.background = pill(false)
        coverBtn.setTextColor(col(R.color.key_text))
        queryLabel.visibility = View.GONE
    }

    /** Le texte tapé avant le curseur (sur la ligne en cours, 80 caractères au plus). Lu seulement quand le panneau est ouvert. */
    private fun readQuery(): String {
        val ic = currentInputConnection ?: return ""
        val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: return ""
        val line = before.substringAfterLast('\n')
        queryRawLen = line.length
        return line.trim()
    }

    private fun runSearch(force: Boolean) {
        val q = readQuery()
        if (!force && q == lastQuery) return
        lastQuery = q
        queryLabel.text = if (q.isEmpty()) "" else "« $q »"
        val gen = ++generation
        if (q.length < 2) {
            strip.removeAllViews()
            setStatus("Tape le titre d'un album ou d'un single, la recherche se fait toute seule.")
            return
        }
        setStatus("Recherche…")
        io.execute {
            try {
                val r = CoverSearch.search(q)
                ui.post { if (gen == generation && coversOpen) showResults(r) }
            } catch (e: Exception) {
                ui.post { if (gen == generation && coversOpen) { strip.removeAllViews(); setStatus("Pas de connexion à internet.") } }
            }
        }
    }

    private fun showResults(r: CoverSearch.Result) {
        strip.removeAllViews()
        scroller.scrollTo(0, 0)
        if (r.covers.isEmpty()) { setStatus("Rien trouvé. Essaie avec le nom de l'artiste en plus."); return }
        setStatus(null)
        r.covers.forEach { c -> strip.addView(coverCell(c)) }
    }

    private fun coverCell(c: Cover): View {
        val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setColor(col(R.color.key_special)); cornerRadius = dp(8).toFloat() }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            tag = c.thumb
        }
        cell.addView(iv, LinearLayout.LayoutParams(dp(92), dp(92)))
        cell.addView(TextView(this).apply {
            text = c.title; textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setTextColor(col(R.color.key_text)); setPadding(0, dp(3), 0, 0)
        }, LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
        val kind = when (c.kind) { "single" -> " · Single"; "ep" -> " · EP"; else -> "" }
        cell.addView(TextView(this).apply {
            text = c.artist + kind; textSize = 11f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setTextColor(col(R.color.mute))
        }, LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
        cell.setOnClickListener { haptic(it); sendCover(c) }
        loadThumb(c.thumb, iv)
        return cell
    }

    private fun loadThumb(url: String, iv: ImageView) {
        thumbs.get(url)?.let { iv.setImageBitmap(it); return }
        io.execute {
            try {
                val b = CoverSearch.get(url)
                val bmp = BitmapFactory.decodeByteArray(b, 0, b.size) ?: return@execute
                thumbs.put(url, bmp)
                ui.post { if (iv.tag == url) iv.setImageBitmap(bmp) }
            } catch (e: Exception) { /* la vignette reste grise */ }
        }
    }

    // ------------------------------------------------------------------ envoi de l'image

    private fun sendCover(c: Cover) {
        setStatus("Envoi de « ${c.title} »…")
        io.execute {
            try {
                val dir = File(cacheDir, "covers").apply { mkdirs() }
                val file = File(dir, "${c.id}.jpg")
                if (!file.exists() || file.length() == 0L) {
                    val tmp = File(dir, "${c.id}.part")
                    tmp.writeBytes(CoverSearch.get(c.full, 15000))
                    tmp.renameTo(file)
                }
                ui.post { commitImage(file, c) }
            } catch (e: Exception) {
                ui.post { setStatus("Impossible de télécharger l'image.") }
            }
        }
    }

    private fun commitImage(file: File, c: Cover) {
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        val uri = FileProvider.getUriForFile(this, "$packageName.covers", file)
        var sent = false
        val deleteText = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("delete_text", true)
        if (ic != null && info != null) {
            val accepts = EditorInfoCompat.getContentMimeTypes(info).any { ClipDescription.compareMimeTypes("image/jpeg", it) }
            if (accepts) {
                if (deleteText) readQuery()   // remet à jour la longueur du texte tapé
                val removed = if (deleteText) ic.getTextBeforeCursor(queryRawLen, 0)?.toString() else null
                ic.beginBatchEdit()
                if (removed != null) ic.deleteSurroundingText(removed.length, 0)
                val desc = ClipDescription(c.title, arrayOf("image/jpeg"))
                sent = InputConnectionCompat.commitContent(
                    ic, info, InputContentInfoCompat(uri, desc, null),
                    InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null,
                )
                if (!sent && removed != null) ic.commitText(removed, 1)   // on remet le texte si l'envoi a échoué
                ic.endBatchEdit()
            }
        }
        if (sent) {
            closeCovers()
        } else {
            // l'appli ne sait pas recevoir une image du clavier : on la copie, il suffit de la coller
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newUri(contentResolver, c.title, uri))
            setStatus("Image copiée : colle-la dans la conversation (appui long sur le champ).")
        }
    }

    // ------------------------------------------------------------------ clavier

    private val accentMap = mapOf(
        "a" to listOf("à", "â", "ä", "æ"), "e" to listOf("é", "è", "ê", "ë"), "i" to listOf("î", "ï"),
        "o" to listOf("ô", "ö", "œ"), "u" to listOf("ù", "û", "ü"), "c" to listOf("ç"), "y" to listOf("ÿ"), "n" to listOf("ñ"),
    )
    private val rowsLetters = listOf("azertyuiop", "qsdfghjklm", "wxcvbn")
    private val rowsSymbols = listOf("1234567890", "@#€_&-+()/", "*\"':;!?")

    private fun keyBackground(special: Boolean, accent: Boolean = false): Drawable {
        val sl = StateListDrawable()
        val r = dp(6).toFloat()
        sl.addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(col(R.color.key_pressed)); cornerRadius = r })
        sl.addState(intArrayOf(), GradientDrawable().apply {
            setColor(col(if (accent) R.color.accent else if (special) R.color.key_special else R.color.key_bg)); cornerRadius = r
        })
        return sl
    }

    private fun frame(weight: Float, special: Boolean = false, accent: Boolean = false): FrameLayout =
        FrameLayout(this).apply {
            background = keyBackground(special, accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
        }

    private fun textIn(f: FrameLayout, s: String, size: Float = 21f, color: Int = col(R.color.key_text)): TextView {
        val t = TextView(this).apply { text = s; textSize = size; gravity = Gravity.CENTER; setTextColor(color) }
        f.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return t
    }

    private fun iconIn(f: FrameLayout, res: Int, tint: Int): ImageView {
        val i = ImageView(this).apply { setImageResource(res); setColorFilter(tint) }
        f.addView(i, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        return i
    }

    private fun row(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50))
        setPadding(dp(3), 0, dp(3), 0)
    }

    private fun spacer(weight: Float) = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, weight) }

    private fun haptic(v: View) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private fun cased(s: String) = if (shift > 0) s.uppercase() else s

    private fun typeText(s: CharSequence) { currentInputConnection?.commitText(s, 1) }

    private fun tapKey(f: FrameLayout, onTap: () -> Unit) {
        f.setOnClickListener { haptic(it); onTap() }
    }

    private fun charKey(ch: String): FrameLayout {
        val f = frame(1f)
        textIn(f, ch)
        tapKey(f) { typeText(ch) }
        return f
    }

    private fun letterKey(ch: String): FrameLayout {
        val f = frame(1f)
        val t = textIn(f, cased(ch))
        letters.add(t to ch)
        attachLetter(f, ch)
        return f
    }

    /** Une lettre : toucher = la lettre ; appui long = les accents (on glisse sur celui voulu puis on lève le doigt). */
    private fun attachLetter(f: FrameLayout, base: String) {
        val variants = accentMap[base]
        var popup: PopupWindow? = null
        var items: List<TextView> = emptyList()
        var popupLeft = 0
        var chosen = -1
        var longFired = false

        fun dismiss() { popup?.dismiss(); popup = null }

        val longRunnable = Runnable {
            val v = variants ?: return@Runnable
            longFired = true
            haptic(f)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply { setColor(col(R.color.key_bg)); cornerRadius = dp(8).toFloat() }
                setPadding(dp(4), dp(4), dp(4), dp(4))
                elevation = dp(6).toFloat()
            }
            items = v.map { s ->
                TextView(this).apply {
                    text = cased(s); textSize = 22f; gravity = Gravity.CENTER; setTextColor(col(R.color.key_text))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(48))
                }
            }
            items.forEach { row.addView(it) }
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val loc = IntArray(2)
            f.getLocationOnScreen(loc)
            val screenW = resources.displayMetrics.widthPixels
            popupLeft = (loc[0] + f.width / 2 - row.measuredWidth / 2).coerceIn(0, maxOf(0, screenW - row.measuredWidth))
            val y = loc[1] - row.measuredHeight - dp(6)
            chosen = -1
            popup = PopupWindow(row, row.measuredWidth, row.measuredHeight).apply {
                isTouchable = false
                isFocusable = false
                showAtLocation(f, Gravity.NO_GRAVITY, popupLeft, y)
            }
        }

        f.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    longFired = false
                    if (variants != null) ui.postDelayed(longRunnable, 350)
                }
                MotionEvent.ACTION_MOVE -> if (popup != null) {
                    val idx = ((ev.rawX - popupLeft - dp(4)) / dp(40)).toInt().coerceIn(0, items.size - 1)
                    if (idx != chosen) {
                        chosen = idx
                        items.forEachIndexed { i, t ->
                            t.background = if (i == idx) GradientDrawable().apply { setColor(col(R.color.accent)); cornerRadius = dp(6).toFloat() } else null
                            t.setTextColor(col(if (i == idx) R.color.on_accent else R.color.key_text))
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    ui.removeCallbacks(longRunnable)
                    if (longFired) {
                        val pick = if (chosen >= 0) items[chosen].text.toString() else cased(base)
                        dismiss()
                        typeText(pick)
                        if (shift == 1) setShift(0)
                    } else {
                        haptic(v)
                        typeText(cased(base))
                        if (shift == 1) setShift(0)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    ui.removeCallbacks(longRunnable)
                    dismiss()
                }
            }
            true
        }
    }

    private fun buildKeys() {
        keys.removeAllViews()
        letters.clear()
        shiftFrame = null
        shiftIcon = null
        val ink = col(R.color.key_text)
        val src = if (symbols) rowsSymbols else rowsLetters

        // rangées 1 et 2
        for (i in 0..1) {
            val r = row()
            src[i].forEach { ch -> r.addView(if (symbols) charKey(ch.toString()) else letterKey(ch.toString())) }
            keys.addView(r)
        }

        // rangée 3 : Maj + lettres + effacer
        val r3 = row()
        val side = if (symbols) 1.5f else 2f
        if (symbols) r3.addView(spacer(side)) else {
            val sf = frame(side, special = true)
            shiftIcon = iconIn(sf, R.drawable.ic_shift, ink)
            shiftFrame = sf
            sf.setOnClickListener {
                haptic(it)
                val now = System.currentTimeMillis()
                if (now - lastShiftTap < 350) setShift(2) else setShift(if (shift == 0) 1 else 0)
                lastShiftTap = now
            }
            r3.addView(sf)
        }
        src[2].forEach { ch -> r3.addView(if (symbols) charKey(ch.toString()) else letterKey(ch.toString())) }
        val del = frame(side, special = true)
        iconIn(del, R.drawable.ic_backspace, ink)
        attachRepeat(del)
        r3.addView(del)
        keys.addView(r3)

        // rangée 4 : ?123 / ABC, virgule, espace, point, entrée
        val mode = frame(1.5f, special = true)
        textIn(mode, if (symbols) "ABC" else "?123", 15f)
        tapKey(mode) { symbols = !symbols; buildKeys() }
        val space = frame(5f)
        textIn(space, "", 13f, col(R.color.mute))
        tapKey(space) { typeText(" ") }
        val enter = frame(1.5f, special = true, accent = true)
        iconIn(enter, R.drawable.ic_enter, col(R.color.on_accent))
        tapKey(enter) { pressEnter() }
        keys.addView(row(mode, charKey(","), space, charKey("."), enter))
        setShift(shift)
    }

    private fun setShift(v: Int) {
        shift = v
        letters.forEach { (t, base) -> t.text = cased(base) }
        shiftIcon?.setColorFilter(col(if (shift == 2) R.color.on_accent else if (shift == 1) R.color.accent else R.color.key_text))
        shiftFrame?.background = keyBackground(special = true, accent = shift == 2)
    }

    private fun autoShift() {
        if (shift == 2 || symbols) return
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo ?: return
        val caps = if (info.inputType != 0) ic.getCursorCapsMode(info.inputType) else 0
        val want = if (caps != 0) 1 else 0
        if (want != shift) setShift(want)
    }

    private fun backspace() {
        val ic = currentInputConnection ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingTextInCodePoints(1, 0)
    }

    /** L'effacer se répète tant qu'on appuie. */
    private fun attachRepeat(f: FrameLayout) {
        val again = object : Runnable {
            override fun run() { backspace(); ui.postDelayed(this, 55) }
        }
        f.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; haptic(v); backspace(); ui.postDelayed(again, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; ui.removeCallbacks(again) }
            }
            true
        }
    }

    private fun pressEnter() {
        val ic = currentInputConnection ?: return
        val opts = currentInputEditorInfo?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        val noAction = opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (!noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }
}
