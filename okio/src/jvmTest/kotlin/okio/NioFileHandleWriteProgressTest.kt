package okio

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path as NioPath
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import okio.FileSystem.Companion.asOkioFileSystem
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Test

class NioFileHandleWriteProgressTest {
  @Test
  fun shortWritesCompleteFileGrowth() {
    val prefix = byteArrayOf(21, 42, 63)
    val size = 8_209
    val expected = prefix.copyOf(size)
    withFile(prefix) { file ->
      WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024).use { nio ->
        val fs = nio.asOkioFileSystem()
        val path = file.toOkioPath()
        fs.openReadWrite(path, mustExist = true).use { writer ->
          writer.resize(size.toLong())
          assertEquals(size.toLong(), writer.size(), "Open handle size after short writes")
        }

        fs.openReadOnly(path).use { reader ->
          assertEquals(size.toLong(), reader.size(), "File size after close and reopen")
          val actual = reader.source().buffer().use { it.readByteArray() }
          assertContentEquals(expected, actual, "Original prefix and every new zero byte after reopen")
          assertEquals(-1, reader.read(size.toLong(), ByteArray(1), 0, 1), "EOF at the requested length")
        }
      }
    }
  }

  @Test
  fun zeroWriteReportsGrowthTargetAndOffset() {
    val prefix = byteArrayOf(21, 42, 63)
    val size = 8_209L
    withFile(prefix) { file ->
      WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024, writeBudget = 2L).use { nio ->
        val fs = nio.asOkioFileSystem()
        val path = file.toOkioPath()
        fs.openReadWrite(path, mustExist = true).use { writer ->
          val failure = try {
            writer.resize(size)
            fail("Resize returned normally at ${writer.size()} bytes after the provider stopped writing")
          } catch (e: IOException) {
            e
          }
          assertEquals("No bytes written growing file to 8209 bytes at 5", failure.message)
          assertEquals(5L, writer.size())
        }
        fs.openReadOnly(path).use { reader ->
          assertEquals(5L, reader.size())
          assertContentEquals(prefix + byteArrayOf(0, 0), reader.source().buffer().use { it.readByteArray() })
          assertEquals(-1, reader.read(5L, ByteArray(1), 0, 1))
        }
      }
    }
  }

  @Test
  fun stoppedGrowthAcrossIntBoundaryReportsLongTarget() {
    val prefix = byteArrayOf(21, 42, 63)
    // Start with a negative narrowed delta, then cover both sides of the target boundary and wrap to zero.
    val targets = listOf(
      prefix.size + (1L shl 31),
      Int.MAX_VALUE.toLong() - 1L,
      Int.MAX_VALUE.toLong(),
      Int.MAX_VALUE.toLong() + 1L,
      prefix.size + (1L shl 32),
    )
    for (size in targets) {
      withFile(prefix) { file ->
        WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024, writeBudget = 2L).use { nio ->
          val fs = nio.asOkioFileSystem()
          val path = file.toOkioPath()
          fs.openReadWrite(path, mustExist = true).use { writer ->
            val failure = assertFailsWith<IOException> { writer.resize(size) }
            assertEquals("No bytes written growing file to $size bytes at 5", failure.message)
            assertEquals(5L, writer.size())
          }
          fs.openReadOnly(path).use { reader ->
            assertEquals(5L, reader.size())
            assertContentEquals(prefix + byteArrayOf(0, 0), reader.source().buffer().use { it.readByteArray() })
            assertEquals(-1, reader.read(size - 1L, ByteArray(1), 0, 1))
          }
        }
      }
    }
  }

  @Test
  fun zeroWriteBeforeGrowthPreservesOriginalFile() {
    val prefix = byteArrayOf(21, 42, 63)
    withFile(prefix) { file ->
      WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024, writeBudget = 0L).use { nio ->
        val fs = nio.asOkioFileSystem()
        val path = file.toOkioPath()
        fs.openReadWrite(path, mustExist = true).use { writer ->
          val failure = assertFailsWith<IOException> { writer.resize(8_209L) }
          assertEquals("No bytes written growing file to 8209 bytes at 3", failure.message)
          assertEquals(3L, writer.size())
        }
        fs.openReadOnly(path).use { reader ->
          assertEquals(3L, reader.size())
          assertContentEquals(prefix, reader.source().buffer().use { it.readByteArray() })
          assertEquals(-1, reader.read(3L, ByteArray(1), 0, 1))
        }
      }
    }
  }

  @Test
  fun throwingGrowthPreservesOriginalAndAcceptedBytes() {
    val prefix = byteArrayOf(21, 42, 63)
    for (budget in listOf(0L, 2L, 8_192L)) {
      val message = "File channel rejected a write after its $budget-byte budget was exhausted"
      withFile(prefix) { file ->
        WriteLimitedNioFileSystem(
          maxBytesPerWrite = 1_024,
          writeBudget = budget,
          exhaustedMessage = message,
        ).use { nio ->
          val fs = nio.asOkioFileSystem()
          val path = file.toOkioPath()
          val expected = prefix.copyOf(prefix.size + budget.toInt())
          fs.openReadWrite(path, mustExist = true).use { writer ->
            val failure = assertFailsWith<IOException> { writer.resize(16_401L) }
            assertEquals(message, failure.message)
            assertEquals(expected.size.toLong(), writer.size())
          }
          fs.openReadOnly(path).use { reader ->
            assertEquals(expected.size.toLong(), reader.size())
            assertContentEquals(expected, reader.source().buffer().use { it.readByteArray() })
            assertEquals(-1, reader.read(expected.size.toLong(), ByteArray(1), 0, 1))
          }
        }
      }
    }
  }

  @Test
  fun shortWritesCompleteArraySlice() {
    val prefix = byteArrayOf(21, 42, 63)
    val data = ByteArray(8_210) { (it % 251 + 1).toByte() }
    val expected = prefix + data.copyOfRange(2, 8_208)
    withFile(prefix) { file ->
      WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024).use { nio ->
        nio.asOkioFileSystem().openReadWrite(file.toOkioPath(), mustExist = true).use { writer ->
          writer.write(3L, data, 2, 8_206)
          assertEquals(expected.size.toLong(), writer.size())
        }
        assertContentEquals(expected, Files.readAllBytes(file))
      }
    }
  }

  @Test
  fun stoppedWriteReportsOffsetAndPreservesAcceptedBytes() {
    val prefix = byteArrayOf(21, 42, 63)
    withFile(prefix) { file ->
      WriteLimitedNioFileSystem(maxBytesPerWrite = 1_024, writeBudget = 2L).use { nio ->
        nio.asOkioFileSystem().openReadWrite(file.toOkioPath(), mustExist = true).use { writer ->
          val failure = assertFailsWith<IOException> {
            writer.write(3L, byteArrayOf(11, 22, 33, 44, 55), 1, 3)
          }
          assertEquals("No bytes written at offset 5 with 1 of 3 bytes remaining", failure.message)
        }
        assertContentEquals(prefix + byteArrayOf(22, 33), Files.readAllBytes(file))
      }
    }
  }
}

private fun withFile(prefix: ByteArray, test: (NioPath) -> Unit) {
  val directory = Files.createTempDirectory("okio-nio-write-progress-")
  val file = directory.resolve("data")
  try {
    Files.write(file, prefix)
    test(file)
  } finally {
    try {
      Files.deleteIfExists(file)
    } finally {
      Files.delete(directory)
    }
  }
}
