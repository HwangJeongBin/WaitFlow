# DLQ 확인 및 안전한 재처리

## 운영 원칙

DLQ 메시지는 Consumer가 3회 처리에 실패했다는 증거다. 원인을 확인하지 않은 자동
재처리는 같은 실패를 반복하고 정상 트래픽을 방해할 수 있으므로 제공하지 않는다.
운영자가 원인을 제거한 뒤 한 건부터 제한적으로 재처리한다.

재처리 기능은 다음 두 조건을 모두 만족할 때만 생성된다.

- `WAITFLOW_NOTIFICATION_MQ_ENABLED=true`
- `WAITFLOW_NOTIFICATION_DLQ_REPLAY_ENABLED=true`

또한 Actuator 기본 공개 목록에는 재처리 Endpoint가 포함되지 않는다. 로컬 운영 시에만
`WAITFLOW_MANAGEMENT_ENDPOINTS=health,info,prometheus,notificationdlq`를 설정한다.
인증과 네트워크 접근 제어가 없는 공개 환경에서는 활성화하면 안 된다.

## 사전 확인

1. RabbitMQ Management UI의 `Queues and Streams`에서
   `waitflow.notification.vacancy.dlq`의 메시지 수를 확인한다.
2. `Get messages`는 `Ack mode`를 `Nack message requeue true`로 선택해 메시지를 DLQ에
   남긴 채 Payload와 `x-death` Header를 확인한다.
3. Consumer 오류 원인과 마지막 실패 시각을 로그에서 확인한다.
4. DB 상태를 확인해 재처리할 Slot에 아직 `WAITING` 대기자가 있는지 확인한다.
5. 원인을 수정한 뒤 한 건만 재처리하고 결과를 관찰한다.

## 로컬 재처리 절차

애플리케이션 시작 전에 PowerShell 환경 변수를 설정한다.

```powershell
$env:WAITFLOW_NOTIFICATION_MQ_ENABLED='true'
$env:WAITFLOW_NOTIFICATION_DLQ_REPLAY_ENABLED='true'
$env:WAITFLOW_MANAGEMENT_ENDPOINTS='health,info,prometheus,notificationdlq'
.\mvnw.cmd spring-boot:run
```

다른 PowerShell에서 한 건을 재처리한다.

```powershell
$body = @{ limit = 1 } | ConvertTo-Json
Invoke-RestMethod `
  -Method Post `
  -Uri 'http://localhost:8080/actuator/notificationdlq' `
  -ContentType 'application/json' `
  -Body $body
```

응답 예시:

```json
{
  "requested": 1,
  "replayed": 1,
  "dlqEmpty": false
}
```

`replayed`가 1인지, Consumer 오류가 다시 발생하지 않는지, 대상 Waitlist가
`NOTIFIED`로 바뀌는지 확인한다. 문제가 없을 때만 다음 소량 배치를 처리한다. 요청
한도는 기본 10건이며 `WAITFLOW_NOTIFICATION_DLQ_REPLAY_MAX_BATCH_SIZE`로 더 작게 조정할
수 있다.

작업 후 애플리케이션을 중지하고 재처리 기능과 Endpoint 공개 설정을 제거한다.

```powershell
Remove-Item Env:WAITFLOW_NOTIFICATION_DLQ_REPLAY_ENABLED
Remove-Item Env:WAITFLOW_MANAGEMENT_ENDPOINTS
```

## 유실 방지 경계

재처리기는 DLQ에서 메시지를 manual-ack로 가져온다. 원래 Exchange로 발행하고
Publisher Confirm을 받은 뒤에만 DLQ 메시지를 ACK한다. Confirm 실패나 Timeout이면
현재 메시지를 DLQ에 requeue한다. 발행 성공 뒤 ACK 전에 연결이 끊기면 같은 메시지가
중복 전달될 수 있지만, Consumer의 `WAITING -> NOTIFIED` 조건이 중복 상태 변경을
막는다. 따라서 이 경로도 exactly-once가 아니라 at-least-once다.
