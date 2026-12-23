"""Makes the archives that Tests/ZipChecks/main.swift unpacks: made-up files, as other programs and as attackers pack them."""
import gzip, io, os, shutil, struct, subprocess, sys, tarfile, zipfile, zlib

out, others = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
at = lambda n: os.path.join(out, n)

# Those of the Android app's checks: Info-ZIP, GNU tar, old names, the old lock.
for n in os.listdir(others):
    if not n.endswith('.rar') or n in ('rar5.rar', 'rar4.rar'): shutil.copy(os.path.join(others, n), at(n))

def files(*names):
    os.makedirs(at('src'), exist_ok=True)
    for n in names:
        with open(at('src/' + n), 'w') as f: f.write(n * 3000)
    return names

# WinZip's AES by 7z, in all three strengths, stored and deflated.
src = files('a.txt', 'Grüße.txt')
for bits in (128, 192, 256):
    subprocess.run(['7z', 'a', '-tzip', f'-mem=AES{bits}', '-pPassword 1', at(f'aes{bits}.zip'), *src], cwd=at('src'), check=True, stdout=subprocess.DEVNULL)
subprocess.run(['7z', 'a', '-tzip', '-mem=AES256', '-mx0', '-psecret', at('aes-stored.zip'), *src], cwd=at('src'), check=True, stdout=subprocess.DEVNULL)
subprocess.run(['7z', 'a', '-t7z', at('real.7z'), *src], cwd=at('src'), check=True, stdout=subprocess.DEVNULL)
subprocess.run(['7z', 'a', '-tzip', '-mm=BZip2', at('bzip2.zip'), *src], cwd=at('src'), check=True, stdout=subprocess.DEVNULL)
d = bytearray(open(at('aes-stored.zip'), 'rb').read())
d[d.index(b'a.txt') + 5 + 11 + 40 + 100] ^= 1
open(at('aes-changed.zip'), 'wb').write(d)

# A stream without sizes in front, as programs write that can't go back.
class OneWay(io.RawIOBase):
    def __init__(self, f): self.f = f
    def writable(self): return True
    def write(self, b): return self.f.write(b)
with open(at('oneway.zip'), 'wb') as f, zipfile.ZipFile(OneWay(f), 'w', zipfile.ZIP_DEFLATED) as z: z.writestr('a/b.txt', 'one way ' * 9000)

# Names that want out, links, and what a Mac leaves.
def entry(z, name, data=b'x', mode=0o100644):
    i = zipfile.ZipInfo(name); i.create_system = 3; i.external_attr = mode << 16
    z.writestr(i, data)
with zipfile.ZipFile(at('hostile.zip'), 'w') as z:
    for n in ('../../evil.txt', '/etc/passwd', 'C:\\Windows\\win.ini', 'a/../../b.txt', './.', '..', 'nul\x01name.txt', '.hidden', '__MACOSX/a/._b.txt', 'a/.DS_Store', '~/x', 'x' * 400 + '.txt', '.txt', 'a.' + '/' * 5 + 'z.pdf'): entry(z, n, n.encode())
    entry(z, 'link', b'/etc/passwd', 0o120777)
    entry(z, 'link/through.txt', b'through')

def tar(name, make, mode='w', **k):
    with tarfile.open(at(name), mode, **k) as t: make(t)
def add(t, name, data=b'x', **k):
    i = tarfile.TarInfo(name); i.size = len(data)
    for a, b in k.items(): setattr(i, a, b)
    t.addfile(i, io.BytesIO(data))
def hostile(t):
    add(t, '../../evil.txt'); add(t, '/abs/olute.txt')
    add(t, 'ln', b'', type=tarfile.SYMTYPE, linkname='/etc'); add(t, 'hard', b'', type=tarfile.LNKTYPE, linkname='/etc/passwd')
    add(t, 'dev', b'', type=tarfile.CHRTYPE); add(t, 'ln/passwd', b'inside'); add(t, 'Ordner/', b'', type=tarfile.DIRTYPE)
tar('hostile.tar', hostile)
long = 'Sehr langer Ordnername ' * 8 + '/' + 'größer ' * 20 + '.txt'
for f, n in ((tarfile.GNU_FORMAT, 'gnu'), (tarfile.PAX_FORMAT, 'pax')): tar(f'long-{n}.tar', lambda t: add(t, long, b'long'), format=f)
tar('v7.tar', lambda t: add(t, 'old.txt', b'old', type=tarfile.AREGTYPE), format=tarfile.USTAR_FORMAT)

# A size in plain bytes instead of digits, right, below zero and beyond the end.
def sized(name, field):
    h = bytearray(tarfile.TarInfo('n.txt').tobuf(tarfile.USTAR_FORMAT)); h[124:136] = field; h[148:156] = b' ' * 8
    h[148:156] = b'%06o\0 ' % sum(h)
    open(at(name), 'wb').write(bytes(h) + b'plain'.ljust(512, b'\0') + b'\0' * 1024)
sized('size-bytes.tar', b'\x80' + (5).to_bytes(11, 'big')); sized('size-minus.tar', b'\xff' * 12)
sized('size-far.tar', b'\x80' + (1 << 62).to_bytes(11, 'big')); sized('size-words.tar', b'not a number')

# GZ: several members, all its extra fields, a wrong checksum, cut off, filling behind it.
two = gzip.compress(b'one ') + gzip.compress(b'two')
open(at('two.txt.gz'), 'wb').write(two + b'\0' * 700)
raw = zlib.compressobj(9, 8, -15); body = b'with all fields'; packed = raw.compress(body) + raw.flush()
end = struct.pack('<II', zlib.crc32(body), len(body))
open(at('fields.gz'), 'wb').write(b'\x1f\x8b\x08\x1f' + b'\0' * 6 + b'\x04\0abcd' + b'name.txt\0' + b'comment\0' + b'hh' + packed + end)
open(at('wrong.gz'), 'wb').write(b'\x1f\x8b\x08\0' + b'\0' * 6 + packed + struct.pack('<II', 1, len(body)))
open(at('nothing.gz'), 'wb').write(gzip.compress(b''))

# Made to fill the phone: one that says so, one that lies, one whose files share the same packed bytes.
z = zipfile.ZipFile(at('bomb.zip'), 'w', zipfile.ZIP_DEFLATED); z.writestr('zeros', b'\0' * 60_000_000); z.close()
d = bytearray(open(at('bomb.zip'), 'rb').read())
for sig, off in ((b'PK\x03\x04', 22), (b'PK\x01\x02', 24)):
    i = d.index(sig); d[i + off:i + off + 4] = struct.pack('<I', 10)
open(at('liar.zip'), 'wb').write(d)
open(at('bomb.gz'), 'wb').write(gzip.compress(b'\0' * 60_000_000))
c = zlib.compressobj(9, 8, -15); data = b'\0' * 4_000_000; p = c.compress(data) + c.flush()
local = struct.pack('<IHHHIIIIHH', 0x04034b50, 20, 0, 8, 0x210000, zlib.crc32(data), len(p), len(data), 1, 0) + b'n' + p
listed = b''.join(struct.pack('<IHHHHIIIIHHHHHII', 0x02014b50, 20, 20, 0, 8, 0x210000, zlib.crc32(data), len(p), len(data), 4, 0, 0, 0, 0, 0, 0) + b'n%03d' % i for i in range(400))
open(at('shared.zip'), 'wb').write(local + listed + struct.pack('<IHHHHIIH', 0x06054b50, 0, 0, 400, 400, len(listed), len(local), 0))

with zipfile.ZipFile(at('many.zip'), 'w') as z:
    for i in range(70_000): z.writestr(f'{i % 100}/{i}', b'')
with zipfile.ZipFile(at('empty.zip'), 'w'): pass
with zipfile.ZipFile(at('damaged.zip'), 'w') as z: z.writestr('a.txt', 'the contents')
d = open(at('damaged.zip'), 'rb').read(); open(at('damaged.zip'), 'wb').write(d.replace(b'the contents', b'the c0ntents', 1))
d = bytearray(open(at('oneway.zip'), 'rb').read()); i = d.index(b'PK\x05\x06'); d[i + 4] = 1
open(at('part.zip'), 'wb').write(d)

for n in ('a.zip', 'b.tar', 'c.gz'): open(at('text-' + n), 'w').write('no archive at all')
open(at('nothing.zip'), 'w').close()
