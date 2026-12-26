package com.mactidar.mail

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.mactidar.mail.ui.MailActivityContent

/** A FragmentActivity because the fingerprint prompt needs one. */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        // Mail is never written into Android's saved state, so there is nothing to restore.
        super.onCreate(null)
        val graph = (application as MailApplication).graph
        graph.activity = this
        setContent { MailActivityContent(graph, this) }
    }

    override fun onDestroy() {
        (application as MailApplication).graph.run { if (activity === this@MainActivity) activity = null }
        super.onDestroy()
    }
}
