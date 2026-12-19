# 판본별 배포 운영

## 세 가지 서명

기존 패치기 APK 서명 키, 기기에서 만든 한글판 서명 키, 원격 배포 목록 서명 키를 독립적으로 관리합니다. 이 저장소에는 목록 검증용 공개키만 둡니다. 서명 PC의 Windows 사용자 보호 저장소와 원래 APK 서명 환경을 유지하세요. 공개키를 교체할 때는 기존 APK의 신뢰 관계와 전환 경로를 먼저 마련해야 합니다.

## 모드 출시

1. 앱의 catalog.json에서 판본 ID·허용 파일·기준 로더와 원본 서명을 확인합니다. 모드 입력에는 허용된 DLL과 보조 자료만 둡니다. 기기 설정을 넣지 않습니다.
2. 서명 PC에서 Python과 cryptography, pywin32를 사용합니다. 기존 키를 다시 생성하지 않습니다. 입력과 출력은 저장소 밖에서 준비합니다.

```
python tools/publish.py --edition lilyange-r18 --version 0.6.4 --code 203 --code 204 --unity 2021.3.43f1 --input INPUT --output DIST --summary "백로그 닫기 버튼과 화면별 이미지 보정"
python tools/verify.py channels/stable/lilyange-r18.json DIST/LilyMod-Android-ko-v0.6.4.zip
```

3. ZIP 파일명에서 .zip을 뺀 태그로 GitHub Release를 만듭니다. 새 파일을 올리고 공개 다운로드 경로에서 크기와 SHA-256을 확인합니다. 기존 버전의 파일을 바꾸지 않습니다.
4. 목록은 ZIP 확인 후 별도 커밋으로 main에 올립니다. 서명 대상은 payload를 Base64로 복원한 원본 바이트입니다. stable과 beta는 별도 순번을 사용합니다. 갱신 간격은 6시간이고 수동 확인은 즉시 요청합니다. 첫 확인은 네트워크가 필요합니다. 목록과 패키지 모두 유효한 캐시가 있으면 재사용합니다.
5. 정상 배포를 유지하려면 기본 180일 만료 전에 같은 ZIP과 최신 호환 정보로 순번을 높여 재서명합니다. 원본 게임만 갱신되어도 호환성을 확인한 뒤 해당 versionCode를 추가해야 합니다. 호환되지 않는 로더 또는 새 파일 종류는 패치기 변경이 필요합니다.
6. 철회 시 같은 ZIP과 --withdraw로 새 순번을 발행합니다. 기기가 새 목록을 받아야 효력이 생깁니다. 복구는 정상 코드를 더 높은 버전으로 발행합니다. 앱 삭제 또는 낮은 버전 강제 설치는 지원하지 않습니다.

## 점검

릴리스 빌드 후 Java 소스 실행기의 클래스 경로에 app/build/tmp/kotlin-classes/release, Android 35의 android.jar, Kotlin 표준 라이브러리를 넣고 tests/ReleaseChecks.java를 실행합니다. 실기에서는 APK 설치 후 실행 전과 첫 실행 후에 각각 내장 DLL과 실제 로딩 DLL을 확인합니다. 패치기 설치 표시만으로 게임 내 실행을 판정하지 않습니다.
