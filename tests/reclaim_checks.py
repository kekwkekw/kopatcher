"""Compile and run ReclaimChecks with the same JSON shims as version_matrix."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from version_matrix import JSON_ARRAY, JSON_OBJECT, TESTS


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--classpath', required=True)
    parser.add_argument('--java', default='java')
    parser.add_argument('--javac', default='javac')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        inputs = [TESTS / 'ReclaimChecks.java']
        for name, source in (('JSONObject', JSON_OBJECT), ('JSONArray', JSON_ARRAY)):
            path = Path(tmp) / f'{name}.java'
            path.write_bytes(source.encode('utf-8'))
            inputs.append(path)
        subprocess.run([args.javac, '-encoding', 'UTF-8', '-classpath', args.classpath,
                        '-d', tmp, *map(str, inputs)], check=True)
        cp = os.pathsep.join([tmp, args.classpath])
        subprocess.run([args.java, '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
                        '-classpath', cp, 'ReclaimChecks'], check=True)


if __name__ == '__main__':
    main()
