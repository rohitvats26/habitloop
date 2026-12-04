# 06 — AWS Infrastructure (Session 3)

Region `ap-south-1`. The Terraform in [`infra/`](../infra/) is the reference; [11-cloud-deployment.md](11-cloud-deployment.md)
is the console runbook that produces the same resources.

## 1. Requirement → resource map

| PDF requirement | Resource(s) | Where |
|---|---|---|
| S3 hosts + globally distributes the frontend | S3 static-website bucket; **optional CloudFront** (`enable_cloudfront`) in front of it | `modules/s3`, `modules/cloudfront` |
| Separate VPC segments: public / app / data | 3 subnet tiers × 2 AZs, separate route tables | `modules/network` |
| ALB in public subnets → backend in private subnets | ALB + path-based rules → 6 target groups; ECS tasks have no public IP | `modules/alb`, `modules/ecs` |
| ECS + Auto Scaling | Fargate cluster, 6 services, target-tracking on CPU (60 %), min = desired, max = 4 | `modules/ecs` |
| ECR private registry | one repository per service | `modules/ecr` |
| RDS (transactional) + DynamoDB (events/analytics) | RDS PostgreSQL (private data subnets, encrypted); DynamoDB single table, PITR + SSE | `modules/rds`, `modules/dynamodb` |
| EventBridge + Lambda | custom bus, 4 rules, normalizer Lambda (java17), SQS consumer queues + DLQs | `modules/eventbridge` |
| Secrets Manager + config separate from code | JWT / RDS / Google secrets injected by ECS `secrets`; URLs & names via task `environment` | `modules/secrets`, `modules/ecs` |
| IAM least privilege per service | one task role per service (see §4) | `modules/ecs` |
| SGs, NACLs, private subnets, HTTPS/TLS | 6 security groups, 3 NACLs, VPC endpoints, HTTPS listener when a certificate is supplied | `modules/network`, `modules/alb` |
| CloudWatch logs, metrics, dashboards, alarms | log group per service, Container Insights, dashboard, 20+ alarms (see §6) | `modules/observability` |

## 2. Network

```
Internet ─▶ ALB (public subnets, SG: 80/443 from anywhere)
              └─▶ ECS Fargate tasks (private app subnets, SG: app ports from ALB SG only)
                       └─▶ RDS (private data subnets, SG: 5432 from ECS SG only)
Tasks ─▶ AWS APIs through VPC endpoints (S3, DynamoDB gateway; ECR, Logs, Secrets Manager, SQS, Events interface)
```
NACLs: public tier allows web + ephemeral; app tier allows VPC-internal + return traffic; data tier allows **only** VPC CIDR.
The NAT instance exists only when Google Health sync is enabled (outbound to Google).

## 3. Compute and images

Services run on Fargate (256 CPU / 512 MB). Images are built from each service `Dockerfile`, pushed to ECR, and
referenced by tag in the task definition. Health checks use `/actuator/health`.

## 4. IAM — one task role per service

| Service | DynamoDB | Secrets Manager (create/read) | `events:PutEvents` | SQS receive |
|---|:--:|:--:|:--:|---|
| user-service | – | – | – | – |
| activity-service | – | – | ✔ (`activity.logged`) | `activity` queue |
| challenge-service | – | – | – | `challenge` queue |
| integration-service | – | ✔ (per-connection tokens) | ✔ (`partner.event.received`) | – |
| analytics-service | ✔ (table + indexes only) | – | ✔ (`analytics.updated`) | `analytics` queue |
| recommendation-service | – | – | – | `recommendation` queue |

The **execution role** (shared) can only pull images, write logs and read the specific secrets injected at start-up.
The **Lambda role** can write logs, `PutEvents` on the bus, and send to its own DLQ.

## 5. Frontend hosting

Default: static SPA in S3 website hosting (HTTP) calling the ALB cross-origin with CORS restricted to that origin.
Optional: `enable_cloudfront = true` adds a CloudFront distribution (HTTPS, edge caching) whose `/api/*` behavior
forwards to the ALB, so the SPA is same-origin. CloudFront is off by default because new AWS accounts can be
blocked from CloudFront until verification completes (doc 11 §12).

## 6. Monitoring (PDF: latency, API failures, authentication issues, queue depth, service restarts)

| PDF signal | Alarm(s) |
|---|---|
| Latency | `alb-latency-p99` |
| API failures | `alb-5xx`, `lambda-errors` |
| Authentication issues | `auth-failures-burst` (log metric filter on `UNAUTHORIZED` in user-service logs) |
| Queue depth | `<queue>-events-depth` and `<queue>-events-oldest-message` for each consumer queue, `dlq-not-empty`, `internal-dlq-not-empty`, `activity/partner-outbox-backlog` |
| Service restarts | `<service>-no-running-tasks` (Container Insights `RunningTaskCount`) + an EventBridge rule that publishes every crashed ECS task to the alarms SNS topic |
| Data tier | `rds-cpu-high` |

The "Ops" dashboard charts ALB traffic/5xx, Lambda errors + DLQ depth, authentication failures and running tasks per service.
