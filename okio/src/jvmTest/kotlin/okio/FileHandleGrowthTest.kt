/*
 * Copyright (c) 2026 Okio Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package okio

import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import okio.FileSystem.Companion.asOkioFileSystem
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Test

class FileHandleGrowthTest {
  @Test
  fun systemFileLargerThanHeap() = checkFileGrowth("system")

  @Test
  fun nioFileLargerThanHeap() = checkFileGrowth("nio")
}

private fun checkFileGrowth(adapter: String) {
  val classpath = listOf(FileGrowth::class.java, FileSystem::class.java, Unit::class.java)
    .map { File(it.protectionDomain.codeSource.location.toURI()).absolutePath }
    .distinct()
    .joinToString(File.pathSeparator)
  val directory = Files.createTempDirectory("okio-growth-").toFile()
  try {
    val file = File(directory, "data")
    val log = File(directory, "result")
    val process = ProcessBuilder(
      File(System.getProperty("java.home"), "bin/java").path,
      "-Xmx16m",
      "-cp",
      classpath,
      FileGrowth::class.java.name,
      adapter,
      file.path,
    ).redirectErrorStream(true).redirectOutput(log).start()
    try {
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), "File growth did not finish for $adapter")
      val output = log.readText()
      assertEquals(0, process.exitValue(), output)
      assertTrue(output.lineSequence().any { it == "$adapter checked all bytes" }, output)
    } finally {
      if (process.isAlive) {
        process.destroyForcibly()
        assertTrue(process.waitFor(5, TimeUnit.SECONDS), "File growth child did not exit")
      }
    }
  } finally {
    check(directory.deleteRecursively()) { "Could not remove $directory" }
  }
}

private object FileGrowth {
  @JvmStatic
  fun main(args: Array<String>) {
    val fs = when (args[0]) {
      "system" -> FileSystem.SYSTEM
      "nio" -> FileSystems.getDefault().asOkioFileSystem()
      else -> error("Unknown adapter ${args[0]}")
    }
    val path = args[1].toPath()
    val prefix = byteArrayOf(21, 42, 63)
    val length = 32L * 1024 * 1024 + 17
    check(length > Runtime.getRuntime().maxMemory())
    val writer = fs.openReadWrite(path)
    writer.use {
      it.write(0L, prefix, 0, prefix.size)
      it.resize(4L)
      it.write(3L, prefix, 0, prefix.size)
      it.resize(3L)
      check(it.size() == 3L)
      it.resize(length)
      check(it.size() == length)
      it.resize(length)
    }
    try {
      writer.resize(length + 1L)
      throw AssertionError("A closed handle accepted resize")
    } catch (expected: IllegalStateException) {
      check(expected.message == "closed") { expected }
    }
    fs.openReadOnly(path).use { reader ->
      check(reader.size() == length)
      val actual = ByteArray(prefix.size)
      check(reader.readBlock(0L, actual, actual.size) == prefix.size)
      check(actual.contentEquals(prefix))
      val chunk = ByteArray(8192)
      var offset = prefix.size.toLong()
      while (offset < length) {
        val count = minOf(chunk.size.toLong(), length - offset).toInt()
        chunk.fill(1)
        check(reader.readBlock(offset, chunk, count) == count) { "Short read at $offset" }
        for (i in 0 until count) {
          check(chunk[i] == 0.toByte()) { "Nonzero data at ${offset + i}" }
        }
        offset += count
      }
      check(reader.read(length, chunk, 0, 1) == -1)
    }
    println("${args[0]} checked all bytes")
  }
}

// FileHandle.read may return a partial block. Count all the bytes up to EOF.
private fun FileHandle.readBlock(offset: Long, target: ByteArray, count: Int): Int {
  var total = 0
  while (total < count) {
    val read = read(offset + total, target, total, count - total)
    if (read == -1) break
    check(read in 1..(count - total)) { "Invalid read length $read at ${offset + total}" }
    total += read
  }
  return total
}
