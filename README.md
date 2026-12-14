# AuraCast 0.3.0

AuraCast는 스마트폰이나 태블릿 화면과 소리를 XREAL AURA로 보내고, AURA의 손 핀치·퍽·키보드로 원본 기기를 조작하는 앱입니다. 양쪽 기기를 같은 Wi‑Fi에 연결합니다.

## 주요 기능

- **화면과 소리를 AURA로 전송합니다.** Android는 스마트폰용 AuraCast 앱으로 연결하고, iPhone·iPad는 별도 앱 설치 없이 제어 센터의 AirPlay 화면 미러링으로 연결합니다.
- **미러링 영상 위에서 바로 조작합니다.** AURA의 손 핀치나 퍽으로 화면을 탭하고, 누른 채 움직여 드래그하거나 스크롤합니다. 하단에 뒤로가기·홈·최근 앱 버튼을 표시할 수 있고, iPad에서는 제어 센터 버튼도 제공합니다.
- **AURA 키보드로 실시간 입력합니다.** 한글·영문·숫자·기호를 원본 입력란에 보냅니다. 지원되는 입력란에서는 키보드가 자동으로 열리며, 하단 버튼으로 직접 여닫을 수도 있습니다. iPhone·iPad 입력은 Bluetooth 키보드와 포인터로 전달합니다.
- **미러링 창이 원본 화면 비율을 따라갑니다.** 폴드7을 접고 펴거나 가로·세로로 회전할 때도 창 크기가 바뀝니다. 화면 아래에서 키보드와 설정을 열거나 미러링을 종료할 수 있습니다.
- **Android 연결 정보를 저장합니다.** 송신 앱이 같은 Wi‑Fi의 AURA를 찾습니다. 최초 연결 코드를 등록해 두면 이후 AURA의 IP가 달라져도 저장된 정보로 다시 연결할 수 있습니다.
- **전송 해상도와 프레임레이트, 소리 시간차를 조절합니다.** Android 해상도는 자동 또는 원본의 50·70·100%, 프레임레이트는 30·60fps 중 선택합니다. 최초 기본값은 70%·30fps입니다. 현재 해상도와 최근 1초의 수신·출력 FPS를 표시하고 영상과 소리의 시간차는 ±500ms 범위에서 보정할 수 있습니다.
- **미러링 중 Android 화면 밝기와 볼륨을 낮춥니다.** 소리 공유가 시작되면 스마트폰의 미디어 볼륨을 낮춥니다. 밝기 낮추기를 켜면 0~50% 범위에서 밝기를 설정할 수 있습니다. 공유가 끝나면 앱이 조절한 설정을 복원합니다.

실기기 확인 대상은 XREAL AURA, 갤럭시 Z 폴드7, M1 iPad입니다. iPadOS 버전이나 Bluetooth 상태에 따라 다시 연결해야 할 수 있습니다.

## 설치 파일

| 설치할 기기 | APK |
| --- | --- |
| XREAL AURA | `AuraCast_Xreal-Aura.apk` |
| Android 스마트폰 | `AuraCast_Smartphone.apk` |

두 앱 모두 기기에는 **AuraCast**로 표시됩니다.

### Android 연결

1. AURA와 스마트폰에 각각 APK를 설치합니다. AURA 앱에서 **Android**를 엽니다.
2. 스마트폰 앱에서 AURA를 선택합니다. 최초 연결에 필요한 코드는 AURA 화면에서 확인할 수 있습니다. 스마트폰에서 Android 화면 공유 요청을 승인합니다.
3. 핀치·퍽으로 조작하려면 스마트폰의 **원격 조작 허용** 안내에 따라 **접근성 → 설치된 앱 → AuraCast**를 켭니다. Android 13 이상에서는 지원되는 입력란에 AURA 키보드에서 조합한 글자가 바로 들어갑니다.
4. AURA에서 미러링 화면 하단의 **설정**을 열면 영상 품질, 소리 동기화, 탐색 버튼, 휴대전화 밝기를 조절할 수 있습니다. 화면 밝기 조절에는 스마트폰의 시스템 설정 변경 권한이 필요합니다.

### iPhone·iPad 연결

1. AURA 앱에서 **iPhone · iPad**를 열고, 화면의 **AURA 입력 연결** 안내에 따라 iPhone·iPad의 Bluetooth 설정에서 AURA와 페어링합니다.
2. iPhone·iPad의 **제어 센터 → 화면 미러링**에서 `AuraCast_XXXX`를 선택합니다. 영상과 소리는 AirPlay로 전송되며, 입력은 Bluetooth로 전달됩니다. iPhone·iPad에는 별도 앱을 설치할 필요가 없습니다.
3. AirPlay 목록에 AURA가 보이지 않으면 AURA의 검색을 갱신합니다. 그래도 보이지 않으면 iPhone·iPad의 Wi‑Fi를 껐다 켠 뒤 목록을 다시 엽니다.

## 소스와 빌드

이 프로젝트의 코드는 OpenAI Codex를 사용해 작성했습니다.

| 모듈 | 역할 |
| --- | --- |
| `app` | AURA 수신 앱. Android 연결과 AirPlay 수신, 영상·소리 출력, 입력 전달을 담당합니다. |
| `sender` | Android 송신 앱. 화면·소리 캡처와 인코딩, 화면 밝기 관리, 입력 적용을 담당합니다. |
| `wire` | Android 연결에 쓰이는 전송 형식, TLS, 설정 및 상태 메시지를 공유합니다. |

JDK 21과 Android SDK Platform 36을 설치한 뒤 프로젝트 루트에서 실행합니다.

```powershell
.\gradlew.bat :app:testReleaseUnitTest :app:assembleRelease :sender:assembleRelease
```

macOS와 Linux에서는 `sh ./gradlew`에 같은 작업 이름을 붙입니다. 빌드 결과는 `app/build/outputs/apk/release/`와 `sender/build/outputs/apk/release/`에 생성됩니다. 설치용 APK는 Android Studio의 **Generate Signed Bundle / APK**에서 사용할 키로 서명한 뒤 위 표의 이름으로 저장합니다. 기존 설치본을 업데이트하려면 동일한 서명 키가 필요합니다.

APK를 공개 배포할 때는 해당 APK를 빌드한 소스 태그 또는 소스 압축 파일과 라이선스 고지를 함께 제공합니다.

## 라이선스

AuraCast 공개판은 GNU GPL 버전 3으로 배포합니다. 외부 구성 요소의 원본 라이선스와 변경 내역은 오픈소스 고지에 있습니다. [GPLv3 전문](LICENSE) · [오픈소스 고지](THIRD_PARTY_NOTICES.md)
