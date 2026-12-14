package it.drive.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private var selected = 0
    private val tabs = listOf("Home", "Speciali", "Condivisi", "File")
    private val symbols = listOf("⌂", "☆", "♧", "▱")
    private val purple = Color.rgb(135,84,220)
    private val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val ink get() = if (dark) Color.WHITE else Color.rgb(28,27,32)
    private val surface get() = if (dark) Color.rgb(35,35,40) else Color.WHITE
    private val bg get() = if (dark) Color.rgb(18,18,20) else Color.rgb(243,243,247)
    private fun dp(n:Int) = (n * resources.displayMetrics.density).toInt()
    private fun label(s:String, size:Float = 16f) = TextView(this).apply { text=s; textSize=size; setTextColor(ink); gravity=Gravity.CENTER_VERTICAL }
    private fun rounded(color:Int, radius:Int) = GradientDrawable().apply { setColor(color); cornerRadius=dp(radius).toFloat() }
    private fun column() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun action(s:String, callback:()->Unit) = label(s,16f).apply { gravity=Gravity.CENTER; setPadding(dp(16),dp(12),dp(16),dp(12)); setOnClickListener { callback() }; isFocusable=true }
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); selected=savedInstanceState?.getInt("tab") ?: 0; render() }
    override fun onSaveInstanceState(outState:Bundle) { outState.putInt("tab",selected); super.onSaveInstanceState(outState) }
    private fun unavailable() { AlertDialog.Builder(this).setTitle("Google Drive").setMessage("Connessione non ancora configurata. Questa versione è un prototipo grafico.").setPositiveButton("OK",null).show() }
    private fun render() {
        window.statusBarColor=bg; window.navigationBarColor=surface
        window.decorView.systemUiVisibility=if(dark) 0 else android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=column().apply { setBackgroundColor(bg) }
        val toolbar=LinearLayout(this).apply { gravity=Gravity.END; addView(action("Cerca") { unavailable() }); addView(action("Account") { unavailable() }) }
        root.addView(toolbar)
        val scroll=ScrollView(this); val body=column().apply { setPadding(dp(20),dp(12),dp(20),dp(24)) }; scroll.addView(body)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        body.addView(label(if(selected==0) "Drive" else tabs[selected],36f).apply { typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL); gravity=Gravity.BOTTOM; setPadding(0,dp(40),0,dp(28)) })
        body.addView(label(listOf("Suggeriti","File speciali","Condivisi con me","Il mio Drive")[selected],19f).apply { setPadding(0,0,0,dp(12)) })
        val panel=column().apply { background=rounded(surface,26); setPadding(dp(20),dp(24),dp(20),dp(24)) }
        panel.addView(label("Nessun account collegato",19f)); panel.addView(label("Collega Google Drive per visualizzare i tuoi file.",15f).apply { setPadding(0,dp(12),0,dp(12)) })
        panel.addView(action("Collega account Google") { unavailable() }.apply { setTextColor(purple) }); body.addView(panel)
        val bottomActions=LinearLayout(this).apply { gravity=Gravity.END; setPadding(dp(16),dp(8),dp(20),dp(12)); addView(action("＋ Nuovo") { unavailable() }.apply { background=rounded(purple,24); setTextColor(Color.WHITE) }) }; root.addView(bottomActions)
        val nav=LinearLayout(this).apply { setBackgroundColor(surface); gravity=Gravity.CENTER }
        tabs.forEachIndexed { index, name -> val item=column().apply { gravity=Gravity.CENTER; setPadding(0,dp(8),0,dp(10)); isFocusable=true; contentDescription=name; setOnClickListener { selected=index; render() } }; item.addView(label(symbols[index],25f).apply { gravity=Gravity.CENTER; if(index==selected) setTextColor(purple) }); item.addView(label(name,12f).apply { gravity=Gravity.CENTER; if(index==selected) setTextColor(purple) }); nav.addView(item,LinearLayout.LayoutParams(0,-2,1f)) }
        root.addView(nav); setContentView(root)
    }
}
