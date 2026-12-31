# AuraCast 0.3.4

스마트폰이나 태블릿의 화면과 소리를 XREAL AURA로 보냅니다. AURA에서 손 핀치나 퍽으로 화면을 누르고 움직이거나 키보드로 글을 입력할 수 있습니다.

기존 버전의 화면 공유와 조작은 XREAL AURA, 갤럭시 Z 폴드7, M1 iPad, iPhone 12 mini에서 확인했습니다. 0.3.4에서는 AURA의 8자리 코드 표시와 재발급을 확인했습니다. 이 버전의 스마트폰 실기기 첫 등록은 아직 확인하지 않았습니다.

## 주요 기능

- **화면과 소리 미러링** · Android는 AuraCast 앱으로, iPhone·iPad는 제어 센터의 화면 미러링으로 연결합니다.
- **손 핀치와 퍽으로 조작** · AURA에 보이는 화면에서 탭, 드래그, 스크롤을 할 수 있습니다.
- **AURA 키보드로 입력** · 한글·영문·숫자·기호를 입력할 수 있습니다. 지원되는 입력란에서는 키보드가 자동으로 열리며, 화면 아래 버튼으로 직접 열 수도 있습니다.
- **화면 비율 자동 맞춤** · 휴대전화 화면의 크기나 방향이 바뀌면 미러링 창도 그 비율에 맞춰 바뀝니다.
- **Android 연결 저장** · 처음 한 번 8자리 코드를 입력하면 이후에는 저장된 AURA를 다시 찾습니다.
- **영상과 소리 조절** · Android 미러링에서 화면 선명도와 움직임의 부드러움을 조절하고, 영상과 소리의 시간차를 맞출 수 있습니다.
- **Android 밝기와 볼륨 조절** · 미러링 중 앱이 낮춘 휴대전화 화면 밝기와 볼륨은 공유가 끝나면 복원됩니다.

## 설치

기기에 맞는 APK를 받아 설치합니다. 기본 연결에서는 두 기기를 같은 Wi-Fi에 연결하세요. [GitHub 릴리스](https://github.com/kk673/AuraCast/releases)

| 설치할 기기 | 버전 | APK |
| --- | --- | --- |
| XREAL AURA | 0.3.4 | `AuraCast_Xreal-Aura.apk` |
| Android 스마트폰 | 0.3.4 | `AuraCast_Smartphone.apk` |
| iPhone·iPad | — | 별도 설치 없이 제어 센터에서 연결 |

설치한 앱은 기기에서 **AuraCast**로 표시됩니다.

## iPhone·iPad 연결

1. AURA의 AuraCast에서 **iPhone · iPad**를 엽니다.
2. iPhone·iPad에서 **제어 센터 → 화면 미러링**을 열고 `AuraCast_XXXX`를 선택합니다.
3. AURA에서 입력을 쓰려면 미러링 화면 아래 **설정 → 입력 → AURA 입력 연결 → Bluetooth 입력 연결**을 누릅니다. AURA에 근처 기기 권한 요청이 뜨면 허용하세요.
4. iPhone·iPad의 **설정 → Bluetooth**에서 AuraCast가 안내하는 기기 이름을 선택합니다. 페어링 요청이 뜨면 수락하세요.

**iPhone에서 핀치나 퍽을 쓰려면** iPhone의 **설정 → 손쉬운 사용 → 터치 → AssistiveTouch**를 켭니다. [Apple 포인터 연결 안내](https://support.apple.com/ko-kr/111775)

### 연결이 안 될 때

- **화면 미러링 목록에 AURA가 없을 때** · AURA 화면의 **목록에 없나요? → 검색 갱신**을 누른 뒤 iPhone·iPad에서 화면 미러링 목록을 다시 엽니다.
- **Bluetooth 목록에 AURA가 없을 때** · AuraCast의 **AURA 입력 연결**에서 **Bluetooth 다시 검색**을 누릅니다.
- **영상은 보이는데 조작이 안 될 때** · AuraCast의 **AURA 입력 연결**에서 **키보드 입력**과 **핀치 입력** 상태를 각각 확인한 뒤 **입력이 안 될 때 · 입력 정보 다시 보내기**를 누릅니다.

## Android 연결

1. AURA의 AuraCast에서 **Android**를 엽니다.
2. 스마트폰의 AuraCast에서 화면에 표시된 AURA를 선택합니다. 양쪽이 0.3.4 이상이면 첫 등록 때 AURA의 **연결 코드 보기**에서 8자리 코드를 확인해 입력합니다. 코드는 2분 동안 한 번 사용할 수 있습니다. 이전 송신 앱으로 처음 등록할 때는 **이전 송신 앱용 24자리 코드**를 엽니다.
3. 스마트폰의 화면 공유 요청을 승인합니다.
4. 핀치나 퍽으로 조작하려면 스마트폰 앱의 **원격 조작 허용** 안내를 따라 **접근성 → 설치된 앱 → AuraCast**를 켭니다.

VPN으로 연결할 때는 AURA의 **수신 주소** 메뉴에서 VPN 주소를 선택하고, 스마트폰의 **주소 직접 입력**에 해당 주소를 넣습니다. 스마트폰에서 그 VPN 주소에 접근할 수 있어야 합니다.

**접근성 설정이 막혀 있으면** 스마트폰의 **설정 → 앱(애플리케이션) → AuraCast → 더보기(⋮) → 제한된 설정 허용**을 누른 뒤 접근성 화면으로 돌아가 AuraCast를 켜세요. [Android 도움말](https://support.google.com/android/answer/12623953?hl=ko)

미러링 화면 아래에서 키보드를 열거나 **설정**을 눌러 영상 품질, 소리 싱크, 휴대전화 화면 밝기를 조절할 수 있습니다. 밝기 조절을 처음 켜면 스마트폰에서 시스템 설정 변경 권한을 요청합니다.

## 0.3.4에서 달라진 점

- Android 첫 등록은 8자리 코드로 진행합니다. 기존의 저장된 연결은 재등록 없이 사용할 수 있습니다.
- AURA는 기본으로 현재 Wi-Fi의 내부 주소에서 Android 화면을 받습니다. VPN 주소는 수신 주소 메뉴에서 선택할 수 있습니다.

## 소스 빌드와 APK 서명

이 프로젝트의 코드는 OpenAI Codex를 사용해 작성했습니다.

| 모듈 | 역할 |
| --- | --- |
| `app` | AURA 수신 앱. Android 연결과 AirPlay 수신, 영상·소리 출력, 입력 전달을 담당합니다. |
| `sender` | Android 송신 앱. 화면·소리 캡처와 인코딩, 화면 밝기 관리, 입력 적용을 담당합니다. |
| `wire` | Android 연결에 쓰이는 전송 형식, TLS, 설정 및 상태 메시지를 공유합니다. |

JDK 21과 Android SDK Platform 36을 설치한 뒤 프로젝트 루트에서 실행합니다.

```powershell
.\gradlew.bat :wire:testDebugUnitTest :app:testReleaseUnitTest :app:assembleRelease :sender:assembleRelease
```

macOS와 Linux에서는 `sh ./gradlew`에 같은 작업 이름을 붙입니다. 빌드 결과는 `app/build/outputs/apk/release/`와 `sender/build/outputs/apk/release/`에 생성됩니다. 설치용 APK는 Android Studio의 **Generate Signed Bundle / APK**에서 사용할 키로 서명한 뒤 위 표의 이름으로 저장합니다. 기존 설치본을 업데이트하려면 동일한 서명 키가 필요합니다.

APK를 공개 배포할 때는 해당 APK를 빌드한 소스 태그 또는 소스 압축 파일과 라이선스 고지를 함께 제공합니다.

## 라이선스

AuraCast 공개판은 GNU GPL 버전 3으로 배포합니다. 외부 구성 요소의 원본 라이선스와 변경 내역은 오픈소스 고지에 있습니다. [GPLv3 전문](LICENSE) · [오픈소스 고지](THIRD_PARTY_NOTICES.md)
