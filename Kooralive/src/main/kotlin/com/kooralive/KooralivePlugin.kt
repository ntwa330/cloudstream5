package com.kooralive
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
@CloudstreamPlugin
class KooralivePlugin : BasePlugin() {
    override fun load() { registerMainAPI(KooraliveProvider()) }
}
