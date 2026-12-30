package com.md.clouddrive

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Amaze/Blik-inspired File Checksum Verifier (v35.5):
 * Computes MD5 & SHA-256 asynchronously with 1-tap Copy & Hash Comparison.
 */
object ChecksumHelper {

    fun digestFile(file: File, algo: String): String {
        val md = MessageDigest.getInstance(algo)
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun showChecksumSheet(activity: Activity, file: File) {
        if (!file.exists() || !file.isFile) return
        val dp = activity.resources.displayMetrics.density
        val light = ThemeHelper.isLight(activity)
        val bg = if (light) ThemeHelper.SURFACE_LIGHT else Color.parseColor("#0E1723")
        val primary = if (light) ThemeHelper.TEXT_PRIMARY_LIGHT else Color.WHITE
        val secondary = if (light) ThemeHelper.TEXT_SECONDARY_LIGHT else Color.parseColor("#94A3B8")
        val accent = ThemeHelper.accentColor(activity)

        val dlg = BottomSheetDialog(activity, R.style.Theme_TeleCloud_BottomSheet)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadii = floatArrayOf(24 * dp, 24 * dp, 24 * dp, 24 * dp, 0f, 0f, 0f, 0f)
            }
        }
        root.addView(View(activity).apply {
            background = GradientDrawable().apply {
                setColor(if (light) Color.parseColor("#CBD5E1") else Color.parseColor("#33FFFFFF"))
                cornerRadius = 99f
            }
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = (14 * dp).toInt()
            }
        })
        root.addView(TextView(activity).apply {
            text = "🔐  File Checksum"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(primary)
        })
        root.addView(TextView(activity).apply {
            text = "${file.name}  •  ${Media.formatBytes(file.length())}"
            textSize = 12f
            setTextColor(secondary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (3 * dp).toInt(); bottomMargin = (14 * dp).toInt() }
        })

        val prog = ProgressBar(activity).apply {
            layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = (10 * dp).toInt()
            }
        }
        root.addView(prog)

        val md5Tv = TextView(activity).apply {
            text = "MD5: calculating…"
            textSize = 12f
            setTextColor(primary)
            typeface = Typeface.MONOSPACE
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
        }
        val shaTv = TextView(activity).apply {
            text = "SHA-256: calculating…"
            textSize = 12f
            setTextColor(primary)
            typeface = Typeface.MONOSPACE
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        }
        root.addView(md5Tv)
        root.addView(shaTv)

        var md5Val = ""
        var shaVal = ""

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        fun mkBtn(label: String, onClick: () -> Unit): TextView = TextView(activity).apply {
            text = label
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(accent)
            setPadding((12 * dp).toInt(), (9 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
            setOnClickListener { onClick() }
        }
        btnRow.addView(mkBtn("📋 Copy MD5") {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MD5", md5Val))
            PremiumToast.make(activity, "MD5 copied", Toast.LENGTH_SHORT).show()
        })
        btnRow.addView(mkBtn("📋 Copy SHA-256") {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SHA-256", shaVal))
            PremiumToast.make(activity, "SHA-256 copied", Toast.LENGTH_SHORT).show()
        })
        btnRow.addView(mkBtn("✓ Compare") {
            PremiumSheet.showInput(activity, "Compare Hash", "Paste expected MD5 or SHA-256", "Hash string", "", "Verify") { expected ->
                val clean = expected.trim().lowercase()
                val ok = clean.isNotEmpty() && (clean == md5Val || clean == shaVal)
                PremiumToast.make(
                    activity,
                    if (ok) "✅ Checksum MATCH — File is intact!" else "❌ Mismatch — Hash does not match",
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        root.addView(btnRow)

        dlg.setContentView(root)
        dlg.show()

        Thread {
            val m = try { digestFile(file, "MD5") } catch (_: Exception) { "Error" }
            val s = try { digestFile(file, "SHA-256") } catch (_: Exception) { "Error" }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                md5Val = m
                shaVal = s
                prog.visibility = View.GONE
                md5Tv.text = "MD5:\n$m"
                shaTv.text = "SHA-256:\n$s"
                btnRow.visibility = View.VISIBLE
            }
        }.start()
    }
}
