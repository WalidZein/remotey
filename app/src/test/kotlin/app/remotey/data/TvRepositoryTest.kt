package app.remotey.data

import app.remotey.MemoryDataStore
import app.remotey.testTv
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvRepositoryTest {

    private val repository = TvRepository(MemoryDataStore())

    @Test
    fun `the TV used last comes first`() = runTest {
        repository.markUsed(testTv("a"), now = 1)
        repository.markUsed(testTv("b"), now = 2)
        repository.markUsed("test:a", now = 3)

        assertEquals(listOf("test:a", "test:b"), repository.tvs.first().map { it.id })
    }

    @Test
    fun `a TV that moved keeps its name and shortcuts`() = runTest {
        repository.markUsed(testTv("a"), now = 1)
        repository.rename("test:a", " Bedroom ")
        repository.updateFavoriteApps("test:a") { listOf(SavedApp("12", "Netflix")) }

        repository.refresh(testTv("a", name = "New name", host = "192.168.1.99"))

        val tv = repository.get("test:a")!!
        assertEquals("Bedroom", tv.name)
        assertEquals("192.168.1.99", tv.host)
        assertEquals("Netflix", tv.favoriteApps!!.single().name)
    }

    @Test
    fun `an empty name goes back to the TV's own name`() = runTest {
        repository.markUsed(testTv("a"), now = 1)
        repository.rename("test:a", "Bedroom")
        repository.rename("test:a", "  ")
        assertEquals("Living Room", repository.get("test:a")!!.name)
    }

    @Test
    fun `TVs that were only seen are not saved`() = runTest {
        repository.refresh(testTv("stranger"))
        assertEquals(emptyList<SavedTv>(), repository.tvs.first())
    }

    @Test
    fun `forgetting a TV removes only its own pairing`() = runTest {
        repository.markUsed(testTv("a"), now = 1)
        repository.markUsed(testTv("b"), now = 2)
        repository.credentials("test:a").set("token", "secret")
        repository.credentials("test:b").set("token", "keep")

        repository.forget("test:a")

        assertNull(repository.get("test:a"))
        assertNull(repository.credentials("test:a").get("token"))
        assertEquals("keep", repository.credentials("test:b").get("token"))
    }
}
