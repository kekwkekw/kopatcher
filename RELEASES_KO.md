# 판본별 배포 운영

## 세 가지 서명

기존 패치기 APK 서명 키, 기기에서 만든 한글판 서명 키, 원격 배포 목록 서명 키를 독립적으로 관리합니다. 이 저장소에는 목록 검증용 공개키만 둡니다. 서명 PC의 Windows 사용자 보호 저장소와 원래 APK 서명 환경을 유지하세요. 공개키를 교체할 때는 기존 APK의 신뢰 관계와 전환 경로를 먼저 마련해야 합니다.

## GitHub Latest와 모드 ZIP

이 저장소의 [최신 릴리스](https://github.com/kekwkekw/kopatcher/releases/latest)는 README의 패치기 설치 링크입니다. **정식 패치기 APK만 Latest로 지정합니다.** 게임별 모드, 시험판 등 다른 자산을 올릴 때는 자동 지정을 사용하지 않습니다.

- 게시 전에 현재 패치기 안정 목록과 Latest의 태그·APK 파일명·크기·SHA-256을 대조합니다. 정식 패치기 출시 때만 새 APK 릴리스에 `--latest`를 명시합니다.
- 모든 게임의 Android 모드 ZIP은 `gh release create <태그> <ZIP> --repo kekwkekw/kopatcher --latest=false`로 게시합니다. 웹에서는 최신 릴리스 지정 옵션을 해제하고 API에서는 `make_latest`를 문자열 `"false"`로 보냅니다. 초안을 공개할 때도 같은 원칙을 적용합니다.
- 모드 게시 직후와 채널 반영 후에 아래 두 조회를 실행합니다. 첫 결과는 **현재 정식 패치기 태그와 APK**여야 합니다. 두 번째 결과는 방금 올린 모드 ZIP이어야 합니다. 파일 상태가 uploaded인지 확인하고 크기와 SHA-256을 발행 기록과 대조합니다.

```sh
gh api repos/kekwkekw/kopatcher/releases/latest --jq '[.tag_name, (.assets[] | [.name,.state,.size,.digest])]'
gh api "repos/kekwkekw/kopatcher/releases/tags/$MOD_TAG" --jq '[.tag_name, (.assets[] | [.name,.state,.size,.digest])]'
```

`MOD_TAG`는 해당 모드 ZIP에서 확장자를 뺀 이름입니다. Latest가 바뀌었다면 동시에 새 패치기가 출시됐는지 먼저 확인합니다. 모드가 Latest를 차지했으면 현재 안정 APK의 태그를 확인해 `gh release edit <정식-패치기-태그> --repo kekwkekw/kopatcher --latest`로 복원하고 재조회합니다. 기존 모드 ZIP과 태그는 설치·복구에 필요하므로 유지합니다. Latest 복구만으로는 목록 순번을 올리지 않습니다.

리리안제는 [소스 배포 절차](https://github.com/kekwkekw/lilyange-ko/blob/main/docs/UPDATE_PIPELINE_KO.md)에 따라 같은 이름의 태그에 소스 릴리스도 게시합니다. 두 저장소의 태그가 가리키는 커밋은 각 저장소 기준입니다. 모드 소스의 기준 커밋은 소스 저장소에서 확인합니다.

## 모드 출시

1. `catalog.json`에서 판본 ID, 필수 DLL 경로, 기준 로더와 원본 서명을 확인합니다. 2.2.0은 `minPatcher`를 먼저 읽어 업데이트 필요 여부를 판단합니다. `--minimum`을 생략하면 판본별 하한(걸크리R 28, 리리안제 26)을 사용하며 그보다 낮게 지정할 수 없습니다.
2. 서명 PC에서 Python과 cryptography, pywin32를 사용합니다. 기존 키를 다시 생성하지 않습니다. 입력과 출력은 저장소 밖에서 준비합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.5 --code 203 --code 204 --unity 2021.3.43f1 --input INPUT --output DIST --feeds STAGING --summary "모드 업데이트"
python tools/verify.py STAGING/stable/lilyange-r18.json DIST/LilyMod-Android-ko-v0.7.5.zip
```

3. ZIP 파일명에서 .zip을 뺀 태그로 `--latest=false`를 명시해 GitHub Release를 만듭니다. 새 파일을 올리고 공개 다운로드 경로에서 크기와 SHA-256을 확인합니다. 기존 버전의 파일을 바꾸지 않습니다.
4. 목록은 ZIP 확인 후 별도 커밋으로 main에 올립니다. 서명 대상은 payload를 Base64로 복원한 원본 바이트입니다. stable과 beta는 별도 순번을 사용합니다. 2.1.2부터 새 실행마다 목록을 조회합니다. 복귀 시 마지막 성공 후 60초가 지나면 다시 조회하고 실패 후 10초 동안 자동 재시도를 억제합니다. 수동 확인과 채널 전환은 즉시 요청하며 진행 중인 같은 요청은 공유합니다. 첫 확인에는 네트워크가 필요합니다. 철회된 목록을 수신했거나 원본·설치 대상·작업 구성이 달라지면 이전 APK를 사용할 수 없습니다.
5. 패치기와 모드의 서명 목록은 발행 시각부터 기본 365일 동안 유효합니다. `--days`로 1~365일을 지정할 수 있습니다. 만료일만 갱신할 때는 기존 배포 파일과 호환 정보를 유지하고 목록 순번을 높여 재서명합니다.
6. 철회 시 같은 ZIP과 --withdraw로 새 순번을 발행합니다. 기기가 새 목록을 받아야 효력이 생깁니다. 복구는 정상 코드를 더 높은 버전으로 발행합니다. 앱 삭제 또는 낮은 버전 강제 설치는 지원하지 않습니다.

## 모드 파일과 원본 호환 범위

발행 전에 `STAGING`에 현재 서명 목록을 같은 경로로 복사합니다. 이미 공개된 목록이 있으면 준비한 목록의 누락이나 낮은 순번을 거부합니다. `publish.py`는 `dllPath`의 DLL에서 MVID를 추출하고 `--module-id`를 지정한 경우 일치 여부를 확인합니다.

파일은 `Mods/`, `UserData/`, `Plugins/`, `UserLibs/` 아래에 둡니다. 절대 경로, 역슬래시, 제어 문자, 빈 경로 요소와 `.`·`..`는 허용하지 않습니다. ZIP에는 파일만 넣습니다. `--strict-catalog-files`를 지정하면 `allowedFiles`와 정확히 일치해야 합니다.

`--code`로 확인한 원본 코드를 나열합니다. 2.2.0부터 `--min-source-code`를 생략하면 이 목록의 최솟값이 하한입니다. 하한 이상이고 Unity 주·부 버전이 같으면 목록 사이의 누락 버전과 더 높은 버전에도 적용을 시도합니다. Unity 패치 버전만 다르면 조립할 때 사용자에게 확인합니다.

`--block-code`는 여러 번 지정할 수 있고 차단이 우선합니다. 새로 발행할 때도 유지할 차단 코드를 모두 지정합니다. 2.1.4 이하는 차단 필드를 읽지 않으므로 차단 코드를 `--code`에서도 제외합니다. 구형 패치기는 모드 파일 구성이 달라지면 최소 패치기 버전 안내 전에 목록을 거부할 수 있습니다. 구성을 바꿀 때는 패치기 업데이트 방법도 함께 공지합니다.

새로 받은 만료 목록은 거부합니다. 저장된 기존 승인 정보의 기한만 지났다면 조립·복구 시 사용자에게 확인합니다. 2.2.1부터 조립 중에 기한이 지나면 자동으로 설치창을 열지 않습니다. 준비된 APK는 게임 카드에서 ‘이전 승인본으로 설치 계속’을 선택해 재조립 없이 사용할 수 있습니다.

원본 호환 코드만 갱신할 때는 아래 예시처럼 `--from-zip`으로 공개 ZIP을 그대로 읽어 목록 순번을 올립니다. ZIP의 SHA-256은 유지됩니다. 유지할 코드와 차단 목록도 함께 지정합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.5 --code 203 --code 204 --code 205 --min-source-code 203 --block-code 206 --unity 2021.3.43f1 --from-zip DIST/LilyMod-Android-ko-v0.7.5.zip --output DIST --feeds STAGING --summary "원본 호환 범위 갱신"
```

## 변경에 따른 확인 범위

- 배포 이력 작성 시 `history.py`가 서명과 파일을 대조합니다. 소스 자료는 배포물과 파일 및 해시가 달라야 하며 APK를 소스로 지정할 수 없습니다.
- `python -B tools/verify.py --check-live --warn-days 45`로 공개 목록의 서명·형식·만료와 배포 이력을 검사합니다. 남은 기간이 45일 미만이면 경고하고 만료되면 실패합니다. GitHub Actions는 main 푸시, PR, 매주 월요일 00:00 UTC와 수동 실행 시 이 검사와 테스트를 실행합니다.
- 목록 만료일만 바꾸면 새 목록과 기존 배포 파일의 연결을 확인합니다. 앱 재설치나 게임 접속은 필요하지 않습니다.
- 설치 및 전환 규칙을 변경하면 해당 판정과 영향받는 실기 경로를 확인합니다. 기존 한글판은 덮어쓰고, 바뀐 모드는 기기에서 실제로 로드된 버전까지 확인합니다. 일상 유지보수에 초기 적대적 검증 전 과정을 요구하지 않습니다.
