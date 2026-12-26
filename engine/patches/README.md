# Android 연동 DLL 생성기

[KoPatcher.Engine](../KoPatcher.Engine/Program.cs)은 모바일 환경에서 Parallel을 false로 설정한다. 기존 Il2CppInterop.Generator의 Pass16 메서드 참조 검사가 이 설정을 무시했다. [수정](pass16.patch)은 false일 때에만 이 루프를 호출 스레드에서 실행한다. true에서는 기존 병렬 처리를 유지한다.

- 기준은 Il2CppInterop 커밋 `22d3804f6f492ff1678b703339bcf7f46e4dfb71`이다. 해당 트리에서 패치를 적용한 뒤 .NET SDK 10.0.404로 Generator의 Release netstandard2.1을 빌드했다. 소스 경로 매핑과 포함된 디버그 심볼이 결과 바이트에 영향을 주므로 재배포 빌드는 확인된 입력 ZIP과 [잠금 목록](../../tools/inputs.lock.json)을 사용한다.
- 빌드 입력 212개 중 변경 대상은 `out/engine/android/assets/engine/Il2CppInterop.Generator.dll` 하나다. 기존 SHA-256은 `b6a2ea53f36eecf1c1f2587330370cca3419b035b265d3ae3a026cc6037d26b5`이며 변경 후 값은 `aedcd74fef1a156194900928fe073c6f5b5b84b98c4cad2f052306e31459ea9d`이다.
- 입력 ZIP의 SHA-256은 `560c3a223e6186c2de45f27e33897cb82f45d3b70d6f50dc7cbbf84e51c080a9`이다. 모드 내려받기나 자체 업데이트에 이 ZIP은 사용하지 않는다.
- 원본 204 표본에서 두 빌드의 연동 DLL 124개를 각각 비교했다. 빌드마다 생성되는 모듈 식별자 16바이트를 제외한 내용이 일치해 기존 조립 계약 production-v2를 유지했다. APK 전달 전에는 모드 승인, 파일 해시, 서명, 원본 및 대상 상태를 계속 확인한다.
- 되돌릴 때는 같은 입력 세트의 잠금 목록과 생성기 DLL을 한 쌍으로 복원한다. 검증에 실패한 파일을 통과시키도록 해시를 임의 변경하지 않는다.

## 라이선스와 DLL 교체

`Il2CppInterop.Generator 1.5.3`과 [Pass16 단일 스레드 수정](pass16.patch)에는 [LGPL-3.0-only](../../THIRD_PARTY_LICENSES/LGPL-3.0.txt)가 적용된다. 직접 서명할 APK를 만드는 사용자는 [원본 소스](https://github.com/BepInEx/Il2CppInterop/tree/22d3804f6f492ff1678b703339bcf7f46e4dfb71)에 [pass16.patch](pass16.patch)를 적용해 위 설정으로 생성기를 다시 빌드할 수 있다. APK를 빌드하기 전에 `out/engine/android/assets/engine/`의 `Il2CppInterop.Generator.dll`을 새 DLL로 교체한다.
