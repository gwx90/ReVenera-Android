# 7-Zip C decoder 26.06

These files are the public-domain 7z decoder from Igor Pavlov's LZMA SDK,
including Dmitry Shkarin's public-domain PPMd work. See the individual
file notices and [upstream license](https://github.com/ip7z/7zip/blob/26.06/DOC/7zC.txt).

Source [ip7z/7zip tag 26.06](https://github.com/ip7z/7zip/archive/refs/tags/26.06.tar.gz),
SHA-256 `63bbf0ede83e4286ec8a2905ed732a12acc36dd4771984d870b054240ce761fa`.

Only the C decoder and headers required by the Android and host targets are
included. The app supplies its own mapped stream, bounded allocator and JNI.
To update, use the source list in CMakeLists.txt and collect local headers
with `clang -MM -DZ7_EXTRACT_ONLY -DZ7_PPMD_SUPPORT` for all three targets.
Strip trailing whitespace and trailing blank lines. No codec logic is changed.
