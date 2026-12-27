# Android 연동 DLL 생성기

[KoPatcher.Engine](../KoPatcher.Engine/Program.cs)은 모바일 환경에서 Parallel을 false로 설정한다. 기존 Il2CppInterop.Generator의 Pass16 메서드 참조 검사가 이 설정을 무시했다. [수정](pass16.patch)은 false일 때에만 이 루프를 호출 스레드에서 실행한다. true에서는 기존 병렬 처리를 유지한다.

- 보관된 소스와 어셈블리에 기록된 SourceRevisionId는 `22d3804f6f492ff1678b703339bcf7f46e4dfb71`이다. 이 ID의 원격 트리 공개 여부는 확인되지 않았다. 수정한 소스에서 .NET SDK 10.0.404로 Generator의 Release netstandard2.1을 빌드했다. 소스 경로 매핑과 포함된 디버그 심볼이 결과 바이트에 영향을 주므로 재배포 빌드는 확인된 입력 ZIP과 [잠금 목록](../../tools/inputs.lock.json)을 사용한다.
- 빌드 입력 212개 중 변경 대상은 `out/engine/android/assets/engine/Il2CppInterop.Generator.dll` 하나다. 기존 SHA-256은 `b6a2ea53f36eecf1c1f2587330370cca3419b035b265d3ae3a026cc6037d26b5`이며 변경 후 값은 `aedcd74fef1a156194900928fe073c6f5b5b84b98c4cad2f052306e31459ea9d`이다.
- 입력 ZIP의 SHA-256은 `560c3a223e6186c2de45f27e33897cb82f45d3b70d6f50dc7cbbf84e51c080a9`이다. 모드 내려받기나 자체 업데이트에 이 ZIP은 사용하지 않는다.
- 원본 204 표본에서 두 빌드의 연동 DLL 124개를 각각 비교했다. 빌드마다 생성되는 모듈 식별자 16바이트를 제외한 내용이 일치해 기존 조립 계약 production-v2를 유지했다. APK 전달 전에는 모드 승인, 파일 해시, 서명, 원본 및 대상 상태를 계속 확인한다.
- 되돌릴 때는 같은 입력 세트의 잠금 목록과 생성기 DLL을 한 쌍으로 복원한다. 검증에 실패한 파일을 통과시키도록 해시를 임의 변경하지 않는다.

## 2.2.1에 포함된 생성기와 공통 라이브러리

[Common 및 Generator 소스](../third_party/Il2CppInterop/src)와 [빌드 스크립트](../third_party/Il2CppInterop/build.ps1)를 이 저장소에 보관한다. 이 두 라이브러리는 BepInEx, knah 외 기여자의 Il2CppInterop 1.5.3이며 [LGPL-3.0-only](../third_party/Il2CppInterop/src/LICENSE)가 적용된다. 2026-12-20 KoPatcher 측에서 수정한 [Pass16](pass16.patch)이 **이미 반영돼 있다**. 패치를 중복 적용하지 않는다. 새 빌드용 스크립트는 보관된 SDK 설정을 재현하고 바깥 Git 저장소 정보의 삽입을 막는다. 외부 커밋이나 KoPatcher 비공개 입력 ZIP 없이 두 DLL을 빌드할 수 있다.

### 재빌드

Windows에서 .NET SDK 10.0.404를 사용한다. 저장소 또는 대응 소스 압축본의 루트에서 PowerShell로 실행한다. 첫 실행에는 프로젝트에 명시된 NuGet 패키지가 필요하다. 완전한 로컬 캐시가 있으면 `-NuGetConfig <절대 경로>`로 오프라인 설정을 지정할 수 있다.

```powershell
./engine/third_party/Il2CppInterop/build.ps1
```

결과 폴더는 `engine/third_party/Il2CppInterop/src/bin/Il2CppInterop.Generator/`다. 포함된 디버그 심볼 때문에 소스의 줄바꿈을 보존한다. `Directory.Build.targets`의 옛 경로는 심볼에 기록되는 가상 경로다. 해당 드라이브나 폴더가 없어도 된다.

| 2.2.1 APK의 assets/engine | SHA-256 |
|---|---|
| Il2CppInterop.Common.dll | `de336a5919de6dc3dcc3df1f66947934202c7db76a7a826eb2742823ce828f19` |
| Il2CppInterop.Generator.dll | `aedcd74fef1a156194900928fe073c6f5b5b84b98c4cad2f052306e31459ea9d` |

### 직접 수정한 DLL 사용

- 전체 앱 빌드 입력이 있는 경우 별도 작업본에서 [기본 입력 복원](../../README.md#유지보수) 후 `out/engine/android/assets/engine/`의 두 DLL을 호환되는 결과물로 교체한다. `gradle :app:assembleRelease`로 APK를 만들고 본인 키로 서명한다. 공식 잠금 목록은 그대로 둔다.
- 전체 앱 빌드 입력 없이도 개인용 사본을 만들 수 있다. 공식 APK의 복사본을 ZIP으로 열어 `assets/engine/` 아래 대응 DLL 항목을 같은 이름으로 **교체**한다. 중복 항목을 만들지 않고 나머지 파일의 압축 방식을 유지한다. Android SDK의 `zipalign -P 16 -f 4 modified.apk aligned.apk`을 실행한 후 `apksigner sign --ks personal.jks --out personal.apk aligned.apk`로 직접 서명한다. 개인용 APK는 공식 서명과 다르므로 별도 시험 기기에서 사용한다. 기존 기기의 패치기를 삭제하면 한글판 서명 키를 잃을 수 있다.
- APK 업데이트 후 엔진을 처음 준비할 때 패치기가 설치 시각에 따라 새 DLL을 추출한다. 이 절차에는 게임별 서명 목록을 수정할 필요가 없다.

이 소스 묶음의 범위는 KoPatcher 엔진의 Common과 Generator다. 별도 로더에 속한 라이브러리와 그 출처는 [서드파티 고지](../../THIRD_PARTY_LICENSES/THIRD_PARTY_NOTICES.md)를 참조한다.
