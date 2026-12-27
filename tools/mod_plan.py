"""Print the installation asset destinations without creating tags or publishing."""
import argparse
import json
from pathlib import Path

from verify import ASSETS, read_signed, verify_archive


def destinations(game, version):
    origin = game.get('modOrigin')
    if origin and tuple(map(int, version.split('.'))) >= tuple(map(int, origin['fromVersion'].split('.'))):
        yield origin['repo']
    # 2.2.1 and earlier construct this URL even for a brand new version.
    yield 'kekwkekw/kopatcher'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('feed', type=Path)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    _, info = read_signed(args.feed)
    verify_archive(args.feed, args.archive, info)
    if not info['enabled']:
        print('Withdrawn. Keep existing assets. No new upload.')
        return
    games = json.loads((ASSETS / 'catalog.json').read_bytes())['games']
    game = next(g for g in games if g['id'] == info['edition'])
    print('Plan only. Use the same file for every destination.', info['bytes'], 'bytes')
    print('Keep existing tags/assets. For new Android-only releases use --latest=false.')
    for repo in destinations(game, info['version']):
        print(f'https://github.com/{repo}/releases/download/{args.archive.stem}/{args.archive.name}')


if __name__ == '__main__':
    main()
