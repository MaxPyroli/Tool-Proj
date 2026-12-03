package fr.panamedev.pochettes

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Écran d'accueil : activer le clavier, le choisir, l'essayer, et les réglages. */
class SettingsActivity : android.app.Activity() {

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ink = getColor(R.color.key_text)
        val mute = getColor(R.color.mute)
        val accent = getColor(R.color.accent)
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }

        fun title(s: String) = TextView(this).apply {
            text = s; textSize = 24f; setTextColor(ink); typeface = Typeface.DEFAULT_BOLD
        }
        fun body(s: String, color: Int = ink) = TextView(this).apply {
            text = s; textSize = 16f; setTextColor(color); setLineSpacing(0f, 1.15f)
        }
        fun heading(s: String) = TextView(this).apply {
            text = s; textSize = 14f; setTextColor(accent); typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(24), 0, dp(6))
        }
        fun button(s: String, onClick: () -> Unit) = Button(this).apply {
            text = s; textSize = 16f; isAllCaps = false
            setTextColor(getColor(R.color.on_accent))
            background = GradientDrawable().apply { setColor(accent); cornerRadius = dp(12).toFloat() }
            setOnClickListener { onClick() }
        }
        val full = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val gap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }

        box.addView(title("Pochettes"), full)
        box.addView(body("Un clavier qui trouve la pochette d'un album ou d'un single d'après son titre, pour l'envoyer en image.", mute), full)

        box.addView(heading("1. ACTIVER LE CLAVIER"), full)
        box.addView(body("Dans les réglages, coche « Pochettes »."), full)
        box.addView(button("Ouvrir les réglages des claviers") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }, gap)

        box.addView(heading("2. LE CHOISIR"), full)
        box.addView(body("Choisis « Pochettes » dans la liste (tu pourras revenir à ton clavier habituel quand tu veux)."), full)
        box.addView(button("Choisir le clavier") {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }, gap)

        box.addView(heading("3. L'ESSAYER"), full)
        box.addView(body("Tape un titre (par exemple « thriller »), puis touche le bouton Pochettes au-dessus des touches. Touche une pochette pour l'envoyer. Si l'application ne reçoit pas les images d'un clavier, l'image est copiée : colle-la."), full)
        box.addView(EditText(this).apply {
            hint = "Écris ici pour essayer"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(ink); setHintTextColor(mute)
        }, gap)

        box.addView(heading("RÉGLAGES"), full)
        box.addView(Switch(this).apply {
            text = "Effacer le texte tapé quand j'envoie une pochette"
            textSize = 16f; setTextColor(ink)
            isChecked = prefs.getBoolean("delete_text", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("delete_text", on).apply() }
        }, full)

        box.addView(heading("CONFIDENTIALITÉ"), full)
        box.addView(body(
            "Un clavier voit ce que tu tapes, alors voici ce que fait celui-ci : " +
                "le texte n'est envoyé nulle part tant que le panneau Pochettes est fermé. " +
                "Quand tu l'ouvres, la ligne que tu viens de taper (80 caractères au plus) est envoyée à Deezer et à Apple pour trouver les pochettes, rien d'autre. " +
                "Il ne cherche jamais dans les champs de mot de passe. " +
                "Rien n'est enregistré, il n'y a ni pub ni pistage, et les images gardées sont effacées au bout d'un jour.", mute), full)
        box.addView(body("Pensé par Paname Dev et codé par Claude · contact@panamedev.fr", mute).apply {
            textSize = 13f; setPadding(0, dp(20), 0, 0)
        }, full)

        val scroll = ScrollView(this).apply { addView(box) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        setContentView(scroll)
    }
}
