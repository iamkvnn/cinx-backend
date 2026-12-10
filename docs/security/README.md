# CINX security and commercial-entitlement documentation

This folder specifies authentication, authorization, plans, subscriptions,
feature entitlements and quotas for CINX.

**Implemented:** the `auth` service as identity provider and only token issuer
(accounts, argon2id passwords, email codes, Google, TOTP, sessions with rotating
refresh tokens, `POST /oauth/token` for services); the role → permission matrix
(`auth` migration `V8__role_permissions.sql`) and service clients (`V9`); the
`CinxJwtAuthenticationConverter` in `common-security`, which turns `roles`,
`entitlements` and scopes into `ROLE_*`, `PERM_*` and `SCOPE_*` authorities
checked with `@PreAuthorize`; separate user and service token chains with
per-target `cinx-<service>-internal` audiences; MFA step-up (`CinxMfaVerifier`,
`MFA_STEP_UP_REQUIRED`); the token freshness check (gateway
`AuthorizationFreshnessWebFilter`, reading the Redis keys auth writes after each
change to `account.changed_at`, failing open while Redis is down); and role
changes through auth with an audit row and the `auth.authorization.changed`
outbox event.

**Not implemented:** two-person approval for granting `PLATFORM_ADMIN` and
`BREAK_GLASS_ADMIN` (auth rejects both in `PUT .../roles`, so there is no grant
path yet); detection of role assignments edited by hand in auth's database; a
working gateway freshness filter (it admits every token, see section 18 of the
design); and live Stripe billing (`cinx.subscription.billing-enabled=false`).
Operations the matrix does not cover yet are named in its `coverage` field.

## Tài liệu

1. [Authentication and authorization](./authentication-authorization.md)
   mô tả trust boundary, auth service, JWT, multi-role, permissions, ownership,
   service identity, WebSocket và audit.
2. [Authorization matrix](./authorization-matrix.yaml) là inventory
   machine-readable cho các operation quan trọng và các operation mới;
   [JSON Schema](./authorization-matrix.schema.json) kiểm tra cấu trúc.
3. [Plans, subscriptions, entitlements and quotas](../commerce/plans-subscriptions-entitlements-quotas.md)
   mô tả commerce model, lifecycle, APIs, events, projections và quota;
   [catalog mẫu](../commerce/plan-catalog-example.yaml) minh họa learner và
   instructor tiers bằng dữ liệu có version.

Tài liệu nền:

- [Service catalog](../architecture/service-catalog.yaml)
- [Interaction map](../architecture/interaction-map.md)
- [Auth review backlog](../reviews/auth-review-backlog.md)
- [AsyncAPI contract](../../contracts/asyncapi/cinx-events.yaml)
- [Internal OpenAPI contract](../../contracts/openapi/cinx-internal.yaml)

## Normative level

- `MUST`, `MUST NOT`, `SHOULD` and `SHOULD NOT` mark a requirement or a strong
  recommendation of the model; where the code has not caught up (see above), the
  code wins and the gap is listed.
- `authorization-matrix.yaml` has `status: active`. It must cover every operation
  before release; its `coverage` field states what is still missing.
- Khi implementation bắt đầu, mọi thay đổi public/internal/event contract
  phải được cập nhật đồng thời trong OpenAPI, AsyncAPI, producer, consumer và
  tests.

## Decisions of the model

1. `auth` sở hữu tài khoản, credential, login, session, role (`LEARNER` cấp lúc
   đăng ký) và là nơi duy nhất phát token; user id là `sub`, một UUID do auth sinh.
2. Đổi role/status là một transaction của auth: `account_role`/status, audit và
   outbox event cùng commit; suspend/ban còn thu hồi mọi session.
3. Role/permission/composite nằm ở migration `V8__role_permissions.sql`, service
   client và permission của chúng ở `V9__service_clients.sql`; đổi bằng migration
   mới, không sửa migration đã chạy.
4. Plan không phải role. `commerce` sở hữu plan, subscription, billing
   lifecycle và effective feature-grant snapshot.
5. Service sử dụng feature sở hữu local entitlement projection và quota
   usage/reservations của feature đó.
6. Authorization dùng RBAC/PBAC cho capability và ABAC/ReBAC cho ownership,
   relationship, resource state; plan entitlement và quota là lớp riêng.
7. User token và service token có trust model, audience và permissions riêng.
8. Web, admin và app đăng nhập bằng màn của Cinx qua `/api/v1/auth/**`; API
   dùng bearer access token, không dùng application session cookie.
9. Suspension, role revoke và permission reduction dùng kiểm tra độ mới của token
   (status/`changedAt`, mục tiêu chặn trong vài giây, không chờ JWT hết hạn);
   hiện filter ở gateway chưa chặn token cũ, mục 18 của thiết kế ghi lỗi này.
10. Subscription bao gồm course catalog được chọn và platform/AI features.
11. Plan học viên/giảng viên là product line và purchase eligibility. Mua plan
    giảng viên không bao giờ cấp `INSTRUCTOR` hoặc bất kỳ authority nào.

## Baseline subscription v1

Đã xác nhận:

- chỉ enable subject `USER`; schema có subject identifier để mở rộng
  organization sau nhưng chưa có seat/membership trong v1;
- một slot `BASE` cho mỗi user; catalog có product line `LEARNING` và `CREATOR`;
- data-managed `DEFAULT_USER_BASE` binding; catalog mẫu trỏ tới `LEARNER_FREE`;
- monthly/yearly recurring plans;
- course catalog và platform/AI feature đều có thể nằm trong plan;
- plan/price/billing policy/feature/quota được quản trị bằng dữ liệu có version,
  không fix cứng trong application code;
- Stripe-hosted Checkout là target cho SPA, thị trường khách hàng `VN`, currency
  `VND`;
- chưa enable team/family, add-on, trial hoặc overage trong v1;
- upgrade có hiệu lực sau provider confirmation; downgrade/cancel cuối kỳ;
- quota là hard limit và reset theo UTC period khai báo cho từng feature;
- operation tốn chi phí như AI dùng reserve/commit/release;
- payment provider nằm sau provider-specific adapter.

Catalog/giá/quota minh họa nằm tại
[`plan-catalog-example.yaml`](../commerce/plan-catalog-example.yaml). Đây là
example bị disable, không phải giá production.

Điểm chặn production còn lại: [Stripe global availability](https://stripe.com/global)
hiện không liệt kê Việt Nam là quốc gia mở merchant account trực tiếp. Cần xác
nhận pháp nhân/tài khoản Stripe ở quốc gia được hỗ trợ và kiểm tra VND recurring
trên chính account đó. Các phê duyệt
còn lại về giá, grace/trial, thuế, refund, instructor compensation và retention
được liệt kê trong
[`plans-subscriptions-entitlements-quotas.md`](../commerce/plans-subscriptions-entitlements-quotas.md#21-confirmed-inputs-and-remaining-approvals).

## Chính sách test hiện tại

Trong giai đoạn phát triển hiện tại, gate chỉ gồm unit test, compile và
static/contract validation. Integration profile, Testcontainers, live
database/broker/Stripe và E2E được hoãn đến khi dự án ổn định. Các
scenario/command đó vẫn được giữ trong rollout dưới dạng deferred backlog và
không được báo là đã pass khi chưa chạy.
