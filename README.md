# AuraCast 0.3.2

[English](#auracast-032) · [한국어](#한국어)

**Mirror the screen and audio from your Android phone, iPhone, or iPad to XREAL AURA.** Control your device with hand pinches, the AURA puck, or the AURA on-screen keyboard.

Version 0.3.2 was verified on a Samsung Galaxy Z Fold7 and XREAL AURA.

## Key features

- **Screen and audio mirroring** from the AuraCast sender app on Android or from Control Center on iPhone and iPad.
- **Direct input** for tapping, dragging, and scrolling on the mirrored screen with hand pinches or the puck.
- **Keyboard input** for Korean, English, numbers, and symbols. The AURA keyboard opens automatically in supported fields and can also be opened from the bottom toolbar.
- **Automatic screen sizing** when the source device rotates or changes its screen dimensions.
- **Saved Android pairing** after entering an eight-character code on first connection.
- **Mirroring settings** for Android resolution and frame rate, plus manual audio/video sync adjustment. The app restores phone brightness and volume after sharing ends if it lowered them during the session.

## Install

Download the APK for each device. For a standard connection, put both devices on the same Wi-Fi network. [Download AuraCast](https://github.com/kk673/AuraCast/releases)

| Device | Install |
| --- | --- |
| XREAL AURA | `AuraCast_Xreal-Aura.apk` |
| Android phone | `AuraCast_Smartphone.apk` |
| iPhone or iPad | Use Screen Mirroring in Control Center. No sender app is required. |

The app appears as **AuraCast** on both Android devices. Korean in-app labels are included below so you can find the corresponding controls.

## Connect an Android phone

1. Open AuraCast on XREAL AURA and select **Android**.
2. Open AuraCast on your phone and select the AURA device shown in the list. For first-time pairing, open **Show connection code (연결 코드 보기)** on AURA and enter the eight-character code on your phone. The code can be used once within two minutes. Both apps must be on version 0.3.2 or later for short-code pairing. Older Android senders can use the **24-character code for older sender apps (이전 송신 앱용 24자리 코드)**.
3. Approve the Android screen-sharing prompt. If you want to tap, drag, or scroll from AURA, select **Allow remote control (원격 조작 허용)** on your phone and enable **AuraCast** under **Settings → Accessibility → Installed apps**. Menu names can vary by phone.
4. Use the keyboard button under the mirrored screen to type. Open **Settings (설정)** there to adjust video quality, audio/video sync, or phone screen brightness. Android asks for permission to modify system settings when you first use automatic dimming.

For a VPN connection, select the VPN address in **Receiving address (수신 주소)** on AURA. Enter the same address under **Enter address manually (주소 직접 입력)** on your phone. The phone must be able to reach that VPN address.

If Android blocks the Accessibility setting, open **Settings → Apps → AuraCast → More (⋮) → Allow restricted settings**, then return to Accessibility and enable AuraCast. [Android Help](https://support.google.com/android/answer/12623953?hl=en)

## Connect an iPhone or iPad

1. Open AuraCast on XREAL AURA and select **iPhone · iPad**.
2. On the iPhone or iPad, open **Control Center → Screen Mirroring** and choose `AuraCast_XXXX`.
3. To send input from AURA, open **Settings → Input → AURA Input Connection → Connect Bluetooth Input (Bluetooth 입력 연결)** below the mirrored screen. Allow nearby-device access on AURA if prompted.
4. On the iPhone or iPad, open **Settings → Bluetooth**, choose the Bluetooth name shown by AuraCast, and accept the pairing request.

For pointer control on iPhone, enable **Settings → Accessibility → Touch → AssistiveTouch**. [Apple Support](https://support.apple.com/en-us/111775)

### Troubleshooting

- **AURA is missing from Screen Mirroring.** On AURA, open **Not listed? (목록에 없나요?) → Refresh discovery (검색 갱신)**, then reopen the Screen Mirroring list on the iPhone or iPad.
- **AURA is missing from Bluetooth settings.** Open **AURA Input Connection (AURA 입력 연결)** and select **Search Bluetooth again (Bluetooth 다시 검색)**.
- **The screen is visible but input is unavailable.** Open **AURA Input Connection (AURA 입력 연결)**, check the keyboard and pinch input status, and select **Resend input information (입력이 안 될 때 · 입력 정보 다시 보내기)**.

## Build from source

Use JDK 21 and Android SDK Platform 36. Run the following from the repository root on Windows.

```powershell
.\gradlew.bat :app:assembleRelease :sender:assembleRelease
```

On macOS or Linux, use `sh ./gradlew :app:assembleRelease :sender:assembleRelease`. APKs are written to `app/build/outputs/apk/release/` and `sender/build/outputs/apk/release/`. Sign the APKs before installing. Use the original signing key to update an existing installation.

| Module | Role |
| --- | --- |
| `app` | AURA receiver for Android streaming, AirPlay, audio and video playback, and input forwarding |
| `sender` | Android sender for capture, encoding, input handling, and screen brightness |
| `wire` | Shared Android transport, TLS pairing, and control messages |

This project was developed with OpenAI Codex.

## License

AuraCast is distributed under the GNU General Public License v3.0. [GPLv3 license](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)

---

## 한국어

# AuraCast 0.3.2

스마트폰이나 태블릿의 화면과 소리를 XREAL AURA로 보냅니다. AURA에서 손 핀치나 퍽으로 화면을 누르고 움직이거나 키보드로 글을 입력할 수 있습니다.

0.3.2는 갤럭시 Z 폴드7과 XREAL AURA에서 확인했습니다.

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
| XREAL AURA | 0.3.2 | `AuraCast_Xreal-Aura.apk` |
| Android 스마트폰 | 0.3.2 | `AuraCast_Smartphone.apk` |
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
2. 스마트폰의 AuraCast에서 화면에 표시된 AURA를 선택합니다. 양쪽이 0.3.2 이상이면 첫 등록 때 AURA의 **연결 코드 보기**에서 8자리 코드를 확인해 입력합니다. 코드는 2분 동안 한 번 사용할 수 있습니다. 이전 송신 앱으로 처음 등록할 때는 **이전 송신 앱용 24자리 코드**를 엽니다.
3. 스마트폰의 화면 공유 요청을 승인합니다.
4. 핀치나 퍽으로 조작하려면 스마트폰 앱의 **원격 조작 허용** 안내를 따라 **접근성 → 설치된 앱 → AuraCast**를 켭니다.

VPN으로 연결할 때는 AURA의 **수신 주소** 메뉴에서 VPN 주소를 선택하고, 스마트폰의 **주소 직접 입력**에 해당 주소를 넣습니다. 스마트폰에서 그 VPN 주소에 접근할 수 있어야 합니다.

**접근성 설정이 막혀 있으면** 스마트폰의 **설정 → 앱(애플리케이션) → AuraCast → 더보기(⋮) → 제한된 설정 허용**을 누른 뒤 접근성 화면으로 돌아가 AuraCast를 켜세요. [Android 도움말](https://support.google.com/android/answer/12623953?hl=ko)

미러링 화면 아래에서 키보드를 열거나 **설정**을 눌러 영상 품질, 소리 싱크, 휴대전화 화면 밝기를 조절할 수 있습니다. 밝기 조절을 처음 켜면 스마트폰에서 시스템 설정 변경 권한을 요청합니다.

## 0.3.2에서 달라진 점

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
