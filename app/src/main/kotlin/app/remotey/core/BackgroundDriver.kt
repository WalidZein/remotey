package app.remotey.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runs all of [driver] on [dispatcher], so that no driver can touch the network on the main
 * thread, not even by closing a TLS socket, which Android answers by crashing the app.
 *
 * Give it a dispatcher that runs one thing at a time: drivers may then treat their own fields as
 * if only one thread used them.
 */
class BackgroundDriver(
    private val driver: RemoteDriver,
    private val dispatcher: CoroutineDispatcher,
) : RemoteDriver {
    override val state get() = driver.state
    override val textBox get() = driver.textBox
    override suspend fun connect(intent: ConnectIntent) = withContext(dispatcher) { driver.connect(intent) }
    override suspend fun submitPairingCode(code: String) = withContext(dispatcher) { driver.submitPairingCode(code) }
    override suspend fun disconnect() = withContext(dispatcher) { driver.disconnect() }
    override suspend fun send(command: RemoteCommand) = withContext(dispatcher) { driver.send(command) }
    override suspend fun installedApps() = withContext(dispatcher) { driver.installedApps() }
    override suspend fun appIcon(app: TvApp) = withContext(dispatcher) { driver.appIcon(app) }
}
