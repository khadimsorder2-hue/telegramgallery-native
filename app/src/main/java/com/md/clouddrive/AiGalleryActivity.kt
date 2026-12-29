package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Google Photos–style Smart AI Gallery (v12.0):
 * - People & Faces carousel (tap to filter person, long-press to name/rename)
 * - Smart AI Categories (People, Documents/OCR, Food, Nature, Duplicates, dynamic ML labels)
 * - Live AI Search across People names, AI object tags, and OCR text inside photos
 * - 100% on-device via Google ML Kit (zero external cloud)
 */
class AiGalleryActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var scanBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var searchInput: EditText
    private lateinit var peopleHeader: TextView
    private lateinit var peopleScroll: HorizontalScrollView
    private lateinit var peopleRow: LinearLayout
    private lateinit var chipRow: LinearLayout
    private lateinit var photoGrid: RecyclerView
    private lateinit var emptyText: TextView

    private var index = AiGalleryEngine.AiIndex()
    private var selectedPersonId: String? = null
    private var selectedTag: String? = null
    private var duplicatesOnly = false
    private var ocrOnly = false
    private var searchQuery = ""
    private var displayed: List<AiGalleryEngine.IndexedPhoto> = emptyList()
    private lateinit var adapter: PhotoAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_ai_gallery)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        window.statusBarColor = Color.parseColor("#0E1723")
        window.navigationBarColor = Color.parseColor("#080E16")

        statusText = findViewById(R.id.aiStatusText)
        scanBtn = findViewById(R.id.aiScanBtn)
        progress = findViewById(R.id.aiProgress)
        searchInput = findViewById(R.id.aiSearchInput)
        peopleHeader = findViewById(R.id.aiPeopleHeader)
        peopleScroll = findViewById(R.id.aiPeopleScroll)
        peopleRow = findViewById(R.id.aiPeopleRow)
        chipRow = findViewById(R.id.aiChipRow)
        photoGrid = findViewById(R.id.aiPhotoGrid)
        emptyText = findViewById(R.id.aiEmptyText)

        findViewById<ImageButton>(R.id.aiBack).setOnClickListener { finish() }

        adapter = PhotoAdapter()
        photoGrid.layoutManager = GridLayoutManager(this, 3)
        photoGrid.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = (s ?: "").toString()
                rebuildGrid()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        scanBtn.setOnClickListener { runAiScan() }

        index = AiGalleryEngine.loadIndex(this)
        renderAll()
        if (index.photos.isEmpty()) {
            runAiScan()
        }
    }

    private fun runAiScan() {
        scanBtn.isEnabled = false
        scanBtn.alpha = 0.6f
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        statusText.text = getString(R.string.ai_collecting_photos)

        Thread {
            try {
                Td.init(applicationContext)
                val savedId = Td.ensureSavedMessagesChat()
                val locked = Prefs.lockedFolderIds(this)
                val chats = LinkedHashSet<Long>()
                if (savedId != 0L && !locked.contains(savedId)) chats.add(savedId)
                Prefs.folders(this).filter { !locked.contains(it.chatId) }.forEach { chats.add(it.chatId) }

                val existingIdx = AiGalleryEngine.loadIndex(this)
                val candidates = mutableListOf<Triple<Long, Long, Pair<String, Int>>>()
                for (cid in chats) {
                    var fromId = 0L
                    var pages = 0
                    while (pages < 3 && candidates.size < 500) {
                        pages++
                        TelegramSafetyGuard.paceHistoryRead()
                        val req = TdApi.SearchChatMessages().apply {
                            chatId = cid
                            query = ""
                            filter = TdApi.SearchMessagesFilterPhoto()
                            fromMessageId = fromId
                            limit = 80
                        }
                        val res = Td.cast<TdApi.FoundChatMessages>(Td.sendSync(req, 15)) ?: break
                        val msgs = res.messages ?: emptyArray()
                        if (msgs.isEmpty()) break
                        for (m in msgs) {
                            fromId = m.id
                            val photo = (m.content as? TdApi.MessagePhoto)?.photo ?: continue
                            val sizes = photo.sizes ?: continue
                            if (sizes.isEmpty()) continue
                            val best = sizes.last().photo
                            var lp = best.local?.path
                            if (lp.isNullOrEmpty() || !File(lp).exists()) {
                                val key = "$cid:${m.id}"
                                if (existingIdx.photos.containsKey(key)) {
                                    lp = existingIdx.photos[key]?.localPath
                                } else {
                                    // Aggressively fetch medium resolution / best preview for ML Kit indexing
                                    val mid = sizes[(sizes.size / 2).coerceIn(0, sizes.size - 1)].photo
                                    val midPath = mid.local?.path
                                    if (!midPath.isNullOrEmpty() && File(midPath).exists()) {
                                        lp = midPath
                                    } else {
                                        val dl = Td.cast<TdApi.File>(
                                            Td.sendSync(TdApi.DownloadFile(mid.id, 24, 0, 0, true), 12)
                                        )
                                        val dlPath = dl?.local?.path
                                        if (!dlPath.isNullOrEmpty() && File(dlPath).exists()) {
                                            lp = dlPath
                                        }
                                    }
                                }
                            }
                            if (!lp.isNullOrEmpty() && File(lp).exists()) {
                                candidates.add(Triple(cid, m.id, Pair(lp, m.date)))
                            }
                        }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            statusText.text = "Indexing cloud photos (${candidates.size})…"
                        }
                        if (msgs.size < 80) break
                    }
                }

                val updated = AiGalleryEngine.scanCachedPhotos(this, candidates) { done, total ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (total > 0) {
                            progress.isIndeterminate = false
                            progress.max = total
                            progress.progress = done
                            statusText.text = getString(R.string.ai_scanning_fmt, done, total)
                        }
                    }
                }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    index = updated
                    scanBtn.isEnabled = true
                    scanBtn.alpha = 1f
                    progress.visibility = View.GONE
                    renderAll()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    scanBtn.isEnabled = true
                    scanBtn.alpha = 1f
                    progress.visibility = View.GONE
                    statusText.text = "Scan error: ${e.message}"
                }
            }
        }.start()
    }

    private fun renderAll() {
        statusText.text = getString(R.string.ai_stats_fmt, index.photos.size, index.people.size)
        buildPeopleCarousel()
        buildChips()
        rebuildGrid()
    }

    private fun buildPeopleCarousel() {
        peopleRow.removeAllViews()
        if (index.people.isEmpty()) {
            peopleHeader.visibility = View.GONE
            peopleScroll.visibility = View.GONE
            return
        }
        peopleHeader.visibility = View.VISIBLE
        peopleScroll.visibility = View.VISIBLE
        val d = resources.displayMetrics.density

        for (person in index.people) {
            val active = selectedPersonId == person.id
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                setOnClickListener {
                    selectedPersonId = if (selectedPersonId == person.id) null else person.id
                    selectedTag = null; duplicatesOnly = false; ocrOnly = false
                    buildPeopleCarousel()
                    buildChips()
                    rebuildGrid()
                }
                setOnLongClickListener {
                    promptRenamePerson(person)
                    true
                }
            }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams((62 * d).toInt(), (62 * d).toInt())
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
                setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_pill_button_tonal)
            }
            if (person.avatarPath.isNotEmpty() && File(person.avatarPath).exists()) {
                Glide.with(this).load(File(person.avatarPath)).circleCrop().into(iv)
            } else {
                iv.setImageResource(R.drawable.ic_view)
            }
            val tv = TextView(this).apply {
                text = "${person.name}\n(${person.photoKeys.size})"
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 2
                setTextColor(if (active) 0xFF2AABEE.toInt() else 0xDDFFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams((72 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (4 * d).toInt()
                }
            }
            card.addView(iv)
            card.addView(tv)
            peopleRow.addView(card)
        }
    }

    private fun promptRenamePerson(person: AiGalleryEngine.PersonCluster) {
        PremiumSheet.showInput(
            this,
            getString(R.string.ai_rename_person),
            "Label this person across your AI Smart Gallery",
            "Enter name",
            person.name,
            getString(R.string.save)
        ) { newName ->
            AiGalleryEngine.renamePerson(this, person.id, newName)
            index = AiGalleryEngine.loadIndex(this)
            buildPeopleCarousel()
        }
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        addChip("All (${index.photos.size})", selectedPersonId == null && selectedTag == null && !duplicatesOnly && !ocrOnly) {
            selectedPersonId = null; selectedTag = null; duplicatesOnly = false; ocrOnly = false
            buildPeopleCarousel(); buildChips(); rebuildGrid()
        }
        addChip("📝 Text / OCR", ocrOnly) {
            ocrOnly = !ocrOnly; duplicatesOnly = false; selectedTag = null; selectedPersonId = null
            buildPeopleCarousel(); buildChips(); rebuildGrid()
        }
        addChip("👯 Similar / Duplicates", duplicatesOnly) {
            duplicatesOnly = !duplicatesOnly; ocrOnly = false; selectedTag = null; selectedPersonId = null
            buildPeopleCarousel(); buildChips(); rebuildGrid()
        }

        // Top dynamic ML Kit labels
        val tagCounts = HashMap<String, Int>()
        for (p in index.photos.values) {
            for (l in p.labels) tagCounts[l] = (tagCounts[l] ?: 0) + 1
        }
        val topTags = tagCounts.entries.sortedByDescending { it.value }.take(10)
        for ((tag, cnt) in topTags) {
            addChip("$tag ($cnt)", selectedTag == tag) {
                selectedTag = if (selectedTag == tag) null else tag
                ocrOnly = false; duplicatesOnly = false; selectedPersonId = null
                buildPeopleCarousel(); buildChips(); rebuildGrid()
            }
        }
    }

    private fun addChip(label: String, active: Boolean, onClick: () -> Unit) {
        val d = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(if (active) Color.WHITE else 0xBBFFFFFF.toInt())
            setBackgroundResource(if (active) R.drawable.bg_pill_button_primary else R.drawable.bg_pill_button_tonal)
            setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * d).toInt() }
            setOnClickListener { onClick() }
        }
        chipRow.addView(tv)
    }

    private fun rebuildGrid() {
        val dupKeys = if (duplicatesOnly) AiGalleryEngine.findSimilarPhotoKeys(index) else emptySet()
        displayed = index.photos.entries.filter { (key, p) ->
            val fExists = File(p.localPath).exists()
            val personOk = selectedPersonId == null || p.personIds.contains(selectedPersonId)
            val tagOk = selectedTag == null || p.labels.any { it.equals(selectedTag, true) }
            val ocrOk = !ocrOnly || p.ocrText.isNotBlank()
            val dupOk = !duplicatesOnly || dupKeys.contains(key)
            val qOk = AiGalleryEngine.matchesQuery(p, index.people, searchQuery)
            fExists && personOk && tagOk && ocrOk && dupOk && qOk
        }.map { it.value }.sortedByDescending { it.date }

        emptyText.visibility = if (displayed.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    inner class PhotoAdapter : RecyclerView.Adapter<PhotoAdapter.VH>() {
        inner class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val size = (resources.displayMetrics.widthPixels - 24) / 3
            val iv = ImageView(this@AiGalleryActivity).apply {
                layoutParams = ViewGroup.MarginLayoutParams(size, size).apply { setMargins(2, 2, 2, 2) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF182330.toInt())
            }
            return VH(iv)
        }

        override fun getItemCount(): Int = displayed.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = displayed[position]
            Glide.with(this@AiGalleryActivity).load(File(p.localPath)).centerCrop().into(holder.iv)
            holder.iv.setOnClickListener {
                val sameChatIds = displayed.filter { it.chatId == p.chatId }.map { it.messageId }.toLongArray()
                startActivity(Intent(this@AiGalleryActivity, ViewerActivity::class.java).apply {
                    putExtra("chatId", p.chatId)
                    putExtra("startId", p.messageId)
                    putExtra("ids", sameChatIds)
                    putExtra("tab", Media.Category.PHOTOS.name)
                })
            }
        }
    }
}
