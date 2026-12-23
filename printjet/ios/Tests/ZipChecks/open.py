"""Opens what Tests/ZipChecks/main.swift packed with other programs."""
import os, subprocess, sys, zipfile

out = sys.argv[1]
failed = 0
def check(what, ok, more=''):
    global failed
    if not ok: failed += 1; print('FAILED', what, more)

def run(*a): return subprocess.run(a, capture_output=True, text=True, cwd=out)
def opens(name, *flags7z):
    r = run('7z', 't', *flags7z, name); check(f'7z opens {name}', r.returncode == 0 and 'Everything is Ok' in r.stdout, r.stdout[-300:] + r.stderr[-300:])

for n in ('packed.zip', 'much.zip'):
    opens(n)
    r = run('unzip', '-tq', n); check(f'unzip opens {n}', r.returncode == 0, r.stdout[-300:] + r.stderr)
    with zipfile.ZipFile(os.path.join(out, n)) as z: check(f'Python opens {n}', z.testzip() is None)
with zipfile.ZipFile(os.path.join(out, 'packed.zip')) as z:
    check('names', z.namelist() == ['Bills/March.txt', 'a.txt', 'A_1.txt', 'a_2.txt', 'Bills/2026/a', 'Bills/2026/a_1', 'Nothing/', 'Reçu été.txt', 'photo.jpg'], z.namelist())
    check('contents', z.read('A_1.txt') == b'second' * 5000 and z.read('Reçu été.txt') == 'ça'.encode())
    check('packed smaller', z.getinfo('A_1.txt').compress_size < 1000, z.getinfo('A_1.txt').compress_size)
    check('a photo is only stored', z.getinfo('photo.jpg').compress_type == 0)
    check('its date', z.getinfo('a.txt').date_time[:3] == (2026, 12, 22), z.getinfo('a.txt').date_time)
    check('a folder is one', z.getinfo('Nothing/').is_dir())
with zipfile.ZipFile(os.path.join(out, 'much.zip')) as z: check('70,000 files', len(z.namelist()) == 70_000, len(z.namelist()))

opens('locked.zip', '-pPassword 1')
r = run('7z', 't', '-pwrong', 'locked.zip'); check('locked against another password', r.returncode != 0)
r = run('7z', 'l', '-slt', 'locked.zip'); check('AES-256', 'AES-256' in r.stdout, r.stdout)
r = run('7z', 'x', '-y', '-pPassword 1', '-olocked-out', 'locked.zip'); check('7z unpacks it', open(os.path.join(out, 'locked-out/big.bin'), 'rb').read() == bytes(i * 7 % 251 for i in range(700_000)))
with open(os.path.join(out, 'locked.zip'), 'rb') as f: d = f.read()
check('nothing of the contents or the password in it', b'second' not in d and 'Pässword'.encode() not in d)

print(f'other programs: {"all fine" if not failed else str(failed) + " failed"}')
sys.exit(failed > 0)
