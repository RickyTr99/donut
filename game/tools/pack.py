#!/usr/bin/env python3
"""Packs what the app needs to build the game on the device: builder.zip, its version and the programs.

pack.py --ndk NDK --build BUILD_DIR --packages DIR --assets DIR --libs DIR
"""
import argparse
import hashlib
import io
import re
import subprocess
import tarfile
import urllib.request
import zipfile
from pathlib import Path

GAME = Path(__file__).resolve().parents[1]
ENGINE = GAME.parent / 'engine'
# clang and lld for Android, built by Termux (https://github.com/termux/termux-packages).
REPOSITORY = 'https://packages.termux.dev/apt/termux-main/pool/main/'
PACKAGES = {
    'c/clang/clang_21.1.8-3_aarch64.deb': '9fb565013b96ce10abd8f8f217aaebb48f72873f53acbf8886329bcea841a21c',
    'libl/libllvm/libllvm_21.1.8-3_aarch64.deb': '5056a73f2645fc9c0759e6f94a1bd6edcf36305acaef58dc685211ced9cc2a02',
    'l/lld/lld_21.1.8-3_aarch64.deb': '6299c8fdff59dcff972f6b444805bcdb211c2bd797a64d2ddb3875e699f30630',
    'libx/libxml2/libxml2_2.15.4-1_aarch64.deb': 'd315861bbcf716cfb088f53cddab9fb6a96430cc66769f79774cc69c2f53bcff',
    'libf/libffi/libffi_3.8.3_aarch64.deb': 'b02d4d1ce52c70c621f2c550d4b79b465b5ab4b89a0f29719657ccef946de73b',
    'z/zlib/zlib_1.4_aarch64.deb': 'e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e',
    'z/zstd/zstd_1.6.0_aarch64.deb': 'c487af7d68664585cc5187330acc7a7a054614cb742fcbb1d8a62e214bb3368a',
    'libi/libiconv/libiconv_1.19.1_aarch64.deb': 'a1c6323eff4f660e16ae6f5832356444b3269c19a4f61146355a49e7c4be5ed1',
}
# File in the packages -> name the programs ask for.
LIBRARIES = {'libLLVM.so': 'libLLVM.so', 'libclang-cpp.so': 'libclang-cpp.so', 'libxml2.so.16.1.4': 'libxml2.so.16',
             'libffi.so': 'libffi.so', 'libz.so.1.4': 'libz.so.1', 'libzstd.so.1.6.0': 'libzstd.so.1', 'libiconv.so': 'libiconv.so'}
PROGRAMS = {'bin/clang-21': 'libclang_tool.so', 'bin/lld': 'liblld_tool.so'}
HOOK = re.compile(r'\b(?:sub_[0-9A-F]{8}|__(?:save|rest)(?:gpr|fpr|vmx)(?:lr)?_\d+)\b')


def package(name, digest, folder):
    file = folder / name.rsplit('/', 1)[1]
    if not file.exists():
        with urllib.request.urlopen(REPOSITORY + name) as answer:
            file.write_bytes(answer.read())
    data = file.read_bytes()
    if hashlib.sha256(data).hexdigest() != digest:
        raise SystemExit(f'Unexpected checksum: {file}')
    at = 8  # a .deb is an ar archive
    while at < len(data):
        member, size = data[at:at + 16].decode().strip(), int(data[at + 48:at + 58])
        if member.startswith('data.tar'):
            return tarfile.open(fileobj=io.BytesIO(data[at + 60:at + 60 + size]))
        at += 60 + size + size % 2
    raise SystemExit(f'No data in {file}')


def main():
    parser = argparse.ArgumentParser()
    for name in ('ndk', 'build', 'packages', 'assets', 'libs'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    for folder in (args.packages, args.assets, args.libs):
        folder.mkdir(parents=True, exist_ok=True)
    host = next(p for p in (args.ndk / 'toolchains/llvm/prebuilt').iterdir() if p.is_dir())
    strip = next(host.glob('bin/llvm-strip*'))
    files = {}

    for name, digest in PACKAGES.items():
        with package(name, digest, args.packages) as tar:
            for member in tar:
                if not member.isfile():
                    continue
                path = member.name.split('/usr/', 1)[-1]
                leaf = path.rsplit('/', 1)[-1]
                if path == 'lib/' + leaf and leaf in LIBRARIES:
                    files['lib/' + LIBRARIES[leaf]] = tar.extractfile(member).read()
                elif re.fullmatch(r'share/doc/[^/]+/(copyright|LICENSE\.TXT)', path):
                    files['licenses/' + path.split('/')[2] + '.txt'] = tar.extractfile(member).read()
                elif path in PROGRAMS:
                    (args.libs / PROGRAMS[path]).write_bytes(tar.extractfile(member).read())
                elif re.fullmatch(r'lib/clang/21/include/(arm|std|__std|float|limits|inttypes|stdint|unwind|tgmath|iso646|__stddef|__stdarg)\w*\.h', path):
                    files['clang/' + leaf] = tar.extractfile(member).read()
    # Packages under a common license only link to it.
    for path in (GAME / 'licenses').iterdir():
        files['licenses/' + path.name] = path.read_bytes()
    files['licenses/GPL-3.0.txt'] = (GAME.parent / 'LICENSE').read_bytes()
    subprocess.run([strip, '-o', args.libs / 'librexglue_tool.so', args.build / 'out/rexglue'], check=True)

    # Only the headers the generated code reaches, found by asking the NDK's compiler.
    sysroot = host / 'sysroot/usr/include'
    roots = [(sysroot, 'sys'), (GAME / 'src', 'inc'), (GAME / 'recompile', 'inc'), (ENGINE / 'include', 'inc')]
    roots += [(ENGINE / 'thirdparty' / name, 'inc') for name in ('fmt/include', 'spdlog/include', 'utfcpp/source', 'tomlplusplus/include',
                                                               'simde', 'xxHash', 'imgui')]
    source = '#include "simpsons_init.h"\n#include "game_patches.h"\n'
    command = [next(p for p in host.glob('bin/clang++*') if p.stem == 'clang++'), '--target=aarch64-linux-android29', '-std=c++23',
               '-DREX_PLATFORM_LINUX=1', '-DNDEBUG', '-fno-char8_t', '-M', '-x', 'c++', '-']
    command += [f'-I{root}' for root, _ in roots[1:]]
    listing = subprocess.run(command, input=source, capture_output=True, text=True, check=True).stdout
    for name in listing.replace('\\\n', ' ').split(':', 1)[1].replace('\\ ', '\0').split():
        path = Path(name.replace('\0', ' ')).resolve()
        for root, prefix in roots:
            if path.is_relative_to(root.resolve()):
                files[f'{prefix}/{path.relative_to(root.resolve()).as_posix()}'] = path.read_bytes()
                break
    # Another clang may take other paths through libc++.
    for path in (sysroot / 'c++/v1').rglob('*'):
        if path.is_file() and 'experimental' not in path.parts:
            files['sys/' + path.relative_to(sysroot).as_posix()] = path.read_bytes()
    del files['inc/simpsons_init.h']  # the generated one takes its place

    # Functions the code written by hand names may be replaced by it.
    hooks = set()
    for folder in ('src', 'modkit'):
        for path in (GAME / folder).rglob('*'):
            if path.suffix in ('.c', '.cpp', '.h', '.inc'):
                hooks.update(HOOK.findall(path.read_text(encoding='utf-8', errors='replace')))
    files['recompile/hooks.txt'] = '\n'.join(sorted(hooks)).encode()
    for name in ('patches.txt', 'base.toml', 'extra.toml'):
        files['recompile/' + name] = (GAME / 'recompile' / name).read_bytes()

    libraries = host / 'sysroot/usr/lib/aarch64-linux-android'
    for name in ('crtbegin_so.o', 'crtend_so.o', 'libandroid.so', 'liblog.so', 'libm.so', 'libdl.so', 'libc.so'):
        files['link/' + name] = (libraries / '29' / name).read_bytes()
    files['link/libunwind.a'] = next(host.glob('lib/clang/*/lib/linux/aarch64/libunwind.a')).read_bytes()
    name = 'libclang_rt.builtins-aarch64-android.a'
    files['link/' + name] = next(host.glob('lib/clang/*/lib/linux/' + name)).read_bytes()
    subprocess.run([strip, '--strip-debug', '-o', args.build / 'game.o', args.build / 'out/game.o'], check=True)
    files['link/game.o'] = (args.build / 'game.o').read_bytes()

    digest = hashlib.sha256()
    with zipfile.ZipFile(args.assets / 'builder.zip', 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as out:
        for name in sorted(files):
            digest.update(name.encode() + b'\0' + hashlib.sha256(files[name]).digest())
            out.writestr(zipfile.ZipInfo(name), files[name], zipfile.ZIP_DEFLATED)
    for path in (GAME.parent / 'android/app/src/main/java').rglob('*.java'):
        if path.name in ('GameBuilder.java', 'RecompiledCode.java'):
            digest.update(path.read_bytes().replace(b'\r\n', b'\n'))
    for path in sorted(args.libs.glob('*_tool.so')):
        digest.update(path.read_bytes())
    (args.assets / 'builder.version').write_text(digest.hexdigest())
    print(f'builder.zip: {len(files)} files, {(args.assets / "builder.zip").stat().st_size >> 20} MB')


if __name__ == '__main__':
    main()
