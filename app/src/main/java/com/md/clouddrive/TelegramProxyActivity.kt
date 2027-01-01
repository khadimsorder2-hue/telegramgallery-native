package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.drinkless.tdlib.TdApi

/**
 * Built-in Telegram MTProto / SOCKS5 Proxy Manager (v35.7) using native TDLib APIs.
 */
class TelegramProxyActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, TelegramProxyActivity::class.java))
        }
    }

    private lateinit var listWrap: LinearLayout
    private lateinit var statusTv: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        val dp = resources.displayMetrics.density
        val isLight = ThemeHelper.isLight(this)
        val bg = if (isLight) ThemeHelper.BG_LIGHT else Color.parseColor("#080E16")
        val txtPrimary = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
        }
        top.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt())
        })
        top.addView(TextView(this).apply {
            text = "Telegram Proxy (MTProto / SOCKS5)"
            setTextColor(txtPrimary)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(top)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }
        btnRow.addView(Button(this).apply {
            text = "＋ Add Proxy"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
            setOnClickListener { promptAddProxy() }
        })
        btnRow.addView(Button(this).apply {
            text = "Disable All"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                Td.send(TdApi.DisableProxy()) {
                    PremiumToast.make(this@TelegramProxyActivity, "Direct connection enabled", Toast.LENGTH_SHORT).show()
                    loadProxies()
                }
            }
        })
        root.addView(btnRow)

        statusTv = TextView(this).apply {
            text = "Loading proxies…"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12.5f
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), (8 * dp).toInt())
        }
        root.addView(statusTv)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), (24 * dp).toInt())
        }
        scroll.addView(listWrap)
        root.addView(scroll)

        setContentView(root)
        ThemeHelper.applyActivitySkin(this)
        loadProxies()
    }

    private fun loadProxies() {
        Td.send(TdApi.GetProxies()) { obj ->
            if (isFinishing || isDestroyed) return@send
            listWrap.removeAllViews()
            val proxies = (obj as? TdApi.AddedProxies)?.proxies ?: emptyArray()
            statusTv.text = if (proxies.isEmpty()) "No proxies configured (Direct connection active)"
            else "${proxies.size} saved proxy server(s)"

            val dp = resources.displayMetrics.density
            val isLight = ThemeHelper.isLight(this)
            val cardBg = if (isLight) ThemeHelper.SURFACE_TONAL_LIGHT else Color.parseColor("#111C2A")
            val txtPrimary = if (isLight) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
            val txtSec = if (isLight) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")

            for (p in proxies) {
                val typeLabel = when (p.proxy.type) {
                    is TdApi.ProxyTypeMtproto -> "MTProto"
                    is TdApi.ProxyTypeSocks5 -> "SOCKS5"
                    else -> "HTTP"
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundColor(cardBg)
                    setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * dp).toInt() }
                    setOnClickListener {
                        Td.send(TdApi.EnableProxy(p.id)) {
                            PremiumToast.make(this@TelegramProxyActivity, "Enabled ${p.proxy.server}:${p.proxy.port}", Toast.LENGTH_SHORT).show()
                            loadProxies()
                        }
                    }
                    setOnLongClickListener {
                        Td.send(TdApi.RemoveProxy(p.id)) { loadProxies() }
                        true
                    }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = "${if (p.isEnabled) "🟢" else "⚪"} ${p.proxy.server}:${p.proxy.port}"
                    setTextColor(txtPrimary)
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                })
                col.addView(TextView(this).apply {
                    text = "$typeLabel • Tap to enable · Long-press to remove"
                    setTextColor(txtSec)
                    textSize = 11.5f
                })
                row.addView(col)
                listWrap.addView(row)
            }
        }
    }

    private fun promptAddProxy() {
        PremiumSheet.showOptions(
            this, "Proxy Type", "Choose protocol", "🌐",
            listOf(
                PremiumSheet.OptionItem("MTProto Proxy", "host:port:secret", "🛡️"),
                PremiumSheet.OptionItem("SOCKS5 Proxy", "host:port or host:port:user:pass", "🔌")
            )
        ) { idx ->
            val hint = if (idx == 0) "server.com:443:dd00001111..." else "1.2.3.4:1080"
            PremiumSheet.showInput(
                this, if (idx == 0) "Add MTProto Proxy" else "Add SOCKS5 Proxy",
                "Format: $hint", hint, "", "Save & Enable"
            ) { raw ->
                val parts = raw.trim().split(":")
                val host = parts.getOrNull(0).orEmpty()
                val port = parts.getOrNull(1)?.toIntOrNull() ?: 443
                if (host.isEmpty()) return@showInput
                val pType: TdApi.ProxyType = if (idx == 0) {
                    TdApi.ProxyTypeMtproto().apply { secret = parts.getOrNull(2).orEmpty() }
                } else {
                    TdApi.ProxyTypeSocks5().apply {
                        username = parts.getOrNull(2).orEmpty()
                        password = parts.getOrNull(3).orEmpty()
                    }
                }
                Td.send(TdApi.AddProxy().apply {
                    proxy = TdApi.Proxy().apply {
                        server = host
                        this.port = port
                        type = pType
                    }
                    enable = true
                }) { res ->
                    if (res is TdApi.Error) {
                        PremiumToast.make(this, res.message ?: "Invalid proxy", Toast.LENGTH_SHORT).show()
                    } else {
                        PremiumToast.make(this, "Proxy added & enabled", Toast.LENGTH_SHORT).show()
                        loadProxies()
                    }
                }
            }
        }
    }
}
