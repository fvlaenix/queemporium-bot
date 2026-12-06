# Integration tests: configure with commands, verify with connectors

QUEEMPORIUM-2. The testing DSL (`src/test/kotlin/com/fvlaenix/queemporium/testing/dsl/`) sets features up by
sending the **real bot commands** as an admin, the way a user does. Connectors are kept for seeding data
(messages, reactions) and for reading the state back.

| Feature | Configure with | Verify with |
|---|---|---|
| Advent | `advent.configureViaCommand(...)` → `/shogun-sama start-advent` | `advent.expectQueue { }`, `advent.expectEntryPosted(...)` (read `AdventDataConnector`) |
| Hall of Fame | `hallOfFame.configureViaCommand(...)` → `/shogun-sama set-hall-of-fame`; `hallOfFame.approveBacklogViaCommand(...)` → `/shogun-sama hall-of-fame oldest` | `hallOfFame.expectQueued(...)`, `expectNotQueued(...)` (read `HallOfFameConnector`) |

The commands run for real: argument parsing, the admin check, validation and the reply are all exercised.
Every call checks its outcome: success must change the state (Advent: entries scheduled; Hall of Fame: the success
reply and the stored configuration), and `expectError = "..."` asserts a rejection (state untouched, reply
contains the text). The returned `AdventCommandResult` / `HallOfFameCommandResult` holds the bot's replies.

## Advent

`start-advent` does **not** take message ids: it ranks the messages of the year (window
`01-12-(year-1)` exclusive … `01-12-year` inclusive; `year` defaults to the clock's year) by their number of reactions
and spreads the top `count` between `start` and `finish`; the lowest ranked is revealed first. So a test seeds
messages with *distinct* reaction counts and then configures:

```kotlin
before {
  enableFeature(FeatureKeys.ADVENT)
  user("admin"); user("alice")
  adventVoters(3)                                  // users voter-1..voter-3
  guild("test-guild") {
    member("admin", isAdmin = true)
    channel("general") {
      adventMessage(author = "alice", text = "Day 1", reactions = 1)   // revealed first
      adventMessage(author = "alice", text = "Day 2", reactions = 2)
      adventMessage(author = "alice", text = "Day 3", reactions = 3)
    }
    channel("advent-reveals")
  }
}
setup {
  advent.configureViaCommand("test-guild", "advent-reveals", start = startTime.plus(1.days), interval = 1.days, count = 3)
}
scenario {
  advent.advanceToNextReveal()
  advent.expectEntryPosted(channel("test-guild", "advent-reveals").id, message("test-guild", "general", 0).id)
}
```

Forms of `configureViaCommand`: `(start: Instant, interval: Duration, count)` (whole minutes, the command's precision),
`(start: String?, finish: String?, count: Int?, year: Int?, sourceChannelId)` (`dd-MM-yyyy-HH:mm`, anything left out gets
the command's default) and `(command = "<one parameter line per batch>")`.

Announcement texts come from the command (`Message number N from <author> with R reactions: <url>!`); to check *which*
message was revealed use `expectEntryPosted` (the forwarded original) rather than custom descriptions.

### Migrating `scheduleEntries` / `scheduleMultipleEntries` (deprecated)

1. Replace the fixture messages by `adventMessage(..., reactions = n)` with distinct `n` (and add `adventVoters(max n)`,
   `member("admin", isAdmin = true)`).
2. Replace the call by `advent.configureViaCommand(guildId, postChannelId, start = startTime, interval = interval, count = n)`.
3. Replace assertions on the custom descriptions by `expectEntryPosted(channelId, messageId)`.
4. `restartLoop` is gone: the command starts the reveal loop itself; `advent.restartAdventLoop()` remains for simulating a restart.

## Hall of Fame

```kotlin
setup {
  hallOfFame.seedMessageToCount("test-guild", "general", messageIndex = 0, count = 3)   // seeding stays on connectors
  hallOfFame.configureViaCommand("test-guild", "hof", threshold = 3)                    // the real command
}
scenario {
  hallOfFame.approveBacklogViaCommand("test-guild", "hof", maxAge = "7d")
  hallOfFame.expectQueued(message, isSent = false)
}
```

* Validation tests: `hallOfFame.configureViaCommand("test-guild", "hof", arguments = "0 this-channel", expectError = "Threshold must be a positive number!")`.
* `commandChannelId = ...` types the command in another channel (the Hall of Fame channel is then sent as an id).
* The `Hall of Fame` features used by the tests: `HALL_OF_FAME`, `SET_HALL_OF_FAME` and, for `approveBacklogViaCommand`, `HALL_OF_FAME_OLDEST`.

### Migrating deprecated helpers

| Old | New |
|---|---|
| `configure`, `configureBlocking`, `configureHallOfFame`, `configureHallOfFameBlocking` | `configureViaCommand` (same arguments) |
| `approveBacklog(guildId, maxAgeDays)` | `approveBacklogViaCommand(guildId, channelId, "<n>d")` |

## Scenario ordering

Inside `scenario { }` the DSL calls that only *queue* steps (`sendMessage`, `expect`, `expectQueue`,
`configureViaCommand`, …) run in order after the block has been built, while direct `suspend` calls
(`advent.advanceToNextReveal()`, `hallOfFame.recheckGuild(...)`, `approveBacklogViaCommand(...)`) run immediately while
it is being built. Check intermediate state directly (e.g. through the connector from `koin`), not with a queued `expect`.
Failures logged as WARN/ERROR fail the test unless declared with `expectLogs { }`.
