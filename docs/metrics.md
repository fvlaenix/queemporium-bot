# Metrics (Prometheus)

The bot serves Prometheus metrics itself: `GET /metrics` on its own HTTP port (default **9090**, the JDK `HttpServer`,
no framework). The existing Prometheus (kube-prometheus-stack, namespace `monitoring`) scrapes it through the
`ServiceMonitor` in [`deploy/k8s/queemporium-classic-metrics.yaml`](../deploy/k8s/queemporium-classic-metrics.yaml).
Code: `src/main/kotlin/com/fvlaenix/queemporium/metrics`.

## Configuration

Nothing is required: the endpoint is on, port 9090, all interfaces. Keys of the master `application.properties`, each
overridable by an environment variable (the variable wins):

| Key | Variable | Default |
| --- | --- | --- |
| `metrics.enabled` | `QUEEMPORIUM_METRICS_ENABLED` | `true` |
| `metrics.port` | `QUEEMPORIUM_METRICS_PORT` | `9090` (`0` picks a free port) |
| `metrics.bind` | `QUEEMPORIUM_METRICS_BIND_ADDRESS` | `0.0.0.0` |

If the port can't be bound, the bot logs an ERROR and keeps running without the endpoint. The server is started before
the features load (so the migrations and the connection pool are recorded) and is closed with Koin on shutdown.

Labels carry only values from small fixed sets (handler class names, event kinds, gRPC methods and status codes,
Hall of Fame states). Ids of messages, users, channels and guilds are never used as labels.

## Metrics

### Application

| Metric | Type | Labels | Meaning |
| --- | --- | --- | --- |
| `queemporium_events_processed_total` | counter | `handler`, `event` | Discord events processed by a feature handler (class name, one handler = one feature), successfully or not. Only events the handler actually overrides are counted; messages dropped by the handler's filter are not. `event`: `ready`, `message_received`, `message_update`, `message_delete`, `reaction_add`, `reaction_remove`. |
| `queemporium_event_duration_seconds` | summary (`_count`, `_sum`, `_max`) | `handler`, `event` | Time a handler spent on an event. |
| `queemporium_handler_errors_total` | counter | `handler`, `operation` | Errors a handler caught and logged (the `Failed to ...` / `Global Panic` log lines). `operation` is a short fixed name (`message_received`, `compare_picture`, `post`, ...). |
| `queemporium_duplicate_image_requests_total` | counter | `method`, `status` | gRPC calls to the duplicate images service, **per attempt** (a retry is another attempt). `method`: `add_image_with_check`, `aliveness_check`, `delete_image`. `status`: gRPC status code (`OK`, `UNAVAILABLE`, `DEADLINE_EXCEEDED`, ...), `NOT_GRPC` for a failure before gRPC. |
| `queemporium_duplicate_image_request_duration_seconds` | summary | `method` | Latency of those attempts. |
| `queemporium_images_not_read_total` | counter | `source`, `reason`, `format` | Images of messages the bot could not read, so they were not checked for duplicates (one per image, the same place writes the `Skipping image ...` / `Can't download image ...` log line). `source`: `attachment`, `embed`. `reason`: `download` (failed on every attempt), `unsupported_format` (no reader, e.g. AVIF), `corrupt` (truncated or broken data), `unexpected`. `format`: detected from the content, not the file name: `png`, `jpeg`, `gif`, `webp`, `avif`, `heic`, `bmp`, `tiff`, `unknown`. |
| `queemporium_hall_of_fame_posts_total` | counter | `result` | Hall of Fame announcements: `posted`, `failed` (error, claim rolled back), `skipped` (nothing sent, claim rolled back). |
| `queemporium_hall_of_fame_messages` | gauge | `state` | Hall of Fame records per state: `NOT_SELECTED`, `TO_SEND`, `POSTING`, `POSTED`. A snapshot refreshed at start, after each send/retrieve cycle, each post and each command that changes states, not on every scrape. |
| `queemporium_coroutines_active` | gauge | `scope` | Live child coroutines of the main scope (running handlers and background jobs). |
| `queemporium_flyway_schema_version` | gauge | | Numeric version of the latest applied migration (0 for a baseline only). |
| `queemporium_flyway_migrations_applied` | gauge | | Migrations in the Flyway history table. |
| `queemporium_flyway_migrations_pending` | gauge | | Migrations on the classpath not applied yet (0 after a successful start). |
| `queemporium_flyway_migrations_executed_total` | counter | | Migrations executed by this process since it started. |

### Infrastructure

- JVM and process (Micrometer binders): `jvm_memory_*`, `jvm_gc_*`, `jvm_threads_*`, `jvm_classes_*`, `jvm_info`,
  `process_cpu_usage`, `system_cpu_*`, `process_uptime_seconds`, `process_files_*`.
- HikariCP pool `queemporium-db`: `hikaricp_connections{,_active,_idle,_pending,_max,_min}`,
  `hikaricp_connections_acquire_seconds`, `hikaricp_connections_usage_seconds`, `hikaricp_connections_timeout_total`, ...
- Thread pool of the bot handlers (`name="MainBotPool"`): `executor_active_threads`, `executor_queued_tasks`,
  `executor_pool_size_threads`, `executor_completed_tasks_total`.

## PromQL examples

```promql
# processed events per second by feature
sum by (handler) (rate(queemporium_events_processed_total[5m]))

# handler errors in the last hour, by handler and operation
sum by (handler, operation) (increase(queemporium_handler_errors_total[1h])) > 0

# average handler latency of message processing
sum by (handler) (rate(queemporium_event_duration_seconds_sum{event="message_received"}[5m]))
  / sum by (handler) (rate(queemporium_event_duration_seconds_count{event="message_received"}[5m]))

# share of failed gRPC attempts to the duplicate images service
sum(rate(queemporium_duplicate_image_requests_total{status!="OK"}[5m]))
  / sum(rate(queemporium_duplicate_image_requests_total[5m]))

# Hall of Fame records waiting to be sent, and failed posts
queemporium_hall_of_fame_messages{state="TO_SEND"}
increase(queemporium_hall_of_fame_posts_total{result="failed"}[1d])

# connection pool saturation
hikaricp_connections_active{pool="queemporium-db"} / hikaricp_connections_max{pool="queemporium-db"}
```

## Kubernetes

[`deploy/k8s/queemporium-classic-metrics.yaml`](../deploy/k8s/queemporium-classic-metrics.yaml) holds a headless
`Service` (port `metrics` -> 9090, selector `app: queemporium-classic`, the label of the Deployment in namespace
`discord`) and the `ServiceMonitor` (label `release: prometheus`, endpoint port `metrics`, `/metrics`, every 30 s).
The manifests are only stored in the repository: they are applied to the cluster by the owner through the infra hub
procedure, never by CI. Check after applying: target `queemporium-classic` is `UP` on the Prometheus *Targets* page and
`queemporium_flyway_migrations_applied` returns a value.

## Grafana dashboard

[`deploy/k8s/grafana-dashboard-queemporium.yaml`](../deploy/k8s/grafana-dashboard-queemporium.yaml) is the dashboard
"QueEmporium — бот и поиск дубликатов" (uid `queemporium-ops`) for the bot and the duplicate images service: health,
Discord events and handler errors, Hall of Fame, requests to the service, search latency, candidates, group sizes and
the ERROR/WARN lines from Loki. It is a ConfigMap in namespace `monitoring` with the label `ingress_dashboards=1`, which
the Grafana sidecar loads into the main organization. Like the other manifests it is applied by the owner through the
infra hub procedure, never by CI. To change it, edit the JSON and re-apply; edits made in the Grafana UI are lost on the
next sidecar reload.
