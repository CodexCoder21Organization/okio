# Short-read regression

The BuildTestEmbedded utilization work found that an overlapping URL spool drain could return
201 callbacks for 200 physical lines, or 200 callbacks with a line replaced. The mechanism is in
`JvmFileHandle.protectedRead`: after a short OS read, a producer can append before the next OS
read. Reusing `arrayOffset` overwrites the earlier bytes; the destination must advance by
`bytesRead`.

Run this one test using the lane's host-wide slot wrapper:

```
tb.sh /absolute/path/to/okio --test fileHandlePreservesAppendBetweenShortReads
```

The script compiles the checked-out `JvmFileHandle.kt` against published Okio 3.4.0, then makes a
local copy of that jar with only the compiled `JvmFileHandle.class` replaced. This tests the source
correction against the exact dependency version used by the consumer. It does not publish a jar,
modify dependency caches, or run the multiplatform suite. All generated files stay under ignored
`build/short-read/`.

`ShortReadRegression` adds a callback immediately after the real `RandomAccessFile.read` call.
The callback appends to the real file, without altering the byte array, read result, requested
length, or offsets. It forces two successive short-read/append boundaries and verifies public
`FileHandle` array reads with a nonzero destination offset, appending to an existing `Buffer`, and
buffered sources with a nonzero file offset. It also checks physical file contents, EOF, source
position, and exactly two callback executions. No test uses reflection or changes member visibility.
