package com.aniwatch

import android.content.Context
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class AniWatchPlugin : BasePlugin() {
    override fun load(context: Context) {
        registerMainAPI(AniWatchProvider())
    }
}
