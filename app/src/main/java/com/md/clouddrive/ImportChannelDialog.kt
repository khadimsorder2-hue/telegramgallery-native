package com.md.clouddrive

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Native Material 3 dialog to fetch already-joined Telegram Channels & Groups
 * with live circular channel/group profile photos, search/filter, rename, and add to Homepage.
 */
object ImportChannelDialog {

    private val avatarColors = intArrayOf(
        0xFF2AABEE.toInt(), 0xFF00D4A8.toInt(), 0xFF8B5CF6.toInt(),
        0xFFF59E0B.toInt(), 0xFFEC4899.toInt(), 0xFF10B981.toInt()
    )

    fun show(activity: Activity, onImported: () -> Unit) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(14), px(16), px(10))
        }

        // Search input
        val searchBox = EditText(activity).apply {
            hint = activity.getString(R.string.import_search_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(0x77FFFFFF)
            textSize = 14f
            setSingleLine()
            background = ContextCompat.getDrawable(activity, R.drawable.bg_input_premium)
            setPadding(px(14), px(10), px(14), px(10))
        }
        root.addView(searchBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = px(10) })

        val statusView = TextView(activity).apply {
            text = activity.getString(R.string.import_loading)
            setTextColor(0xAAFFFFFF.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, px(20), 0, px(20))
        }
        root.addView(statusView)

        val recycler = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            visibility = View.GONE
        }
        root.addView(recycler, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, px(360)
        ))

        val (dialog, body, _) = PremiumSheet.create(
            activity,
            activity.getString(R.string.import_channel_title),
            "Add any Telegram channel or group as a Drive folder",
            "📢"
        )
        body.addView(root)

        val allChats = mutableListOf<Td.JoinedChat>()
        val shownChats = mutableListOf<Td.JoinedChat>()
        val existingIds = Prefs.folders(activity).map { it.chatId }.toHashSet()
        val downloadedPhotos = ConcurrentHashMap<Int, String>()
        val requestedPhotoIds = ConcurrentHashMap.newKeySet<Int>()

        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_surface_card)
                    setPadding(px(12), px(10), px(12), px(10))
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = px(8) }
                }

                // Circular Avatar Container (Fallback Initial + Live Photo ImageView)
                val avatarBox = FrameLayout(activity)
                val fallbackTv = TextView(activity).apply {
                    gravity = Gravity.CENTER
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_cat_icon)
                }
                val avatarIv = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    visibility = View.GONE
                }
                avatarBox.addView(fallbackTv, FrameLayout.LayoutParams(px(42), px(42)))
                avatarBox.addView(avatarIv, FrameLayout.LayoutParams(px(42), px(42)))
                row.addView(avatarBox, LinearLayout.LayoutParams(px(42), px(42)))

                val col = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(12), 0, px(6), 0)
                }
                val titleTv = TextView(activity).apply {
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                }
                val subTv = TextView(activity).apply {
                    setTextColor(0x99FFFFFF.toInt())
                    textSize = 11.5f
                    maxLines = 1
                }
                col.addView(titleTv)
                col.addView(subTv)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val tagTv = TextView(activity).apply {
                    textSize = 10.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(px(8), px(4), px(8), px(4))
                    background = ContextCompat.getDrawable(activity, R.drawable.bg_chip)
                }
                row.addView(tagTv)

                row.tag = arrayOf<View>(fallbackTv, avatarIv, titleTv, subTv, tagTv)
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun getItemCount() = shownChats.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val chat = shownChats[position]
                @Suppress("UNCHECKED_CAST")
                val views = holder.itemView.tag as Array<View>
                val fallbackTv = views[0] as TextView
                val avatarIv = views[1] as ImageView
                val titleTv = views[2] as TextView
                val subTv = views[3] as TextView
                val tagTv = views[4] as TextView

                val color = avatarColors[abs(chat.chatId.hashCode()) % avatarColors.size]
                fallbackTv.backgroundTintList = ColorStateList.valueOf(color)
                fallbackTv.text = chat.title.firstOrNull()?.uppercaseChar()?.toString() ?: if (chat.isChannel) "C" else "G"

                val localPath = downloadedPhotos[chat.photoFileId] ?: chat.photoLocalPath
                if (localPath.isNotEmpty() && File(localPath).exists()) {
                    avatarIv.visibility = View.VISIBLE
                    Glide.with(activity).load(File(localPath)).circleCrop().into(avatarIv)
                } else {
                    val miniBmp = Td.minithumbnail(chat.miniThumbBytes, 96)
                    if (miniBmp != null) {
                        avatarIv.visibility = View.VISIBLE
                        Glide.with(activity).load(miniBmp).circleCrop().into(avatarIv)
                    } else {
                        avatarIv.visibility = View.GONE
                    }
                    if (chat.photoFileId != 0 && requestedPhotoIds.add(chat.photoFileId)) {
                        Td.send(TdApi.DownloadFile(chat.photoFileId, 16, 0, 0, false), null)
                    }
                }

                titleTv.text = chat.title
                val typeStr = if (chat.isChannel) "Channel" else "Group"
                subTv.text = if (chat.isProtected) {
                    "$typeStr  •  ${activity.getString(R.string.restricted_badge)}"
                } else {
                    typeStr
                }

                val isAdded = existingIds.contains(chat.chatId)
                if (isAdded) {
                    tagTv.text = activity.getString(R.string.already_added)
                    tagTv.setTextColor(0xFF00D4A8.toInt())
                } else if (chat.isProtected) {
                    tagTv.text = "🔒 +Add"
                    tagTv.setTextColor(0xFFFFC107.toInt())
                } else {
                    tagTv.text = "+ Add"
                    tagTv.setTextColor(0xFF2AABEE.toInt())
                }

                holder.itemView.setOnClickListener {
                    promptRenameAndAdd(activity, chat) {
                        dialog.dismiss()
                        onImported()
                    }
                }
            }
        }
        recycler.adapter = adapter

        // Live photo download listener for channel/group avatars
        val photoListener: (TdApi.File) -> Unit = { f ->
            val loc = f.local
            if (loc != null && loc.isDownloadingCompleted && !loc.path.isNullOrEmpty() && requestedPhotoIds.contains(f.id)) {
                downloadedPhotos[f.id] = loc.path
                activity.runOnUiThread {
                    if (!activity.isFinishing && dialog.isShowing) {
                        val idx = shownChats.indexOfFirst { it.photoFileId == f.id }
                        if (idx >= 0) adapter.notifyItemChanged(idx)
                    }
                }
            }
        }
        Td.addFileListener(photoListener)
        dialog.setOnDismissListener { Td.removeFileListener(photoListener) }

        fun applyFilter(query: String) {
            val q = query.trim().lowercase()
            shownChats.clear()
            for (c in allChats) {
                if (q.isEmpty() || c.title.lowercase().contains(q)) {
                    shownChats.add(c)
                }
            }
            adapter.notifyDataSetChanged()
            if (shownChats.isEmpty()) {
                statusView.visibility = View.VISIBLE
                statusView.text = activity.getString(R.string.import_empty)
                recycler.visibility = View.GONE
            } else {
                statusView.visibility = View.GONE
                recycler.visibility = View.VISIBLE
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { applyFilter(s?.toString() ?: "") }
        })

        dialog.show()

        // Fetch joined channels & groups off main thread
        Thread {
            val fetched = Td.fetchJoinedChannelsAndGroups()
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                allChats.clear()
                allChats.addAll(fetched)
                applyFilter(searchBox.text?.toString() ?: "")
            }
        }.start()
    }

    private fun promptRenameAndAdd(activity: Activity, chat: Td.JoinedChat, onAdded: () -> Unit) {
        PremiumSheet.showInput(
            activity,
            activity.getString(R.string.import_rename_title),
            "Name this folder on your Home grid",
            "Folder name",
            chat.title,
            activity.getString(R.string.ok)
        ) { customName ->
            val clean = customName.ifEmpty { chat.title }
            Prefs.addFolder(
                activity,
                Prefs.CloudFolder(
                    chatId = chat.chatId,
                    title = clean,
                    emoji = if (chat.isChannel) "📢" else "👥",
                    createdAt = System.currentTimeMillis(),
                    isUserCreated = false
                )
            )
            PremiumToast.make(activity, activity.getString(R.string.channel_imported, clean), Toast.LENGTH_SHORT).show()
            onAdded()
        }
    }
}
