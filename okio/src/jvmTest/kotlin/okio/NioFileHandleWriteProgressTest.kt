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
