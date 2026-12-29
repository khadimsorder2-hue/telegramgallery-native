package com.md.clouddrive

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Material 3 Obsidian-Slate Bottom Sheet Builder (v16.0):
 * Replaces every stock AlertDialog with cohesive, tactile dark rounded bottom sheets.
 */
object PremiumSheet {

    data class OptionItem(
        val title: String,
        val subtitle: String? = null,
        val icon: String = "•",
        val isDanger: Boolean = false,
        val badge: String? = null
    )

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun create(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        iconEmoji: String? = null
    ): Triple<BottomSheetDialog, LinearLayout, LinearLayout> {
        val dlg = BottomSheetDialog(ctx, R.style.Theme_TeleCloud_BottomSheet)
        val isLight = ThemeHelper.isLight(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (isLight) {
                val d = ctx.resources.displayMetrics.density
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(ThemeHelper.SURFACE_LIGHT)
                    cornerRadii = floatArrayOf(24f * d, 24f * d, 24f * d, 24f * d, 0f, 0f, 0f, 0f)
                }
            } else {
                setBackgroundResource(R.drawable.bg_bottom_sheet)
            }
            setPadding(dp(ctx, 18), dp(ctx, 10), dp(ctx, 18), dp(ctx, 20))
        }

        // Drag handle pill
        val handle = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(0x55FFFFFF)
                cornerRadius = dp(ctx, 3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(ctx, 14)
            }
        }
        root.addView(handle)

        // Header row
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 12) }
        }
        if (!iconEmoji.isNullOrBlank()) {
            val badge = TextView(ctx).apply {
                text = iconEmoji
                textSize = 18f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x332AABEE)
                }
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 42)).apply {
                    marginEnd = dp(ctx, 12)
                }
            }
            header.addView(badge)
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(ctx).apply {
            text = title
            textSize = 17.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(0xFF94A3B8.toInt())
                setPadding(0, dp(ctx, 2), 0, 0)
            })
        }
        header.addView(titleCol)

        val closeBtn = TextView(ctx).apply {
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x22FFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 32), dp(ctx, 32))
            setOnClickListener { dlg.dismiss() }
        }
        header.addView(closeBtn)
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(body)
        root.addView(scroll)

        dlg.setContentView(root)
        dlg.setOnShowListener {
            if (isLight) {
                dlg.window?.navigationBarColor = ThemeHelper.SURFACE_LIGHT
                ThemeHelper.applyLightToDialog(ctx, root)
            }
        }
        dlg.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dlg.behavior.skipCollapsed = true
        return Triple(dlg, body, root)
    }

    fun addOptionCard(
        ctx: Context,
        container: LinearLayout,
        item: OptionItem,
        selected: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(if (selected) R.drawable.bg_sheet_row_selected else R.drawable.bg_sheet_row)
            setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 8) }
            setOnClickListener { onClick() }
        }
        val iconView = TextView(ctx).apply {
            text = item.icon
            textSize = 16f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (item.isDanger) 0x26EF4444 else if (selected) 0x332AABEE else 0x16FFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36)).apply {
                marginEnd = dp(ctx, 12)
            }
        }
        card.addView(iconView)

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(ctx).apply {
            text = item.title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (item.isDanger) 0xFFFCA5A5.toInt() else Color.WHITE)
        })
        if (!item.subtitle.isNullOrBlank()) {
            col.addView(TextView(ctx).apply {
                text = item.subtitle
                textSize = 12f
                setTextColor(0xFF94A3B8.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(ctx, 2), 0, 0)
            })
        }
        card.addView(col)

        if (!item.badge.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = item.badge
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (selected) 0xFF22C55E.toInt() else 0xFF2AABEE.toInt())
                setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 8), dp(ctx, 4))
                background = GradientDrawable().apply {
                    setColor(if (selected) 0x2222C55E else 0x222AABEE)
                    cornerRadius = dp(ctx, 10).toFloat()
                }
            })
        } else if (selected) {
            card.addView(TextView(ctx).apply {
                text = "✓"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(0xFF2AABEE.toInt())
            })
        }
        container.addView(card)
        return card
    }

    fun showOptions(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        iconEmoji: String? = null,
        options: List<OptionItem>,
        onSelect: (Int) -> Unit
    ) {
        val (dlg, body, _) = create(ctx, title, subtitle, iconEmoji)
        options.forEachIndexed { idx, opt ->
            addOptionCard(ctx, body, opt) {
                dlg.dismiss()
                onSelect(idx)
            }
        }
        dlg.show()
    }

    fun showSingleChoice(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        items: List<String>,
        selectedIdx: Int,
        onSelect: (Int) -> Unit
    ) {
        val (dlg, body, _) = create(ctx, title, subtitle, "⚡")
        items.forEachIndexed { idx, label ->
            val sel = idx == selectedIdx
            addOptionCard(
                ctx, body,
                OptionItem(label, null, if (sel) "●" else "○"),
                selected = sel
            ) {
                dlg.dismiss()
                onSelect(idx)
            }
        }
        dlg.show()
    }

    fun showMultiChoice(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        items: List<String>,
        checked: BooleanArray,
        positiveText: String,
        onConfirm: (BooleanArray) -> Unit
    ) {
        val (dlg, body, root) = create(ctx, title, subtitle, "🧹")
        val state = checked.copyOf()
        items.forEachIndexed { idx, label ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (state[idx]) R.drawable.bg_sheet_row_selected else R.drawable.bg_sheet_row)
                setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(ctx, 8) }
            }
            val cb = CheckBox(ctx).apply {
                isChecked = state[idx]
                buttonTintList = android.content.res.ColorStateList.valueOf(0xFF2AABEE.toInt())
            }
            val tv = TextView(ctx).apply {
                text = label
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(ctx, 8)
                }
            }
            cb.setOnCheckedChangeListener { _, isC ->
                state[idx] = isC
                row.setBackgroundResource(if (isC) R.drawable.bg_sheet_row_selected else R.drawable.bg_sheet_row)
            }
            row.setOnClickListener { cb.isChecked = !cb.isChecked }
            row.addView(cb)
            row.addView(tv)
            body.addView(row)
        }
        root.addView(primaryButton(ctx, positiveText) {
            dlg.dismiss()
            onConfirm(state)
        })
        dlg.show()
    }

    fun showInput(
        ctx: Context,
        title: String,
        subtitle: String? = null,
        hint: String = "",
        initialText: String = "",
        positiveText: String = ctx.getString(R.string.ok),
        onSubmit: (String) -> Unit
    ) {
        val (dlg, body, root) = create(ctx, title, subtitle, "✏️")
        val input = EditText(ctx).apply {
            this.hint = hint
            setText(initialText)
            setSelection(initialText.length)
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF64748B.toInt())
            textSize = 15f
            setBackgroundResource(R.drawable.bg_input_premium)
            setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(ctx, 12) }
        }
        body.addView(input)
        root.addView(primaryButton(ctx, positiveText) {
            val v = input.text.toString().trim()
            if (v.isNotEmpty()) {
                dlg.dismiss()
                onSubmit(v)
            }
        })
        dlg.show()
    }

    fun showConfirm(
        ctx: Context,
        title: String,
        message: String,
        iconEmoji: String = "⚠️",
        positiveText: String = ctx.getString(R.string.ok),
        isDanger: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val (dlg, body, root) = create(ctx, title, null, iconEmoji)
        body.addView(TextView(ctx).apply {
            text = message
            textSize = 14f
            setTextColor(0xFFCBD5E1.toInt())
            setLineSpacing(0f, 1.25f)
            setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 16))
        })
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val cancelBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.cancel)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(0xFFCBD5E1.toInt())
            setBackgroundResource(R.drawable.bg_sheet_row)
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 46), 1f).apply { marginEnd = dp(ctx, 8) }
            setOnClickListener { dlg.dismiss() }
        }
        val okBtn = TextView(ctx).apply {
            text = positiveText
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundResource(if (isDanger) R.drawable.bg_danger_btn else R.drawable.bg_pill_button_primary)
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 46), 1f)
            setOnClickListener {
                dlg.dismiss()
                onConfirm()
            }
        }
        btnRow.addView(cancelBtn)
        btnRow.addView(okBtn)
        root.addView(btnRow)
        dlg.show()
    }

    fun primaryButton(ctx: Context, label: String, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            text = label
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_pill_button_primary)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 48)
            ).apply { topMargin = dp(ctx, 8) }
            setOnClickListener { onClick() }
        }
    }
}
