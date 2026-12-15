package com.md.clouddrive

import android.content.Intent
import android.os.Bundle

/**
 * Category shortcut entry: opens FolderTabsActivity focused on one category
 * of Saved Messages (photos / videos / media / audio / archives / docs).
 */
class GalleryActivity : android.app.Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = Intent(this, FolderTabsActivity::class.java)
        i.putExtras(intent)
        startActivity(i)
        finish()
    }
}
