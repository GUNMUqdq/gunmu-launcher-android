package com.tungsten.fcl.activity

import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.tungsten.fcl.R
import com.tungsten.fcl.util.AuthorConfig
import com.tungsten.fcllibrary.component.FCLActivity

/**
 * 棍木启动器 · 作者专属控制台：修改启动器标题、副标题、版本号显示、作者名、公告与口令。
 */
class AuthorActivity : FCLActivity() {
    private lateinit var etTitle: EditText
    private lateinit var etSubtitle: EditText
    private lateinit var etVersion: EditText
    private lateinit var etAuthor: EditText
    private lateinit var etAnnTitle: EditText
    private lateinit var etAnnContent: EditText
    private lateinit var etCode: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_author)

        etTitle = findViewById(R.id.author_et_title)
        etSubtitle = findViewById(R.id.author_et_subtitle)
        etVersion = findViewById(R.id.author_et_version)
        etAuthor = findViewById(R.id.author_et_author)
        etAnnTitle = findViewById(R.id.author_et_ann_title)
        etAnnContent = findViewById(R.id.author_et_ann_content)
        etCode = findViewById(R.id.author_et_code)

        findViewById<TextView>(R.id.author_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.author_reset).setOnClickListener {
            AuthorConfig.reset(this)
            fill()
            Toast.makeText(this, R.string.author_reset_done, Toast.LENGTH_SHORT).show()
        }
        findViewById<TextView>(R.id.author_save).setOnClickListener {
            AuthorConfig.save(this, etTitle.text.toString(), "title")
            AuthorConfig.save(this, etSubtitle.text.toString(), "subtitle")
            AuthorConfig.save(this, etVersion.text.toString(), "version")
            AuthorConfig.save(this, etAuthor.text.toString(), "author")
            AuthorConfig.save(this, etAnnTitle.text.toString(), "ann_title")
            AuthorConfig.save(this, etAnnContent.text.toString(), "ann_content")
            AuthorConfig.save(this, etCode.text.toString(), "code")
            Toast.makeText(this, R.string.author_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
        fill()
    }

    private fun fill() {
        etTitle.setText(AuthorConfig.raw(this, "title", ""))
        etSubtitle.setText(AuthorConfig.raw(this, "subtitle", ""))
        etVersion.setText(AuthorConfig.raw(this, "version", ""))
        etAuthor.setText(AuthorConfig.raw(this, "author", ""))
        etAnnTitle.setText(AuthorConfig.raw(this, "ann_title", ""))
        etAnnContent.setText(AuthorConfig.raw(this, "ann_content", ""))
        etCode.setText(AuthorConfig.raw(this, "code", AuthorConfig.DEFAULT_CODE))
        // 空值显示默认提示，避免看起来像没保存
        etTitle.hint = AuthorConfig.title(this)
        etSubtitle.hint = AuthorConfig.subtitle(this)
        etVersion.hint = AuthorConfig.version(this)
        etAuthor.hint = AuthorConfig.author(this)
        etAnnTitle.hint = AuthorConfig.announcementTitle(this)
        etAnnContent.hint = AuthorConfig.announcementContent(this)
        etCode.hint = AuthorConfig.DEFAULT_CODE
    }
}
