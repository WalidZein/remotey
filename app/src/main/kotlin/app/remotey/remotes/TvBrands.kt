package app.remotey.remotes

import app.remotey.core.TvBrand
import app.remotey.remotes.firetv.FireTv
import app.remotey.remotes.googletv.GoogleTv
import app.remotey.remotes.lg.LgTv
import app.remotey.remotes.roku.RokuTv
import app.remotey.remotes.samsung.SamsungTv

/** Every kind of TV the app supports. Add new brands here. */
object TvBrands {
    val all: List<TvBrand> = listOf(RokuTv, FireTv, GoogleTv, SamsungTv, LgTv)

    fun byId(id: String): TvBrand? = all.find { it.id == id }
}
