package okio

import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Test

class FileHandleConcurrentAppendTest {
  @Test
  fun readsPreserveEveryReportedByteDuringAppend() {
    // Four independent spools, each with one appender and four readers.
    val executor = Executors.newFixedThreadPool(20)
    val directories = List(4) { Files.createTempDirectory("okio-concurrent-append-") }
    try {
      val futures = directories.flatMap { directory ->
        val file = directory.resolve("spool").toOkioPath()
        FileSystem.SYSTEM.write(file) { writeByte(1) }
        val published = AtomicLong(1)
        val start = CyclicBarrier(5)
        val writer = executor.submit(
          Callable {
            FileSystem.SYSTEM.openReadWrite(file).use { handle ->
              start.await(30, TimeUnit.SECONDS)
              val chunk = ByteArray(64)
              repeat(10_000) { iteration ->
                val offset = 1L + iteration * chunk.size
                for (index in chunk.indices) chunk[index] = ((offset + index) % 251 + 1).toByte()
                handle.write(offset, chunk, 0, chunk.size)
                published.set(offset + chunk.size)
              }
            }
          },
        )
        val readers = List(4) {
          executor.submit(
            Callable {
              FileSystem.SYSTEM.openReadOnly(file).use { handle ->
                start.await(30, TimeUnit.SECONDS)
                val destination = ByteArray(8198)
                repeat(10_000) { iteration ->
                  destination.fill(0)
                  val offset = maxOf(0L, published.get() - 32)
                  val count = handle.read(offset, destination, 3, 8192)
                  assertTrue(count in 1..8192, "count=$count at offset=$offset, iteration=$iteration")
                  for (index in 0 until count) {
                    assertEquals(
                      ((offset + index) % 251 + 1).toByte(),
                      destination[index + 3],
                      "offset=$offset, index=$index, count=$count, iteration=$iteration",
                    )
                  }
                  for (index in 0 until 3) assertEquals(0.toByte(), destination[index])
                  for (index in count + 3 until destination.size) assertEquals(0.toByte(), destination[index])
                }
              }
            },
          )
        }
        listOf(writer) + readers
      }
      futures.forEach { it.get(30, TimeUnit.SECONDS) }
    } finally {
      executor.shutdownNow()
      assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
      directories.forEach { directory ->
        Files.deleteIfExists(directory.resolve("spool"))
        Files.delete(directory)
      }
    }
  }
}
