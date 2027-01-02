package com.md.clouddrive

import android.content.Context
import android.os.Build
import java.util.Locale
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Single TDLib client wrapper for the whole app.
 * All network traffic goes ONLY to Telegram servers (TDLib handles that).
 */
object Td {

    const val API_ID = 36563185
    const val API_HASH = "91e8ee822735ddb3cd39486fabf42c9e"
    const val APP_VERSION = "5.0"
    const val DEVICE_MODEL = "Android"

    @Volatile var client: Client? = null
        private set

    val mainHandler = Handler(Looper.getMainLooper())

    private val updateHandlers = CopyOnWriteArrayList<(TdApi.Object) -> Unit>()
    private val fileListeners = CopyOnWriteArrayList<(TdApi.File) -> Unit>()

    /** Legacy single-listener hook preserved for safety. */
    @Volatile var fileProgressListener: ((TdApi.File) -> Unit)? = null

    /** Latest authorization state received from TDLib. */
    @Volatile var lastAuthState: TdApi.AuthorizationState? = null
        private set

    @Volatile var hasSession = false
        private set

    @Volatile private var readyLatch = CountDownLatch(1)

    class TdFuture {
        @Volatile var result: TdApi.Object? = null
        val latch = CountDownLatch(1)
        fun await(timeoutSec: Long = 30): TdApi.Object {
            latch.await(timeoutSec, TimeUnit.SECONDS)
            return result ?: TdApi.Error().also { it.code = -1; it.message = "timeout" }
        }
    }

    @Volatile private var params: TdApi.SetTdlibParameters? = null

    fun init(context: Context) {
        if (client != null) return
        synchronized(this) {
            if (client != null) return
            readyLatch = CountDownLatch(1)
            val p = TdApi.SetTdlibParameters()
            p.useTestDc = false
            val slot = Prefs.activeAccountSlot(context)
            val dirName = if (slot == 0) "tdlib" else "tdlib_acc_$slot"
            p.databaseDirectory = File(context.getDir(dirName, Context.MODE_PRIVATE), "db").absolutePath
            p.filesDirectory = File(context.getDir(dirName, Context.MODE_PRIVATE), "files").absolutePath
            p.databaseEncryptionKey = ByteArray(0)
            p.useFileDatabase = true
            p.useChatInfoDatabase = true
            p.useMessageDatabase = true
            p.useSecretChats = false
            p.apiId = API_ID
            p.apiHash = API_HASH
            p.systemLanguageCode = Locale.getDefault().language.ifBlank { "en" }
            p.deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { DEVICE_MODEL }
            p.systemVersion = "Android ${Build.VERSION.RELEASE}"
            p.applicationVersion = try {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "20.0"
            } catch (_: Exception) { "20.0" }
            params = p

            client = Client.create({ obj -> dispatchUpdate(obj) }, null, null)
            client?.send(TdApi.SetLogVerbosityLevel(1), null)
        }
    }

    fun switchAccount(context: Context, slotId: Int) {
        Prefs.setActiveAccountSlot(context, slotId)
        destroy()
        init(context.applicationContext)
    }

    fun destroy() {
        synchronized(this) {
            client?.send(TdApi.Close(), null)
            client = null
            hasSession = false
            lastAuthState = null
            myUserId = 0L
            savedMessagesChatId = 0L
            readyLatch = CountDownLatch(1)
        }
    }

    private fun dispatchUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateAuthorizationState) {
            val st = obj.authorizationState
            lastAuthState = st
            if (st is TdApi.AuthorizationStateWaitTdlibParameters) {
                client?.send(params ?: return, null)
            }
            if (st is TdApi.AuthorizationStateReady) {
                hasSession = true
                readyLatch.countDown()
            } else if (st is TdApi.AuthorizationStateWaitPhoneNumber ||
                st is TdApi.AuthorizationStateClosed
            ) {
                hasSession = false
            }
        }
        if (obj is TdApi.UpdateFile) {
            fileProgressListener?.invoke(obj.file)
            for (l in fileListeners) {
                try { l(obj.file) } catch (_: Exception) {}
            }
        }
        for (h in rawUpdateHandlers) {
            try { h(obj) } catch (_: Exception) {}
        }
        for (h in updateHandlers) {
            mainHandler.post {
                try { h(obj) } catch (_: Exception) {}
            }
        }
    }

    fun addUpdateHandler(h: (TdApi.Object) -> Unit) {
        updateHandlers.addIfAbsent(h)
    }

    fun removeUpdateHandler(h: (TdApi.Object) -> Unit) {
        updateHandlers.remove(h)
    }

    /** Raw background-thread update handler (for UploadQueue / streaming without main-thread lag). */
    private val rawUpdateHandlers = CopyOnWriteArrayList<(TdApi.Object) -> Unit>()

    fun addRawUpdateHandler(h: (TdApi.Object) -> Unit) {
        rawUpdateHandlers.addIfAbsent(h)
    }

    fun removeRawUpdateHandler(h: (TdApi.Object) -> Unit) {
        rawUpdateHandlers.remove(h)
    }

    fun addFileListener(l: (TdApi.File) -> Unit) {
        fileListeners.addIfAbsent(l)
    }

    fun removeFileListener(l: (TdApi.File) -> Unit) {
        fileListeners.remove(l)
    }

    /** Wait (from background thread) until TDLib session is authorized. */
    fun ensureReady(timeoutSec: Long = 20): Boolean {
        if (hasSession) return true
        val st = cast<TdApi.AuthorizationState>(sendSync(TdApi.GetAuthorizationState(), 5))
        if (st is TdApi.AuthorizationStateReady) {
            hasSession = true
            readyLatch.countDown()
            return true
        }
        return try {
            readyLatch.await(timeoutSec, TimeUnit.SECONDS) && hasSession
        } catch (_: InterruptedException) {
            hasSession
        }
    }

    /** Send a TDLib request; callback on main thread. */
    fun send(f: TdApi.Function<*>, onResult: ((TdApi.Object) -> Unit)? = null) {
        val c = client
        if (c == null) {
            onResult?.let { mainHandler.post { it(TdApi.Error().also { e -> e.code = -2; e.message = "not initialized" }) } }
            return
        }
        c.send(f, Client.ResultHandler { obj -> mainHandler.post { onResult?.invoke(obj) } })
    }

    /** Send and block current (background) thread for result. */
    fun sendSync(f: TdApi.Function<*>, timeoutSec: Long = 30): TdApi.Object {
        val fut = TdFuture()
        val c = client ?: return TdApi.Error().also { it.code = -2; it.message = "not initialized" }
        c.send(f, Client.ResultHandler { obj ->
            fut.result = obj
            fut.latch.countDown()
        })
        return fut.await(timeoutSec)
    }

    fun <T : TdApi.Object> cast(obj: TdApi.Object): T? {
        if (obj is TdApi.Error) {
            Log.e("Td", "TDLib error ${obj.code}: ${obj.message}")
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return obj as? T
    }

    // ---------------------------------------------------------------------
    // Shared TDLib helpers
    // ---------------------------------------------------------------------

    @Volatile var myUserId: Long = 0L
    @Volatile var savedMessagesChatId: Long = 0L

    fun isMyChat(chatId: Long): Boolean = chatId != 0L && (chatId == myUserId || chatId == savedMessagesChatId)

    fun savedChatId(): Long = if (savedMessagesChatId != 0L) savedMessagesChatId else myUserId

    fun ensureSavedMessagesChat(): Long {
        if (!ensureReady(20)) return 0L
        var uid = myUserId
        if (uid == 0L) {
            val me = cast<TdApi.User>(sendSync(TdApi.GetMe(), 15)) ?: return 0L
            uid = me.id
            myUserId = uid
        }
        if (savedMessagesChatId != 0L) return savedMessagesChatId

        val req = TdApi.CreatePrivateChat()
        req.userId = uid
        req.force = false
        val chat = cast<TdApi.Chat>(sendSync(req, 20))
        val cid = chat?.id ?: uid
        savedMessagesChatId = cid
        return cid
    }

    fun openChat(chatId: Long) {
        if (chatId == 0L) return
        val req = TdApi.OpenChat()
        req.chatId = chatId
        send(req, null)
    }

    fun closeChat(chatId: Long) {
        if (chatId == 0L) return
        val req = TdApi.CloseChat()
        req.chatId = chatId
        send(req, null)
    }

    /** Joined Telegram channel or group available to import as a TeleCloud folder. */
    data class JoinedChat(
        val chatId: Long,
        val title: String,
        val isChannel: Boolean,
        val isProtected: Boolean,
        val photoFileId: Int = 0,
        val photoLocalPath: String = "",
        val miniThumbBytes: ByteArray? = null
    )

    /**
     * Fetches all joined Telegram channels & groups (both Main and Archived chat lists).
     * Must be called on a background thread.
     */
    fun fetchJoinedChannelsAndGroups(): List<JoinedChat> {
        if (!ensureReady(20)) return emptyList()
        // Loop LoadChats until TDLib returns 404 (all chats loaded) so older/removed channels are never missed
        for (listType in listOf(TdApi.ChatListMain(), TdApi.ChatListArchive())) {
            for (i in 0 until 12) {
                val res = sendSync(TdApi.LoadChats(listType, 100), 12)
                if (res is TdApi.Error && res.code == 404) break
                if (res == null) break
            }
        }

        val ids = LinkedHashSet<Long>()
        cast<TdApi.Chats>(sendSync(TdApi.GetChats(TdApi.ChatListMain(), 500), 15))?.chatIds?.forEach { ids.add(it) }
        cast<TdApi.Chats>(sendSync(TdApi.GetChats(TdApi.ChatListArchive(), 250), 10))?.chatIds?.forEach { ids.add(it) }

        val out = mutableListOf<JoinedChat>()
        for (id in ids) {
            toJoinedChat(id)?.let { out.add(it) }
        }
        return out
    }

    /** Live TDLib search across local cache + Telegram servers for channels/groups (fixes removed channel re-import). */
    fun searchChannelsAndGroups(query: String): List<JoinedChat> {
        val q = query.trim()
        if (q.isEmpty() || !ensureReady(12)) return emptyList()
        val ids = LinkedHashSet<Long>()
        cast<TdApi.Chats>(sendSync(TdApi.SearchChats().apply { query = q; limit = 50 }, 10))?.chatIds?.forEach { ids.add(it) }
        cast<TdApi.Chats>(sendSync(TdApi.SearchChatsOnServer().apply { query = q; limit = 50 }, 10))?.chatIds?.forEach { ids.add(it) }
        val out = mutableListOf<JoinedChat>()
        for (id in ids) {
            toJoinedChat(id)?.let { out.add(it) }
        }
        return out
    }

    private fun toJoinedChat(id: Long): JoinedChat? {
        if (isMyChat(id)) return null
        val chat = cast<TdApi.Chat>(sendSync(TdApi.GetChat(id), 8)) ?: return null
        val title = chat.title?.trim().orEmpty()
        if (title.isEmpty()) return null
        val photoSmall = chat.photo?.small
        val photoId = photoSmall?.id ?: 0
        val photoPath = photoSmall?.local?.path?.takeIf { photoSmall.local.isDownloadingCompleted } ?: ""
        val mini = chat.photo?.minithumbnail?.data
        return when (val t = chat.type) {
            is TdApi.ChatTypeSupergroup -> JoinedChat(chat.id, title, isChannel = t.isChannel, isProtected = chat.hasProtectedContent, photoFileId = photoId, photoLocalPath = photoPath, miniThumbBytes = mini)
            is TdApi.ChatTypeBasicGroup -> JoinedChat(chat.id, title, isChannel = false, isProtected = chat.hasProtectedContent, photoFileId = photoId, photoLocalPath = photoPath, miniThumbBytes = mini)
            else -> null
        }
    }

    /**
     * Downloads a TDLib file synchronously with automatic file-reference refresh via GetMessage
     * if the initial file reference expired (common in channels/groups & restricted chats).
     */
    fun downloadFileBlocking(chatId: Long, messageId: Long, fileId: Int, timeoutSec: Long = 300): TdApi.File? {
        val first = cast<TdApi.File>(sendSync(TdApi.DownloadFile().apply {
            this.fileId = fileId
            this.priority = 32
            this.offset = 0
            this.limit = 0
            this.synchronous = true
        }, timeoutSec))
        if (first?.local?.isDownloadingCompleted == true && !first.local.path.isNullOrEmpty() && File(first.local.path).exists()) {
            return first
        }
        // Refresh message from server to get a fresh file reference & retry
        if (chatId != 0L && messageId != 0L) {
            val freshMsg = cast<TdApi.Message>(sendSync(TdApi.GetMessage(chatId, messageId), 20))
            val freshFileId = freshMsg?.let { Media.Item.fromMessage(it)?.mainFile()?.id }
            if (freshFileId != null && freshFileId != 0) {
                val retry = cast<TdApi.File>(sendSync(TdApi.DownloadFile().apply {
                    this.fileId = freshFileId
                    this.priority = 32
                    this.offset = 0
                    this.limit = 0
                    this.synchronous = true
                }, timeoutSec))
                if (retry?.local?.isDownloadingCompleted == true && !retry.local.path.isNullOrEmpty() && File(retry.local.path).exists()) {
                    return retry
                }
            }
        }
        return first
    }

    /**
     * Decode TDLib minithumbnail (raw JPEG bytes) to a Bitmap.
     * Very cheap — ideal for low-RAM folder/album previews.
     */
    private val miniByteCache = ConcurrentHashMap<Int, Bitmap>()
    fun minithumbnail(bytes: ByteArray?, maxDim: Int = 160): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val key = bytes.contentHashCode()
        miniByteCache[key]?.let { if (!it.isRecycled) return it }
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val out = if (bmp.width > maxDim && bmp.height > 0) {
                val sc = maxDim.toFloat() / bmp.width
                val scaled = Bitmap.createScaledBitmap(bmp, maxDim, (bmp.height * sc).toInt().coerceAtLeast(1), true)
                bmp.recycle()
                scaled
            } else bmp
            if (miniByteCache.size > 96) miniByteCache.clear()
            miniByteCache[key] = out
            out
        } catch (_: Exception) { null }
    }
}
