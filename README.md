# KoPatcher

[![Latest Release](https://img.shields.io/github/v/release/kekwkekw/kopatcher?filter=kopatcher-v*&label=Latest%20Release)](https://github.com/kekwkekw/kopatcher/releases/latest)
[![Verify](https://github.com/kekwkekw/kopatcher/actions/workflows/verify.yml/badge.svg)](https://github.com/kekwkekw/kopatcher/actions/workflows/verify.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue)](LICENSE)

Android의 원본 게임을 읽어 별도 한글판을 기기에서 만드는 설치기입니다. 원본 게임·계정·저장 데이터는 배포하지 않습니다.

> **KoPatcher 및 공식 배포 모드는 무료 오픈소스입니다.** 공식 배포처는 <https://github.com/kekwkekw/kopatcher>입니다.
> GitHub Releases에는 패치기 APK(`kopatcher-v*`)와 기존 버전 호환용 모드 ZIP이 함께 표시될 수 있습니다. **패치기 APK만 직접 설치하세요.** 게임 모드는 패치기가 자동으로 내려받습니다.

## 설치와 업데이트

**이미 설치했다면 패치기와 한글판을 그대로 두세요.** 패치기를 삭제하거나 앱 데이터를 지우면 한글판 업데이트에 필요한 기기별 서명 키가 사라질 수 있습니다.

### 처음 설치할 때

1. 원본 게임을 설치합니다. [최신 패치기 릴리스](https://github.com/kekwkekw/kopatcher/releases/latest)에서 `KoPatcher-v<버전>.apk`를 받아 다운로드 폴더에서 엽니다.
2. ‘한패 설치기’를 열고 게임 카드에서 제공 버전을 확인한 뒤 **한글판 만들기**를 누릅니다. 기본은 안정 채널입니다. 패치기가 모드 ZIP을 받아 한글판을 만드는 데 몇 분 걸릴 수 있습니다.
3. Android 설치창에서 한글판을 설치합니다. 권한 설정에서 돌아왔거나 설치창을 닫았다면 해당 게임 카드에서 **설치 계속**을 누릅니다.
4. 한글판을 실행하고 게임의 추가 데이터 다운로드를 마칩니다. 데이터가 많을 수 있어 Wi-Fi를 권장합니다. DMM 로그인 후 앱을 고르는 창이 뜨면 **걸크리R** 또는 **리리안제**를 선택하세요. 원본과 아이콘이 같을 수 있습니다. ‘한 번만’을 선택하면 다음 창에서도 한글판을 골라야 할 수 있습니다.

**삼성 기기에서 설치 권한을 묻는 경우**

Android는 APK를 여는 앱마다 설치 권한을 따로 관리합니다. ‘내 파일’에서 패치기 APK를 열 때는 ‘내 파일’, 패치기로 한글판을 설치하거나 패치기 자체를 업데이트할 때는 ‘한패 설치기’가 출처입니다. ‘앱 설치 권한 설정’에서 출처를 확인하고 설치에 필요한 앱에만 ‘이 출처의 앱 설치 허용’을 켜세요. 설치 후에는 다시 꺼도 됩니다.

### 설치 후 확인과 업데이트

- **실행 확인** · 카드의 ‘최신’은 설치 버전을 뜻합니다. 게임을 한 번 실행한 뒤 패치기로 돌아와 게임 상세에서 마지막 실행 버전과 ‘초기화 완료’, ‘번역 동기화 완료’를 확인하세요. 실행 기록은 기기에만 저장됩니다.
- **첫 실행에 원본 이미지가 보일 때** · 게임 모드가 번역 데이터를 별도로 받습니다. 동기화가 끝나면 게임을 완전히 종료하고 다시 실행해 보세요. 초기화 실패가 반복되면 ‘한글판 복구’를 사용하세요.
- **패치기 업데이트** · 2.1.1 이상은 ‘업데이트 다시 확인’ 후 ‘패치기 업데이트’를 선택하세요. 2.1.0은 최신 APK를 직접 받아 기존 패치기 위에 설치하세요.
- **게임과 모드 업데이트** · 원본 게임을 먼저 업데이트한 뒤 해당 카드에서 한글판을 업데이트합니다. 모드만 바뀌었다면 패치기 APK를 다시 받을 필요가 없습니다. 시험판이 없으면 ‘안정판으로 전환’을 누르세요. 네트워크 확인 중에도 기존 한글판을 실행할 수 있습니다.

### 2.3.0 변경점

- 지원 버전의 모드 ZIP은 게임별 저장소에서 먼저 받습니다. 해당 파일 요청에 404가 반환되면 KoPatcher에서 같은 파일을 찾습니다. [적용 버전과 배포 경로](RELEASES_KO.md)
- 새 홈 화면에서 게임별 설치 상태와 진행 상황을 확인할 수 있습니다. 설정에서 테마와 마스코트 표시 방식을 고를 수 있습니다.
- 설치창을 취소해도 ‘설치 계속’으로 이어갈 수 있습니다. 원본이나 채널이 바뀌어 더 이상 쓸 수 없는 파일은 게임 상세의 ‘설치 대기 취소’에서 정리하세요. 설치된 한글판과 기기 서명 키는 유지됩니다.
- 패치기 자체 업데이트를 다운로드하는 동안 한글판 설치·복구와 채널 전환을 잠시 멈춥니다. 이미 설치한 한글판은 실행할 수 있습니다.
- 설정의 ‘패치 진행·완료 알림 설정’에서 알림을 관리할 수 있습니다. 알림을 꺼도 패치는 진행됩니다.
- 대기 파일의 용량을 중복 계산하던 문제를 고치고, 현재 쓰는 Unity 캐시를 재사용하도록 정리 기준을 맞췄습니다.

### 2.2.1 변경점

- KoPatcher 전용 E5-1 아이콘을 적용했습니다.
- 설치 완료 판정을 개선했습니다. 배포 정보가 만료됐거나 Unity 패치 버전이 다르면 설치 재개 전에 다시 확인하며, 배포 목록을 확인하는 동안에는 설치를 보류합니다.
- 패치기 업데이트 설치 직전에 APK 크기와 배포 정보를 다시 확인합니다. Android API 28 이상에서는 `SigningInfo`로 서명 인증서를 조회합니다.
- 배포 도구가 허용·차단 버전의 중복과 모드별 최소 패치기 버전을 검증합니다.
- Apache-2.0 라이선스와 서드파티 고지를 APK의 `assets/licenses/`에 자동으로 포함합니다.

### 2.2.0 변경점

- 원본 게임이 목록의 `minSourceCode` 이상이고 Unity 계열이 같으면 새 버전에도 모드를 자동 적용할 수 있습니다. `blockedSourceCodes`에 지정된 버전은 차단합니다.
- 지원하는 목록 형식을 읽고 `minPatcher`를 확인합니다. 더 새 패치기가 필요하면 패치기를 먼저 업데이트하세요. 모드 파일은 `Mods/`, `UserData/`, `Plugins/`, `UserLibs/` 아래의 안전한 상대 경로만 허용합니다.
- 설치가 끝난 APK 파일, 오래된 패키지와 지원이 종료된 게임의 작업 파일을 자동 정리합니다. 문제가 생기면 ‘진단 로그 공유’ 버튼으로 로그를 전달할 수 있습니다.

### 걸즈 크리에이션 R 기존 사용자

2.1.4부터 지원하는 기존 GCMod 7.0.3 한글판은 ‘GCCanvas로 전환’을 선택하고 Android에서 **업데이트**를 누릅니다. 한글판 이름은 ‘걸크리R’입니다. 최신 게임의 모드 설정은 구형 GCMod와 별도로 관리됩니다. 서명 불일치 또는 미확인 모드라면 기존 앱을 보존하고 카드에 표시된 문구와 설치 이력을 확인하세요.

지원 기준은 arm64 단일 원본 APK입니다. [걸즈 크리에이션 R 안정 목록](channels/stable/girlscreation-r18.json)과 [리리안제 안정 목록](channels/stable/lilyange-r18.json)이 각 게임의 호환 범위를 정합니다. 일반판은 이번 걸즈 크리에이션 R의 전환 대상에서 제외됩니다.

## 새 게임 제안과 모드 기여

[신규 게임·판본 등록 신청](https://github.com/kekwkekw/kopatcher/issues/new?template=new_game.yml)에서 지원을 제안할 수 있습니다. 직접 개발한 모드를 연결하려면 [기여 안내](CONTRIBUTING.md)와 [Android 모드 개발 규약](docs/ANDROID_MOD_KO.md)을 확인하세요.

## 유지보수

- `catalog.json`의 구형 `versions` 매핑은 기존 설치본 식별용으로 유지합니다. 실제 제공 버전은 [서명된 채널 목록](channels/)이 결정합니다.
- 앱과 엔진은 이 저장소에서 관리합니다. 패치기, 판본별 모드, 번역 CDN의 버전은 독립적입니다. Android 설치기는 2.0.3과 동일한 앱 ID 및 개발자 서명을 유지합니다. 한글판은 기기별 기존 키를 사용합니다.
- Android 프로젝트는 JDK 17 이상, SDK 35, 빌드 도구 36, NDK 27.2, CMake 3.22.1 기준입니다. Unity Android 모듈의 NDK 위치는 `local.properties`의 `kopatcher.ndkPath`에 지정합니다. CI에서는 JDK 21과 Gradle 9.8.0을 사용합니다.
- 새 작업 폴더에서 `python tools/inputs.py <경로>`로 잠금 목록에 맞는 Android 엔진과 로더를 복원하고 `gradle :app:assembleRelease`로 서명 전 APK를 만듭니다. [빌드 안내](engine/patches/README.md)를 참조하세요. 구형 GCMod 번들은 APK에 동봉하지 않습니다.
- `tools/publish.py`가 DLL에서 MVID를 자동으로 읽습니다. 원본 호환 코드만 바뀌면 `--from-zip`으로 기존 ZIP을 재사용합니다. `python -B tools/verify.py --check-live`로 배포 목록과 이력을 검증할 수 있습니다. GitHub Actions에서도 이 검사와 테스트를 실행합니다.
- [패치기 자체 업데이트 및 복구](OPERATIONS_D_KO.md) · [모드 배포 운영](RELEASES_KO.md)에서 서명·승격 순서와 복구 제약을 확인하세요.

## 라이선스 및 고지

KoPatcher 코드는 [Apache-2.0](LICENSE)으로 배포합니다. KoPatcher 브랜드, E5-1 아이콘, 오리지널 캐릭터·UI 아트와 공식 서명 키에 대한 권리는 kekwkekw가 별도로 유보합니다. [권리 및 배포 고지](NOTICE)와 [서드파티 목록](THIRD_PARTY_LICENSES/THIRD_PARTY_NOTICES.md)을 참조하세요.

Il2CppInterop에는 [LGPL-3.0-only](THIRD_PARTY_LICENSES/LGPL-3.0.txt)가 적용됩니다. [Common·수정된 Generator 전체 소스](engine/third_party/Il2CppInterop/src)를 제공합니다. 재빌드와 DLL 교체 방법은 [빌드 안내](engine/patches/README.md)에 있습니다.
