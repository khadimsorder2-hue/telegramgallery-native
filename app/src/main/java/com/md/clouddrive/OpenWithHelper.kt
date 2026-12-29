package com.md.clouddrive

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Premium "Open With" sheet: lists every device app that can open the given
 * file format (ACTION_VIEW + queryIntentActivities), each with its real
 * launcher icon, and launches the picked app with a granted FileProvider URI.
 * Falls back to the system chooser when nothing resolves.
 */
object OpenWithHelper {

    fun show(activity: Activity, file: File, mime: String, title: String? = null) {
        if (!file.exists()) {
            PremiumToast.make(activity, "File not found on device", Toast.LENGTH_SHORT).show()
            return
        }
        val uri: Uri = try {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        } catch (_: Exception) {
            PremiumToast.make(activity, "Cannot share this file safely", Toast.LENGTH_SHORT).show()
            return
        }
        val m = (mime.ifBlank { "*/*" }).lowercase()
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, m)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val pm = activity.packageManager
        val resolvers = try {
            pm.queryIntentActivities(base, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (_: Exception) {
            emptyList<ResolveInfo>()
        }

        val seen = HashSet<String>()
        val apps = resolvers.filter { ri ->
            ri.activityInfo != null && seen.add("${ri.activityInfo.packageName}/${ri.activityInfo.name}")
        }.sortedBy { (it.loadLabel(pm) ?: "").toString().lowercase() }

        val kind = if (m == "*/*") "this file" else "${m.substringBefore('/')} format"
        val (dlg, body, _) = PremiumSheet.create(
            activity,
            title ?: "Open With",
            if (apps.isEmpty()) "No dedicated app found — open via system chooser"
            else "${apps.size} app(s) on this device support $kind",
            "📲"
        )

        apps.take(14).forEachIndexed { idx, ri ->
            body.addView(appRow(activity, pm, ri, idx == 0) {
                dlg.dismiss()
                launch(activity, base, ri)
            })
        }

        PremiumSheet.addOptionCard(
            activity, body,
            PremiumSheet.OptionItem(
                "More apps… (System Chooser)",
                "Android's own picker with every capable app", "🗂️"
            )
        ) {
            dlg.dismiss()
            try {
                activity.startActivity(Intent.createChooser(base, "Open with"))
            } catch (_: Exception) {
                PremiumToast.make(activity, "No app found to open this file", Toast.LENGTH_SHORT).show()
            }
        }
        dlg.show()
    }

    private fun launch(activity: Activity, base: Intent, ri: ResolveInfo) {
        try {
            val target = Intent(base).apply {
                setClassName(ri.activityInfo.packageName, ri.activityInfo.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(target)
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent.createChooser(base, "Open with"))
            } catch (_: Exception) {
                PremiumToast.make(activity, "No app found to open this file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun appRow(
        activity: Activity, pm: PackageManager, ri: ResolveInfo,
        recommended: Boolean, onClick: () -> Unit
    ): LinearLayout {
        val dp = { v: Int -> PremiumSheet.dp(activity, v) }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_row)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }

        val iconWrap = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x1FFFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        val icon = ImageView(activity).apply {
            val d = try { ri.loadIcon(pm) } catch (_: Exception) { null }
            if (d != null) setImageDrawable(d) else setImageResource(android.R.drawable.ic_menu_manage)
            imageTintList = null
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        iconWrap.addView(icon)
        row.addView(iconWrap)

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        col.addView(TextView(activity).apply {
            text = try {
                (ri.loadLabel(pm) ?: ri.activityInfo.packageName).toString()
            } catch (_: Exception) {
                ri.activityInfo.packageName
            }
            textSize = 14.5f
            setTextColor(0xFFF1F5F9.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(TextView(activity).apply {
            text = if (recommended) "Recommended  •  ${ri.activityInfo.packageName}"
            else ri.activityInfo.packageName
            textSize = 11.5f
            setTextColor(0xFF64748B.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col)

        row.addView(TextView(activity).apply {
            text = "›"
            textSize = 18f
            setTextColor(0xFF64748B.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        return row
    }
}
