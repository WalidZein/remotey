package app.remotey

import android.app.Application

class RemoteyApp : Application() {
    val container by lazy { AppContainer(this) }
}
