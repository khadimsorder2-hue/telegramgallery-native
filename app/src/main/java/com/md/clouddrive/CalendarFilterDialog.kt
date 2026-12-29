package com.md.clouddrive

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Premium Uploaded-Dates-Only Calendar BottomSheet (v26.6):
 * Displays ONLY months and dates that actually contain uploaded files,
 * with month quick-filter chips, exact file counts, and instant tap-to-filter.
 */
object CalendarFilterDialog {

    fun show(
        ctx: Context,
        dayCounts: Map<String, Int>,        // "yyyy-MM-dd" -> file count
        selectedDayKey: String?,
        onSelectDay: (String?) -> Unit
    ) {
        val dialog = BottomSheetDialog(ctx)
        val dp = ctx.resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        // Keep strictly dates with at least 1 uploaded file, sorted newest first
        val activeDays = dayCounts.entries
            .filter { it.value > 0 }
            .sortedByDescending { it.key }

        val totalFiles = activeDays.sumOf { it.value }

        val parseFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val monthKeyFmt = SimpleDateFormat("yyyy-MM", Locale.US)
        val monthLabelFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
        val monthHeaderFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        val dayNumFmt = SimpleDateFormat("dd", Locale.getDefault())
        val dayShortFmt = SimpleDateFormat("EEE", Locale.getDefault())
        val monthShortFmt = SimpleDateFormat("MMM", Locale.getDefault())

        // Group active dates by "yyyy-MM" preserving newest-first order
        val byMonth = LinkedHashMap<String, MutableList<Pair<String, Int>>>()
        for ((key, cnt) in activeDays) {
            val mKey = if (key.length >= 7) key.substring(0, 7) else key
            byMonth.getOrPut(mKey) { mutableListOf() }.add(key to cnt)
        }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_bottom_sheet)
            setPadding(18.dp(), 14.dp(), 18.dp(), 22.dp())
        }

        // Handle bar
        val handle = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(42.dp(), 4.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 14.dp()
            }
            background = GradientDrawable().apply {
                cornerRadius = 4.dp().toFloat()
                setColor(0x44FFFFFF)
            }
        }
        root.addView(handle)

        // Header Row: Title + Active Summary Pill
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(ctx).apply {
            text = "Uploaded Dates"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(ctx).apply {
            text = if (activeDays.isNotEmpty()) {
                "$totalFiles files across ${activeDays.size} upload date${if (activeDays.size == 1) "" else "s"}"
            } else {
                ctx.getString(R.string.calendar_no_files)
            }
            textSize = 12f
            setTextColor(Color.parseColor("#8FA3B5"))
        })
        headerRow.addView(titleCol)

        if (activeDays.isNotEmpty()) {
            val pill = TextView(ctx).apply {
                text = "${activeDays.size} days"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#00D4A8"))
                setBackgroundResource(R.drawable.bg_pill_button_tonal)
                setPadding(11.dp(), 5.dp(), 11.dp(), 5.dp())
            }
            headerRow.addView(pill)
        }
        root.addView(headerRow)

        var activeMonthFilter: String? = null // null = All uploaded months

        // Month Filter Chips (only months that have uploaded files)
        val chipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12.dp(), 0, 10.dp())
        }
        val chipScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(chipRow)
        }
        if (byMonth.size > 1) {
            root.addView(chipScroll)
        }

        // Scrollable Dates List
        val datesContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 360.dp()
            ).apply { topMargin = if (byMonth.size > 1) 2.dp() else 12.dp() }
            addView(datesContainer)
        }
        root.addView(scroll)

        fun renderDates() {
            datesContainer.removeAllViews()
            if (activeDays.isEmpty()) {
                datesContainer.addView(TextView(ctx).apply {
                    text = "No uploaded files on any date yet"
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#8FA3B5"))
                    gravity = Gravity.CENTER
                    setPadding(0, 48.dp(), 0, 48.dp())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                })
                return
            }

            val monthsToShow = if (activeMonthFilter == null) {
                byMonth.entries.toList()
            } else {
                byMonth.entries.filter { it.key == activeMonthFilter }
            }

            for ((mKey, days) in monthsToShow) {
                // Month section header
                val mHeaderText = try {
                    val d = parseFmt.parse("$mKey-01")
                    if (d != null) monthHeaderFmt.format(d) else mKey
                } catch (_: Exception) { mKey }
                val mTotal = days.sumOf { it.second }

                val mHeaderRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 6.dp(); bottomMargin = 8.dp() }
                }
                mHeaderRow.addView(TextView(ctx).apply {
                    text = mHeaderText
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor("#E6FFFFFF"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                mHeaderRow.addView(TextView(ctx).apply {
                    text = "$mTotal files • ${days.size}d"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#8FA3B5"))
                })
                datesContainer.addView(mHeaderRow)

                // 3-column grid of ONLY dates that have uploaded files
                val cols = 3
                var idx = 0
                while (idx < days.size) {
                    val gridRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = 8.dp() }
                    }
                    for (c in 0 until cols) {
                        if (idx < days.size) {
                            val (key, cnt) = days[idx++]
                            val isSelected = key == selectedDayKey
                            val parsed = try { parseFmt.parse(key) } catch (_: Exception) { null }
                            val dayNum = parsed?.let { dayNumFmt.format(it) } ?: key.takeLast(2)
                            val dayDow = parsed?.let { dayShortFmt.format(it) } ?: ""
                            val monShort = parsed?.let { monthShortFmt.format(it) } ?: ""

                            val card = LinearLayout(ctx).apply {
                                orientation = LinearLayout.VERTICAL
                                gravity = Gravity.CENTER
                                setBackgroundResource(
                                    if (isSelected) R.drawable.bg_calendar_day_selected
                                    else R.drawable.bg_calendar_day_active
                                )
                                setPadding(8.dp(), 10.dp(), 8.dp(), 10.dp())
                                layoutParams = LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                                ).apply {
                                    if (c < cols - 1) marginEnd = 8.dp()
                                }
                            }

                            card.addView(TextView(ctx).apply {
                                text = "$dayNum $monShort"
                                textSize = 14f
                                setTypeface(null, Typeface.BOLD)
                                setTextColor(if (isSelected) Color.parseColor("#0E1621") else Color.WHITE)
                                gravity = Gravity.CENTER
                            })

                            if (dayDow.isNotEmpty()) {
                                card.addView(TextView(ctx).apply {
                                    text = dayDow
                                    textSize = 10.5f
                                    setTextColor(if (isSelected) Color.parseColor("#334155") else Color.parseColor("#94A3B8"))
                                    gravity = Gravity.CENTER
                                })
                            }

                            card.addView(TextView(ctx).apply {
                                text = "$cnt ${if (cnt == 1) "file" else "files"}"
                                textSize = 11f
                                setTypeface(null, Typeface.BOLD)
                                setTextColor(if (isSelected) Color.parseColor("#0E1621") else Color.parseColor("#00D4A8"))
                                gravity = Gravity.CENTER
                                setPadding(0, 3.dp(), 0, 0)
                            })

                            card.setOnClickListener {
                                onSelectDay(key)
                                dialog.dismiss()
                            }
                            UiPolish.attachSpringPress(card, 0.95f)
                            gridRow.addView(card)
                        } else {
                            // Empty spacer to keep 3-column alignment
                            gridRow.addView(View(ctx).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    0, 1, 1f
                                ).apply {
                                    if (c < cols - 1) marginEnd = 8.dp()
                                }
                            })
                        }
                    }
                    datesContainer.addView(gridRow)
                }
            }
        }

        fun renderChips() {
            chipRow.removeAllViews()
            val chipItems = mutableListOf<Pair<String?, String>>(null to "All (${byMonth.size})")
            for (mKey in byMonth.keys) {
                val label = try {
                    val d = monthKeyFmt.parse(mKey)
                    if (d != null) monthLabelFmt.format(d) else mKey
                } catch (_: Exception) { mKey }
                chipItems.add(mKey to label)
            }
            for ((mKey, label) in chipItems) {
                val active = activeMonthFilter == mKey
                val chip = TextView(ctx).apply {
                    text = label
                    textSize = 12f
                    setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (active) Color.WHITE else Color.parseColor("#B3FFFFFF"))
                    setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
                    setPadding(13.dp(), 7.dp(), 13.dp(), 7.dp())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 8.dp() }
                    setOnClickListener {
                        activeMonthFilter = mKey
                        renderChips()
                        renderDates()
                    }
                }
                UiPolish.attachSpringPress(chip, 0.95f)
                chipRow.addView(chip)
            }
        }

        // Clear filter button
        val resetBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.calendar_all_dates)
            gravity = Gravity.CENTER
            setTextColor(0xFF2AABEE.toInt())
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 44.dp()
            ).apply { topMargin = 12.dp() }
            setOnClickListener {
                onSelectDay(null)
                dialog.dismiss()
            }
        }
        UiPolish.attachSpringPress(resetBtn, 0.97f)
        root.addView(resetBtn)

        if (byMonth.size > 1) renderChips()
        renderDates()
        dialog.setContentView(root)
        dialog.setOnShowListener {
            if (ThemeHelper.isLight(ctx)) {
                dialog.window?.navigationBarColor = ThemeHelper.SURFACE_LIGHT
                ThemeHelper.applyLightToDialog(ctx, root)
            }
        }
        dialog.show()
    }
}
