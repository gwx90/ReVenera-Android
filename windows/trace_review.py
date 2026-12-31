"""Report only module offsets from the failed test process, never the dump itself."""
import pathlib
import struct
import sys

data = pathlib.Path(sys.argv[1]).read_bytes()
def fields(fmt, offset):
    return struct.unpack_from("<" + fmt, data, offset)
n, start = fields('II', 8)
dirs = {}
for i in range(n):
    kind, size, offset = fields('III', start + 12*i)
    dirs[kind] = offset

thread, = fields("I", dirs[6])
modules = []
for i in range(fields("I", dirs[4])[0]):
    addr, size, name = fields("QI8xI", dirs[4] + 4 + 108*i)
    end = name + 4 + fields('I', name)[0]
    modules.append((addr, addr+size, pathlib.PureWindowsPath(data[name+4:end].decode("utf-16le")).name))
for i in range(fields("I", dirs[3])[0]):
    tid, count, rva = fields('I28xII', dirs[3]+4+48*i)
    if tid != thread:
        continue
    print("Exception thread module offsets")
    for index in range(0, min(count, 4096) - 7, 8):
        value, = fields('Q', rva+index)
        for lo, hi, name in modules:
            if lo <= value < hi:
                print(f"offset {index} {name}+0x{value-lo:x}")
                break
