# KoPatcher 2.3.0 서드파티 고지

각 구성 요소에는 해당 프로젝트의 라이선스가 적용됩니다. [Apache-2.0 전문](../LICENSE), [LGPL-3.0 전문](LGPL-3.0.txt), [LemonLoader 및 LemonLoader.Patcher 원문 고지](LemonLoader-NOTICE.txt)를 함께 제공합니다.

## Android 앱

[앱 빌드 설정](../app/build.gradle.kts)에서 선언한 라이브러리입니다. Compose 모듈의 버전은 BOM으로 지정합니다.

| 구성 요소 및 출처 | 버전 또는 리비전 | 라이선스 |
| --- | --- | --- |
| [AndroidX](https://android.googlesource.com/platform/frameworks/support/) | `core-ktx` 1.15.0, `activity-compose` 1.9.3, `lifecycle-runtime-ktx` 2.8.7 | Apache-2.0 |
| [Jetpack Compose](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/compose/) | BOM 2024.12.01, `ui`, `ui-graphics`, `material3` | Apache-2.0 |
| [Android apksig](https://android.googlesource.com/platform/tools/apksig/) | 8.7.3 | Apache-2.0 |
| [MorpheApp/ARSCLib@9b742c412d](https://github.com/MorpheApp/ARSCLib/tree/9b742c412d) | `com.github.MorpheApp:ARSCLib` | Apache-2.0 |
| [Bouncy Castle](https://github.com/bcgit/bc-java) | `bcpkix-jdk18on` 1.79 | [Bouncy Castle License](https://www.bouncycastle.org/licence.html) (MIT 계열) |
| [.NET Runtime](https://github.com/dotnet/runtime) | 엔진 입력의 Android용 `crypto.jar` | MIT |

## 패치 엔진

[엔진 프로젝트](../engine/KoPatcher.Engine/KoPatcher.Engine.csproj)와 [빌드 입력 목록](../tools/inputs.lock.json)에 포함된 라이브러리입니다. 버전과 리비전은 엔진 DLL의 제품 정보 기준입니다.

| 구성 요소 및 출처 | 버전 또는 리비전 | 라이선스 |
| --- | --- | --- |
| [LemonLoader.Patcher.Core](LemonLoader-NOTICE.txt) (Jitsu) | 2.1.0, `a153ae83f057d0b5a556c4d2c715bdfb51372466` | Apache-2.0 |
| [Cpp2IL@37faddb862c2c53a77a7cace38b900b2710400ed](https://github.com/SamboyCoding/Cpp2IL/tree/37faddb862c2c53a77a7cace38b900b2710400ed) | Cpp2IL.Core, LibCpp2IL, WasmDisassembler 2022.1.0 및 StableNameDotNet 0.1.0 | MIT |
| [Il2CppInterop](../engine/third_party/Il2CppInterop/src) | Il2CppInterop.Common 1.5.3, Il2CppInterop.Generator 1.5.3 및 [Pass16 수정](../engine/patches/pass16.patch) | [LGPL-3.0-only](LGPL-3.0.txt) |
| [AsmResolver](https://github.com/Washi1337/AsmResolver/tree/7947c98dafd694d06b700e4ce54931a1f3c6eb6c) | 6.0.1 (DotNet, PE, PE.File 포함) | MIT |
| [AssetRipper.Primitives](https://github.com/AssetRipper/AssetRipper.Primitives) 및 [AssetRipper.CIL](https://github.com/AssetRipper/AssetRipper.CIL) | 각각 3.2.0, 1.3.2 | MIT |
| [Disarm](https://github.com/SamboyCoding/Disarm/tree/9f2061e964875002deab31259b8c892ddf1f25ce) | 2022.1.0-master.117 | MIT |
| [Capstone](https://github.com/capstone-engine/capstone) | [Gee.External.Capstone](https://github.com/ds5678/Capstone.NET/tree/b90e380c14e857865c94a355954236e678bd557c) 2.3.2 바인딩 | BSD-3-Clause (Capstone) |
| [Iced](https://github.com/icedland/iced) | 1.21.0 | MIT |
| [MonoMod](https://github.com/MonoMod/MonoMod) | Backports 1.1.2, ILHelpers | MIT |
| [QuestPatcher.Axml](https://github.com/Lauriethefish/QuestPatcher) | 1.0.0 | Zlib |
| [.NET Runtime](https://github.com/dotnet/runtime) 및 Microsoft.Extensions | CoreCLR, JIT, 네이티브 라이브러리, `host_runtime_contract.h`, 기본 클래스 라이브러리 및 확장 모듈 (11.0.0-dev, Logging.Abstractions 6.0.3) | MIT |

Il2CppInterop DLL은 실행 중 동적으로 불러옵니다. KoPatcher의 `Il2CppInterop.Generator.dll`은 병렬 처리가 꺼졌을 때 Pass16 검사를 호출 스레드에서 실행합니다. 이 수정도 LGPL-3.0-only로 제공합니다. [수정이 반영된 전체 소스](../engine/third_party/Il2CppInterop/src)와 [변경 내역](../engine/patches/pass16.patch)와 [직접 서명하는 APK의 DLL 빌드 및 교체 방법](../engine/patches/README.md)을 참조하세요.

## 번들 로더

`LemonLoader-v0.7.4-android.4-Android-arm64.zip`의 `lemonloader-release.json`과 `*.deps.json` 기준입니다. 원문 라이선스와 고지는 ZIP 내부의 `LICENSE.md`, `NOTICE.txt`, `licenses/`에 있습니다. 런타임의 추가 고지는 `licenses/dotnet-runtime/THIRD-PARTY-NOTICES.TXT`에 있습니다.

| 구성 요소 및 출처 | 버전 또는 모듈 | 라이선스 |
| --- | --- | --- |
| [MelonLoader](https://github.com/LavaGang/MelonLoader) (Lava Gang) 및 [LemonLoader](LemonLoader-NOTICE.txt) (Jitsu) | MelonLoader 0.7.4, Android 포트 v0.7.4-android.4, NativeHost, Il2Cpp 지원 모듈, JniEnvironmentGenerator | Apache-2.0 |
| [.NET Runtime](https://github.com/dotnet/runtime/tree/def004750b532f2e81d8b6ff91d19b4d5a3c1b79) | 11.0.0, android-arm64 | MIT |
| [Java.Interop](https://github.com/dotnet/android) | 1.0.0 | MIT |
| [Dobby](https://github.com/jmpews/Dobby) | 네이티브 후킹 | Apache-2.0 |
| [plthook](https://github.com/kubo/plthook) | [Kubo Takehiro의 원문 고지](LemonLoader-NOTICE.txt) | BSD-2-Clause |
| [Il2CppInterop](https://github.com/BepInEx/Il2CppInterop) | Common, HarmonySupport, Runtime 1.5.1-ci.845 | [LGPL-3.0-only](LGPL-3.0.txt) |
| [HarmonyX](https://github.com/BepInEx/HarmonyX) 및 [Harmony](https://github.com/pardeike/Harmony) | HarmonyX 2.10.2 (`0Harmony.dll`) | MIT |
| [MonoMod](https://github.com/MonoMod/MonoMod) | MonoMod, RuntimeDetour, Utils 22.7.31.1 및 MonoMod.Common | MIT |
| [Mono.Cecil](https://github.com/jbevain/cecil) | 0.11.6 (Mdb, Pdb, Rocks 포함) | MIT |
| [AsmResolver](https://github.com/Washi1337/AsmResolver) | 6.0.0-beta.5 (DotNet, PE, PE.File 포함) | MIT |
| [AssetRipper.Primitives](https://github.com/AssetRipper/AssetRipper.Primitives) | 3.2.0 | MIT |
| [AssetsTools.NET](https://github.com/nesrak1/AssetsTools.NET) | 3.0.4 | MIT |
| [bHapticsLib](https://github.com/HerpDerpinstine/bHapticsLib) | 1.0.6 | NOASSERTION |
| [Iced](https://github.com/icedland/iced) | 1.21.0 | MIT |
| [IndexRange](https://github.com/bgrainger/IndexRange) | 1.1.1 | MIT |
| [Newtonsoft.Json](https://github.com/JamesNK/Newtonsoft.Json) | 13.0.4 | MIT |
| [Tomlet](https://github.com/SamboyCoding/Tomlet) | Samboy063.Tomlet 6.2.0 | MIT |
| [WebSocketDotNet](https://github.com/SamboyCoding/WebSocketDotNet) | 1.0.0 | NOASSERTION |
| [TerraFX.Interop.Windows](https://github.com/terrafx/terrafx.interop.windows) | 10.0.22621.2 | MIT |
| [Microsoft.Diagnostics.NETCore.Client](https://github.com/dotnet/diagnostics) 및 [Microsoft.Diagnostics.Runtime](https://github.com/microsoft/clrmd) | 각각 0.2.661903, 3.1.512801 | MIT |
| [Microsoft.Extensions](https://github.com/dotnet/runtime) | Configuration, DependencyInjection, Logging 및 각 Abstractions, Options, Primitives 10.0.3, 지원 모듈의 Logging.Abstractions 6.0.1 | MIT |
| [Microsoft.Bcl.Memory 및 System 라이브러리](https://github.com/dotnet/runtime) | Bcl.Memory 9.0.14, Configuration.ConfigurationManager, Diagnostics.EventLog, Security.Cryptography.ProtectedData, Security.Permissions, Windows.Extensions 10.0.3 | MIT |

`NOASSERTION`은 번들에 포함된 고지에서 라이선스 식별자를 확인하지 못한 항목입니다. 실행 중 별도로 내려받는 게임별 번역 모드와 제3자의 게임 파일은 각각의 라이선스 및 이용 조건을 따릅니다.
