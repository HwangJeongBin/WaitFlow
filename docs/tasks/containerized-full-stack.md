# Containerized Full-stack Demo

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

인프라는 Docker Compose로 실행할 수 있지만 Backend와 Frontend는 로컬 Java·Node 환경에서
각각 시작해야 한다. 리뷰어가 프로젝트를 체험하기 전에 여러 Runtime과 실행 절차를 알아야
한다.

## 목표

- 하나의 Compose Profile로 Frontend, Backend와 필수 인프라를 실행한다.
- Frontend가 같은 Origin의 `/api` 요청을 Backend로 전달한다.
- 서비스 준비 순서와 Health 상태를 Compose가 관리한다.
- Application Container는 Root 권한으로 실행하지 않는다.

## 범위 밖

- 공개 Cloud 배포와 TLS 인증서
- 외부 IdP와 운영 Secret 관리
- Container Registry 게시와 Multi-architecture Image

## 설계

- Backend는 Java 21 Multi-stage Build로 실행 가능 JAR만 Runtime Image에 복사한다.
- Backend 의존성은 별도 선다운로드 단계 없이 BuildKit Maven Cache를 사용하는 실제 Package
  단계에서 필요한 항목만 받는다.
- Runtime은 별도 `waitflow` 사용자로 실행한다.
- Frontend는 Node 22에서 빌드하고 Nginx Stable Image로 정적 파일을 제공한다.
- Nginx가 `/api/`를 `backend:8080`으로 Proxy해 별도 CORS 설정 없이 기존 API Client를
  유지한다.
- `app` Profile에서 필수 인프라의 Healthcheck 이후 Backend, Backend Healthcheck 이후
  Frontend를 시작한다.
- Alpine 내부 `localhost`의 IPv6 우선 해석 영향을 피하도록 Frontend Healthcheck는
  Nginx가 Listen하는 `127.0.0.1`을 사용한다.

## 구현 단계

1. Backend·Frontend Multi-stage Dockerfile과 Build Context 정리
2. Nginx SPA Fallback·API Proxy 구성
3. Compose App Profile, Healthcheck와 환경변수 연결
4. Image Build, 전체 기동과 사용자 API Smoke Test

## 완료 조건

- [x] Backend·Frontend Production Image 정의
- [x] 같은 Origin API Proxy와 SPA Fallback 구현
- [x] Compose App Profile과 Health 순서 구현
- [x] Image Build와 실제 전체 기동 검증
- [x] 기존 Backend·Frontend 회귀 검증

## 검증 계획

```powershell
docker compose config
docker compose --profile app build backend frontend
docker compose --profile app up -d
curl.exe --fail http://localhost:5173/health
curl.exe --fail http://localhost:5173/api/v1/slots
```

---

## 실제 결과

### 변경 결과

- `Dockerfile`: Java 21 Multi-stage Build와 비루트 Runtime Image 추가
- `frontend/Dockerfile`: Node 22 Build와 Nginx Stable Runtime Image 추가
- `frontend/nginx.conf`: SPA Fallback, Health Endpoint와 `/api/` Proxy 추가
- `compose.yaml`: `app` Profile, 서비스 의존 Healthcheck와 내부 연결 환경변수 추가
- `README.md`: 리뷰어용 원클릭 실행·중지 절차와 접속 정보 추가

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Compose 모델 | `docker compose --profile app config` | 성공 |
| Backend Image | `docker compose --profile app build backend` | 117개 Source Compile·실행 JAR 생성 성공 |
| Frontend Image | `docker compose --profile app build frontend` | Vite Production build 성공 |
| 전체 기동 | `docker compose --profile app up -d` | 5개 서비스 기동, 모두 Healthy |
| Frontend Health | `GET http://localhost:5173/health` | `200 ok` |
| API Proxy | `GET http://localhost:5173/api/v1/slots` | `200`, Slot JSON 반환 |
| Runtime 권한 | Backend Container User 확인 | `waitflow` 비루트 사용자 |
| 브라우저 확인 | In-app browser, `http://localhost:5173` | 달력·시간·예약 화면과 API 데이터 표시 |
| Backend 회귀 | `.\mvnw.cmd --batch-mode --no-transfer-progress test` | 114개 통과 |
| Frontend 회귀 | `npm test` | 11개 통과 |

### 계획 대비 차이

- Maven `dependency:go-offline`이 Docker Build에서 장시간 정체되어 별도 선다운로드 단계를
  제거하고 BuildKit Maven Cache를 실제 Package 단계에 연결했다.
- Alpine 내부 `localhost`가 IPv6를 우선 사용해 Nginx IPv4 Listener의 Healthcheck가
  실패했다. 검사 주소를 `127.0.0.1`로 고정한 뒤 Healthy 상태를 확인했다.

### 알려진 한계와 후속 후보

- 기본 관리자 계정과 인프라 비밀번호는 로컬 데모 전용이다. 공개 배포 전 Secret Manager와
  외부 인증으로 교체해야 한다.
- TLS, Image Registry 게시, Digest 고정과 정기 취약점 Scan은 공개 배포 대상이 정해질 때
  추가한다.
