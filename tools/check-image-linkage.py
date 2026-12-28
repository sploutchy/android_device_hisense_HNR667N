#!/usr/bin/env python3
"""Checks that our e-ink service fits the framework that is really in a built image.

    tools/check-image-linkage.py <system.img> [--apex DIR]     exit code 0 = OK, 1 = mismatch

hisense-eink-services.jar runs inside system_server and is compiled against the complete class
files. The build then shrinks services.jar (R8): unused methods disappear and default methods of
interfaces can lose their body. The compiler does not notice; the phone does, at every start
(boot loop). Run it on every image before you install it.

For the jars inside the image this script checks:
 1. every method and field our jar refers to exists, is accessible and is (or is not) static alike,
 2. every class of ours has a body for each abstract method it inherits, by the rules of the
    runtime (superclasses first, then interface defaults),
 3. no class or method we extend or override is final.

Classes that are not in /system/framework or /system/system_ext/framework (Java itself, Wi-Fi,
connectivity ...) come from the APEX modules. The image has them compressed, so they are read from
the build output (out/target/product/*/apex, option --apex). A class found nowhere is an error.
Needs debugfs (e2fsprogs). Takes a few seconds, changes nothing.
"""
import argparse
import glob
import os
import struct
import subprocess
import sys
import tempfile
import zipfile

OUR_JAR = 'hisense-eink-services.jar'
APEX = os.path.expanduser('~/android/lineage/out/target/product/generic_arm64/apex')
PUBLIC, PRIVATE, PROTECTED, STATIC, FINAL = 1, 2, 4, 8, 0x10
INTERFACE, ABSTRACT = 0x200, 0x400


class Class:
    def __init__(self, name, flags, parent, interfaces, jar):
        self.name, self.flags, self.parent = name, flags, parent
        self.interfaces, self.jar = interfaces, jar
        self.methods, self.fields = {}, {}   # (name, type) -> flags


class Dex:
    def __init__(self, data, jar):
        self.d, self.jar = data, jar
        if data[:4] != b'dex\n':
            raise ValueError(jar + ': not a dex file')
        h = struct.unpack_from('<20I', data, 32)
        (self.ns, so), (self.nt, to), (self.np, po), (self.nf, fo), (self.nm, mo), (nc, co) = (
            h[i:i + 2] for i in range(6, 18, 2))
        self.so = so
        self.types = [self.string(i) for i in struct.unpack_from('<%dI' % self.nt, data, to)]
        protos = []
        for i in range(self.np):
            _, ret, params = struct.unpack_from('<III', data, po + 12 * i)
            args = ''
            if params:
                n, = struct.unpack_from('<I', data, params)
                args = ''.join(self.types[t]
                               for t in struct.unpack_from('<%dH' % n, data, params + 4))
            protos.append('(%s)%s' % (args, self.types[ret]))
        self.field_refs, self.method_refs = [], []
        for i in range(self.nf):
            c, t, n = struct.unpack_from('<HHI', data, fo + 8 * i)
            self.field_refs.append((self.types[c], self.string(n), self.types[t]))
        for i in range(self.nm):
            c, p, n = struct.unpack_from('<HHI', data, mo + 8 * i)
            self.method_refs.append((self.types[c], self.string(n), protos[p]))
        self.classes = [self.read_class(co + 32 * i) for i in range(nc)]

    def uleb(self, pos):
        value = shift = 0
        while True:
            b = self.d[pos]
            pos += 1
            value |= (b & 0x7f) << shift
            if b < 0x80:
                return value, pos
            shift += 7

    def string(self, index):
        offset, = struct.unpack_from('<I', self.d, self.so + 4 * index)
        _, start = self.uleb(offset)
        return self.d[start:self.d.index(b'\0', start)].decode('utf-8', 'surrogatepass')

    def read_class(self, pos):
        c, flags, parent, ifs, _, _, data, _ = struct.unpack_from('<8I', self.d, pos)
        interfaces = []
        if ifs:
            n, = struct.unpack_from('<I', self.d, ifs)
            interfaces = [self.types[t] for t in struct.unpack_from('<%dH' % n, self.d, ifs + 4)]
        result = Class(self.types[c], flags,
                       None if parent == 0xffffffff else self.types[parent], interfaces, self.jar)
        if data:
            counts = []
            for _ in range(4):
                n, data = self.uleb(data)
                counts.append(n)
            for kind, n in enumerate(counts):
                index = 0
                for _ in range(n):
                    diff, data = self.uleb(data)
                    index += diff
                    access, data = self.uleb(data)
                    if kind < 2:
                        _, name, sig = self.field_refs[index]
                        result.fields[name, sig] = access
                    else:
                        _, data = self.uleb(data)
                        _, name, sig = self.method_refs[index]
                        result.methods[name, sig] = access
        return result


def dexes(path):
    with zipfile.ZipFile(path) as z:
        return [Dex(z.read(n), os.path.basename(path)) for n in sorted(z.namelist())
                if n.startswith('classes') and n.endswith('.dex')]


class Checker:
    def __init__(self):
        self.classes, self.errors, self.unknown = {}, [], set()

    def add(self, dex_list, replace=False):
        for dex in dex_list:
            for c in dex.classes:
                if replace or c.name not in self.classes:
                    self.classes[c.name] = c

    def get(self, name):
        c = self.classes.get(name)
        if c is None:
            self.unknown.add(name)
        return c

    def parents(self, c):
        """The class and its superclasses."""
        while c is not None:
            yield c
            c = self.get(c.parent) if c.parent else None

    def interfaces(self, c):
        """All interfaces of the class and its superclasses."""
        seen = {}
        todo = [i for p in self.parents(c) for i in p.interfaces]
        while todo:
            name = todo.pop()
            if name in seen:
                continue
            i = self.get(name)
            seen[name] = i
            if i:
                todo += i.interfaces
        return [i for i in seen.values() if i]

    def find(self, c, key, what):
        """Declaration that a reference to c resolves to: (class, flags) or None."""
        for p in self.parents(c):
            if key in getattr(p, what):
                return p, getattr(p, what)[key]
        found = [(i, getattr(i, what)[key]) for i in self.interfaces(c) if key in getattr(i, what)]
        found.sort(key=lambda f: f[1] & ABSTRACT)
        return found[0] if found else None

    def check_reference(self, ref, what, ours):
        owner, name, sig = ref
        if owner.startswith('['):
            return
        c = self.get(owner)
        if c is None:
            return
        found = self.find(c, (name, sig), what)
        label = '%s.%s%s%s' % (owner, name, ':' if what == 'fields' else '', sig)
        if not found:
            # MethodHandle.invoke etc. have any signature.
            if owner not in ('Ljava/lang/invoke/MethodHandle;', 'Ljava/lang/invoke/VarHandle;'):
                self.errors.append('missing: ' + label)
            return
        holder, flags = found
        if holder.name in ours:
            return
        if flags & PRIVATE or not flags & (PUBLIC | PROTECTED):
            self.errors.append('not accessible: ' + label)

    def check_class(self, c, ours):
        for p in list(self.parents(c))[1:]:
            if p.name in ours:
                continue
            if p.flags & FINAL:
                self.errors.append('%s extends final %s' % (c.name, p.name))
            for key, flags in c.methods.items():
                if key[0].startswith('<') or flags & (STATIC | PRIVATE):
                    continue
                if p.methods.get(key, 0) & FINAL and not p.methods[key] & PRIVATE:
                    self.errors.append('%s overrides final %s.%s%s' % ((c.name, p.name) + key))
        if c.flags & (ABSTRACT | INTERFACE):
            return
        holders = list(self.parents(c))
        interfaces = self.interfaces(c)
        wanted = {}
        for h in holders + interfaces:
            for key, flags in h.methods.items():
                if flags & ABSTRACT and not flags & STATIC:
                    wanted.setdefault(key, h)
        for key, h in sorted(wanted.items()):
            # Nearest declaration in the superclasses wins, also when it is abstract.
            nearest = next((p.methods[key] for p in holders
                            if key in p.methods and not p.methods[key] & (STATIC | PRIVATE)), None)
            if nearest is not None:
                ok = not nearest & ABSTRACT
            else:
                # A default that a more special interface has made abstract again does not count.
                declaring = [i for i in interfaces if key in i.methods]
                special = [i for i in declaring if not any(
                    i is not j and i in self.interfaces(j) for j in declaring)]
                ok = any(not i.methods[key] & (ABSTRACT | PRIVATE | STATIC) for i in special)
            if not ok:
                self.errors.append('no body in %s for abstract %s.%s%s (%s)'
                                   % ((c.name, h.name) + key + (h.jar,)))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('image')
    parser.add_argument('--apex', default=APEX)
    args = parser.parse_args()
    checker = Checker()
    with tempfile.TemporaryDirectory() as tmp:
        for i, folder in enumerate(('/system/framework', '/system/system_ext/framework')):
            out = subprocess.run(['/usr/sbin/debugfs', '-R', 'ls -p ' + folder, args.image],
                                 capture_output=True, text=True).stdout
            names = [l.split('/')[5] for l in out.splitlines() if l.count('/') > 5]
            os.mkdir('%s/%d' % (tmp, i))
            for name in names:
                if name.endswith('.jar'):
                    subprocess.run(['/usr/sbin/debugfs', '-R', 'dump %s/%s %s/%d/%s'
                                    % (folder, name, tmp, i, name), args.image],
                                   capture_output=True, check=True)
        ours_path = '%s/0/%s' % (tmp, OUR_JAR)
        for needed in (ours_path, tmp + '/0/services.jar', tmp + '/0/framework.jar'):
            if not os.path.exists(needed) or not os.path.getsize(needed):
                sys.exit('not in the image: ' + os.path.basename(needed))
        ours = dexes(ours_path)
        # Only what system_server loads before our jar may be used; other jars are not on its path.
        main_jars = ['framework.jar', 'framework-graphics.jar', 'framework-location.jar',
                     'framework-ondeviceintelligence-platform.jar', 'ext.jar',
                     'telephony-common.jar', 'voip-common.jar', 'ims-common.jar', 'services.jar',
                     'org.lineageos.platform.jar']
        checker.add(ours)
        for jar in main_jars:
            if os.path.exists('%s/0/%s' % (tmp, jar)):
                checker.add(dexes('%s/0/%s' % (tmp, jar)))
        image_classes = len(checker.classes)
    for jar in sorted(glob.glob(args.apex + '/com.android.*/javalib/*.jar')):
        if '.debug' not in jar and '.testing' not in jar:
            checker.add(dexes(jar))
    names = {c.name for d in ours for c in d.classes}
    methods = fields = 0
    for dex in ours:
        for ref in dex.method_refs:
            methods += 1
            checker.check_reference(ref, 'methods', names)
        for ref in dex.field_refs:
            fields += 1
            checker.check_reference(ref, 'fields', names)
        for name in dex.types:
            name = name.lstrip('[')
            if name.startswith('L'):
                checker.get(name)
        for c in dex.classes:
            checker.check_class(c, names)
    for name in sorted(checker.unknown):
        checker.errors.append('class not found: ' + name)
    print('%s: %d classes of ours, %d method and %d field references, against %d classes of the '
          'image and %d of the modules' % (args.image, len(names), methods, fields,
                                           image_classes - len(names),
                                           len(checker.classes) - image_classes))
    for e in sorted(set(checker.errors)):
        print('ERROR ' + e)
    print('FAILED' if checker.errors else 'OK')
    return 1 if checker.errors else 0


if __name__ == '__main__':
    sys.exit(main())
