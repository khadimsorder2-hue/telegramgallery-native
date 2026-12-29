package com.md.clouddrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.sqrt

/**
 * On-Device Google Photos–style AI Gallery Engine (v12.0):
 * 100% offline & private (runs locally via Google ML Kit):
 * - People & Faces: FaceDetection + cropped face avatars + cosine-similarity clustering + custom naming
 * - Smart Categories: ImageLabeling auto-tags (Food, Nature, Documents, Animals, Vehicles, etc.)
 * - Photo OCR: TextRecognition extracts readable text inside photos for instant search & Copy Text
 * - Duplicate / Similar Photo Finder: 64-bit perceptual dHash grouping (Hamming distance <= 6)
 */
object AiGalleryEngine {

    data class IndexedPhoto(
        val chatId: Long,
        val messageId: Long,
        val localPath: String,
        val date: Int,
        val labels: List<String>,
        val ocrText: String,
        val dHash: Long,
        val personIds: List<String>
    )

    data class PersonCluster(
        val id: String,
        val name: String,
        val avatarPath: String,
        val embedding: FloatArray,
        val photoKeys: MutableList<String> // "chatId:messageId"
    )

    data class AiIndex(
        val photos: MutableMap<String, IndexedPhoto> = LinkedHashMap(),
        val people: MutableList<PersonCluster> = mutableListOf()
    )

    private const val INDEX_FILE = "telecloud_ai_index_v12.json"
    private const val FACE_SIM_THRESHOLD = 0.79f

    @Synchronized
    fun loadIndex(ctx: Context): AiIndex {
        val f = File(ctx.filesDir, INDEX_FILE)
        val idx = AiIndex()
        if (!f.exists()) return idx
        try {
            val root = JSONObject(f.readText())
            val pArr = root.optJSONArray("photos") ?: JSONArray()
            for (i in 0 until pArr.length()) {
                val o = pArr.getJSONObject(i)
                val labels = mutableListOf<String>()
                val lArr = o.optJSONArray("labels") ?: JSONArray()
                for (j in 0 until lArr.length()) labels.add(lArr.getString(j))
                val pids = mutableListOf<String>()
                val piArr = o.optJSONArray("personIds") ?: JSONArray()
                for (j in 0 until piArr.length()) pids.add(piArr.getString(j))
                val chatId = o.optLong("chatId", 0L)
                val msgId = o.optLong("messageId", 0L)
                val key = "$chatId:$msgId"
                idx.photos[key] = IndexedPhoto(
                    chatId = chatId,
                    messageId = msgId,
                    localPath = o.optString("localPath", ""),
                    date = o.optInt("date", 0),
                    labels = labels,
                    ocrText = o.optString("ocrText", ""),
                    dHash = o.optLong("dHash", 0L),
                    personIds = pids
                )
            }
            val peArr = root.optJSONArray("people") ?: JSONArray()
            for (i in 0 until peArr.length()) {
                val o = peArr.getJSONObject(i)
                val embArr = o.optJSONArray("emb") ?: JSONArray()
                val emb = FloatArray(embArr.length()) { k -> embArr.optDouble(k, 0.0).toFloat() }
                val pKeys = mutableListOf<String>()
                val pkArr = o.optJSONArray("photoKeys") ?: JSONArray()
                for (k in 0 until pkArr.length()) pKeys.add(pkArr.getString(k))
                idx.people.add(
                    PersonCluster(
                        id = o.optString("id", "p_$i"),
                        name = o.optString("name", "Person ${i + 1}"),
                        avatarPath = o.optString("avatarPath", ""),
                        embedding = emb,
                        photoKeys = pKeys
                    )
                )
            }
        } catch (_: Exception) {}
        return idx
    }

    @Synchronized
    fun saveIndex(ctx: Context, idx: AiIndex) {
        try {
            val root = JSONObject()
            val pArr = JSONArray()
            for (ph in idx.photos.values) {
                pArr.put(JSONObject().apply {
                    put("chatId", ph.chatId)
                    put("messageId", ph.messageId)
                    put("localPath", ph.localPath)
                    put("date", ph.date)
                    put("labels", JSONArray(ph.labels))
                    put("ocrText", ph.ocrText)
                    put("dHash", ph.dHash)
                    put("personIds", JSONArray(ph.personIds))
                })
            }
            val peArr = JSONArray()
            for (pe in idx.people) {
                peArr.put(JSONObject().apply {
                    put("id", pe.id)
                    put("name", pe.name)
                    put("avatarPath", pe.avatarPath)
                    val ea = JSONArray()
                    for (v in pe.embedding) ea.put(v.toDouble())
                    put("emb", ea)
                    put("photoKeys", JSONArray(pe.photoKeys))
                })
            }
            root.put("photos", pArr)
            root.put("people", peArr)
            File(ctx.filesDir, INDEX_FILE).writeText(root.toString())
        } catch (_: Exception) {}
    }

    fun renamePerson(ctx: Context, personId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val idx = loadIndex(ctx)
        val pos = idx.people.indexOfFirst { it.id == personId }
        if (pos >= 0) {
            idx.people[pos] = idx.people[pos].copy(name = clean)
            saveIndex(ctx, idx)
        }
    }

    /**
     * Incrementally scans locally cached photos from TDLib using ML Kit Face Detection,
     * Image Labeling, Text Recognition (OCR), and dHash duplicate fingerprinting.
     */
    fun scanCachedPhotos(
        ctx: Context,
        candidates: List<Triple<Long, Long, Pair<String, Int>>>, // (chatId, msgId, (localPath, date))
        onProgress: (done: Int, total: Int) -> Unit
    ): AiIndex {
        val idx = loadIndex(ctx)
        val toScan = candidates.filter { (cid, mid, pair) ->
            val key = "$cid:$mid"
            val f = File(pair.first)
            f.exists() && !idx.photos.containsKey(key)
        }
        val total = toScan.size
        if (total == 0) {
            onProgress(0, 0)
            return idx
        }

        val faceOpts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setMinFaceSize(0.05f)
            .enableTracking()
            .build()
        val faceDetector = FaceDetection.getClient(faceOpts)
        val labeler = ImageLabeling.getClient(
            ImageLabelerOptions.Builder().setConfidenceThreshold(0.48f).build()
        )
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val barcodeScanner = BarcodeScanning.getClient()
        val faceDir = File(ctx.filesDir, "ai_faces").apply { mkdirs() }

        try {
            for ((i, entry) in toScan.withIndex()) {
                val (cid, mid, pair) = entry
                val (path, date) = pair
                val key = "$cid:$mid"
                onProgress(i + 1, total)

                val bmp = decodeScaled(path, 720) ?: continue
                try {
                    val img = InputImage.fromBitmap(bmp, 0)
                    val dHash = computeDHash(bmp)

                    // 1. Faces & People Clustering
                    val matchedPersonIds = mutableListOf<String>()
                    val faces = try { Tasks.await(faceDetector.process(img)) } catch (_: Exception) { emptyList() }
                    for (face in faces) {
                        val crop = cropFace(bmp, face.boundingBox) ?: continue
                        val emb = faceEmbedding(crop)
                        val cluster = findOrCreateCluster(idx, emb, crop, faceDir, key)
                        if (!matchedPersonIds.contains(cluster.id)) matchedPersonIds.add(cluster.id)
                        crop.recycle()
                    }

                    // 2. Smart AI Labels (Aggressive)
                    val rawLabels = try { Tasks.await(labeler.process(img)) } catch (_: Exception) { emptyList() }
                    val labels = rawLabels.take(10).map { it.text }.toMutableList()
                    if (faces.isNotEmpty() && labels.none { it.equals("People", true) }) {
                        labels.add(0, "People")
                    }
                    if (faces.size >= 2 && labels.none { it.equals("Group", true) }) {
                        labels.add("Group")
                    } else if (faces.size == 1 && labels.none { it.equals("Portrait", true) }) {
                        labels.add("Portrait")
                    }

                    // 3. On-Device OCR Text + Screenshot / Document Auto-Tag
                    val ocr = try {
                        Tasks.await(recognizer.process(img)).text.trim().take(500)
                    } catch (_: Exception) { "" }
                    if (ocr.length >= 18 && labels.none { it.equals("Documents", true) }) {
                        labels.add("Documents")
                    }
                    if (bmp.height > bmp.width * 1.72 && ocr.length >= 15 && labels.none { it.equals("Screenshots", true) }) {
                        labels.add("Screenshots")
                    }

                    // 4. QR / Barcode Detection
                    val barcodes = try { Tasks.await(barcodeScanner.process(img)) } catch (_: Exception) { emptyList() }
                    if (barcodes.isNotEmpty() && labels.none { it.equals("QR & Codes", true) }) {
                        labels.add("QR & Codes")
                    }

                    idx.photos[key] = IndexedPhoto(
                        chatId = cid,
                        messageId = mid,
                        localPath = path,
                        date = date,
                        labels = labels,
                        ocrText = ocr,
                        dHash = dHash,
                        personIds = matchedPersonIds
                    )
                } finally {
                    bmp.recycle()
                }
                if ((i + 1) % 15 == 0) {
                    idx.people.sortByDescending { it.photoKeys.size }
                    saveIndex(ctx, idx)
                }
            }
            // Sort people by photo count descending
            idx.people.sortByDescending { it.photoKeys.size }
            saveIndex(ctx, idx)
        } finally {
            try { faceDetector.close() } catch (_: Exception) {}
            try { labeler.close() } catch (_: Exception) {}
            try { recognizer.close() } catch (_: Exception) {}
            try { barcodeScanner.close() } catch (_: Exception) {}
        }
        return idx
    }

    /** 1-tap on-demand OCR for ViewerActivity ("Copy Text from Photo"). */
    fun extractTextNow(path: String, onResult: (String) -> Unit) {
        Thread {
            val bmp = decodeScaled(path, 1280)
            if (bmp == null) { onResult(""); return@Thread }
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                val txt = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0))).text.trim()
                onResult(txt)
            } catch (_: Exception) {
                onResult("")
            } finally {
                bmp.recycle()
                try { recognizer.close() } catch (_: Exception) {}
            }
        }.start()
    }

    /** Finds perceptual duplicate/similar photo groups (Hamming distance <= 6). */
    fun findSimilarPhotoKeys(idx: AiIndex): Set<String> {
        val list = idx.photos.entries.toList()
        val dupKeys = LinkedHashSet<String>()
        for (i in list.indices) {
            val h1 = list[i].value.dHash
            if (h1 == 0L) continue
            for (j in i + 1 until list.size) {
                val h2 = list[j].value.dHash
                if (h2 == 0L) continue
                if (java.lang.Long.bitCount(h1 xor h2) <= 6) {
                    dupKeys.add(list[i].key)
                    dupKeys.add(list[j].key)
                }
            }
        }
        return dupKeys
    }

    private fun decodeScaled(path: String, maxDim: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (o.outWidth / s > maxDim || o.outHeight / s > maxDim) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (_: Exception) { null }

    private fun cropFace(bmp: Bitmap, box: Rect): Bitmap? {
        val padX = (box.width() * 0.25f).toInt()
        val padY = (box.height() * 0.25f).toInt()
        val left = (box.left - padX).coerceIn(0, bmp.width - 1)
        val top = (box.top - padY).coerceIn(0, bmp.height - 1)
        val right = (box.right + padX).coerceIn(left + 1, bmp.width)
        val bottom = (box.bottom + padY).coerceIn(top + 1, bmp.height)
        val w = right - left
        val h = bottom - top
        if (w < 24 || h < 24) return null
        val cropped = Bitmap.createBitmap(bmp, left, top, w, h)
        val scaled = Bitmap.createScaledBitmap(cropped, 128, 128, true)
        if (scaled != cropped) cropped.recycle()
        return scaled
    }

    /** Normalized 16x16 grayscale face patch vector for fast offline face clustering. */
    private fun faceEmbedding(faceBmp: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(faceBmp, 16, 16, true)
        val vec = FloatArray(256)
        var mean = 0f
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val c = small.getPixel(x, y)
                val gray = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF))
                vec[y * 16 + x] = gray
                mean += gray
            }
        }
        small.recycle()
        mean /= 256f
        var norm = 0f
        for (i in vec.indices) {
            vec[i] -= mean
            norm += vec[i] * vec[i]
        }
        val denom = sqrt(norm).coerceAtLeast(1e-5f)
        for (i in vec.indices) vec[i] /= denom
        return vec
    }

    private fun cosineSim(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    private fun findOrCreateCluster(
        idx: AiIndex,
        emb: FloatArray,
        avatarBmp: Bitmap,
        faceDir: File,
        photoKey: String
    ): PersonCluster {
        var best: PersonCluster? = null
        var bestSim = FACE_SIM_THRESHOLD
        for (p in idx.people) {
            val sim = cosineSim(emb, p.embedding)
            if (sim >= bestSim) {
                bestSim = sim
                best = p
            }
        }
        if (best != null) {
            if (!best.photoKeys.contains(photoKey)) best.photoKeys.add(photoKey)
            return best
        }
        val id = "person_${System.currentTimeMillis()}_${idx.people.size}"
        val avFile = File(faceDir, "$id.jpg")
        try {
            FileOutputStream(avFile).use { avatarBmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } catch (_: Exception) {}
        val created = PersonCluster(
            id = id,
            name = "Person ${idx.people.size + 1}",
            avatarPath = avFile.absolutePath,
            embedding = emb,
            photoKeys = mutableListOf(photoKey)
        )
        idx.people.add(created)
        return created
    }

    /** 64-bit perceptual difference hash (dHash) on 9x8 grayscale grid. */
    private fun computeDHash(bmp: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val c1 = small.getPixel(x, y)
                val c2 = small.getPixel(x + 1, y)
                val g1 = ((c1 shr 16) and 0xFF) * 30 + ((c1 shr 8) and 0xFF) * 59 + (c1 and 0xFF) * 11
                val g2 = ((c2 shr 16) and 0xFF) * 30 + ((c2 shr 8) and 0xFF) * 59 + (c2 and 0xFF) * 11
                if (g1 > g2) hash = hash or (1L shl bit)
                bit++
            }
        }
        small.recycle()
        return hash
    }

    fun matchesQuery(p: IndexedPhoto, people: List<PersonCluster>, q: String): Boolean {
        val needle = q.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return true
        if (p.labels.any { it.lowercase(Locale.US).contains(needle) }) return true
        if (p.ocrText.lowercase(Locale.US).contains(needle)) return true
        val personNames = people.filter { p.personIds.contains(it.id) }.map { it.name.lowercase(Locale.US) }
        return personNames.any { it.contains(needle) }
    }

    /** 1-tap on-device QR / Barcode / Wi-Fi / Payment scanner on any photo. */
    fun scanBarcodeNow(path: String, onResult: (List<String>) -> Unit) {
        Thread {
            val bmp = decodeScaled(path, 1280)
            if (bmp == null) { onResult(emptyList()); return@Thread }
            val scanner = BarcodeScanning.getClient()
            try {
                val codes = Tasks.await(scanner.process(InputImage.fromBitmap(bmp, 0)))
                val out = codes.mapNotNull { it.rawValue?.trim() }.filter { it.isNotEmpty() }.distinct()
                onResult(out)
            } catch (_: Exception) {
                onResult(emptyList())
            } finally {
                bmp.recycle()
                try { scanner.close() } catch (_: Exception) {}
            }
        }.start()
    }

    /** Generates smart Telegram #hashtags from an image URI using offline ML Kit ImageLabeling. */
    fun generateHashtagsForUri(ctx: Context, uri: android.net.Uri, onResult: (String) -> Unit) {
        Thread {
            val labeler = ImageLabeling.getClient(
                ImageLabelerOptions.Builder().setConfidenceThreshold(0.65f).build()
            )
            try {
                val img = InputImage.fromFilePath(ctx, uri)
                val labels = Tasks.await(labeler.process(img))
                val tags = labels.take(5)
                    .map { "#" + it.text.replace(Regex("[^a-zA-Z0-9]"), "") }
                    .filter { it.length > 2 }
                    .distinct()
                    .joinToString(" ")
                onResult(tags)
            } catch (_: Exception) {
                onResult("")
            } finally {
                try { labeler.close() } catch (_: Exception) {}
            }
        }.start()
    }
}
