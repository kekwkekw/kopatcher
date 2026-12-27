"""Offline smoke test with an existing signed stable feed and its actual install ZIP."""
import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
from verify import ASSETS, read_signed, verify_archive

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--classpath', required=True)
parser.add_argument('archives', type=Path, nargs='+')
args = parser.parse_args()
games = json.loads((ASSETS / 'catalog.json').read_bytes())['games']
for archive in args.archives:
    game = next(g for g in games if archive.name.startswith(g['artifact'] + '-v'))
    origin = game['modOrigin']
    feed = ROOT / 'channels/stable' / (game['id'] + '.json')
    _, info = read_signed(feed)
    verify_archive(feed, archive, info)
    subprocess.run(['java', '-cp', args.classpath, ROOT / 'tests/ModOriginChecks.java',
                    archive, game['id'], game['artifact'], origin['repo'], origin['fromVersion'],
                    info['version'], info['sha256'], game['dllPath'],
                    *(v for entry in info['files'].items() for v in entry)], check=True)
