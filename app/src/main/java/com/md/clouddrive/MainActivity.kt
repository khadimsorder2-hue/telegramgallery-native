package com.md.clouddrive

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Premium home: Saved Messages hero, category cards (albums / photos / videos /
 * media / audio / archive / docs), user cloud folders (private channels),
 * FAB speed-dial (upload / sync folder / new folder).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var adapter: HomeAdapter
    private val rows = mutableListOf<Row>()
    private var me: TdApi.User? = null
    private var savedChatId: Long = 0L
    private val loading = AtomicBoolean(false)
    private var speedOpen = false

    private var fab: com.google.android.material.floatingactionbutton.FloatingActionButton? = null
    private var speedDial: LinearLayout? = null
    private var speedScrim: View? = null
    private var homeContent: LinearLayout? = null

    sealed class Row {
        data class Hero(
            val chatId: Long,
            val title: String,
            val count: Int,
            val isSaved: Boolean
        ) : Row()

        data class CategoryRow(val cat: Media.Category, val count: Int) : Row()
        data class FolderRow(val f: Prefs.CloudFolder, val count: Int) : Row()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val recycler = findViewById<RecyclerView>(R.id.folderRecycler)
        adapter = HomeAdapter()
        val lm = GridLayoutManager(this, 2)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return if (position == 0) 2 else 1
            }
        }
        recycler.layoutManager = lm
        recycler.adapter = adapter

        fab = findViewById(R.id.fab)
        speedDial = findViewById(R.id.speedDial)
        speedScrim = findViewById(R.id.speedScrim)
        homeContent = findViewById(R.id.homeContent)

        findViewById<TextView>(R.id.settingsBtn).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        findViewById<LinearLayout>(R.id.storageStrip).setOnClickListener {
            Toast.makeText(this, R.string.unlimited_hint, Toast.LENGTH_SHORT).show()
        }

        fab?.setOnClickListener { toggleSpeed() }
        findViewById<View>(R.id.actionTheme).setOnClickListener {
            performHaptic()
            closeSpeed()
            ThemeKit.toggle(this)
        }
        findViewById<View>(R.id.actionUpload).setOnClickListener { closeSpeed(); pickFiles() }
        findViewById<View>(R.id.actionSyncFolder).setOnClickListener { closeSpeed(); pickSyncFolder() }
        findViewById<View>(R.id.actionNewFolder).setOnClickListener { closeSpeed(); createCloudFolder() }
        speedScrim?.setOnClickListener { closeSpeed() }

        Td.init(applicationContext)
        Td.addUpdateHandler(::onUpdate)
        refreshBadge()
        load()
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeUpdateHandler(::onUpdate)
    }

    override fun onResume() {
        super.onResume()
        refreshBadge()
        load()
    }

    private fun refreshBadge() {
        val on = Prefs.syncOn(this)
        val badge = findViewById<TextView>(R.id.syncBadge)
        badge.text = getString(if (on) R.string.sync_on else R.string.sync_off)
        badge.setTextColor(
            if (on) ContextCompat.getColor(this, R.color.accent)
            else ContextCompat.getColor(this, R.color.appTextSecondary)
        )
        // keep the FAB theme row in sync with the current mode
        val themeIcon = findViewById<ImageView>(R.id.speedThemeIcon)
        val themeLabel = findViewById<TextView>(R.id.speedThemeLabel)
        themeIcon?.setImageResource(ThemeKit.toggleIcon(this))
        themeIcon?.setColorFilter(ContextCompat.getColor(this, R.color.white))
        themeLabel?.setText(ThemeKit.toggleLabel(this))
    }

    private fun toggleSpeed() {
        speedOpen = !speedOpen
        val sd = speedDial ?: return
        val dur = if (Prefs.animations(this)) 220L else 0L
        if (speedOpen) {
            showScrim()
            sd.visibility = View.VISIBLE
            sd.alpha = 0f
            sd.translationY = 40f
            sd.animate().alpha(1f).translationY(0f).setDuration(dur).start()
            fab?.animate()?.rotation(135f)?.setDuration(dur)?.start()
        } else {
            closeSpeed()
        }
        performHaptic()
    }

    /** Frosted-glass dim over the whole screen; only the FAB options stay crisp. */
    private fun showScrim() {
        val scrim = speedScrim ?: return
        scrim.alpha = if (Prefs.animations(this)) 0f else 1f
        scrim.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(if (Prefs.animations(this)) 200L else 0L).start()
        // blur the content behind the scrim (frosted glass) on API 31+
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                val effect = android.graphics.RenderEffect.createBlurEffect(
                    24f, 24f, android.graphics.Shader.TileMode.CLAMP
                )
                homeContent?.setRenderEffect(effect)
            } catch (_: Exception) {}
        }
    }

    private fun hideScrim() {
        val scrim = speedScrim ?: return
        scrim.animate().alpha(0f).setDuration(180)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { scrim.visibility = View.GONE }
            }).start()
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try { homeContent?.setRenderEffect(null) } catch (_: Exception) {}
        }
    }

    private fun closeSpeed() {
        if (!speedOpen) return
        speedOpen = false
        val sd = speedDial ?: return
        sd.animate().alpha(0f).translationY(40f).setDuration(180)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { sd.visibility = View.GONE }
            }).start()
        fab?.animate()?.rotation(0f)?.setDuration(220)?.start()
        hideScrim()
    }

    private fun performHaptic() {
        if (Prefs.haptics(this)) {
            performHapticFeedbackSafe()
        }
    }

    private fun performHapticFeedbackSafe() {
        try {
            fab?.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        } catch (_: Exception) {}
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateNewMessage && obj.message.isOutgoing) {
            runOnUiThread { load() }
        }
    }

    // ------------------------------------------------------------------
    // Data loading
    // ------------------------------------------------------------------

    private fun load() {
        if (!loading.compareAndSet(false, true)) return
        Thread {
            // me + saved chat
            val meUser = Td.cast<TdApi.User>(Td.sendSync(TdApi.GetMe())) ?: run {
                runOnUiThread { loading.set(false) }
                return@Thread
            }
            me = meUser
            Td.myUserId = meUser.id
            savedChatId = meUser.id

            val counts = HashMap<Media.Category, Int>()
            counts[Media.Category.ALL_MEDIA] = countMsg(savedChatId, TdApi.SearchMessagesFilterPhotoAndVideo())
            counts[Media.Category.PHOTOS] = countMsg(savedChatId, TdApi.SearchMessagesFilterPhoto())
            counts[Media.Category.VIDEOS] = countMsg(savedChatId, TdApi.SearchMessagesFilterVideo())
            counts[Media.Category.AUDIO] = countMsg(savedChatId, TdApi.SearchMessagesFilterAudio())
            counts[Media.Category.ARCHIVE] = countArchive(savedChatId)
            val totalCount = totalIn(savedChatId)
            counts[Media.Category.DOCS] = (totalCount -
                (counts[Media.Category.ALL_MEDIA] ?: 0) -
                (counts[Media.Category.AUDIO] ?: 0)).coerceAtLeast(0)

            val folders = Prefs.folders(this)
            val folderCounts = HashMap<Long, Int>()
            for (f in folders) folderCounts[f.chatId] = totalIn(f.chatId)

            val stats = Td.cast<TdApi.StorageStatisticsFast>(Td.sendSync(TdApi.GetStorageStatisticsFast(), 15))

            runOnUiThread {
                loading.set(false)
                rows.clear()
                rows.add(Row.Hero(savedChatId, getString(R.string.saved_messages), counts[Media.Category.ALL_MEDIA] ?: 0, true))
                rows.add(Row.CategoryRow(Media.Category.ALL_MEDIA, counts[Media.Category.ALL_MEDIA] ?: 0))
                rows.add(Row.CategoryRow(Media.Category.PHOTOS, counts[Media.Category.PHOTOS] ?: 0))
                rows.add(Row.CategoryRow(Media.Category.VIDEOS, counts[Media.Category.VIDEOS] ?: 0))
                rows.add(Row.CategoryRow(Media.Category.AUDIO, counts[Media.Category.AUDIO] ?: 0))
                rows.add(Row.CategoryRow(Media.Category.ARCHIVE, counts[Media.Category.ARCHIVE] ?: 0))
                rows.add(Row.CategoryRow(Media.Category.DOCS, counts[Media.Category.DOCS] ?: 0))
                for (f in folders) rows.add(Row.FolderRow(f, folderCounts[f.chatId] ?: 0))
                adapter.notifyDataSetChanged()

                findViewById<TextView>(R.id.greetingText).text =
                    getString(R.string.hello_name, meUser.firstName)
                findViewById<TextView>(R.id.statusLine).text =
                    getString(R.string.status_ready)

                if (stats != null) {
                    findViewById<TextView>(R.id.storageText).text =
                        getString(R.string.cache_used, Media.formatBytes(stats.filesSize))
                }
            }
        }.start()
    }

    private fun countMsg(chatId: Long, filter: TdApi.SearchMessagesFilter): Int {
        val c = TdApi.GetChatMessageCount()
        c.chatId = chatId
        c.filter = filter
        c.returnLocal = false
        return Td.cast<TdApi.Count>(Td.sendSync(c, 20))?.count ?: 0
    }

    private fun totalIn(chatId: Long): Int {
        val c = TdApi.GetChatMessageCount()
        c.chatId = chatId
        c.filter = TdApi.SearchMessagesFilterEmpty()
        c.returnLocal = false
        return Td.cast<TdApi.Count>(Td.sendSync(c, 20))?.count ?: 0
    }

    /** Archives counted via document search + name filter (TDLib has no archive filter). */
    private fun countArchive(chatId: Long): Int {
        var count = 0
        var from = 0L
        while (true) {
            val q = TdApi.SearchChatMessages()
            q.chatId = chatId
            q.query = ""
            q.fromMessageId = from
            q.offset = 0
            q.limit = 50
            q.filter = TdApi.SearchMessagesFilterDocument()
            val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(q, 30)) ?: break
            for (m in res.messages) {
                val doc = (m.content as? TdApi.MessageDocument)?.document
                if (doc != null && Media.Item.isArchiveName(doc.fileName)) count++
            }
            if (res.messages.isEmpty() || res.nextFromMessageId == 0L) break
            from = res.nextFromMessageId
            if (from == 0L) break
        }
        return count
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_media)), 2001)
    }

    private fun pickSyncFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, 2002)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            2001 -> {
                val uris = data?.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } }
                    ?: listOf(data?.data).filterNotNull()
                if (uris.isNotEmpty()) UploadActivity.start(this, ArrayList(uris))
            }
            2002 -> {
                val tree = data?.data ?: return
                contentResolver.takePersistableUriPermission(
                    tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                chooseSyncDestination(tree)
            }
            2003 -> {
                // destination chosen for sync folder
                val chatId = data?.getLongExtra("chatId", 0L) ?: 0L
                val tree = data?.data ?: return
                SyncEngine.addFolder(this, tree, chatId)
                Toast.makeText(this, R.string.sync_folder_added, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Ask which destination the synced folder should upload to. */
    private fun chooseSyncDestination(tree: Uri) {
        val folders = Prefs.folders(this)
        val names = mutableListOf(getString(R.string.saved_messages))
        val ids = mutableListOf(0L)
        for (f in folders) { names.add(f.title); ids.add(f.chatId) }
        AlertDialog.Builder(this)
            .setTitle(R.string.sync_destination)
            .setItems(names.toTypedArray()) { _, which ->
                SyncEngine.addFolder(this, tree, ids[which])
                Toast.makeText(this, R.string.sync_folder_added, Toast.LENGTH_LONG).show()
                if (!Prefs.syncOn(this)) {
                    Prefs.setSyncOn(this, true)
                    refreshBadge()
                }
                SyncEngine.schedule(this)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Create a cloud folder = private channel owned by the user. */
    private fun createCloudFolder() {
        val input = EditText(this).apply {
            hint = getString(R.string.folder_name_hint)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.new_cloud_folder)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                createChannelFolder(name)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun createChannelFolder(name: String) {
        Toast.makeText(this, R.string.creating_folder, Toast.LENGTH_SHORT).show()
        Thread {
            val req = TdApi.CreateNewSupergroupChat()
            req.title = name
            req.isChannel = true
            req.description = "TeleCloud folder"
            val chat = Td.cast<TdApi.Chat>(Td.sendSync(req, 30))
            runOnUiThread {
                if (chat == null) {
                    Toast.makeText(this, R.string.err_td, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                Prefs.addFolder(this, Prefs.CloudFolder(
                    chat.id, name, "📁", System.currentTimeMillis(), true
                ))
                Toast.makeText(this, R.string.folder_created, Toast.LENGTH_LONG).show()
                load()
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // Adapter
    // ------------------------------------------------------------------

    inner class HomeAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        inner class HeroVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.heroIcon)
            val title: TextView = v.findViewById(R.id.heroTitle)
            val count: TextView = v.findViewById(R.id.heroCount)
            val card: View = v.findViewById(R.id.heroCard)
        }

        inner class CatVH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.catIcon)
            val title: TextView = v.findViewById(R.id.catTitle)
            val count: TextView = v.findViewById(R.id.catCount)
            val card: View = v.findViewById(R.id.catCard)
        }

        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Hero -> 0
            else -> 1
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = layoutInflater.inflate(R.layout.item_folder, parent, false)
            return if (viewType == 0) HeroVH(v) else CatVH(v)
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is HeroVH -> {
                    val h = rows[position] as Row.Hero
                    holder.title.text = h.title
                    holder.count.text = getString(R.string.items_count, h.count)
                    holder.icon.setImageResource(R.drawable.ic_folder)
                    holder.card.setOnClickListener {
                        openFolder(h.chatId, h.title, true)
                    }
                }
                is CatVH -> {
                    val r = rows[position]
                    when (r) {
                        is Row.CategoryRow -> {
                            holder.icon.setImageResource(r.cat.icon())
                            holder.icon.backgroundTintList = android.content.res.ColorStateList.valueOf(
                                ContextCompat.getColor(this@MainActivity, r.cat.color())
                            )
                            holder.title.text = getString(r.cat.title())
                            holder.count.text = getString(R.string.items_count, r.count)
                            holder.card.setOnClickListener {
                                openCategory(r.cat, savedChatId)
                            }
                        }
                        is Row.FolderRow -> {
                            holder.icon.setImageResource(R.drawable.ic_folder)
                            holder.icon.backgroundTintList = android.content.res.ColorStateList.valueOf(
                                ContextCompat.getColor(this@MainActivity, R.color.primary)
                            )
                            holder.title.text = r.f.title
                            holder.count.text = getString(R.string.items_count, r.count)
                            holder.card.setOnClickListener {
                                openFolder(r.f.chatId, r.f.title, false)
                            }
                            holder.card.setOnLongClickListener {
                                deleteCloudFolder(r.f)
                                true
                            }
                        }
                        else -> {}
                    }
                }
            }
        }

        private fun deleteCloudFolder(f: Prefs.CloudFolder) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle(f.title)
                .setMessage(getString(R.string.delete_folder_q, f.title))
                .setPositiveButton(R.string.delete) { _, _ ->
                    Thread {
                        // delete all messages, leave and remove from config
                        Td.send(TdApi.LeaveChat().apply { chatId = f.chatId }) { }
                        runOnUiThread {
                            Prefs.removeFolder(this@MainActivity, f.chatId)
                            load()
                        }
                    }.start()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun openFolder(chatId: Long, title: String, isSaved: Boolean) {
        startActivity(Intent(this, FolderTabsActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("title", title)
            putExtra("isSaved", isSaved)
        })
    }

    private fun openCategory(cat: Media.Category, chatId: Long) {
        startActivity(Intent(this, GalleryActivity::class.java).apply {
            putExtra("chatId", chatId)
            putExtra("title", getString(cat.title()))
            putExtra("category", cat.name)
        })
    }
}
