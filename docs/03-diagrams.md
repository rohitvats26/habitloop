# 03 — Diagrams

## 1. System architecture
```mermaid
flowchart LR
  B[Browser SPA] -->|HTTPS/HTTP| S3[(S3 site)]
  B -->|REST + JWT| ALB[ALB public subnets]
  ALB --> U[user] & A[activity] & C[challenge] & I[integration] & AN[analytics] & R[recommendation]
  U & A & C & I --> RDS[(RDS)]
  AN --> DDB[(DynamoDB)]
  I -->|partner.event.received| EB{{EventBridge}}
  EB --> L[normalizer Lambda]
  L -->|partner.activity.normalized| EB
  A -->|activity.logged| EB
  AN -->|analytics.updated| EB
  EB --> Q[(SQS per consumer + DLQ)]
  Q --> A & C & AN & R
  U & A & C & I & AN & R --> CW[CloudWatch]
```

## 2. End-to-end wearable flow
```mermaid
sequenceDiagram
  participant W as Wearable/Google Health
  participant I as Integration Svc
  participant DB as RDS
  participant EB as EventBridge
  participant L as Lambda
  participant A as Activity Svc
  participant AN as Analytics Svc
  participant R as Recommendation Svc
  W->>I: sync / webhook
  I->>DB: store event + outbox (1 tx)
  I->>EB: partner.event.received
  EB->>L: invoke (retry 2, DLQ)
  L->>L: validate, enrich, normalize
  L->>EB: partner.activity.normalized
  EB->>A: via SQS
  A->>DB: activity log (idempotent)
  A->>EB: activity.logged
  EB->>AN: via SQS
  AN->>AN: update DynamoDB aggregates
  AN->>EB: analytics.updated
  EB->>R: via SQS
  R->>R: new timing suggestions
```

## 3. Network tiers
```mermaid
flowchart TB
  Internet --> ALB
  subgraph Public subnets
    ALB
  end
  subgraph Private app subnets
    ECS[ECS Fargate services]
  end
  subgraph Private data subnets
    RDS[(RDS)]
  end
  ALB --> ECS --> RDS
  ECS -.VPC endpoints.-> AWS[ECR, Logs, Secrets, SQS, Events, S3, DynamoDB]
```
The editable draw.io version is `docs/diagrams/network-architecture.drawio`.
