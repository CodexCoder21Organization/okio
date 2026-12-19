package okio

import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.AccessMode
import java.nio.file.CopyOption
import java.nio.file.DirectoryStream
import java.nio.file.FileSystem as NioFileSystem
import java.nio.file.FileSystems
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path as NioPath
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileAttributeView
import java.nio.file.spi.FileSystemProvider

/** Wraps the default provider and can limit how many bytes one real file channel accepts. */
internal class WriteLimitedNioFileSystem(
  maxBytesPerWrite: Int,
  writeBudget: Long = Long.MAX_VALUE,
  exhaustedMessage: String? = null,
) : NioFileSystem() {
  private val delegate = FileSystems.getDefault()
  private val provider = WriteLimitedProvider(maxBytesPerWrite, writeBudget, exhaustedMessage)

  override fun provider(): FileSystemProvider = provider
  override fun close() = Unit
  override fun isOpen() = delegate.isOpen
  override fun isReadOnly() = delegate.isReadOnly
  override fun getSeparator() = delegate.separator
  override fun getRootDirectories() = delegate.rootDirectories
  override fun getFileStores() = delegate.fileStores
  override fun supportedFileAttributeViews() = delegate.supportedFileAttributeViews()
  override fun getPath(first: String, vararg more: String): NioPath =
    ProviderPath(delegate.getPath(first, *more))
  override fun getPathMatcher(syntaxAndPattern: String) = delegate.getPathMatcher(syntaxAndPattern)
  override fun getUserPrincipalLookupService() = delegate.userPrincipalLookupService
  override fun newWatchService() = delegate.newWatchService()

  private inner class ProviderPath(val real: NioPath) : NioPath by real {
    override fun getFileSystem(): NioFileSystem = this@WriteLimitedNioFileSystem
  }

  private inner class WriteLimitedProvider(
    private val maxBytesPerWrite: Int,
    private val writeBudget: Long,
    private val exhaustedMessage: String?,
  ) : FileSystemProvider() {
    private val real = delegate.provider()

    override fun newFileChannel(
      path: NioPath,
      options: MutableSet<out OpenOption>,
      vararg attrs: FileAttribute<*>,
    ): FileChannel {
      val channel = real.newFileChannel(unwrap(path), options, *attrs)
      return WriteLimitedChannel(channel, maxBytesPerWrite, writeBudget, exhaustedMessage)
    }

    private fun unwrap(path: NioPath) = (path as ProviderPath).real

    override fun getScheme() = real.scheme
    override fun newFileSystem(uri: URI, env: MutableMap<String, *>) = real.newFileSystem(uri, env)
    override fun getFileSystem(uri: URI) = real.getFileSystem(uri)
    override fun getPath(uri: URI): NioPath = ProviderPath(real.getPath(uri))
    override fun newByteChannel(path: NioPath, options: MutableSet<out OpenOption>, vararg attrs: FileAttribute<*>) =
      real.newByteChannel(unwrap(path), options, *attrs)
    override fun newDirectoryStream(dir: NioPath, filter: DirectoryStream.Filter<in NioPath>) =
      real.newDirectoryStream(unwrap(dir), filter)
    override fun createDirectory(dir: NioPath, vararg attrs: FileAttribute<*>) =
      real.createDirectory(unwrap(dir), *attrs)
    override fun delete(path: NioPath) = real.delete(unwrap(path))
    override fun copy(source: NioPath, target: NioPath, vararg options: CopyOption) =
      real.copy(unwrap(source), unwrap(target), *options)
    override fun move(source: NioPath, target: NioPath, vararg options: CopyOption) =
      real.move(unwrap(source), unwrap(target), *options)
    override fun isSameFile(path: NioPath, path2: NioPath) = real.isSameFile(unwrap(path), unwrap(path2))
    override fun isHidden(path: NioPath) = real.isHidden(unwrap(path))
    override fun getFileStore(path: NioPath) = real.getFileStore(unwrap(path))
    override fun checkAccess(path: NioPath, vararg modes: AccessMode) = real.checkAccess(unwrap(path), *modes)
    override fun <V : FileAttributeView> getFileAttributeView(path: NioPath, type: Class<V>, vararg options: LinkOption) =
      real.getFileAttributeView(unwrap(path), type, *options)
    override fun <A : BasicFileAttributes> readAttributes(path: NioPath, type: Class<A>, vararg options: LinkOption) =
      real.readAttributes(unwrap(path), type, *options)
    override fun readAttributes(path: NioPath, attributes: String, vararg options: LinkOption) =
      real.readAttributes(unwrap(path), attributes, *options)
    override fun setAttribute(path: NioPath, attribute: String, value: Any?, vararg options: LinkOption) =
      real.setAttribute(unwrap(path), attribute, value, *options)
  }
}

private class WriteLimitedChannel(
  private val delegate: FileChannel,
  private val maxBytesPerWrite: Int,
  writeBudget: Long,
  private val exhaustedMessage: String?,
) : FileChannel() {
  private var remainingBudget = writeBudget

  override fun write(src: ByteBuffer): Int = writeUpToLimit(src) { delegate.write(it) }
  override fun write(src: ByteBuffer, position: Long): Int = writeUpToLimit(src) { delegate.write(it, position) }

  private inline fun writeUpToLimit(src: ByteBuffer, write: (ByteBuffer) -> Int): Int {
    val count = minOf(src.remaining().toLong(), maxBytesPerWrite.toLong(), remainingBudget).toInt()
    if (count == 0) {
      if (exhaustedMessage != null) throw IOException(exhaustedMessage)
      return 0
    }
    val originalLimit = src.limit()
    val bounds: java.nio.Buffer = src
    bounds.limit(src.position() + count)
    try {
      val written = write(src)
      remainingBudget -= written
      return written
    } finally {
      bounds.limit(originalLimit)
    }
  }

  override fun read(dst: ByteBuffer) = delegate.read(dst)
  override fun read(dst: ByteBuffer, position: Long) = delegate.read(dst, position)
  override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int) = delegate.read(dsts, offset, length)
  override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int) = delegate.write(srcs, offset, length)
  override fun position() = delegate.position()
  override fun position(newPosition: Long): FileChannel {
    delegate.position(newPosition)
    return this
  }
  override fun size() = delegate.size()
  override fun truncate(size: Long): FileChannel {
    delegate.truncate(size)
    return this
  }
  override fun force(metaData: Boolean) = delegate.force(metaData)
  override fun transferTo(position: Long, count: Long, target: WritableByteChannel) =
    delegate.transferTo(position, count, target)
  override fun transferFrom(source: ReadableByteChannel, position: Long, count: Long) =
    delegate.transferFrom(source, position, count)
  override fun map(mode: MapMode, position: Long, size: Long) = delegate.map(mode, position, size)
  override fun lock(position: Long, size: Long, shared: Boolean) = delegate.lock(position, size, shared)
  override fun tryLock(position: Long, size: Long, shared: Boolean) = delegate.tryLock(position, size, shared)
  override fun implCloseChannel() = delegate.close()
}
