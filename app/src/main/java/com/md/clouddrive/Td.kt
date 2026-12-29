package com.md.clouddrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Single TDLib client wrapper for the whole app.
 * All network traffic goes ONLY to Telegram servers (TDLib handles that).
 */
object Td {

    const val API_ID = 36563185
    const val API_HASH = "91e8ee822735ddb3cd39486fabf42c9e"
    const val APP_VERSION = "34.5"
    const val DEVICE_MODEL = "Android"

    @Volatile var client: Client? = null
        private set

    val mainHandler = Handler(Looper.getMainLooper())

    private val updateHandlers = mutableListOf<(TdApi.Object) -> Unit>()

    /** Multi-registry of file download progress listeners (activities add/remove). */
    private val fileListeners = java.util.concurrent.CopyOnWriteArrayList<(TdApi.File) -> Unit>()

    fun addFileListener(l: (TdApi.File) -> Unit) { fileListeners.add(l) }
    fun removeFileListener(l: (TdApi.File) -> Unit) { fileListeners.remove(l) }

    class TdFuture {
        @Volatile var result: TdApi.Object? = null
        val latch = CountDownLatch(1)
        fun await(timeoutSec: Long = 30): TdApi.Object {
            latch.await(timeoutSec, TimeUnit.SECONDS)
            @Suppress("UNCHECKED_CAST")
            return result ?: TdApi.Error().also { it.code = -1; it.message = "timeout" }
        }
    }

    @Volatile private var params: TdApi.SetTdlibParameters? = null
    @Volatile var hasSession = false
        private set

    fun init(context: Context) {
        if (client != null) return
        synchronized(this) {
            if (client != null) return
            val p = TdApi.SetTdlibParameters()
            p.useTestDc = false
            p.databaseDirectory = File(context.getDir("tdlib", Context.MODE_PRIVATE), "db").absolutePath
            p.filesDirectory = File(context.getDir("tdlib", Context.MODE_PRIVATE), "files").absolutePath
            p.databaseEncryptionKey = ByteArray(0)
            p.useFileDatabase = true
            p.useChatInfoDatabase = true
            p.useMessageDatabase = true
            p.useSecretChats = false
            p.apiId = API_ID
            p.apiHash = API_HASH
            p.systemLanguageCode = "en"
            p.deviceModel = DEVICE_MODEL
            p.applicationVersion = APP_VERSION
            params = p

            client = Client.create({ obj -> dispatchUpdate(obj) }, null, null)
            client?.send(TdApi.SetLogVerbosityLevel(1), null)
        }
    }

    fun destroy() {
        synchronized(this) {
            client?.send(TdApi.Close(), null)
            client = null
            hasSession = false
        }
    }

    private fun dispatchUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateAuthorizationState) {
            val st = obj.authorizationState
            if (st is TdApi.AuthorizationStateWaitTdlibParameters) {
                client?.send(params ?: return, null)
            }
            if (st is TdApi.AuthorizationStateReady) hasSession = true
        }
        if (obj is TdApi.UpdateFile) {
            for (l in fileListeners) l(obj.file)
        }
        val hs: List<(TdApi.Object) -> Unit>
        synchronized(updateHandlers) { hs = updateHandlers.toList() }
        mainHandler.post { for (h in hs) h(obj) }
    }

    fun addUpdateHandler(h: (TdApi.Object) -> Unit) {
        synchronized(updateHandlers) { updateHandlers.add(h) }
    }

    fun removeUpdateHandler(h: (TdApi.Object) -> Unit) {
        synchronized(updateHandlers) { updateHandlers.remove(h) }
    }

    /** Send a TDLib request; callback on main thread. */
    fun send(f: TdApi.Function<*>, onResult: ((TdApi.Object) -> Unit)? = null) {
        val c = client
        if (c == null) {
            onResult?.let { it(TdApi.Error().also { e -> e.code = -2; e.message = "not initialized" }) }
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

    /** Own user id (0 until authorized). */
    @Volatile var myUserId: Long = 0L

    fun isMyChat(chatId: Long): Boolean = chatId == myUserId

    /** Saved Messages chat id == own user id. */
    fun savedChatId(): Long = myUserId

    /**
     * Decode TDLib minithumbnail (raw JPEG bytes) to a Bitmap.
     * Very cheap — ideal for low-RAM folder/album previews.
     */
    private val miniByteCache = ConcurrentHashMap<Int, Bitmap>()
    fun minithumbnail(bytes: ByteArray?, maxDim: Int = 160): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val key = bytes.size * 31 + bytes.first()
        miniByteCache[key]?.let { return it }
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null && bmp.width > maxDim) {
                val sc = maxDim.toFloat() / bmp.width
                val scaled = Bitmap.createScaledBitmap(bmp, maxDim, (bmp.height * sc).toInt(), true)
                bmp.recycle()
                if (miniByteCache.size > 64) miniByteCache.clear()
                miniByteCache[key] = scaled
                scaled
            } else bmp
        } catch (e: Exception) { null }
    }
}
