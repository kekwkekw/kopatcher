# 판본별 배포 운영

## 세 가지 서명

기존 패치기 APK 서명 키, 기기에서 만든 한글판 서명 키, 원격 배포 목록 서명 키를 독립적으로 관리합니다. 이 저장소에는 목록 검증용 공개키만 둡니다. 서명 PC의 Windows 사용자 보호 저장소와 원래 APK 서명 환경을 유지하세요. 공개키를 교체할 때는 기존 APK의 신뢰 관계와 전환 경로를 먼저 마련해야 합니다.

## 모드 ZIP의 위치와 GitHub Latest

패치기 자체 APK와 `channels/patcher/stable.json`, 게임별 `channels/{stable,beta}/<판본>.json`과 이력은 KoPatcher에서 관리합니다. [패치기 Latest](https://github.com/kekwkekw/kopatcher/releases/latest)는 정식 패치기 릴리스를 가리킵니다. 2.3.0 릴리스에는 APK와 대응 소스 ZIP이 있습니다. 게임의 번역 CDN은 독립적으로 갱신합니다.

**KoPatcher 2.3.0부터** 아래 시작 버전 이상의 모드 ZIP을 게임별 저장소에서 먼저 찾습니다. 2.2.1 이하에서는 계속 KoPatcher의 호환 릴리스를 사용합니다.

| 판본 | 게임 저장소 | 적용 시작 버전 | 태그 |
|---|---|---|---|
| `lilyange-r18` | `kekwkekw/lilyange-ko` | 0.7.5 | `LilyMod-Android-ko-v<버전>` |
| `girlscreation-r18` | `kekwkekw/gctrans` | 1.0.13 | `GCCanvas-Android-ko-v<버전>` |

- [내장 카탈로그](app/src/main/assets/catalog.json)의 `artifact`, `modOrigin.repo`, `modOrigin.fromVersion`으로 경로를 정합니다. 새 게임도 해당 판본에 이 값을 넣습니다. 목록에 URL을 넣지 않습니다. 시작 버전 미만이나 매핑이 없는 기존 판본은 KoPatcher만 사용합니다.
- 파일명은 `<태그>.zip`입니다. 설치·갱신·복구 모두 서명된 해시 기준 캐시를 먼저 검사합니다. 적용 버전부터 게임 저장소가 HTTP 404를 돌려준 경우에만 KoPatcher의 같은 태그·파일명으로 다시 요청합니다. 403, 시간 초과, 경로 위반, 파일 손상, 서명·해시 오류는 대체 조건이 아닙니다. 다른 버전이나 다른 채널로 넘어가지 않습니다.
- 2.2.1 지원 중에는 **새 버전도 반드시 두 곳에 같은 파일을 게시**합니다. 안정판과 시험판 모두 적용합니다. 같은 태그를 공유하면 바이트도 같아야 합니다. 예전 태그 및 자산은 보존합니다. 병행 게시 종료는 구형 앱의 복구와 최소 지원 버전을 별도로 결정한 뒤 진행합니다.

### 2.3.0 전환 기록

[리리안제 0.7.5](https://github.com/kekwkekw/lilyange-ko/releases/tag/LilyMod-Android-ko-v0.7.5)는 기존 소스 릴리스에 설치 ZIP을 추가했습니다. [걸크리R 1.0.13](https://github.com/kekwkekw/gctrans/releases/tag/GCCanvas-Android-ko-v1.0.13)은 [배포 이력의 소스 커밋](history/released/girlscreation-r18/stable/5.json)을 기준으로 Android 전용 태그를 사용합니다. PC판 태그와 Latest는 그대로 유지합니다. 기존과 같은 설치 파일을 두 곳에 게시해 모드 버전·해시·호환 범위를 유지했습니다. 패치기 자체 업데이트는 [별도 절차](OPERATIONS_D_KO.md)를 따릅니다.

### 새 버전 병행 게시와 장애 대응

- `tools/mod_plan.py`에 설치 ZIP과 서명 목록을 넘겨 두 게시 경로를 확인합니다. 이 도구는 서명과 파일을 확인하고 URL을 출력합니다.
- 게임 저장소의 검증한 소스 커밋에 해당 태그를 둡니다. 새 Android 전용 릴리스는 `gh release create <태그> <ZIP> --repo <게임-저장소> --verify-tag --latest=false`를 사용합니다. 리리안제 정식 소스와 함께 게시할 때는 [LilyMod 절차](https://github.com/kekwkekw/lilyange-ko/blob/main/docs/UPDATE_PIPELINE_KO.md)를 따릅니다. 기존 릴리스에는 `gh release upload <태그> <ZIP> --repo <게임-저장소>`로 누락 파일만 추가합니다.
- KoPatcher의 새 호환 릴리스에는 항상 `gh release create <태그> <같은-ZIP> --repo kekwkekw/kopatcher --latest=false`를 사용합니다. 초안 공개 시에도 최신 지정은 끕니다. 양쪽 공개 확인 후에만 새 서명 목록과 이력을 반영합니다. 두 저장소에서 태그 이름은 같고 커밋은 각 저장소 기준입니다.
- 게시 전후 및 채널 갱신 후에 Latest와 해당 태그의 공개 자산을 확인합니다. KoPatcher Latest는 현재 정식 APK, gctrans Latest는 PC판이어야 합니다. 다른 출시와 겹치지 않았는지 확인한 뒤 오지정된 경우에만 `gh release edit <정상-태그> --repo <저장소> --latest`로 되돌립니다. Latest 복원에는 재서명이 필요 없습니다.

```sh
gh api "repos/$REPO/releases/latest" --jq '[.tag_name, .assets[].name]'
gh api "repos/$REPO/releases/tags/$MOD_TAG" --jq '[.tag_name, (.assets[] | [.name,.state,.size,.digest])]'
```

- 한쪽만 게시됐다면 목록 전환을 보류합니다. 공개 후 파일 누락은 원래 서명한 정확한 ZIP만 복구합니다. 잘못된 내용이나 버전 충돌은 기존 목록 철회와 더 높은 정상 버전으로 처리합니다. 승인된 버전을 낮추거나 해시를 바꾸지 않습니다.
- 경로 코드 변경 시에는 기존 컴파일 클래스 경로로 `python -B tests/mod_origins.py --classpath "<CP>" <리리안제-ZIP> <걸크리-ZIP>`을 실행할 수 있습니다. 공개 안정 목록과 로컬 ZIP을 사용하며 HTTP 응답은 모의 처리합니다.

## 모드 출시

아래 명령의 버전과 원본 코드는 예시입니다. 실제 배포 시에는 해당 판본의 승인된 값을 사용합니다.

1. `catalog.json`에서 판본 ID, 필수 DLL 경로, 기준 로더와 원본 서명을 확인합니다. 2.2.0부터 지원 형식의 목록에서 `minPatcher`를 읽어 업데이트 필요 여부를 판단합니다. `--minimum`을 생략하면 판본별 하한(걸크리R 28, 리리안제 26)을 사용하며 그보다 낮게 지정할 수 없습니다.
2. 서명 PC에서 Python과 cryptography, pywin32를 사용합니다. 기존 키를 다시 생성하지 않습니다. 입력과 출력은 저장소 밖에서 준비합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.6 --code 204 --code 206 --unity 2021.3.43f1 --input INPUT --output DIST --feeds STAGING --summary "모드 업데이트"
python tools/mod_plan.py STAGING/stable/lilyange-r18.json DIST/LilyMod-Android-ko-v0.7.6.zip
```

3. 위 병행 게시 절차를 따릅니다. 공개 ZIP마다 같은 목록으로 `tools/verify.py <목록> <ZIP>`을 실행합니다.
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

이 예시에서는 원본 코드의 최솟값이 204이므로 `--min-source-code`를 생략합니다. 원본 버전 하한은 204로, 리리안제의 최소 패치기 코드는 26으로 유지됩니다. `--min-source-code`나 `--block-code`를 명시하거나 ZIP의 파일 목록이 `allowedFiles`와 다르면 `--minimum`을 30 이상으로 지정해야 합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.5 --code 204 --code 206 --code 207 --unity 2021.3.43f1 --from-zip DIST/LilyMod-Android-ko-v0.7.5.zip --output DIST --feeds STAGING --summary "원본 호환 범위 갱신"
```

## 변경에 따른 확인 범위

- 배포 이력 작성 시 `history.py`가 서명과 파일을 대조합니다. 소스 자료는 배포물과 파일 및 해시가 달라야 하며 APK를 소스로 지정할 수 없습니다. 새 이력에는 `sourceBase`로 소스 커밋을 남기고, `sourceKind`로 일반 소스 자료(`source`)와 DLL 등 설치 ZIP 내부의 빌드 입력물(`build-input`)을 구분합니다. 기존 기록은 그대로 유지합니다.
- `python -B tools/verify.py --check-live --warn-days 45`로 공개 목록의 서명·형식·만료와 배포 이력을 검사합니다. 현재 목록의 순번이 같은 게임·채널의 공개 이력보다 낮거나 동일 순번의 내용이 다르면 중단합니다. 먼저 공개한 목록에 나중에 이력을 추가할 수 있습니다. 발행 전 최신 main과도 대조하세요. 남은 기간이 45일 미만이면 경고하고 만료되면 실패합니다. GitHub Actions는 main 푸시, PR, 매주 월요일 00:00 UTC와 수동 실행 시 이 검사와 테스트를 실행합니다.
- 목록 만료일만 바꾸면 새 목록과 기존 배포 파일의 연결을 확인합니다. 앱 재설치나 게임 접속은 필요하지 않습니다.
- 설치 및 전환 규칙을 변경하면 해당 판정과 영향받는 실기 경로를 확인합니다. 기존 한글판은 덮어쓰고, 바뀐 모드는 기기에서 실제로 로드된 버전까지 확인합니다. 일상 유지보수에 초기 적대적 검증 전 과정을 요구하지 않습니다.
