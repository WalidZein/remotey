package app.remotey.tvsim

import app.remotey.tvsim.firetv.FakeFireTv
import app.remotey.tvsim.googletv.FakeGoogleTv
import app.remotey.tvsim.lg.FakeLg
import app.remotey.tvsim.roku.FakeRoku
import app.remotey.tvsim.samsung.FakeSamsung
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.concurrent.thread

/**
 * Starts every simulated TV, or only the ones named as arguments: `--args="roku lg"`.
 *
 * Prints what each TV shows and receives. Typing `lg deny` or `firetv idle` makes that TV do
 * something; a TV's name alone lists what it can do.
 */
fun main(args: Array<String>) {
    val available = mapOf(
        "roku" to ::FakeRoku,
        "firetv" to ::FakeFireTv,
        "googletv" to ::FakeGoogleTv,
        "samsung" to ::FakeSamsung,
        "lg" to ::FakeLg,
    )
    val running = available.filterKeys { args.isEmpty() || it in args }.mapValues { (_, create) -> create() }
    running.forEach { (id, tv) ->
        tv.start()
        report(id, "${tv.name} is on")
    }
    Runtime.getRuntime().addShutdownHook(Thread { running.values.forEach { it.close() } })
    thread(isDaemon = true) { generateSequence(::readlnOrNull).forEach { act(running, it.trim().split(' ')) } }

    val printed = running.mapValues { (_, tv) -> tv.activity.mapValues { (_, value) -> copy(value) }.toMutableMap() }
    while (true) {
        Thread.sleep(REFRESH_MS)
        running.forEach { (id, tv) ->
            tv.activity.forEach { (label, current) ->
                val before = printed.getValue(id).put(label, copy(current))
                if (current is List<*>) {
                    current.drop((before as List<*>).size).forEach { report(id, "$label: $it") }
                } else if (current != before) {
                    report(id, "$label: ${current ?: "-"}")
                }
            }
        }
    }
}

private const val REFRESH_MS = 20L

/** The live lists keep growing, so comparing needs a copy. */
private fun copy(value: Any?): Any? = if (value is List<*>) value.toList() else value

private fun report(id: String, message: String) =
    println("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $id $message")

private fun act(running: Map<String, FakeTv>, words: List<String>) {
    val tv = running[words.first()] ?: return println("Running: ${running.keys.joinToString()}")
    val action = tv.actions[words.getOrNull(1)] ?: return println("${words.first()} can: ${tv.actions.keys.joinToString()}")
    action()
    report(words.first(), "did: ${words[1]}")
}
