# Rewrites package names inside .class files (what Maven's shade relocation does): every constant-pool
# string that contains FROM gets it replaced by TO. Class files point into the constant pool by index,
# so strings may change length safely.
# Usage: python relocate.py <classes dir> <from, e.g. org/bstats/> <to>
import os
import struct
import sys


def rewrite(data, old, new):
    if data[:4] != b"\xca\xfe\xba\xbe":
        return data
    out = bytearray(data[:10])
    count = struct.unpack(">H", data[8:10])[0]
    i, idx = 10, 1
    while idx < count:
        tag = data[i]
        if tag == 1:
            n = struct.unpack(">H", data[i + 1:i + 3])[0]
            s = data[i + 3:i + 3 + n]
            s2 = s.replace(old, new).replace(old.replace(b"/", b"."), new.replace(b"/", b"."))
            out += bytes([1]) + struct.pack(">H", len(s2)) + s2
            i += 3 + n
        elif tag in (7, 8, 16, 19, 20):
            out += data[i:i + 3]; i += 3
        elif tag == 15:
            out += data[i:i + 4]; i += 4
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            out += data[i:i + 5]; i += 5
        elif tag in (5, 6):
            out += data[i:i + 9]; i += 9; idx += 1
        else:
            raise ValueError(f"unknown constant tag {tag}")
        idx += 1
    out += data[i:]
    return bytes(out)


root, old, new = sys.argv[1], sys.argv[2].encode(), sys.argv[3].encode()
n = 0
for d, _, files in os.walk(root):
    for f in files:
        if f.endswith(".class"):
            p = os.path.join(d, f)
            b = open(p, "rb").read()
            b2 = rewrite(b, old, new)
            if b2 != b:
                open(p, "wb").write(b2)
                n += 1
print(f"relocated {n} classes")
