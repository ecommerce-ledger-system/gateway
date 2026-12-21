#!/usr/bin/env bash
# board 가 부르는 API 의 응답을 한 폴더에 떠 둔다. 두 번 떠서 diff 하면 계약이 바뀌었는지 알 수 있다.
#
#   ./scripts/contract-check.sh http://localhost:8080 /tmp/before   # 이관 전 (backend 단독)
#   ./scripts/contract-check.sh http://localhost:8080 /tmp/after    # 이관 후 (gateway → backend + ledger-api)
#   diff -r /tmp/before /tmp/after
#
# 빈 DB 에서 시작한다고 가정하고 데이터를 지운 뒤 데모 데이터를 만든다 (DELETE /api/v1/admin/demo-data).
# 두 쪽 모두 막 띄운 서버(인메모리 DB)에서 돌릴 것: 데모 초기화는 id 시퀀스를 되돌리지 않는다.
# 시각 문자열은 <ts> 로 바꿔 비교한다. 같은 날 같은 시드면 데모 데이터의 금액·id 는 같다.
set -euo pipefail

BASE_URL=${1:?"사용법: $0 <base-url> <out-dir>"}
OUT=${2:?"사용법: $0 <base-url> <out-dir>"}
mkdir -p "$OUT"
rm -f "$OUT"/*.json

PREV_MONTH=$(TZ=Asia/Seoul date -v-1m +%Y-%m 2>/dev/null || TZ=Asia/Seoul date -d '-1 month' +%Y-%m)
NOW=$(date -u +%Y-%m-%dT%H:%M:%SZ)
step=0

# 이름, 메서드, 경로, [본문], [X-Member-Id]
call() {
  local name=$1 method=$2 path=$3 body=${4:-} member=${5:-}
  step=$((step + 1))
  local file
  file=$(printf "%s/%02d-%s.json" "$OUT" "$step" "$name")
  local args=(-s -o "$OUT/.body" -w '%{http_code}' -X "$method" -H 'Content-Type: application/json')
  [[ -n $body ]] && args+=(--data "$body")
  [[ -n $member ]] && args+=(-H "X-Member-Id: $member")
  local status
  status=$(curl "${args[@]}" "$BASE_URL$path")
  local parsed='null'
  if [[ -s $OUT/.body ]]; then
    parsed=$(jq '.' "$OUT/.body" 2>/dev/null || jq -Rs '.' "$OUT/.body")
  fi
  jq -n --arg req "$method $path" --argjson status "$status" --argjson body "$parsed" '{request: $req, status: $status, body: $body}' \
    | jq -S 'walk(if type == "string" and test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T") then "<ts>" else . end)
             | walk(if type == "object" then del(.requestId, .path) else . end)' > "$file"
  rm -f "$OUT/.body"
  echo "$status $method $path"
  LAST=$file
}

# 0. 초기화 → 데모 데이터
call demo-delete DELETE /api/v1/admin/demo-data
call demo-generate POST /api/v1/admin/demo-data
call demo-generate-again POST /api/v1/admin/demo-data

# 1. 읽기 (board 첫 화면과 패널)
call members GET '/api/v1/members?page=0&size=100'
call member-1 GET /api/v1/members/1
call member-missing GET /api/v1/members/999999
call orders GET '/api/v1/admin/orders?page=0&size=100'
call histories GET '/api/v1/admin/orders/histories?page=0&size=100'
call transactions GET '/api/v1/ledger/transactions?page=0&size=100'
call transactions-head GET '/api/v1/ledger/transactions?page=0&size=1'
call trial-balance GET /api/v1/ledger/trial-balance
call adjusting GET '/api/v1/ledger/transactions?eventType=ADJUSTING_ENTRY&page=0&size=100'
call reversals GET '/api/v1/ledger/transactions?eventType=REVERSAL&page=0&size=100'
call order-1-transactions GET '/api/v1/ledger/transactions?referenceId=order:1&page=0&size=100'
call periods GET /api/v1/ledger/periods
call period-trial-balance GET "/api/v1/ledger/periods/$PREV_MONTH/trial-balance"
call member-account-1 GET /api/v1/ledger/accounts/members/1
call member-account-missing GET /api/v1/ledger/accounts/members/999999
call account-1 GET /api/v1/ledger/accounts/1
call account-1-entries GET '/api/v1/ledger/accounts/1/entries?page=0&size=20'
call bad-event-type GET '/api/v1/ledger/transactions?eventType=NOPE&page=0&size=10'

# 2. 회원
call join POST /api/v1/members/join '{"email":"contract-buyer@example.com"}'
BUYER=$(jq '.body.id' "$LAST")
call join-seller POST /api/v1/members/join '{"email":"contract-seller@example.com"}'
SELLER=$(jq '.body.id' "$LAST")
call join-duplicate POST /api/v1/members/join '{"email":"contract-buyer@example.com"}'
call join-invalid POST /api/v1/members/join '{"email":"not-an-email"}'
call buyer-account GET "/api/v1/ledger/accounts/members/$BUYER"

# 3. 예치금 충전
call charge POST /api/v1/ledger/transactions "{\"eventType\":\"DEPOSIT_CHARGED\",\"eventId\":\"deposit_charge:contract-1\",\"referenceId\":\"member:$BUYER\",\"effectiveAt\":\"$NOW\",\"amount\":50000,\"memberId\":$BUYER}"
call charge-again POST /api/v1/ledger/transactions "{\"eventType\":\"DEPOSIT_CHARGED\",\"eventId\":\"deposit_charge:contract-1\",\"referenceId\":\"member:$BUYER\",\"effectiveAt\":\"$NOW\",\"amount\":50000,\"memberId\":$BUYER}"
call charge-not-allowed POST /api/v1/ledger/transactions "{\"eventType\":\"PURCHASE_CONFIRMED\",\"eventId\":\"x:1\",\"referenceId\":\"x\",\"effectiveAt\":\"$NOW\",\"amount\":1000}"

# 4. 주문 — 예치금 부족(롤백), 결제 후 취소, 결제 전 취소, 구매확정까지
call order-insufficient POST /api/v1/orders "{\"sellerId\":$SELLER,\"payMethod\":\"CARD\",\"totalAmount\":1000,\"depositAmount\":999999}" "$BUYER"
call orders-after-insufficient GET '/api/v1/admin/orders?page=0&size=1'
call order-self POST /api/v1/orders "{\"sellerId\":$BUYER,\"payMethod\":\"CARD\",\"totalAmount\":1000}" "$BUYER"
call order-unknown-seller POST /api/v1/orders "{\"sellerId\":999999,\"payMethod\":\"CARD\",\"totalAmount\":1000}" "$BUYER"
call order-invalid POST /api/v1/orders '{"payMethod":"CARD","totalAmount":-1}' "$BUYER"

call order-a POST /api/v1/orders "{\"sellerId\":$SELLER,\"payMethod\":\"CARD\",\"totalAmount\":30000,\"depositAmount\":10000}" "$BUYER"
A=$(jq '.body.orderNo' "$LAST")
call order-a-paid POST "/api/v1/orders/$A/status" '{"status":"PAID","reason":null}' "$BUYER"
call order-a-cancel POST "/api/v1/orders/$A/status" '{"status":"CANCELLED","reason":"계약 테스트"}' "$BUYER"
call order-a-transactions GET "/api/v1/ledger/transactions?referenceId=order:$A&page=0&size=100"

call order-b POST /api/v1/orders "{\"sellerId\":$SELLER,\"payMethod\":\"BANK_TRANSFER\",\"totalAmount\":5000,\"depositAmount\":2000}" "$BUYER"
B=$(jq '.body.orderNo' "$LAST")
call order-b-cancel POST "/api/v1/orders/$B/status" '{"status":"CANCELLED","reason":null}' "$BUYER"
call order-b-transactions GET "/api/v1/ledger/transactions?referenceId=order:$B&page=0&size=100"

call order-c POST /api/v1/orders "{\"sellerId\":$SELLER,\"payMethod\":\"MOBILE\",\"totalAmount\":20000,\"depositAmount\":0}" "$BUYER"
C=$(jq '.body.orderNo' "$LAST")
call order-c-paid POST "/api/v1/orders/$C/status" '{"status":"PAID","reason":null}' "$BUYER"
call order-c-wrong-actor POST "/api/v1/orders/$C/status" '{"status":"PREPARING","reason":null}' "$BUYER"
call order-c-preparing POST "/api/v1/orders/$C/status" '{"status":"PREPARING","reason":null}' "$SELLER"
call order-c-shipping POST "/api/v1/orders/$C/status" '{"status":"SHIPPING","reason":null}' "$SELLER"
call order-c-delivered POST "/api/v1/orders/$C/status" '{"status":"DELIVERED","reason":null}' "$SELLER"
call order-c-confirmed POST "/api/v1/orders/$C/status" '{"status":"CONFIRMED","reason":null}' "$BUYER"
call order-c-transactions GET "/api/v1/ledger/transactions?referenceId=order:$C&page=0&size=100"
call order-missing POST /api/v1/orders/999999/status '{"status":"PAID","reason":null}' "$BUYER"

call buyer-account-after GET "/api/v1/ledger/accounts/members/$BUYER"
call seller-account-after GET "/api/v1/ledger/accounts/members/$SELLER"

# 5. 결산 정리 분개·역분개
call adjusting-post POST /api/v1/ledger/transactions "{\"eventType\":\"ADJUSTING_ENTRY\",\"eventId\":\"adjustment:contract-1\",\"referenceId\":\"adjustment:ACCRUED_REVENUE\",\"effectiveAt\":\"$NOW\",\"amount\":7000,\"adjustmentType\":\"ACCRUED_REVENUE\",\"memo\":\"계약 테스트\",\"autoReverse\":true}"
ADJ=$(jq '.body.transactionId' "$LAST")
call reverse POST "/api/v1/ledger/transactions/$ADJ/reverse" '{"effectiveAt":null,"memo":"계약 테스트 역분개"}'
call reverse-again POST "/api/v1/ledger/transactions/$ADJ/reverse" '{"effectiveAt":null,"memo":"계약 테스트 역분개"}'
call reverse-missing POST /api/v1/ledger/transactions/999999/reverse '{"effectiveAt":null,"memo":null}'

# 6. 기간 마감·취소
call period-close POST "/api/v1/ledger/periods/$PREV_MONTH/close"
call period-close-again POST "/api/v1/ledger/periods/$PREV_MONTH/close"
call periods-after-close GET /api/v1/ledger/periods
call period-reopen POST "/api/v1/ledger/periods/$PREV_MONTH/reopen"
call trial-balance-after GET /api/v1/ledger/trial-balance

# 7. 마지막 상태
call transactions-final GET '/api/v1/ledger/transactions?page=0&size=100'
call members-final GET '/api/v1/members?page=0&size=100'
call histories-final GET '/api/v1/admin/orders/histories?page=0&size=100'
call demo-delete-final DELETE /api/v1/admin/demo-data
call transactions-empty GET '/api/v1/ledger/transactions?page=0&size=1'
call members-empty GET '/api/v1/members?page=0&size=1'

echo "완료: $step 건 → $OUT"
