package com.aniwatch

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class AniWatchPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AniWatchProvider())
    }
}
