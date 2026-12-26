# 판본별 배포 운영

## 세 가지 서명

기존 패치기 APK 서명 키, 기기에서 만든 한글판 서명 키, 원격 배포 목록 서명 키를 독립적으로 관리합니다. 이 저장소에는 목록 검증용 공개키만 둡니다. 서명 PC의 Windows 사용자 보호 저장소와 원래 APK 서명 환경을 유지하세요. 공개키를 교체할 때는 기존 APK의 신뢰 관계와 전환 경로를 먼저 마련해야 합니다.

## 모드 출시

1. `catalog.json`에서 판본 ID, 필수 DLL 경로, 기준 로더와 원본 서명을 확인합니다. 2.2.0은 `minPatcher`를 먼저 읽어 업데이트 필요 여부를 판단합니다. `--minimum`을 생략하면 판본별 하한(걸크리R 28, 리리안제 26)을 사용하며 그보다 낮게 지정할 수 없습니다.
2. 서명 PC에서 Python과 cryptography, pywin32를 사용합니다. 기존 키를 다시 생성하지 않습니다. 입력과 출력은 저장소 밖에서 준비합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.5 --code 203 --code 204 --unity 2021.3.43f1 --input INPUT --output DIST --feeds STAGING --summary "모드 업데이트"
python tools/verify.py STAGING/stable/lilyange-r18.json DIST/LilyMod-Android-ko-v0.7.5.zip
```

3. ZIP 파일명에서 .zip을 뺀 태그로 GitHub Release를 만듭니다. 새 파일을 올리고 공개 다운로드 경로에서 크기와 SHA-256을 확인합니다. 기존 버전의 파일을 바꾸지 않습니다.
4. 목록은 ZIP 확인 후 별도 커밋으로 main에 올립니다. 서명 대상은 payload를 Base64로 복원한 원본 바이트입니다. stable과 beta는 별도 순번을 사용합니다. 2.1.2부터 패치기를 새로 열면 각 목록을 조회합니다. 같은 화면으로 복귀하면 목록별 마지막 성공 후 60초 이상 지났을 때 조회하며 실패 직후 10초간 자동 재시도를 억제합니다. 수동 확인과 채널 전환은 즉시 요청하고 진행 중인 같은 요청은 공유합니다. 첫 확인에는 네트워크가 필요합니다. 실패하면 이전 확인 시각을 표시하고 유효한 승인 목록과 해시가 일치하는 ZIP만 재사용합니다. 만료·철회되거나 설치 조건이 바뀌면 이전 APK도 사용할 수 없습니다.
5. 패치기와 모드의 서명 목록은 발행 시각부터 기본 365일 동안 유효합니다. `--days`로 1~365일을 지정할 수 있습니다. 만료일만 갱신할 때는 기존 배포 파일과 호환 정보를 유지하고 목록 순번을 높여 재서명합니다.
6. 철회 시 같은 ZIP과 --withdraw로 새 순번을 발행합니다. 기기가 새 목록을 받아야 효력이 생깁니다. 복구는 정상 코드를 더 높은 버전으로 발행합니다. 앱 삭제 또는 낮은 버전 강제 설치는 지원하지 않습니다.

## 2.2.0 모드 파일과 원본 호환 범위

발행 전에 `STAGING`에 현재 서명 목록을 같은 경로로 복사합니다. 이미 공개된 목록이 있으면 준비한 목록의 누락이나 낮은 순번을 거부합니다. `publish.py`는 `dllPath`의 DLL에서 MVID를 추출하고 `--module-id`를 지정한 경우 일치 여부를 확인합니다.

파일은 `Mods/`, `UserData/`, `Plugins/`, `UserLibs/` 아래에 둡니다. 절대 경로, 역슬래시, 제어 문자, 빈 경로 요소와 `.`·`..`는 허용하지 않습니다. ZIP에는 파일만 넣습니다. `--strict-catalog-files`를 지정하면 `allowedFiles`와 정확히 일치해야 합니다.

`--code`로 확인한 원본 코드를 나열합니다. `--min-source-code`를 지정하면 `minSourceCode` 이상이면서 Unity 계열이 같은 원본에도 자동 적용합니다. `--block-code`는 여러 번 지정할 수 있고 `blockedSourceCodes`의 차단이 우선합니다.

원본 호환 코드만 갱신할 때는 아래 예시처럼 `--from-zip`으로 공개 ZIP을 그대로 읽어 목록 순번을 올립니다. ZIP의 SHA-256은 유지됩니다. 유지할 코드와 차단 목록도 함께 지정합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.7.5 --code 203 --code 204 --code 205 --min-source-code 203 --block-code 206 --unity 2021.3.43f1 --from-zip DIST/LilyMod-Android-ko-v0.7.5.zip --output DIST --feeds STAGING --summary "원본 호환 범위 갱신"
```

## 변경에 따른 확인 범위

- 배포 이력 작성 시 `history.py`가 서명과 파일을 대조합니다. 소스 자료는 배포물과 파일 및 해시가 달라야 하며 APK를 소스로 지정할 수 없습니다.
- `python -B tools/verify.py --check-live --warn-days 45`로 공개 목록의 서명·형식·만료와 배포 이력을 검사합니다. 남은 기간이 45일 미만이면 경고하고 만료되면 실패합니다. GitHub Actions는 main 푸시, PR, 매주 월요일 00:00 UTC와 수동 실행 시 이 검사와 테스트를 실행합니다.
- 목록 만료일만 바꾸면 새 목록과 기존 배포 파일의 연결을 확인합니다. 앱 재설치나 게임 접속은 필요하지 않습니다.
- 설치 및 전환 규칙을 변경하면 해당 판정과 영향받는 실기 경로를 확인합니다. 기존 한글판은 덮어쓰고, 바뀐 모드는 기기에서 실제로 로드된 버전까지 확인합니다. 일상 유지보수에 초기 적대적 검증 전 과정을 요구하지 않습니다.
