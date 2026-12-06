# queemporium-bot

`queemporium-bot` is a modular Discord bot written in Kotlin. It uses feature toggles to load only the commands and
dependencies you enable.

## Stack

- Kotlin 2.0 (JVM toolchain 21)
- JDA 5
- Koin 4 for dependency injection
- gRPC/Protobuf for service integrations
- Exposed + MySQL for persistence
- JUnit 5 + MockK for tests

## How It Starts

1. `LaunchBotKt` starts Koin with base modules.
2. `BotConfiguration` is loaded from YAML.
3. `FeatureLoader` loads enabled feature modules from `FeatureRegistry`.
4. All enabled `ListenerAdapter`s are registered in JDA.

## Build And Run

- `./gradlew build` - compile, run tests, and build artifacts.
- `./gradlew test` - run the test suite.
- `./gradlew runServer` - run from source (`LaunchBotKt`).
- `./gradlew runServerJar` - build `build/libs/runServer.jar`.
- `./gradlew clean` - remove build outputs.

### Lint (ktlint)

[ktlint](https://pinterest.github.io/ktlint/) runs as part of `./gradlew check` (and therefore `build`) and in CI on every
pull request. It is configured in soft mode: violations that already existed when the linter was introduced are recorded
in `config/ktlint/baseline.xml` and are not reported; new violations are printed and written to `build/reports/ktlint/`,
but do not fail the build. Style settings (2-space indent, 120 columns) live in `.editorconfig`.

- `./gradlew ktlintCheck` - run the linter only.
- `./gradlew ktlintCheck -PktlintStrict` - run the linter and fail on any new violation.
- `./gradlew ktlintFormat` - auto-fix violations in files you touched (review the diff; it also rewrites baseline-covered
  code in those files, so avoid running it on unrelated files).
- `./gradlew ktlintGenerateBaseline` - regenerate the baseline after fixing old violations or when intentionally accepting
  the current state. Commit the updated `config/ktlint/baseline.xml`.

## Configuration

### 1) Master config location

- `APP_CONFIG_PATH` (optional): path to `application.properties`.
- If `APP_CONFIG_PATH` is not set, the app loads `/application.properties` from resources.

### 2) `application.properties`

This file points to feature-specific configs:

```properties
bot.properties.path=/path/to/bot-properties.yaml
database.properties.path=/path/to/database.properties
search.properties.path=/path/to/search.properties
duplicate.image.properties.path=/path/to/duplicate-image.properties
s3.properties.path=/path/to/s3.properties
```

Only `bot.properties.path` is strictly required at startup. Others are required only when their feature modules are
enabled.

### 3) Bot feature YAML

Minimal example:

```yaml
token: "YOUR_DISCORD_BOT_TOKEN"
features:
  ping:
    enabled: true
  search:
    enabled: false
  hall-of-fame:
    enabled: true
    params:
      debug: false
```

Unknown feature keys are ignored with a warning. `token` may be omitted when `QUEEMPORIUM_BOT_TOKEN` is set.

### 4) Environment variable overrides (optional)

Every variable below is optional. If it is not set (or is blank), the value from the config file is used exactly as
before, so existing files and Kubernetes Secrets keep working unchanged. **When a variable is set, it wins over the
file value.** Setting variables also lets a file omit those values (or the whole file, except the bot YAML, which is
still needed for `features`).

| Variable | Overrides |
| --- | --- |
| `APP_CONFIG_PATH` | location of `application.properties` (read as before) |
| `QUEEMPORIUM_BOT_PROPERTIES_PATH`, `QUEEMPORIUM_DATABASE_PROPERTIES_PATH`, `QUEEMPORIUM_SEARCH_PROPERTIES_PATH`, `QUEEMPORIUM_DUPLICATE_IMAGE_PROPERTIES_PATH`, `QUEEMPORIUM_S3_PROPERTIES_PATH` | `*.properties.path` keys of `application.properties` |
| `QUEEMPORIUM_BOT_TOKEN` | `token` in the bot YAML (the key may then be omitted) |
| `QUEEMPORIUM_DB_URL`, `QUEEMPORIUM_DB_DRIVER`, `QUEEMPORIUM_DB_USER`, `QUEEMPORIUM_DB_PASSWORD`, `QUEEMPORIUM_DB_MAX_POOL_SIZE` | `url`, `driver`, `user`, `password`, `maximumPoolSize` in `database.properties` |
| `QUEEMPORIUM_SEARCH_API_KEY` | `API_KEY` in `search.properties` |
| `QUEEMPORIUM_DUPLICATE_IMAGE_HOSTNAME`, `QUEEMPORIUM_DUPLICATE_IMAGE_PORT` | `hostname`, `port` in `duplicate-image.properties` |
| `QUEEMPORIUM_S3_ACCESS_KEY`, `QUEEMPORIUM_S3_SECRET_KEY`, `QUEEMPORIUM_S3_REGION`, `QUEEMPORIUM_S3_BUCKET_NAME` | `accessKey`, `secretKey`, `region`, `bucketName` in `s3.properties` |
| `QUEEMPORIUM_METRICS_ENABLED`, `QUEEMPORIUM_METRICS_PORT`, `QUEEMPORIUM_METRICS_BIND_ADDRESS` | `metrics.enabled`, `metrics.port`, `metrics.bind` in `application.properties` (default: on, port 9090); see [docs/metrics.md](docs/metrics.md) |

Secret values are never logged; the log only says which variable overrode which property.

## Feature Keys

Current keys from `FeatureRegistry`:

- `debug`
- `ping`
- `permissions-info`
- `logger-message`
- `search`
- `pixiv-compressed-detector`
- `author-collect`
- `author-mapping`
- `exclude-channel`
- `messages-store`
- `dependent-deleter`
- `set-duplicate-channel`
- `upload-pictures`
- `revenge-pictures`
- `online-picture-compare`
- `hall-of-fame`
- `set-hall-of-fame`
- `hall-of-fame-oldest`
- `advent`
- `online-emoji-store`
- `long-term-emoji-store`
- `send-image`

### Feature dependencies

Some features use services provided by other features, so they must be enabled together. If a required feature is
missing or has `enabled: false`, the bot does not start and logs which feature needs which, for example:
`feature 'online-picture-compare' requires feature 'messages-store', which is not enabled`.

| Feature | Requires |
|---------|----------|
| `dependent-deleter`, `upload-pictures`, `revenge-pictures`, `online-picture-compare`, `online-emoji-store`, `long-term-emoji-store` | `messages-store` |

Optional: `online-emoji-store` also triggers Hall of Fame posting when `hall-of-fame` is enabled; without it reactions are
stored but nothing is posted (the log says so at start).

Params of `online-emoji-store`: `distanceInDays` (default 7), `emojisThreshold` (16). Params of `long-term-emoji-store`:
`distanceInDays` (7), `emojisThreshold` (16), `isShuffle` (true), `retryDelaySeconds` (300).
The former `guildThreshold`, `channelThreshold` and `messageThreshold` params of both features no longer do anything.
A YAML that still has them keeps loading: they are ignored and a `WARN` is logged once at start; remove them when convenient.

Reference sample config in repository: `src/main/resources/bot-properties.yaml` (replace secrets with your own values).

## Project Layout

- `src/main/kotlin` - bot commands, DI, config, feature loading, services.
- `src/main/resources` - default config/resources and logging config.
- `src/test/kotlin` - tests, fixtures, scenario DSL, virtual-time utilities.
- `discord-bots-rpc` - protobuf contracts for generated gRPC stubs.
- `docs` and `doc` - testing/command guides and deployment notes.

## Testing Notes

- All logging goes through SLF4J (`Logging.getLogger(...)`, backed by logback); `java.util.logging` is not used in
  `src/main`. Libraries that log through JUL are bridged to SLF4J in `LaunchBot`.
- Test base (`BaseKoinTest`) auto-enforces no unexpected WARN/ERROR logs from project packages.
- For expected warnings/errors, tests should declare them with `expectLogs { ... }`.
- Use fixture DSL and virtual-time helpers for deterministic command tests (
  `src/test/kotlin/com/fvlaenix/queemporium/testing`).

## Documentation

- Install and deployment notes: [doc/install.md](doc/install.md)
- Complex command guide: [docs/complex_command_guide.md](docs/complex_command_guide.md)

## Security

- Do not commit live tokens, API keys, or credentials.
- Prefer external config files and secret management in CI/production; secrets can also be passed through the
  environment variables listed above.

## Credits

- `src/main/resources/images/what-a-pixel.jpg` - Senukin
