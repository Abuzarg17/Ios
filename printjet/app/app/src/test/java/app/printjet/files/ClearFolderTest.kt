package app.printjet.files

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClearFolderTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun severalCanClearTheSameFolderAtOnce() {
        val threads = 4
        val pool = Executors.newFixedThreadPool(threads)
        val together = CyclicBarrier(threads)
        try {
            repeat(500) { round ->
                val folder = File(temporary.root, "$round")
                repeat(3) { File(folder, "part $it").apply { mkdirs() }.resolve("page").writeText("x") }
                pool.invokeAll(List(threads) { Callable { together.await(); clearFolder(folder) } }).forEach { it.get() }
                assertFalse(folder.exists())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
