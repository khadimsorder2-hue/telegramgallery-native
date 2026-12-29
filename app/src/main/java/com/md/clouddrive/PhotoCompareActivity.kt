package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import com.bumptech.glide.Glide
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Dual-Pane Interactive Side-by-Side Photo Compare (v27.0):
 * Compare 2 shots with independent pinch-to-zoom, live resolution & byte size badges,
 * and 1-tap Keep A / Keep B (deletes the weaker shot) / Keep Both.
 */
class PhotoCompareActivity : AppCompatActivity() {

    private lateinit var imgA: ZoomImageView
    private lateinit var imgB: ZoomImageView
    private lateinit var badgeA: TextView
    private lateinit var badgeB: TextView

    private var chatA = 0L
    private var msgA = 0L
    private var chatB = 0L
    private var msgB = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        setContentView(R.layout.activity_photo_compare)
        window.statusBarColor = Color.parseColor("#05080F")
        window.navigationBarColor = Color.parseColor("#05080F")

        chatA = intent.getLongExtra("chatA", 0L)
        msgA = intent.getLongExtra("msgA", 0L)
        chatB = intent.getLongExtra("chatB", 0L)
        msgB = intent.getLongExtra("msgB", 0L)

        imgA = findViewById(R.id.cmpImageA)
        imgB = findViewById(R.id.cmpImageB)
        badgeA = findViewById(R.id.cmpBadgeA)
        badgeB = findViewById(R.id.cmpBadgeB)

        findViewById<ImageButton>(R.id.cmpBackBtn).setOnClickListener { finish() }
        findViewById<AppCompatButton>(R.id.cmpKeepBothBtn).setOnClickListener { finish() }

        findViewById<AppCompatButton>(R.id.cmpKeepABtn).setOnClickListener {
            confirmDeleteOther("Keep Photo A?", "Delete Photo B from this cloud folder?", chatB, msgB)
        }
        findViewById<AppCompatButton>(R.id.cmpKeepBBtn).setOnClickListener {
            confirmDeleteOther("Keep Photo B?", "Delete Photo A from this cloud folder?", chatA, msgA)
        }

        loadPhotoIntoPane(chatA, msgA, "A", imgA, badgeA)
        loadPhotoIntoPane(chatB, msgB, "B", imgB, badgeB)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
    }

    private fun loadPhotoIntoPane(
        chatId: Long,
        msgId: Long,
        label: String,
        target: ZoomImageView,
        badge: TextView
    ) {
        Thread {
            val msg = Td.cast<TdApi.Message>(Td.sendSync(TdApi.GetMessage(chatId, msgId), 15))
            val item = msg?.let { Media.Item.fromMessage(it) }
            if (item == null) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) badge.text = "$label  •  Unavailable"
                }
                return@Thread
            }
            FileResolver.download(this, chatId, item) { path ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!path.isNullOrEmpty() && File(path).exists()) {
                        val f = File(path)
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        try { BitmapFactory.decodeFile(path, opts) } catch (_: Exception) {}
                        val dim = if (opts.outWidth > 0 && opts.outHeight > 0) "${opts.outWidth}×${opts.outHeight}" else ""
                        val sz = Media.formatBytes(f.length())
                        badge.text = if (dim.isNotEmpty()) "$label  •  $dim  •  $sz" else "$label  •  $sz"
                        Glide.with(this).load(f).into(target)
                    } else {
                        badge.text = "$label  •  Could not load"
                    }
                }
            }
        }.start()
    }

    private fun confirmDeleteOther(title: String, msg: String, targetChat: Long, targetMsg: Long) {
        if (targetChat == 0L || targetMsg == 0L) {
            finish()
            return
        }
        PremiumSheet.showConfirm(this, title, msg, "🗑️", "Delete Other", isDanger = true) {
            Thread {
                val res = Td.sendSync(TdApi.DeleteMessages().apply {
                    chatId = targetChat
                    messageIds = longArrayOf(targetMsg)
                    revoke = true
                }, 15)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (res is TdApi.Error) {
                        PremiumToast.make(this, res.message ?: getString(R.string.err_td), Toast.LENGTH_SHORT).show()
                    } else {
                        PremiumToast.make(this, "Kept best shot ✨", Toast.LENGTH_SHORT).show()
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            }.start()
        }
    }

    companion object {
        fun open(ctx: Context, chatA: Long, msgA: Long, chatB: Long, msgB: Long) {
            ctx.startActivity(Intent(ctx, PhotoCompareActivity::class.java).apply {
                putExtra("chatA", chatA)
                putExtra("msgA", msgA)
                putExtra("chatB", chatB)
                putExtra("msgB", msgB)
            })
        }
    }
}
