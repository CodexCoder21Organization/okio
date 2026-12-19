/*
 * Copyright (C) 2023 Square, Inc.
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

import java.nio.Buffer as NioBuffer
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal class NioFileSystemFileHandle(
  readWrite: Boolean,
  private val fileChannel: FileChannel,
) : FileHandle(readWrite) {

  @Synchronized
  override fun protectedResize(size: Long) {
    val currentSize = size()
    if (size <= currentSize) {
      fileChannel.truncate(size)
      return
    }

    var remaining = size - currentSize
    val zeros = ByteBuffer.allocate(minOf(remaining, 8192L).toInt())
    // Use Buffer's position and limit methods for Java 8 compatibility.
    val bounds: NioBuffer = zeros
    fileChannel.position(currentSize)
    while (remaining > 0L) {
      bounds.position(0)
      bounds.limit(minOf(remaining, bounds.capacity().toLong()).toInt())
      val count = fileChannel.write(zeros)
      if (count == 0) throw IOException("No bytes written growing file to $size bytes at ${size - remaining}")
      remaining -= count
    }
  }

  @Synchronized
  override fun protectedSize(): Long {
    return fileChannel.size()
  }

  @Synchronized
  override fun protectedRead(
    fileOffset: Long,
    array: ByteArray,
    arrayOffset: Int,
    byteCount: Int,
  ): Int {
    fileChannel.position(fileOffset)
    val byteBuffer = ByteBuffer.wrap(array, arrayOffset, byteCount)
    var bytesRead = 0
    while (bytesRead < byteCount) {
      val readResult = fileChannel.read(byteBuffer)
      if (readResult == -1) {
        if (bytesRead == 0) return -1
        break
      }
      bytesRead += readResult
    }
    return bytesRead
  }

  @Synchronized
  override fun protectedWrite(
    fileOffset: Long,
    array: ByteArray,
    arrayOffset: Int,
    byteCount: Int,
  ) {
    fileChannel.position(fileOffset)
    val byteBuffer = ByteBuffer.wrap(array, arrayOffset, byteCount)
    while (byteBuffer.hasRemaining()) {
      val remaining = byteBuffer.remaining()
      if (fileChannel.write(byteBuffer) == 0) {
        val offset = fileOffset + (byteCount - remaining)
        throw IOException("No bytes written at offset $offset with $remaining of $byteCount bytes remaining")
      }
    }
  }

  @Synchronized
  override fun protectedFlush() {
    fileChannel.force(true)
  }

  @Synchronized
  override fun protectedClose() {
    fileChannel.close()
  }
}
