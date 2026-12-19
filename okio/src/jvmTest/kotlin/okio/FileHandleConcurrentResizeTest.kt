package okio

import java.nio.file.Files
import java.nio.file.Path as NioPath
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.FileSystem.Companion.asOkioFileSystem
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Test

class FileHandleConcurrentResizeTest {
  @Test
  fun systemResizeAndRead() = checkConcurrentResize(FileSystem.SYSTEM, ResizeOverlap.READ)

  @Test
  fun systemResizeAndWrite() = checkConcurrentResize(FileSystem.SYSTEM, ResizeOverlap.WRITE)

  @Test
  fun systemResizeAndResize() = checkConcurrentResize(FileSystem.SYSTEM, ResizeOverlap.RESIZE)

  @Test
  fun nioResizeAndRead() {
    WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024).use {
      checkConcurrentResize(it.asOkioFileSystem(), ResizeOverlap.READ)
    }
  }

  @Test
  fun nioResizeAndWrite() {
    WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024).use {
      checkConcurrentResize(it.asOkioFileSystem(), ResizeOverlap.WRITE)
    }
  }

  @Test
  fun nioResizeAndResize() {
    WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024).use {
      checkConcurrentResize(it.asOkioFileSystem(), ResizeOverlap.RESIZE)
    }
  }
}

private enum class ResizeOverlap { READ, WRITE, RESIZE }

private fun checkConcurrentResize(fs: FileSystem, overlap: ResizeOverlap) {
  // Four independent files bound storage to less than 100 KiB, with two callers per handle.
  val executor = Executors.newFixedThreadPool(8)
  val completed = ExecutorCompletionService<Unit>(executor)
  val futures = mutableListOf<Future<Unit>>()
  val directories = mutableListOf<NioPath>()
  val handles = mutableListOf<FileHandle>()
  val prefix = ByteArray(31) { (it + 1).toByte() }
  val patch = ByteArray(17) { (it + 101).toByte() }
  val grownSize = 24_593
  try {
    repeat(4) {
      val directory = Files.createTempDirectory("okio-concurrent-resize-")
      directories.add(directory)
      val handle = fs.openReadWrite(directory.resolve("data").toOkioPath())
      handles += handle
      val start = CyclicBarrier(2)
      val finish = CyclicBarrier(2)
      futures += completed.submit(
        Callable {
          // Each round needs the previous round's two calls to finish before resetting this file.
          repeat(1_000) { iteration ->
            handle.resize(0L)
            handle.write(0L, prefix, 0, prefix.size)
            start.await(30, TimeUnit.SECONDS)
            handle.resize(grownSize.toLong())
            finish.await(30, TimeUnit.SECONDS)

            val actual = handle.source().buffer().use { it.readByteArray() }
            val expected = when (overlap) {
              ResizeOverlap.READ -> prefix.copyOf(grownSize)
              ResizeOverlap.WRITE -> prefix.copyOf(grownSize).also { patch.copyInto(it, 7) }
              ResizeOverlap.RESIZE -> when (actual.size) {
                17 -> prefix.copyOf(17)
                else -> prefix.copyOf(17).copyOf(grownSize)
              }
            }
            assertContentEquals(expected, actual, "$overlap at iteration $iteration")
            assertEquals(expected.size.toLong(), handle.size())
            assertEquals(-1, handle.read(expected.size.toLong(), ByteArray(1), 0, 1))
          }
        },
      )
      futures += completed.submit(
        Callable {
          repeat(1_000) { iteration ->
            start.await(30, TimeUnit.SECONDS)
            when (overlap) {
              ResizeOverlap.READ -> {
                val actual = ByteArray(14) { -1 }
                val count = handle.read(27L, actual, 1, 12)
                assertTrue(count in 1..12, "Read count $count at iteration $iteration")
                val expected = ByteArray(14) { -1 }
                prefix.copyInto(expected, 1, 27, 27 + min(count, 4))
                if (count > 4) expected.fill(0, 5, count + 1)
                assertContentEquals(expected, actual, "Read contents at iteration $iteration")
              }
              ResizeOverlap.WRITE -> handle.write(7L, patch, 0, patch.size)
              ResizeOverlap.RESIZE -> handle.resize(17L)
            }
            finish.await(30, TimeUnit.SECONDS)
          }
        },
      )
    }
    repeat(futures.size) {
      assertNotNull(completed.poll(30, TimeUnit.SECONDS), "Concurrent resize callers did not finish").get()
    }
  } finally {
    futures.forEach { it.cancel(true) }
    executor.shutdownNow()
    try {
      assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS), "Concurrent resize callers did not exit")
    } finally {
      try {
        handles.forEach { it.close() }
      } finally {
        directories.forEach {
          Files.deleteIfExists(it.resolve("data"))
          Files.delete(it)
        }
      }
    }
  }
}
