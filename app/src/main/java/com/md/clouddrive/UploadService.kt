package com.md.clouddrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.DocumentsContract
import android.util.Log
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream

/**
 * Foreground service that uploads picked media to a Telegram chat via TDLib.
 * Data flows ONLY to Telegram servers.
 */
class UploadService : Service() {

    companion object {
        const val CH = "upload"
        fun start(context: Context, uris: ArrayList<Uri>, chatId: Long) {
            val i = Intent(context, UploadService::class.java)
            i.putParcelableArrayListExtra("uris", uris)
            i.putExtra("chatId", chatId)
            context.startForegroundService(i)
        }
    }

    private var chatId = 0L
    private var done = 0
    private var total = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uris = intent?.getParcelableArrayListExtra<Uri>("uris") ?: arrayListOf()
        chatId = intent?.getLongExtra("chatId", 0L) ?: 0L
        total = uris.size

        createChannel()
        startForeground(1, buildNotification())

        Thread {
            for (uri in uris) {
                uploadOne(uri)
                done++
                notifyProgress()
            }
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    private fun uploadOne(uri: Uri) {
        try {
            val resolver = contentResolver
            val name = queryName(uri) ?: "file_${System.currentTimeMillis()}"
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val tmp = File(cacheDir, name)
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            } ?: return

            val isImage = mime.startsWith("image/") && mime != "image/gif"
            val msg: TdApi.InputMessageContent = if (isImage) {
                val inputPhoto = TdApi.InputPhoto()
                inputPhoto.photo = TdApi.InputFileLocal(tmp.absolutePath)
                val content = TdApi.InputMessagePhoto()
                content.photo = inputPhoto
                content
            } else {
                val inputDoc = TdApi.InputDocument()
                inputDoc.document = TdApi.InputFileLocal(tmp.absolutePath)
                val content = TdApi.InputMessageDocument()
                content.document = inputDoc
                content
            }
            val send = TdApi.SendMessage()
            send.chatId = chatId
            send.inputMessageContent = msg
            val res = Td.sendSync(send, 120)
            if (res is TdApi.Error) Log.e("UploadService", "send failed: ${res.message}")
            tmp.delete()
        } catch (e: Exception) {
            Log.e("UploadService", "upload failed", e)
        }
    }

    private fun queryName(uri: Uri): String? = try {
        var name: String? = null
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx)
                if (name == null) {
                    val oi = c.getColumnIndex("_display_name")
                    if (oi >= 0) name = c.getString(oi)
                }
            }
        }
        name ?: uri.lastPathSegment
    } catch (e: Exception) { null }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, getString(R.string.uploading), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val b = if (android.os.Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CH) else Notification.Builder(this)
        return b
            .setContentTitle(getString(R.string.uploading))
            .setContentText(getString(R.string.counter, done + 1, total))
            .setSmallIcon(R.drawable.ic_upload)
            .setOngoing(true)
            .setProgress(total, done, false)
            .build()
    }

    private fun notifyProgress() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(1, buildNotification())
    }
}
