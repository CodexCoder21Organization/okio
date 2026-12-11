# Short-read regression

After a short OS read, a producer can append before the next OS read in
`JvmFileHandle.protectedRead`. Reusing `arrayOffset` overwrites earlier bytes;
the destination must advance by `bytesRead`.

Run the focused regressions against the complete checked-out JVM module:

```sh
scripts/test.bash --test fileHandlePreservesAppendBetweenShortReads
```

The ordinary JVM task also includes both regressions:

```sh
./gradlew -Dkjs=false -Dknative=false -Dkwasm=false :okio:jvmTest
```

`FileHandleConcurrentAppendTest` uses only the public `FileSystem` and `FileHandle`
API. Four real temporary files each have one appender and four independent readers,
with 10,000 operations per caller. Every reported byte must match its file position,
and bytes outside the destination range must remain unchanged. There are no sleeps,
artificial load, or scheduling callbacks in this test.

`ShortReadRegression` is a supplementary deterministic diagnostic, run by the
`:okio:shortReadRegression` dependency of `:okio:jvmTest` in a separate JVM.
Its agent forces the schedule through implementation internals: it inserts an
append callback immediately after the actual `RandomAccessFile.read` call in
`JvmFileHandle.protectedRead`. It does not alter the read result, destination,
requested length, or offsets. This diagnostic depends on that implementation shape
and its read-loop behavior; it is not a public-API-only test. Instrumentation never
runs in the JVM executing the ordinary public-API tests.

The diagnostic preserves its three cases: a nonzero array destination offset,
appending to an existing `Buffer`, and a buffered source at a nonzero file offset.
It also checks physical file contents, EOF, source position, and two forced appends.
Gradle compiles it against the current module jar, not a published Okio jar or a
class replacement. Generated classes, agent jar, and reports remain under ignored
build directories. The focused command uses the same Gradle tasks as the normal run.
