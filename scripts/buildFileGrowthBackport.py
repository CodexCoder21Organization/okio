#!/usr/bin/env python3
"""Build the bounded file-growth correction for the compatible 3.4.0 JVM artifact."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile

PREVIOUS_VERSION = '3.4.0.3'
VERSION = '3.4.0.4'
ARTIFACT = 'okio-jvm'
REPOSITORY = 'https://kotlin.directory/com/squareup/okio/okio-jvm'
JAR_SHA256 = '3c4ceee561cdaa08f28214b911d5201b7d8ba540c647745e8ff93eebcccabd07'
POM_SHA256 = '41bc94abe6e90d5629cc5375aa1af66aad91cdd1084d9e4fce97d71509449c97'
SOURCE_SHA256 = {
    'JvmFileHandle': 'afc39e06ed887baa383e6f04cd019d9c9f7e837a5f4174a06f33a8d2eb61a6bd',
    'NioFileSystemFileHandle': '9c5b8631d3ac79e314491acbf61a12933c2364f0df264f067f0ea9c64a944022',
}
MANIFEST = 'META-INF/MANIFEST.MF'


def command(*args):
    return subprocess.check_output(args, text=True, timeout=180).strip()


def verified(data, name, expected):
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected:
        raise ValueError(f'{name} SHA-256 was {actual}, expected {expected}')
    return data


def previous(extension, expected):
    url = f'{REPOSITORY}/{PREVIOUS_VERSION}/{ARTIFACT}-{PREVIOUS_VERSION}.{extension}'
    with urllib.request.urlopen(url, timeout=60) as response:
        return verified(response.read(), url, expected)


def update_version(data, field):
    before = field.format(PREVIOUS_VERSION).encode()
    if data.count(before) != 1:
        raise ValueError(f'Expected exactly one {before!r}, found {data.count(before)}')
    return data.replace(before, field.format(VERSION).encode())


def compile_handles(temp, baseline, sources):
    cs = shutil.which('coursier') or shutil.which('cs')
    if cs is None:
        raise RuntimeError('Coursier is required on PATH to resolve the Kotlin compiler')
    compiler = command(cs, 'fetch', '-r', 'https://kotlin.directory',
                       'org.jetbrains.kotlin:kotlin-compiler-embeddable:1.8.22', '--classpath')
    stdlib = command(cs, 'fetch', '-r', 'https://kotlin.directory',
                     'org.jetbrains.kotlin:kotlin-stdlib:1.8.0', '--classpath')
    classes = temp / 'classes'
    subprocess.run([
        'java', '-Xmx128m', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-language-version', '1.8', '-api-version', '1.8',
        '-jvm-target', '1.8', '-module-name', 'okio', '-Xjvm-default=all',
        '-cp', os.pathsep.join([str(baseline), stdlib]), '-d', classes, *sources,
    ], check=True, timeout=180)
    generated = sorted(path.relative_to(classes).as_posix() for path in classes.rglob('*.class'))
    expected = sorted(f'okio/{name}.class' for name in SOURCE_SHA256)
    if generated != expected:
        raise ValueError(f'Expected only {expected} from the Kotlin compiler, found {generated}')
    handles = [f'okio.{name}' for name in SOURCE_SHA256]
    before = command('javap', '-protected', '-s', '-classpath', baseline, *handles)
    after = command('javap', '-protected', '-s', '-classpath', classes, *handles)
    if before != after:
        raise ValueError(f'File handle ABI changed from {before} to {after}')
    return {name: (classes / name).read_bytes() for name in expected}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-directory', required=True, type=Path)
    output = parser.parse_args().output_directory.resolve()
    if output.exists() and (not output.is_dir() or any(output.iterdir())):
        raise ValueError(f'Output directory must be absent or empty: {output}')
    output.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parent.parent
    native = root / 'okio/src/jvmMain/kotlin/okio'
    with tempfile.TemporaryDirectory(prefix='file-growth-', dir=output.parent) as temporary:
        temp = Path(temporary)
        sources = []
        for name, digest in SOURCE_SHA256.items():
            path = native / f'{name}.kt'
            source = temp / path.name
            source.write_bytes(verified(path.read_text(encoding='utf-8').encode(), path, digest))
            sources.append(source)
        baseline = temp / 'previous.jar'
        baseline.write_bytes(previous('jar', JAR_SHA256))
        pom = update_version(previous('pom', POM_SHA256), '<version>{}</version>')
        replacements = compile_handles(temp, baseline, sources)
        jar = temp / f'{ARTIFACT}-{VERSION}.jar'
        # Retain the original module metadata, entry order and fixed timestamps.
        with zipfile.ZipFile(baseline) as old, zipfile.ZipFile(jar, 'w') as new:
            for name, data in replacements.items():
                if old.read(name) == data:
                    raise ValueError(f'{name} is unchanged from {PREVIOUS_VERSION}')
            replacements[MANIFEST] = update_version(old.read(MANIFEST), 'Bundle-Version: {}')
            for entry in old.infolist():
                data = replacements.get(entry.filename)
                new.writestr(entry, old.read(entry) if data is None else data)
        descriptor = temp / f'{ARTIFACT}-{VERSION}.pom'
        descriptor.write_bytes(pom)
        for path in (jar, descriptor):
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            path.rename(output / path.name)
            print(f'{digest}  {path.name}')


if __name__ == '__main__':
    main()
