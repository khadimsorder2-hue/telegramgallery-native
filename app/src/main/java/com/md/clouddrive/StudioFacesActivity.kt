package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated Full-Screen On-Device Faces & People Studio (v32.0):
 * - Scans full device gallery with Google ML Kit FaceDetection (100% offline/private)
 * - Crops real face thumbnails, clusters matching faces via cosine similarity, caches results
 * - Overview: 3-column grid of Face Thumbnails + Name + exact Gallery Photo Count badge
 * - Detail View (on tapping any face): Full 3-column Photo Gallery of all photos with that face,
 *   with Rename, Merge Person, Hide Group, tap-to-open LocalMediaViewerActivity,
 *   and full Multi-Select controls (Select All, Upload to Cloud, Share, Move to Vault, Trash/Delete).
 */
class StudioFacesActivity : AppCompatActivity() {

    companion object {
        private const val CACHE_FILE = "studio_faces_cache_v32.json"
        private const val FACE_SIM_THRESHOLD = 0.78f

        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, StudioFacesActivity::class.java))
        }
    }

    data class FacePerson(
        val id: String,
        var name: String,
        val avatarPath: String,
        val embedding: FloatArray,
        val photoPaths: MutableList<String>
    )

    private val io = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)

    private lateinit var rootView: View
    private lateinit var toolbar: View
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var actionPrimary: TextView
    private lateinit var actionSecondary: TextView
    private lateinit var headerSlot: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var busyView: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var bottomDock: LinearLayout

    private val people = mutableListOf<FacePerson>()
    private var totalScannedPhotos = 0
    private var sortByName = false

    // Detail mode state (when a person is opened)
    private var activePerson: FacePerson? = null
    private val selectedPaths = LinkedHashSet<String>()
    private var selectMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_studio_screen)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        rootView = findViewById(R.id.studioRoot)
        toolbar = findViewById(R.id.studioToolbar)
        titleTv = findViewById(R.id.studioTitle)
        subTv = findViewById(R.id.studioSubtitle)
        actionPrimary = findViewById(R.id.studioActionPrimary)
        actionSecondary = findViewById(R.id.studioActionSecondary)
        headerSlot = findViewById(R.id.studioHeaderSlot)
        recycler = findViewById(R.id.studioRecycler)
        emptyView = findViewById(R.id.studioEmpty)
        emptyTitle = findViewById(R.id.studioEmptyTitle)
        emptySub = findViewById(R.id.studioEmptySub)
        busyView = findViewById(R.id.studioBusy)
        busyText = findViewById(R.id.studioBusyText)
        busyBar = findViewById(R.id.studioBusyBar)
        bottomDock = findViewById(R.id.studioBottomDock)

        applyInsets()
        findViewById<View>(R.id.studioBack).setOnClickListener { handleBackPress() }

        loadCache()
        if (people.isNotEmpty()) {
            showPeopleGrid()
        } else {
            showPeopleGrid()
            startFaceScan()
        }
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            toolbar.setPadding(dp(6) + bars.left, dp(8) + bars.top, dp(12) + bars.right, dp(8))
            bottomDock.setPadding(dp(12) + bars.left, dp(10), dp(12) + bars.right, dp(12) + bars.bottom)
            recycler.setPadding(dp(8) + bars.left, dp(6), dp(8) + bars.right, dp(24) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    private fun handleBackPress() {
        when {
            selectMode -> {
                selectMode = false
                selectedPaths.clear()
                activePerson?.let { showPersonDetail(it) }
            }
            activePerson != null -> {
                activePerson = null
                showPeopleGrid()
            }
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleBackPress()
    }

    private fun showPeopleGrid() {
        activePerson = null
        selectMode = false
        selectedPaths.clear()
        bottomDock.visibility = View.GONE

        titleTv.text = "Faces & People"
        val validPeople = people.filter { p -> p.photoPaths.any { File(it).exists() } }
        val totalFacePhotos = validPeople.flatMap { it.photoPaths }.distinct().size
        subTv.text = if (validPeople.isEmpty()) {
            "On-device ML Kit · private face grouping"
        } else {
            "${validPeople.size} people · $totalFacePhotos photos · $totalScannedPhotos scanned"
        }

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = "Rescan"
        actionPrimary.setOnClickListener { startFaceScan(forceFresh = true) }

        actionSecondary.visibility = if (validPeople.size > 1) View.VISIBLE else View.GONE
        actionSecondary.text = if (sortByName) "Count" else "A-Z"
        actionSecondary.setOnClickListener {
            sortByName = !sortByName
            showPeopleGrid()
        }

        headerSlot.visibility = View.GONE
        headerSlot.removeAllViews()

        val sorted = if (sortByName) {
            validPeople.sortedBy { it.name.lowercase() }
        } else {
            validPeople.sortedByDescending { it.photoPaths.count { p -> File(p).exists() } }
        }

        if (sorted.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "No faces indexed yet"
            emptySub.text = "Tap Rescan to detect and group faces across your local gallery privately on-device."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 3)
            recycler.adapter = PeopleAdapter(sorted)
        }
    }

    private fun showPersonDetail(person: FacePerson) {
        activePerson = person
        val existingPhotos = person.photoPaths.filter { File(it).exists() }
        titleTv.text = person.name
        subTv.text = if (selectMode) {
            "${selectedPaths.size} of ${existingPhotos.size} selected"
        } else {
            "${existingPhotos.size} photo${if (existingPhotos.size == 1) "" else "s"} in gallery"
        }

        actionPrimary.visibility = View.VISIBLE
        actionPrimary.text = if (selectMode) "Done" else "Select"
        actionPrimary.setOnClickListener {
            selectMode = !selectMode
            if (!selectMode) selectedPaths.clear()
            showPersonDetail(person)
        }

        actionSecondary.visibility = View.VISIBLE
        actionSecondary.text = if (selectMode) "All" else "Options"
        actionSecondary.setOnClickListener {
            if (selectMode) {
                if (selectedPaths.size == existingPhotos.size) {
                    selectedPaths.clear()
                } else {
                    selectedPaths.clear()
                    selectedPaths.addAll(existingPhotos)
                }
                showPersonDetail(person)
            } else {
                showPersonOptions(person)
            }
        }

        // Person header card with avatar, count, Rename & Merge quick pills
        headerSlot.removeAllViews()
        headerSlot.visibility = View.VISIBLE
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_surface_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val avatar = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = null
            clipToOutline = true
        }
        if (File(person.avatarPath).exists()) {
            Glide.with(this).load(File(person.avatarPath)).circleCrop().into(avatar)
        } else if (existingPhotos.isNotEmpty()) {
            Glide.with(this).load(File(existingPhotos.first())).circleCrop().into(avatar)
        }
        card.addView(avatar)

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        infoCol.addView(TextView(this).apply {
            text = person.name
            setTextColor(Color.WHITE)
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
        })
        val totalSize = existingPhotos.sumOf { File(it).length() }
        infoCol.addView(TextView(this).apply {
            text = "${existingPhotos.size} photos • ${Media.formatBytes(totalSize)}"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
        })
        card.addView(infoCol)

        val renamePill = TextView(this).apply {
            text = "Rename"
            setTextColor(Color.parseColor("#2AABEE"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_pill_button_tonal)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { promptRenamePerson(person) }
        }
        card.addView(renamePill)
        headerSlot.addView(card)

        if (existingPhotos.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = "No photos remaining"
            emptySub.text = "All photos in this face group were moved or deleted."
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.layoutManager = GridLayoutManager(this, 3)
            recycler.adapter = PersonPhotosAdapter(existingPhotos)
        }

        renderSelectionDock(existingPhotos)
    }

    private fun renderSelectionDock(existingPhotos: List<String>) {
        if (!selectMode || selectedPaths.isEmpty()) {
            bottomDock.visibility = View.GONE
            return
        }
        bottomDock.visibility = View.VISIBLE
        bottomDock.removeAllViews()
        val chosenFiles = selectedPaths.map { File(it) }.filter { it.exists() }

        fun addDockBtn(label: String, colorHex: String, onClick: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colorHex))
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_pill_dark)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener { onClick() }
            }
            bottomDock.addView(tv)
        }

        addDockBtn("☁️ Cloud", "#2AABEE") {
            CloudFolderPicker.show(this, chosenFiles) { _, _ ->
                PremiumToast.make(this, "Queued ${chosenFiles.size} photo(s) for upload", Toast.LENGTH_SHORT).show()
            }
        }
        addDockBtn("📤 Share", "#FFFFFF") { shareFiles(chosenFiles) }
        addDockBtn("🔐 Vault", "#A78BFA") { moveToVault(chosenFiles) }
        addDockBtn("🗑️ Trash", "#EF4444") { confirmTrashOrDelete(chosenFiles) }
    }

    private fun showPersonOptions(person: FacePerson) {
        val opts = listOf(
            PremiumSheet.OptionItem("Rename person", "Give this face group a name", "✏️"),
            PremiumSheet.OptionItem("Merge with another person", "Combine duplicate face groups", "🔗"),
            PremiumSheet.OptionItem("Upload all to Cloud", "Back up all ${person.photoPaths.size} photos", "☁️"),
            PremiumSheet.OptionItem("Remove face group", "Hides group only (photos stay safe)", "🙈", isDanger = true)
        )
        PremiumSheet.showOptions(this, person.name, "${person.photoPaths.size} photos", "👤", opts) { idx ->
            when (idx) {
                0 -> promptRenamePerson(person)
                1 -> promptMergePerson(person)
                2 -> {
                    val fl = person.photoPaths.map { File(it) }.filter { it.exists() }
                    CloudFolderPicker.show(this, fl) { _, _ -> }
                }
                3 -> {
                    people.removeAll { it.id == person.id }
                    saveCache()
                    showPeopleGrid()
                }
            }
        }
    }

    private fun promptRenamePerson(person: FacePerson) {
        val input = EditText(this).apply {
            setText(person.name)
            hint = "Enter name"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setSelection(text.length)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Person")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ ->
                val clean = input.text.toString().trim()
                if (clean.isNotEmpty()) {
                    person.name = clean
                    saveCache()
                    showPersonDetail(person)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptMergePerson(source: FacePerson) {
        val others = people.filter { it.id != source.id }
        if (others.isEmpty()) {
            PremiumToast.make(this, "No other face groups to merge with", Toast.LENGTH_SHORT).show()
            return
        }
        val opts = others.map { p ->
            PremiumSheet.OptionItem(p.name, "${p.photoPaths.size} photos", "👤")
        }
        PremiumSheet.showOptions(this, "Merge ${source.name} into…", "All photos will be combined", "🔗", opts) { idx ->
            val target = others[idx]
            for (path in source.photoPaths) {
                if (!target.photoPaths.contains(path)) target.photoPaths.add(path)
            }
            people.removeAll { it.id == source.id }
            saveCache()
            PremiumToast.make(this, "Merged into ${target.name}", Toast.LENGTH_SHORT).show()
            showPersonDetail(target)
        }
    }

    private fun shareFiles(files: List<File>) {
        if (files.isEmpty()) return
        try {
            val uris = ArrayList(files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
            val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share ${files.size} photo(s)"))
        } catch (_: Exception) {
            PremiumToast.make(this, "Could not share photos", Toast.LENGTH_SHORT).show()
        }
    }

    private fun moveToVault(files: List<File>) {
        val vault = File(filesDir, "tc_vault").apply { mkdirs() }
        var moved = 0
        for (f in files) {
            try {
                val dst = File(vault, f.name)
                f.copyTo(dst, overwrite = true)
                moved++
            } catch (_: Exception) {}
        }
        selectMode = false
        selectedPaths.clear()
        PremiumToast.make(this, "Copied $moved photo(s) into Private Vault", Toast.LENGTH_SHORT).show()
        activePerson?.let { showPersonDetail(it) }
    }

    private fun confirmTrashOrDelete(files: List<File>) {
        val opts = listOf(
            PremiumSheet.OptionItem("Move to Local Trash", "Recoverable for 30 days", "♻️"),
            PremiumSheet.OptionItem("Delete Permanently", "Remove from device now", "🗑️", isDanger = true)
        )
        PremiumSheet.showOptions(this, "Remove ${files.size} photo(s)?", null, "🗑️", opts) { idx ->
            var okCount = 0
            for (f in files) {
                val ok = if (idx == 0) LocalTrashManager.moveToTrash(this, f) else try { f.delete() } catch (_: Exception) { false }
                if (ok) {
                    okCount++
                    people.forEach { it.photoPaths.remove(f.absolutePath) }
                }
            }
            saveCache()
            selectMode = false
            selectedPaths.clear()
            PremiumToast.make(this, "Removed $okCount photo(s)", Toast.LENGTH_SHORT).show()
            activePerson?.let { showPersonDetail(it) }
        }
    }

    private fun startFaceScan(forceFresh: Boolean = false) {
        cancelled.set(false)
        busyView.visibility = View.VISIBLE
        busyBar.progress = 0
        busyText.text = "Discovering gallery photos…"

        io.execute {
            val gallery = OnDeviceMediaTools.listGalleryImages(this, 800)
            if (gallery.isEmpty()) {
                runOnUiThread {
                    busyView.visibility = View.GONE
                    showPeopleGrid()
                    PremiumToast.make(this, "No local photos found", Toast.LENGTH_SHORT).show()
                }
                return@execute
            }

            if (forceFresh) {
                people.clear()
            }
            val alreadyIndexed = people.flatMap { it.photoPaths }.toHashSet()
            val toScan = if (forceFresh) gallery else gallery.filter { !alreadyIndexed.contains(it.absolutePath) }

            val faceDir = File(filesDir, "studio_face_thumbs").apply { mkdirs() }
            val opts = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.08f)
                .build()
            val detector = FaceDetection.getClient(opts)

            val total = toScan.size.coerceAtLeast(1)
            toScan.forEachIndexed { idx, file ->
                if (cancelled.get()) return@forEachIndexed
                if (idx % 3 == 0 || idx == toScan.lastIndex) {
                    val pct = ((idx + 1) * 100) / total
                    runOnUiThread {
                        busyText.text = "Scanning faces ${idx + 1} / ${toScan.size}"
                        busyBar.progress = pct
                    }
                }
                val bmp = OnDeviceMediaTools.decodeScaled(file.absolutePath, 640) ?: return@forEachIndexed
                try {
                    val faces = Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0)))
                    for (face in faces) {
                        val crop = OnDeviceMediaTools.cropFace(bmp, face.boundingBox) ?: continue
                        val emb = OnDeviceMediaTools.faceEmbedding(crop)
                        var best: FacePerson? = null
                        var bestSim = FACE_SIM_THRESHOLD
                        for (p in people) {
                            val sim = OnDeviceMediaTools.cosineSim(p.embedding, emb)
                            if (sim > bestSim) {
                                bestSim = sim
                                best = p
                            }
                        }
                        if (best != null) {
                            if (!best.photoPaths.contains(file.absolutePath)) {
                                best.photoPaths.add(file.absolutePath)
                            }
                            // Gently average centroid for tighter cluster accuracy
                            for (k in best.embedding.indices) {
                                best.embedding[k] = best.embedding[k] * 0.85f + emb[k] * 0.15f
                            }
                        } else {
                            val pid = "face_${System.currentTimeMillis()}_${people.size}"
                            val avatarFile = File(faceDir, "$pid.jpg")
                            OnDeviceMediaTools.saveFaceAvatar(crop, avatarFile)
                            people.add(
                                FacePerson(
                                    id = pid,
                                    name = "Person ${people.size + 1}",
                                    avatarPath = avatarFile.absolutePath,
                                    embedding = emb,
                                    photoPaths = mutableListOf(file.absolutePath)
                                )
                            )
                        }
                        crop.recycle()
                    }
                } catch (_: Exception) {
                } finally {
                    bmp.recycle()
                }
            }
            try { detector.close() } catch (_: Exception) {}
            totalScannedPhotos = gallery.size
            saveCache()

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyView.visibility = View.GONE
                showPeopleGrid()
            }
        }
    }

    private fun loadCache() {
        val f = File(filesDir, CACHE_FILE)
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText())
            totalScannedPhotos = root.optInt("scanned", 0)
            val arr = root.optJSONArray("people") ?: JSONArray()
            people.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val embArr = o.optJSONArray("emb") ?: JSONArray()
                val emb = FloatArray(embArr.length()) { k -> embArr.optDouble(k, 0.0).toFloat() }
                val paths = mutableListOf<String>()
                val pa = o.optJSONArray("paths") ?: JSONArray()
                for (k in 0 until pa.length()) {
                    val p = pa.getString(k)
                    if (File(p).exists()) paths.add(p)
                }
                if (paths.isNotEmpty()) {
                    people.add(
                        FacePerson(
                            id = o.optString("id", "p_$i"),
                            name = o.optString("name", "Person ${i + 1}"),
                            avatarPath = o.optString("avatar", ""),
                            embedding = emb,
                            photoPaths = paths
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveCache() {
        try {
            val root = JSONObject()
            root.put("scanned", totalScannedPhotos)
            val arr = JSONArray()
            for (p in people) {
                arr.put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("avatar", p.avatarPath)
                    val ea = JSONArray()
                    for (v in p.embedding) ea.put(v.toDouble())
                    put("emb", ea)
                    put("paths", JSONArray(p.photoPaths))
                })
            }
            root.put("people", arr)
            File(filesDir, CACHE_FILE).writeText(root.toString())
        } catch (_: Exception) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        cancelled.set(true)
        io.shutdownNow()
        super.onDestroy()
    }

    inner class PeopleAdapter(private val list: List<FacePerson>) :
        RecyclerView.Adapter<PeopleAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val avatar: ImageView = v.findViewById(R.id.faceAvatar)
            val countBadge: TextView = v.findViewById(R.id.faceCountBadge)
            val name: TextView = v.findViewById(R.id.faceName)
            val sub: TextView = v.findViewById(R.id.faceSub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_face_cluster, parent, false))

        override fun getItemCount() = list.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val p = list[pos]
            val count = p.photoPaths.count { File(it).exists() }
            h.name.text = p.name
            h.countBadge.text = "$count"
            h.sub.text = "$count photo${if (count == 1) "" else "s"}"
            val thumbFile = File(p.avatarPath).takeIf { it.exists() }
                ?: p.photoPaths.firstOrNull { File(it).exists() }?.let { File(it) }
            if (thumbFile != null) {
                Glide.with(this@StudioFacesActivity).load(thumbFile).centerCrop().into(h.avatar)
            }
            UiPolish.attachSpringPress(h.itemView, 0.95f)
            h.itemView.setOnClickListener { showPersonDetail(p) }
            h.itemView.setOnLongClickListener {
                showPersonOptions(p)
                true
            }
        }
    }

    inner class PersonPhotosAdapter(private val paths: List<String>) :
        RecyclerView.Adapter<PersonPhotosAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.studioThumb)
            val check: ImageView = v.findViewById(R.id.studioCheck)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_studio_photo, parent, false))

        override fun getItemCount() = paths.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val path = paths[pos]
            Glide.with(this@StudioFacesActivity).load(File(path)).centerCrop().into(h.thumb)
            val isSel = selectedPaths.contains(path)
            h.check.visibility = if (selectMode) View.VISIBLE else View.GONE
            h.check.alpha = if (isSel) 1f else 0.35f
            h.thumb.alpha = if (selectMode && isSel) 0.72f else 1f

            h.itemView.setOnClickListener {
                if (selectMode) {
                    if (isSel) selectedPaths.remove(path) else selectedPaths.add(path)
                    notifyItemChanged(pos)
                    subTv.text = "${selectedPaths.size} of ${paths.size} selected"
                    renderSelectionDock(paths)
                } else {
                    LocalMediaViewerActivity.open(this@StudioFacesActivity, paths, pos)
                }
            }
            h.itemView.setOnLongClickListener {
                if (!selectMode) {
                    selectMode = true
                    selectedPaths.add(path)
                    activePerson?.let { showPersonDetail(it) }
                }
                true
            }
        }
    }
}
