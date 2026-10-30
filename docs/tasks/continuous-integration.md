# Continuous Integration

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

백엔드와 프런트엔드는 로컬에서 검증되지만 저장소에 자동 검증 구성이 없다. 리뷰어는
변경 후 전체 테스트가 유지되는지 직접 환경을 구성해 확인해야 한다.

## 목표

- Push와 Pull Request마다 백엔드 전체 회귀 테스트를 자동 실행한다.
- 프런트엔드는 고정된 Node 버전에서 의존성 설치, 테스트와 Production build를 검증한다.
- 최소 권한과 중복 실행 취소를 적용한다.
- Backend·Frontend 검증 후 Container Full-stack의 Health와 Proxy 경로를 자동 검증한다.

## 범위 밖

- 공개 환경 배포와 Container Registry 게시
- 운영 Secret과 외부 IdP 설정
- Branch protection의 저장소 설정 변경

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `pom.xml` | Java 21 백엔드와 Testcontainers 구성 | Backend CI의 실행 기준 |
| `frontend/package-lock.json` | 프런트엔드 의존성 고정 | `npm ci`와 Cache 기준 |
| `compose.yaml` | Full-stack App Profile과 Healthcheck | Container Smoke 실행 기준 |
| `AGENTS.md` | 로컬 완료 검증 명령 정의 | CI에서 같은 검증을 자동화 |

## 설계

### 선택한 방식

GitHub Actions의 독립된 Backend·Frontend Job을 사용한다. Backend Job은 GitHub-hosted
Runner의 Docker를 통해 Testcontainers 통합 테스트까지 실행한다. Frontend Job은 로컬
검증 환경과 동일한 Node 22에서 Lockfile 기반 설치 후 테스트와 빌드를 실행한다.

Windows에서 Git이 Maven Wrapper의 실행 권한을 보존하지 않는 현재 저장소 특성을 고려해
Backend Job은 Wrapper를 `bash ./mvnw`로 실행한다.

Workflow 권한은 `contents: read`만 부여한다. 같은 Ref에서 새 실행이 시작되면 이전 실행을
취소해 불필요한 Runner 사용과 오래된 결과 대기를 줄인다.

Backend와 Frontend Job이 모두 통과하면 Container Smoke Job을 실행한다. Compose `app`
Profile을 Image Build부터 시작하고 모든 서비스가 Healthy가 될 때까지 기다린다. 이후
Frontend Health, 사용자 API와 Basic 인증 운영 API를 Nginx Proxy 경유로 호출한다. 실패
시 Container 상태와 최근 로그를 출력하고, 모든 경우에 임시 Container와 Volume을 정리한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| Backend·Frontend 단일 Job | 구성 단순 | 실패 원인 구분이 늦고 병렬 실행 불가 | 제외 |
| CI에서 Docker Compose 전체 기동 | 실제 실행 환경과 유사 | 실행 시간 증가 | Full-stack Image가 생긴 후 Smoke 범위로 채택 |
| 기능별로 Test를 축소 | 실행이 빠름 | 기존 기능 회귀를 놓칠 수 있음 | 제외 |

## 구현 단계

1. Backend·Frontend GitHub Actions Workflow 추가
2. README에 CI 상태와 실행 범위 기록
3. 로컬 전체 검증과 Workflow 정적 검토
4. Full-stack Container Smoke와 실패 진단·정리 단계 추가

## 완료 조건

- [x] Push와 Pull Request Trigger 구현
- [x] Java 21 Backend 전체 검증 Job 구현
- [x] Node 22 Frontend Test·Build Job 구현
- [x] 최소 권한과 중복 실행 취소 적용
- [x] 로컬 회귀 테스트와 Workflow 검토
- [x] Container Smoke Job과 선행 Job 의존 관계 구현
- [x] Full-stack Health·API·인증 Proxy Smoke 검증

## 검증 계획

```powershell
.\mvnw.cmd test
Set-Location frontend
npm test
npm run build
Set-Location ..
docker compose --profile app up --build --wait --wait-timeout 240
```

확인할 결과:

- 전체 백엔드 테스트 통과
- 프런트엔드 테스트와 Production build 통과
- Workflow의 Action 버전, Cache 경로와 Working Directory 일치
- Frontend Health, 사용자 API와 인증 운영 API Proxy 응답

---

## 실제 결과

### 변경 결과

- `.github/workflows/ci.yml`: Push·Pull Request용 Backend·Frontend 병렬 CI 추가
- `.github/workflows/ci.yml`: 선행 검증 후 실행하는 Container Smoke와 실패 진단·정리 추가
- `README.md`: CI Badge, 구현 상태와 자동 검증 범위 추가
- `docs/tasks/continuous-integration.md`: 설계 선택과 실제 검증 결과 기록

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Backend 전체 회귀 | `.\mvnw.cmd --batch-mode --no-transfer-progress test` | 114개 통과 |
| Backend Package | `.\mvnw.cmd --batch-mode --no-transfer-progress -DskipTests verify` | 실행 가능 JAR 생성 성공 |
| Frontend 테스트 | `npm test` | 11개 통과 |
| Frontend Production build | `npm run build` | 성공 |
| Container Workflow 모델 | YAML Parse와 `docker compose --profile app config` | 성공 |
| Full-stack 준비 | `docker compose --profile app up --build --wait --wait-timeout 240` | 5개 서비스 Healthy |
| Frontend Health | `GET /health` | `200 ok` |
| 사용자 API Proxy | `GET /api/v1/slots` | `200`, Slot 66건 확인 |
| 운영 인증 Proxy | Basic Auth `GET /api/v1/admin/session` | `200`, `admin` 확인 |
| Workflow 검토 | YAML Parse와 설정 대조 | 성공 |
| Diff 검토 | `git diff --check` | 성공 |

### 계획 대비 차이

Windows Checkout에서 `mvnw`의 실행 권한이 보존되지 않는 현재 저장소 상태를 확인했다.
Linux Runner에서도 동작하도록 계획의 직접 실행 대신 `bash ./mvnw`를 사용했다.

초기 CI 설계 당시에는 실행 시간과 Testcontainers 중복 때문에 Compose 전체 기동을 제외했다.
이후 Production Image와 `app` Profile이 구현되어 Image·Nginx Proxy·Healthcheck 자체가 새로운
검증 대상이 되었으므로, Backend·Frontend 성공 후 실행하는 Smoke Job으로 범위를 조정했다.

### 알려진 한계와 후속 후보

- 실제 GitHub-hosted Runner의 Container Smoke 결과는 Workflow를 Commit·Push한 뒤 확인해야 한다.
- Branch protection에서 Backend, Frontend와 Container Smoke를 필수 Check로 지정하는 설정은
  이번 코드 변경 범위에 포함하지 않았다.

