# AuraCast 0.3.0 오픈소스 고지

AuraCast 공개판의 결합 소스는 GNU GPL 버전 3으로 배포합니다. 아래 외부 구성 요소의 원본 라이선스와 저작권 고지는 각각 적용됩니다. [GPLv3 전문](LICENSE)

## AirPlay 수신

- **java-airplay**. 커밋 `345560b23b56e68b0b931056e7c065d820de267d`의 수신·프로토콜 구현을 Android에 맞게 수정했습니다. 원본은 MIT로 표기되며, Sergei Fedorov의 저작권과 MIT 전문을 포함합니다. [원본 소스](https://github.com/serezhka/java-airplay/tree/345560b23b56e68b0b931056e7c065d820de267d) · [저작권 및 MIT 전문](app/src/main/resources/META-INF/LICENSE-java-airplay.txt)
- **playfair**. GPLv3로 배포된 원본의 `hand_garble.c`, `omg_hax.c`, `modified_md5.c`, `sap_hash.c`와 대응되는 Java 구현 및 테이블이 java-airplay를 거쳐 포함됩니다. 이 부분의 소스는 `FairPlayScrambler`, `SapKeySchedule`, `FairPlayDigest`, `SapHash`, `SapTables`에서 확인할 수 있습니다. [원본 소스 및 라이선스](https://github.com/EstebanKubata/playfair) · [AuraCast의 반영 위치](app/src/main/java/com/github/serezhka/airplay/protocol/fairplay)
- **변경 내역**. 2026-12-12에 수신 코드를 AuraCast에 통합하고 Android에서 동작하도록 키 교환, DNS-SD·Bluetooth 발견 방식과 영상·소리 및 세션 처리의 일부를 수정했습니다. 2026-12-14 공개 소스 정리에서는 릴리즈 빌드에 필요한 코드와 설정을 추려 GPLv3 및 외부 저작권 고지를 정리했습니다.

## 포함된 라이브러리

| 구성 요소 | 라이선스 | 고지 |
| --- | --- | --- |
| Netty 4.2.20.Final | Apache-2.0 | 수신 앱의 네트워크 처리. [LICENSE, NOTICE 및 구성 요소 고지](app/src/main/assets/open-source/netty) |
| dd-plist 1.30 | MIT | 수신 앱의 속성 목록 처리. [고지](app/src/main/assets/open-source/dd-plist.txt) |
| SLF4J API 2.0.20 | MIT | 수신 앱의 로깅 API. [고지](app/src/main/assets/open-source/slf4j-api.txt) |
| EdDSA-Java 0.3.0 | CC0-1.0 | 수신 앱의 Ed25519 서명 구현. [CC0 전문](app/src/main/assets/open-source/eddsa-CC0-1.0.txt) |
| m3u8-parser 0.30 | MIT | 수신 앱의 HLS 목록 처리. [고지](app/src/main/assets/open-source/m3u8-parser.txt) |
| AndroidX XR SceneCore 1.0.0, XR Runtime·ARCore, AndroidX Activity·Core·Lifecycle 및 전이 의존성 | Apache-2.0 | 수신 앱의 창과 수명주기 관리. [고지](app/src/main/assets/open-source/androidx-NOTICE.txt) · [원본 라이선스](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt) |
| Google Impress `com.google.ar:impress:1.0.0` | Apache-2.0 | SceneCore의 네이티브 렌더링 의존성. [Maven 메타데이터](https://dl.google.com/dl/android/maven2/com/google/ar/impress/1.0.0/impress-1.0.0.pom) |
| Google ARCore SDK `com.google.ar:core:1.56.0` | ARCore 추가 서비스 약관 | AndroidX XR ARCore의 전이 바이너리 의존성으로 Gradle이 받습니다. [버전별 SDK 라이선스 제1절](https://chromium.googlesource.com/external/github.com/google-ar/arcore-android-sdk/%2B/refs/tags/v1.56.0/LICENSE) · [추가 서비스 약관](https://developers.google.com/ar/develop/terms) |
| Kotlin 표준 라이브러리 2.2.10, JetBrains Annotations 13.0 | Apache-2.0 | 수신·송신 앱 공통. [고지](wire/src/main/assets/open-source) |
| kotlinx.coroutines 1.9.0 | Apache-2.0 | 수신 앱의 AndroidX 런타임 의존성. [원본 라이선스](https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/LICENSE.txt) |

Android Gradle Plugin과 Lombok은 빌드에 사용합니다. JUnit 및 Hamcrest는 단위 시험에 사용합니다. 그 밖의 개별 라이선스 원문은 위 링크와 앱의 `assets/open-source/`, `META-INF/` 리소스에 있습니다.

수신 APK를 별도로 배포하기 전에는 Google ARCore 바이너리에 적용되는 약관과 GPLv3 조건을 함께 검토합니다.
