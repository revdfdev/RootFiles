package com.rootfiles.app.ui

import android.os.Bundle
import android.view.View
import com.rootfiles.app.databinding.ActivityPageBinding

/** A screen with a back arrow, a title and one body view. */
abstract class PageActivity : BaseActivity() {
    protected lateinit var page: ActivityPageBinding

    protected fun setPage(savedInstanceState: Bundle?, title: String, body: View?) {
        page = ActivityPageBinding.inflate(layoutInflater)
        setContentView(page.root)
        page.toolbar.title = title
        page.toolbar.setNavigationIcon(com.rootfiles.app.R.drawable.ic_back)
        page.toolbar.navigationContentDescription = "Back"
        page.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        body?.let { page.body.addView(it) }
        fitSystemBars(page.root, page.appBar, page.body)
    }
}
