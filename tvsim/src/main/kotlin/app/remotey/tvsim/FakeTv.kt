package app.remotey.tvsim

/**
 * A pretend TV that speaks a brand's real protocol on localhost.
 *
 * Unit tests run drivers against it on random ports; `./gradlew :tvsim:run` starts all of them on
 * their real ports so the app in an emulator can connect to `10.0.2.2`.
 */
interface FakeTv : AutoCloseable {
    val name: String

    /** What the TV shows and has received, for printing: a label and its value. Lists only grow. */
    val activity: Map<String, Any?>

    /** Things a person at the TV could do, by the name typed into the running simulator. */
    val actions: Map<String, () -> Unit> get() = emptyMap()

    /** Starts listening. Returns once the ports are open. */
    fun start()
}
