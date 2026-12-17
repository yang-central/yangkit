#!/usr/bin/env python3
"""Compare YangKit's existing public/protected Java API in two packaged Maven trees."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile


def artifacts(root):
    jars = {}
    for pom in sorted(root.glob('yangkit-*/pom.xml')):
        target = pom.parent / 'target'
        module = pom.parent.name
        files = [p for p in target.glob(module + '-*.jar')
                 if not p.name.endswith(('-sources.jar', '-javadoc.jar', '-tests.jar'))]
        if len(files) != 1:
            raise ValueError(f'Expected one packaged artifact in {target}, got {files}')
        jars[module] = files[0]
    if not jars:
        raise ValueError(f'No YangKit artifacts in {root}')
    return jars


def signatures(jars):
    # Include the owning artifact to detect classes moving between modules.
    api = {}
    owners = {}
    for module, jar in jars.items():
        with ZipFile(jar) as archive:
            for entry in archive.namelist():
                if not entry.endswith('.class') or entry.startswith('META-INF/') or entry.endswith('package-info.class'):
                    continue
                name = entry[:-6].replace('/', '.')
                if name in owners:
                    raise ValueError(f'Duplicate class {name}')
                owners[name] = module
    names = sorted(owners)
    cp = os.pathsep.join(map(str, jars.values()))
    for offset in range(0, len(names), 150):
        batch = names[offset:offset + 150]
        dump = subprocess.check_output(['javap', '-protected', '-s', '-constants', '-classpath', cp] + batch,
                                       text=True)
        seen = set()
        for block in re.split(r'^\}', dump, flags=re.MULTILINE):
            header = re.search(r'^([^\n]*?\b(?:class|interface) ([\w.$]+)[^\n]*?) \{$', block, re.MULTILINE)
            if not header:
                continue
            declaration, name = header.groups()
            seen.add(name)
            if not declaration.startswith(('public ', 'protected ')):
                continue
            members = set()
            for member, descriptor in re.findall(r'^  ((?:public|protected) .*);\n    descriptor: (.+)$',
                                                  block, re.MULTILINE):
                # Synchronization is an implementation detail, not a linking requirement.
                member = re.sub(r'^(public|protected) synchronized ', r'\1 ', member)
                members.add((member, descriptor))
            api[owners[name], name] = (declaration, members)
        if seen != set(batch):
            raise ValueError(f'Unparsed class headers: {seen.symmetric_difference(batch)}')
    return api


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    args = parser.parse_args()
    jars = artifacts(args.baseline)
    old = signatures(jars)
    new = signatures(artifacts(args.candidate))
    failures = []
    additions = 0
    for key, (declaration, members) in sorted(old.items()):
        if key not in new:
            failures.append(f'Missing class {key}')
            continue
        current, available = new[key]
        if declaration != current:
            failures.append(f'Class changed: {declaration} -> {current}')
        for method, desc in sorted(members - available):
            failures.append(f'Missing or changed in {key}: {method} [{desc}]')
        for method, desc in sorted(available - members):
            additions += 1
            if ' abstract ' in method:
                failures.append(f'New abstract member in {key}: {method} [{desc}]')
            else:
                print(f'Added in {key[1]}: {method}')
    print(f'Baseline: {len(jars)} jars, {len(old)} types, {sum(len(m) for _, m in old.values())} members')
    print(f'New types: {len(new.keys() - old.keys())}, additions to existing types: {additions}')
    for message in failures:
        print(message)
    print(f'Incompatible changes: {len(failures)}')
    return int(bool(failures))


if __name__ == '__main__':
    sys.exit(main())
