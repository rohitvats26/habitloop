# 11 — Cloud Deployment Runbook & Screenshot Evidence (Session 3)

This is the step-by-step guide for standing up HabitLoop on AWS through the Management Console, and the checklist
of screenshots that document the live deployment. It walks each resource in the order you create it, says what
to set, and marks where to capture evidence. The architecture these resources implement is in
[06-aws-infrastructure.md](06-aws-infrastructure.md).

> Every image slot below is empty until you deploy. Capture the screen during the real setup, save it under
> `docs/screenshots/` with the filename shown, and it renders inline here.

---

## 1. Prerequisites

| Need | Why |
|------|-----|
| AWS account + an IAM user/role with the rights to create these resources | build the stack |
| AWS CLI v2, authenticated (`aws sts get-caller-identity`) | identity check + image push |
| Docker | build and push the service images |
| Java 17 + Maven | build the services and the normalizer Lambda jar |
| Node 20 + npm | build the frontend |

Region used throughout: **`ap-south-1`** (Mumbai). Keep the same region for every resource.

> **Cost note.** Fargate (~7 small tasks) and the ALB have **no free tier**, so they bill by the hour. RDS
> `db.t3.micro`, DynamoDB on-demand, Lambda, EventBridge, S3 and CloudFront stay within the 12-month / always-free
> tiers. For a demo: create → capture screenshots → delete the billable resources. A short-lived demo costs a few
> dollars.

---

## 2. Screenshot conventions

- Save every image under `docs/screenshots/` using the filename in each step (e.g. `01-caller-identity.png`).
- Capture the **whole console panel** including the region selector (top-right) and the resource name/ID, so each
  image is self-verifying.
- **Never** capture a secret *value* (Secrets Manager "Retrieve secret value", tokens, passwords). The secret's
  **name/ARN** in the list view is the evidence; the value stays hidden.
- The account ID may be blurred.

---

## 3. Build steps (local) Build the backend + normalizer jar

```powershell
cd backend
mvn -q -DskipTests package
```

📸 **`02-maven-build.png`** — `BUILD SUCCESS` for all modules (services + `lambda-normalizer`).

![Maven build success](screenshots/02-maven-build.png)

---

## 4. Networking (Console → VPC)

Create the VPC and its subnets. Use **VPC → Create VPC → "VPC and more"** to lay down the tiers in one pass, or
create each piece individually.

- **VPC:** `habitloop-dev`, CIDR `10.0.0.0/16`, DNS hostnames + resolution enabled.
- **Subnets (2 AZs):** public `10.0.0.0/24`, `10.0.1.0/24`; private-app `10.0.10.0/24`, `10.0.11.0/24`;
  private-data `10.0.20.0/24`, `10.0.21.0/24`.
- **Internet Gateway:** attach to the VPC; default route for the public subnets.
- **Route tables:** public → IGW; app → local (+ endpoints); data → local only.
- **VPC endpoints (instead of a NAT Gateway):** gateway endpoints for S3 and DynamoDB; interface endpoints for
  ECR `api`/`dkr`, Secrets Manager, CloudWatch Logs, **SQS** and **EventBridge (`events`)** — this gives private
  egress with **no NAT Gateway**. The last two are required: the services long-poll SQS and call `PutEvents`, and
  without those endpoints (and with no NAT) the event pipeline silently stalls.
- **Network ACLs:** one per tier; the data tier denies inbound from anything but the app subnets.

📸 **`03-vpc.png`** — the `habitloop-dev` VPC (`10.0.0.0/16`).
📸 **`04-subnets.png`** — all six subnets across two AZs.
📸 **`05-route-tables.png`** — the three route tables (public/app/data).
📸 **`06-vpc-endpoints.png`** — the gateway + interface endpoints; **no NAT Gateway** in the list.

![VPC](screenshots/03-vpc.png)
![Subnets across two AZs](screenshots/04-subnets.png)
![Route tables](screenshots/05-route-tables.png)
![VPC endpoints (no NAT Gateway)](screenshots/06-vpc-endpoints.png)

---

## 5. Security groups (Console → EC2 → Security Groups)

- **alb-sg:** inbound 443 (and 80 for the redirect) from `0.0.0.0/0`.
- **ecs-sg:** inbound only from **alb-sg** (service ports); no public inbound.
- **rds-sg:** inbound 5432 only from **ecs-sg**.

📸 **`07-security-groups.png`** — the three SGs with their source rules (ALB→ECS→RDS chain visible).

![Security groups](screenshots/07-security-groups.png)

---

## 6. Data tier

### 6.1 RDS PostgreSQL (Console → RDS → Create database)

- Engine PostgreSQL, **`db.t3.micro`**, **single-AZ**, storage encrypted (KMS).
- Place in the **private data subnets** (DB subnet group), **not publicly accessible**, attach **rds-sg**.
- Let RDS manage the master password in Secrets Manager; enable automated backups.
- Create the per-service databases once the instance is Available (one DB per service keeps the
  database-per-service boundary):

```powershell
# host = the RDS endpoint from the console (RDS -> Databases -> your instance -> Connectivity)
psql "postgres://<master>:<pwd>@<rds-endpoint>:5432/postgres" -c "CREATE DATABASE habitloop_user;"
psql "postgres://<master>:<pwd>@<rds-endpoint>:5432/postgres" -c "CREATE DATABASE habitloop_activity;"
psql "postgres://<master>:<pwd>@<rds-endpoint>:5432/postgres" -c "CREATE DATABASE habitloop_challenge;"
psql "postgres://<master>:<pwd>@<rds-endpoint>:5432/postgres" -c "CREATE DATABASE habitloop_integration;"
```

📸 **`08-rds-instance.png`** — RDS → Databases: `db.t3.micro`, single-AZ, **not publicly accessible**, status
*Available*.

![RDS instance](screenshots/08-rds-instance.png)

### 6.2 DynamoDB (Console → DynamoDB → Create table)

- Table `habitloop-analytics`, partition/sort keys per [04-database-design.md](04-database-design.md), a GSI
  `GSI1`, **on-demand** capacity, encryption at rest, **PITR** enabled.

📸 **`09-dynamodb.png`** — the `habitloop-analytics` table with `GSI1`, on-demand, PITR on.

![DynamoDB analytics table](screenshots/09-dynamodb.png)

---

## 7. Container images (Console → ECR, then push)

Create one ECR repository per service (`habitloop/user-service`, `habitloop/activity-service`,
`habitloop/challenge-service`, `habitloop/integration-service`, `habitloop/analytics-service`,
`habitloop/recommendation-service`), then push the images built in step 3.2:

```powershell
aws ecr get-login-password --region ap-south-1 | docker login --username AWS --password-stdin <acct>.dkr.ecr.ap-south-1.amazonaws.com
# per service:
docker build -t <acct>.dkr.ecr.ap-south-1.amazonaws.com/habitloop/<service>:latest backend/<service>
docker push  <acct>.dkr.ecr.ap-south-1.amazonaws.com/habitloop/<service>:latest
```

📸 **`10-ecr-repos.png`** — ECR → Repositories: one per service.
📸 **`11-ecr-images.png`** — open one repo showing the pushed image tag.

![ECR repositories](screenshots/10-ecr-repos.png)
![Pushed image in a repo](screenshots/11-ecr-images.png)

---

## 8. Secrets (Console → Secrets Manager)

Create the application secrets (the RDS master was created with the instance in step 6.1):

- `habitloop-dev/jwt-secret` — the JWT signing key.
- If Google Health is used: `habitloop-dev/google/client-id`, `.../client-secret`, `.../webhook-secret`.

📸 **`12-secrets.png`** — the secrets list (names/ARNs only — **do not** reveal any value).

![Secrets Manager entries](screenshots/12-secrets.png)

---

## 9. Compute (Console → ECS)

- **Cluster:** `habitloop-dev` on **Fargate**.
- **Task definitions:** one per service, referencing its ECR image, CPU/memory sized per profile
  (integration/analytics a little larger), with environment and **Secrets Manager** references for DB creds, the
  JWT key, and (if used) the Google secrets. Set `EVENTS_TRANSPORT=eventbridge` and `SECRET_STORE_BACKEND=aws`.
- **Services:** one per task def, placed in the **private app subnets**, attached to **ecs-sg**, min 2 tasks,
  target-tracking auto scaling on CPU (~60%), registered to the matching ALB target group.
- **Health check:** `/actuator/health`.
- **IAM — one task role per service (least privilege):** create `habitloop-<service>-task` for each service and
  attach only what it needs — DynamoDB (analytics only), Secrets Manager create/read (integration only),
  `events:PutEvents` (activity, integration, analytics) and `sqs:Receive/Delete/ChangeVisibility/GetQueueAttributes`
  on **its own** queue (activity, challenge, analytics, recommendation). The matrix is in
  [06-aws-infrastructure.md §4](06-aws-infrastructure.md). The shared *execution* role only pulls images, writes logs and reads the injected secrets.
- **CORS:** set `HABITLOOP_CORS_ALLOWED_ORIGINS` on every service to the frontend origin (the S3 website URL, or the
  CloudFront URL) instead of the local-dev default `*`.

📸 **`13-ecs-cluster.png`** — the cluster with all six services.
📸 **`14-ecs-services-running.png`** — services list, each `Running N/N`.
📸 **`15-ecs-task-health.png`** — one service's task `HEALTHY`.

![ECS cluster](screenshots/13-ecs-cluster.png)
![ECS services running](screenshots/14-ecs-services-running.png)
![ECS task healthy](screenshots/15-ecs-task-health.png)

---

## 10. Load balancing (Console → EC2 → Load Balancers)

- **ALB** in the public subnets, attached to **alb-sg**, HTTPS listener (ACM cert) with an HTTP→HTTPS redirect.
- **Target groups** per service, health check `/actuator/health`, with path rules:
  - `/api/auth/*`, `/api/users/*` → user-service
  - `/api/habits/*`, `/api/activity/*` → activity-service
  - `/api/challenges/*`, `/api/invitations/*`, `/api/achievements/*` → challenge-service
  - `/api/integrations/*`, `/api/webhooks/*` → integration-service
  - `/api/analytics/*` → analytics-service
  - `/api/recommendations/*` → recommendation-service

📸 **`16-alb.png`** — the ALB, state *active*, its DNS name.
📸 **`17-target-groups.png`** — per-service target groups with **healthy** targets.

![ALB](screenshots/16-alb.png)
![Target groups healthy](screenshots/17-target-groups.png)

---

## 11. Event pipeline (Console → EventBridge, Lambda, SQS)

- **EventBridge → Buses:** custom bus `habitloop-bus`.
- **SQS:** one queue per consumer (analytics, challenge, activity, recommendation) + a shared internal **DLQ**.
- **Lambda:** `partner-event-normalizer` (Java 17, 512 MB, 30 s), upload the **`-lambda.jar`** from step 3,
  handler `com.habitloop.normalizer.PartnerEventLambdaHandler::handleRequest`, env `EVENT_BUS_NAME=habitloop-bus`.
  Asynchronous invocation: 2 retries, **on failure → the partner-events DLQ** (the role needs `sqs:SendMessage` on it).
- **DLQ access policy:** the rule target's dead-letter queue must allow `sqs:SendMessage` from `events.amazonaws.com`
  (condition `aws:SourceArn` = the `partner.event.received` rule), otherwise undeliverable events are dropped silently.
- **EventBridge → Rules** on the bus, each with its target:
  - `activity.logged` → analytics + challenge queues
  - `partner.event.received` (source `habitloop.integration`) → the **normalizer Lambda**
  - `partner.activity.normalized` (source `habitloop.normalizer`) → activity queue
  - `analytics.updated` → recommendation queue

📸 **`18-eventbridge-bus.png`** — `habitloop-bus`.
📸 **`19-eventbridge-rules.png`** — the rules with their targets.
📸 **`20-lambda.png`** — the `partner-event-normalizer` function + its DLQ.
📸 **`21-sqs-queues.png`** — the per-consumer queues + internal DLQ.

![EventBridge bus](screenshots/18-eventbridge-bus.png)
![EventBridge rules](screenshots/19-eventbridge-rules.png)
![Normalizer Lambda](screenshots/20-lambda.png)
![SQS queues](screenshots/21-sqs-queues.png)
![SQS queues + DLQ](screenshots/21-sqs-queues-dlq.png)

---

## 12. Frontend (Console → S3)

- **S3 bucket** for the static build: **Static website hosting = On**, with a bucket policy allowing public read
  of objects (`s3:GetObject` only) and the **error document** set to `index.html` (SPA fallback).
- Build and upload the frontend (point every `VITE_*_SERVICE_URL` at the **ALB** DNS name, so the browser calls
  `/api/*` on the ALB — cross-origin, allowed by the backend's CORS config):

```powershell
cd frontend
npm install; npm run build
aws s3 sync build/ s3://<frontend-bucket>/ --delete
```

📸 **`22-s3-bucket.png`** — the bucket with static website hosting enabled.

![S3 static website bucket](screenshots/22-s3-bucket.png)


**Note:-** CloudFront is intentionally excluded from this deployment. During creation, the AWS console displayed: “Your
account must be verified before you can add new CloudFront resources.” The CloudShell panel also reported that
account verification is in progress and may take up to two days for new accounts. This is an AWS account-level
restriction, not a frontend configuration error. Do not retry CloudFront creation until AWS Support/account
verification clears the restriction. The frontend is served directly from the S3 website endpoint in the
meantime, and the browser calls the ALB directly for `/api/*` (cross-origin, CORS).

---

## 13. Monitoring (Console → CloudWatch)

- **Dashboard** "HabitLoop Ops": API latency/errors, ECS health, the event pipeline, DLQ depth.
- **Alarms** (→ an SNS topic): API p99 latency, ALB 5xx, auth-failure spike, ECS unhealthy/restart loop,
  normalizer-Lambda errors, DLQ depth > 0, outbox backlog, low RDS storage.
- **Logs:** each ECS service ships structured JSON logs to its own log group.
- **How the PDF's monitor list is covered:** latency → `alb-latency-p99`; API failures → `alb-5xx` + Lambda errors;
  authentication issues → a **log metric filter** on `UNAUTHORIZED` in the user-service group feeding `auth-failures-burst`;
  queue depth → `ApproximateNumberOfMessagesVisible` / age alarms per queue + DLQ alarms; service restarts →
  `RunningTaskCount < 1` per service (Container Insights) and an EventBridge rule that forwards crashed-task events to the SNS topic.

📸 **`24-cloudwatch-dashboard.png`** — the "HabitLoop Ops" dashboard.
📸 **`25-cloudwatch-alarms.png`** — the alarms list.
📸 **`26-cloudwatch-logs.png`** — one service's log group with structured JSON logs (`tenantId` / `traceId`).

![CloudWatch dashboard](screenshots/24-cloudwatch-dashboard.png)
![CloudWatch alarms](screenshots/25-cloudwatch-alarms.png)
![CloudWatch logs](screenshots/26-cloudwatch-logs.png)

---

## 14. The app working

Open the S3 domain in a browser.

📸 **`27-app-login.png`** — the login/register page over the S3 website URL (HTTP; the website URL visible).
📸 **`28-app-dashboard.png`** — logged in: the dashboard with habits / analytics loaded (the SPA calls the API on
the ALB — cross-origin, CORS).

![App login over HTTP](screenshots/27-app-login.png)
![App dashboard working](screenshots/28-app-dashboard.png)

---

## 15. Evidence checklist

| #  | File | Shows | Resource |
|----|------|-------|----------|
| 01 | `02-maven-build.png` | BUILD SUCCESS | build |
| 02 | `03-vpc.png` | VPC `10.0.0.0/16` | VPC |
| 03 | `04-subnets.png` | 6 subnets / 2 AZs | VPC |
| 04 | `05-route-tables.png` | public/app/data tables | VPC |
| 05 | `06-vpc-endpoints.png` | endpoints, no NAT GW | VPC |
| 06 | `07-security-groups.png` | ALB→ECS→RDS chain | EC2 |
| 07 | `08-rds-instance.png` | db.t3.micro, private | RDS |
| 08 | `09-dynamodb.png` | analytics table + GSI1 | DynamoDB |
| 09 | `10-ecr-repos.png` | one repo per service | ECR |
| 10 | `11-ecr-images.png` | pushed image tag | ECR |
| 11 | `12-secrets.png` | secret names/ARNs (no values) | Secrets Manager |
| 12 | `13-ecs-cluster.png` | cluster + 6 services | ECS |
| 13 | `14-ecs-services-running.png` | Running N/N | ECS |
| 14 | `15-ecs-task-health.png` | task HEALTHY | ECS |
| 15 | `16-alb.png` | ALB active + DNS | ALB |
| 16 | `17-target-groups.png` | healthy targets | ALB |
| 17 | `18-eventbridge-bus.png` | habitloop-bus | EventBridge |
| 18 | `19-eventbridge-rules.png` | rules + targets | EventBridge |
| 19 | `20-lambda.png` | normalizer Lambda + DLQ | Lambda |
| 20 | `21-sqs-queues.png` | queues + internal DLQ | SQS |
| 21 | `22-s3-bucket.png` | static website bucket | S3 |
| 22 | `24-cloudwatch-dashboard.png` | ops dashboard | CloudWatch |
| 23 | `25-cloudwatch-alarms.png` | alarms | CloudWatch |
| 24 | `26-cloudwatch-logs.png` | structured logs | CloudWatch |
| 25 | `27-app-login.png` | login page (HTTP) | app |
| 27 | `28-app-dashboard.png` | working dashboard | app |

Items 30–31 apply only when Google Health is deployed; the core deliverable is 01–29.
