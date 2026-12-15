package com.md.clouddrive

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.drinkless.tdlib.TdApi

/**
 * Folder list — each "folder" is a Saved Messages album-channel in the user's
 * own Telegram account. Everything stays inside Telegram.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var adapter: FolderAdapter
    private val folders = mutableListOf<Folder>()
    private var me: TdApi.User? = null

    data class Folder(
        val chatId: Long,
        val title: String,
        var photoPath: String?,
        var count: Int
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))

        val recycler = findViewById<RecyclerView>(R.id.folderRecycler)
        adapter = FolderAdapter()
        recycler.layoutManager = GridLayoutManager(this, 2)
        recycler.adapter = adapter

        findViewById<Button>(R.id.uploadBtn).setOnClickListener { pickAndUploadToSaved() }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener { showSettings() }

        Td.init(applicationContext)
        Td.addUpdateHandler(::onUpdate)
        loadFolders()
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeUpdateHandler(::onUpdate)
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateNewMessage && obj.message.isOutgoing) {
            // refresh counts when an upload completes
            loadFolders()
        }
    }

    private fun loadFolders() {
        Thread {
            // "Saved Messages" chat id is the own user id
            val meObj = Td.sendSync(TdApi.GetMe())
            val meUser = Td.cast<TdApi.User>(meObj)
            if (meUser == null) {
                runOnUiThread { Toast.makeText(this, R.string.err_td, Toast.LENGTH_SHORT).show() }
                return@Thread
            }
            me = meUser
            val chatObj = Td.sendSync(TdApi.CreatePrivateChat(meUser.id, false))
            val chat = Td.cast<TdApi.Chat>(chatObj) ?: return@Thread

            // count photo+video messages in Saved Messages
            val cnt = TdApi.GetChatMessageCount()
            cnt.chatId = chat.id
            cnt.filter = TdApi.SearchMessagesFilterPhotoAndVideo()
            cnt.returnLocal = false
            val countRes = Td.cast<TdApi.Count>(Td.sendSync(cnt))
            val count = countRes?.count ?: 0

            val photo = chat.photo?.minithumbnail
            val folder = Folder(chat.id, getString(R.string.saved_messages), null, count)
            runOnUiThread {
                folders.clear()
                folders.add(folder)
                adapter.notifyDataSetChanged()
                title = "${getString(R.string.app_name)} — ${meUser.firstName}"
            }
        }.start()
    }

    private fun createFolder() {
        val input = EditText(this).apply { hint = getString(R.string.folder_name_hint) }
        AlertDialog.Builder(this)
            .setTitle(R.string.new_folder)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                Toast.makeText(this, R.string.folder_note, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickAndUploadToSaved() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            setType("image/*")
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        }
        startActivityForResult(Intent.createChooser(intent, getString(R.string.pick_media)), 2001)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2001 && resultCode == RESULT_OK) {
            val uris = data?.clipData?.let { cd -> (0 until cd.itemCount).map { cd.getItemAt(it).uri } } ?: listOf(data?.data).filterNotNull()
            if (uris.isNotEmpty()) startUpload(uris, savedChatId())
        }
    }

    private fun savedChatId(): Long = folders.firstOrNull()?.chatId ?: me?.id ?: 0L

    private fun startUpload(uris: List<Uri>, chatId: Long) {
        UploadService.start(this, ArrayList(uris), chatId)
    }

    private fun showSettings() {
        val items = arrayOf(getString(R.string.settings_logout))
        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setItems(items) { _, _ -> logout() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun logout() {
        AlertDialog.Builder(this)
            .setMessage(R.string.logout_confirm)
            .setPositiveButton(R.string.ok) { _, _ ->
                Td.send(TdApi.LogOut()) { }
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Adapter ----
    inner class FolderAdapter : RecyclerView.Adapter<FolderAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.folderTitle)
            val count: TextView = v.findViewById(R.id.folderCount)
            val icon: ImageView = v.findViewById(R.id.folderIcon)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(layoutInflater.inflate(R.layout.item_folder, parent, false))

        override fun getItemCount() = folders.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = folders[position]
            holder.title.text = f.title
            holder.count.text = getString(R.string.items_count, f.count)
            holder.icon.setImageResource(R.drawable.ic_folder)
            holder.itemView.setOnClickListener {
                startActivity(Intent(this@MainActivity, GalleryActivity::class.java).apply {
                    putExtra("chatId", f.chatId)
                    putExtra("title", f.title)
                })
            }
        }
    }
}
