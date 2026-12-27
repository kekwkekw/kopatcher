# Android 모드를 KoPatcher에 연결하기

[기여 안내](../CONTRIBUTING.md) · [게임 등록 신청](https://github.com/kekwkekw/kopatcher/issues/new?template=new_game.yml) · [카탈로그 JSON 예시](examples/catalog.example.json) · [배포 운영](../RELEASES_KO.md)

이 문서는 Android 모드가 있거나 개발 중인 기여자를 위한 안내입니다. **게임을 제안하는 단계에서는 기술 정보가 모두 필요하지 않습니다.** 새 판본 지원에는 패치기 변경이 필요하고, 등록 후 같은 방식으로 배포하는 모드 업데이트는 게임별로 진행할 수 있습니다.

## 1. 지원 가능성 확인

현재 대상은 **ARM64 Unity IL2CPP 단일 APK**입니다. [원본 판정 코드](../app/src/main/java/kr/kopatcher/app/engine/UnityVersionReader.kt)는 아래 두 파일이 비어 있지 않은지 확인합니다.

```text
lib/arm64-v8a/libil2cpp.so
assets/bin/Data/Managed/Metadata/global-metadata.dat
```

원본 패키지명, 서명 인증서의 SHA-256 지문, 확인한 원본 `versionCode`와 Unity 버전을 준비합니다. 분할 APK, 다른 엔진, 다른 로더가 필요한 게임은 먼저 이슈에서 지원 범위를 논의해 주세요. 두 파일이 있어도 로그인 복귀와 실제 로더 호환성은 따로 확인해야 합니다.

## 2. 설치용 ZIP 준비

예시 모드의 첫 버전은 1.0.0입니다. 소스·문서와 설치 파일을 구분하고, 설치 ZIP의 최상위에는 아래와 같이 상대 경로를 바로 넣습니다.

```text
SampleMod-Android-ko-v1.0.0.zip
└── Mods/
    └── SampleMod.dll
```

- ZIP의 실제 항목은 파일만 포함합니다. 위 그림의 `Mods/`는 경로를 나타냅니다. 상위 프로젝트 폴더나 빈 디렉터리 항목을 추가하지 마세요.
- 허용되는 경로 시작은 `Mods/`, `UserData/`, `Plugins/`, `UserLibs/`입니다. 구분자는 `/`를 사용합니다. 중복 경로, 절대 경로, 역슬래시, 빈 구성 요소, `.`·`..`는 허용되지 않습니다.
- 주 DLL은 `dllPath`와 경로 및 대소문자가 같아야 합니다. 도구가 최종 DLL에서 모듈 식별자(MVID)를 읽습니다. 폰트 등 부속 파일을 포함하면 필요한 고지 파일도 함께 관리합니다.
- [현행 설치기](../app/src/main/java/kr/kopatcher/app/model/ReleaseChannel.kt)는 ZIP 자체와 압축 해제 후 개별 파일을 각각 128 MiB로 제한합니다. 빈 파일은 제외하고 압축 해제 후 전체 크기는 256 MiB 이내로 맞춥니다.
- 공개 버전은 `1.0.0`과 같은 숫자 세 부분으로 표기합니다. 시험판은 `beta` 채널로 구분합니다. 같은 버전을 공유하는 채널은 같은 ZIP을 사용합니다. 공개한 파일을 바꾸려면 새 버전을 발행합니다.

모드 담당자는 소스 저장소와 커밋, 빌드 방법, 최종 입력 파일 또는 설치 ZIP, 동봉 파일의 라이선스와 변경 요약을 준비합니다. 원본 게임 APK나 설치된 한글판을 전송할 필요는 없습니다.

## 3. 판본 등록 PR

[예시 파일](examples/catalog.example.json)은 형식을 보여 주는 가상 카탈로그입니다. **반복 숫자로 채운 해시, 패키지명, 저장소, 버전 코드 33 등은 예시 값**입니다. 실제 등록 시에는 [앱 카탈로그](../app/src/main/assets/catalog.json)의 기존 `games` 배열에 검토한 항목 하나만 추가합니다. 예시 파일 전체를 덮어쓰지 마세요.

| 필드 | 결정 기준 |
|---|---|
| `id`, `name`, `edition` | 판본별 고유 ID는 영문 소문자·숫자·하이픈을 사용합니다. 목록 파일명과 실행 기록에 쓰이므로 공개 후 안정적으로 유지합니다. 이름과 배포처·판본을 구분합니다. |
| `sourcePackage`, `sourceCert` | 원본 앱의 패키지명과 서명 인증서 지문입니다. APK 파일 자체의 해시와 구별합니다. |
| `targetPackage`, `targetAppName` | 원본 및 다른 판본과 충돌하지 않는 한글판 패키지명과 홈 화면 표시명입니다. 설치 후에도 같은 패키지명을 유지합니다. |
| `minPatcher` | 이 게임을 처음 지원할 패치기의 정수 버전 코드를 관리자와 정합니다. 원본 게임의 `versionCode`와 별개입니다. |
| `loaderAsset`, `loaderSha`, `removeOtherAbis` | 패치기에 포함된 실제 로더의 경로·해시와 ABI 처리 방법을 확인합니다. 로더 변경은 관리자와 먼저 협의합니다. |
| `dllPath`, `dllSha`, `modSha` | 주 DLL의 ZIP 내부 경로, 해당 DLL과 최종 설치 ZIP 각각의 SHA-256입니다. 모든 해시·인증서 지문은 소문자 16진수 64자리로 기록합니다. |
| `versions`, `modVersion`, `modAsset` | DLL 해시에서 버전으로 연결하는 매핑과 표시 정보입니다. 첫 DLL의 해시를 매핑에 넣고 기존 매핑은 보존합니다. 원격 배포 시 `modAsset`은 빈 문자열입니다. 실제 제공 버전은 서명 목록에서 결정됩니다. |
| `allowedFiles` | 최초 설치 ZIP에 담긴 파일 경로 전체입니다. 주 DLL을 포함합니다. 구성이 바뀌면 관리자에게 알려 주세요. |
| `artifact`, `modOrigin.repo`, `modOrigin.fromVersion` | 파일명 접두어, 공개 GitHub 저장소 `owner/repo`, 이 저장소에서 받기 시작할 모드 버전입니다. `artifact`는 다른 판본과 구분합니다. |

[AndroidManifest.xml](../app/src/main/AndroidManifest.xml)의 기존 `<queries>` 안에도 두 패키지를 추가합니다. 예시의 경우 아래와 같습니다.

```xml
<package android:name="com.example.samplegame" />
<package android:name="com.example.samplegame.mod" />
```

[카탈로그 로더](../app/src/main/java/kr/kopatcher/app/model/GameCatalog.kt)와 홈 카드에서 새 판본이 원본과 한글판을 구분하는지 확인합니다. 다른 게임 전용 전환 로직을 복사하지 마세요. 새 아이콘이 필요하면 [아이콘 처리](../app/src/main/java/kr/kopatcher/app/ui/KoIcons.kt)를 참고하세요.

## 4. 모드 실행 기록 연동

패치기의 설치 버전 표시와 게임에서 실제 로드된 버전 표시는 따로 관리합니다. 실행 기록을 지원하려면 게임 측 Android 브리지에서 다음 규약을 사용합니다.

- 정식 수신 패키지는 `kr.kopatcher.app`, URI는 `content://kr.kopatcher.app.runtime`입니다. 수신 패키지와 공식 인증서를 확인한 뒤 `ContentResolver.call`의 메서드로 `report-v1`, 인자로 아래 문자열, extras로 `null`을 전달합니다.
- 형식은 공백 없이 `job|version|module|init|cdn`이며 전체 150자 이내입니다. `job`은 설치된 APK의 [assets/kopatcher/build.json](../app/src/main/java/kr/kopatcher/app/model/BuildStamp.kt)에 기록된 설치 작업 ID입니다. `version`과 `module`에는 실제 실행 중인 모드 버전과 로드된 DLL의 MVID를 넣습니다. 두 UUID는 하이픈을 포함한 소문자로 보냅니다.
- `init`은 `ready` 또는 `failed`, `cdn`은 `current`, `local`, `disabled`, `pending`, `deferred` 중 실제 상태를 사용합니다. 예를 들어 로컬 번역만 사용한 상태는 `local`입니다. 사용자·계정 정보나 로그를 추가하지 않습니다.
- [수신 코드](../app/src/main/java/kr/kopatcher/app/model/RuntimeReceipt.kt)는 호출 앱과 UID, 기기별 서명, 설치 작업을 확인합니다. 전송이 안 되면 실행 확인이 대기 상태로 남을 수 있습니다. 마지막 초기화와 동기화 결과는 게임 전체의 번역 품질을 보장하지 않습니다.

## 5. 첫 공개와 다음 업데이트

태그 형식은 `<artifact>-v<버전>`입니다. 예시의 태그는 `SampleMod-Android-ko-v1.0.0`, 파일명은 `SampleMod-Android-ko-v1.0.0.zip`입니다. GitHub Releases에서 해당 태그에 설치 ZIP을 첨부합니다. GitHub가 자동 생성하는 소스 압축 파일과 구분하세요.

1. 모드 담당자와 관리자가 판본 ID, 채널, 버전, 원본 코드 및 Unity 버전, 차단할 코드, 배포 파일과 공개 시점을 맞춥니다. 실제 게시 전 [배포 운영 문서](../RELEASES_KO.md)에 따라 목적지를 확인합니다.
2. 현행 병행 배포 정책에서는 게임 저장소와 KoPatcher 호환 릴리스에 같은 ZIP을 사용합니다. 관리자가 양쪽을 확인한 뒤 공식 서명 목록과 이력을 반영합니다. 설치 파일을 받을 때 게임 저장소에서 HTTP 404가 발생한 경우에만 KoPatcher의 동일 파일을 시도합니다.
3. 최초 등록에는 해당 판본을 포함한 패치기 출시도 필요합니다. 이후 DLL만 바뀌면 새 모드 버전을 준비합니다. 같은 형식의 번역 데이터만 바뀌면 게임별 CDN으로 갱신합니다.

검토 결과에는 실제로 확인한 경로만 적습니다. 최초 지원 시 원본 인식, 설치, 로그인 후 한글판 복귀, 홈 화면, 실제 실행 버전과 번역 상태가 주요 확인 지점입니다. 확인하지 못한 항목은 미확인으로 남겨 주세요.
