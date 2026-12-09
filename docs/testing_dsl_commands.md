# Integration tests: configure with commands, verify with connectors

QUEEMPORIUM-2. The testing DSL (`src/test/kotlin/com/fvlaenix/queemporium/testing/dsl/`) sets features up by
sending the **real bot commands** as an admin, the way a user does. Connectors are kept for seeding data
(messages, reactions) and for reading the state back.

> **The rule: a command for configuration, a connector for seeding and verifying.**
> If the bot has an admin command that configures a feature, a test configures it with that command (through the DSL
> helper) and reads the result back through the connector. Connectors write only what no command can: messages,
> reactions and other history the feature works on, and state that has to exist before the bot starts.

| Feature | Configure with | Verify with |
|---|---|---|
| Advent | `advent.configureViaCommand(...)` → `/shogun-sama start-advent` | `advent.expectQueue { }`, `advent.expectEntryPosted(...)` (read `AdventDataConnector`) |
| Hall of Fame | `hallOfFame.configureViaCommand(...)` → `/shogun-sama set-hall-of-fame`; `hallOfFame.approveBacklogViaCommand(...)` → `/shogun-sama hall-of-fame oldest` | `hallOfFame.expectQueued(...)`, `expectNotQueued(...)` (read `HallOfFameConnector`) |
| Exclude Channel | `excludeChannel.addViaCommand(...)` / `removeViaCommand(...)` → `/shogun-sama beg-remove-decree` / `beg-add-decree` | `excludeChannel.expectExcluded(...)`, `expectNotExcluded(...)` (read `GuildInfoConnector.isChannelExcluded`) |
| Emoji Store | no command exists, see below | `reactions.expectCount(...)`, `reactions.expectPersisted(...)` |

The commands run for real: argument parsing, the admin check, validation and the reply are all exercised.
Every call checks its outcome: success must change the state (Advent: entries scheduled; Hall of Fame: the success
reply and the stored configuration; Exclude Channel: the success reply and the channel's state), and
`expectError = "..."` (Exclude Channel: `expectReply = "..."`) asserts a rejection (state untouched, reply
contains the text). The returned `AdventCommandResult` / `HallOfFameCommandResult` / `ExcludeChannelCommandResult`
holds the bot's replies. The admin is the user `admin` by default: declare it in the fixture with
`user("admin")` and `member("admin", isAdmin = true)`; to test the permission check, pass a regular user.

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
`(start: String?, finish: String?, count: Int?, year: Int?, sourceChannelId, topFrom: String?, topTo: String?)`
(`dd-MM-yyyy-HH:mm`, anything left out gets the command's default) and `(command = "<one parameter line per batch>")`.

The selection window can be set explicitly instead of `year`: `topFrom` / `topTo` (`dd-MM-yyyy-HH:mm`, UTC, window
`(topFrom, topTo]`, only together, `topFrom` strictly before `topTo`, not with `year`). It is independent of the
publication schedule (`start` / `finish`): `topFrom = "01-06-2024-00:00", topTo = "30-06-2024-00:00"` with
`start = "05-12-2024-00:00"` publishes the top of June in December. Any token of a parameter line that is not one of
`start/finish/guildId/count/channelId/channelName/year/topFrom/topTo` is rejected (`Unknown parameter '...'`), so
a mistyped key in the `command = ...` form fails the command instead of being ignored. Rejections log WARNs: declare
them with `expectLogs { warn("com.fvlaenix.queemporium.commands.advent.AdventCommand", count = N) }`
(1 for errors found while building the queue, 2 for errors found while parsing a parameter line); the sample tests are in
`commands/advent/AdventTopWindowTest`.

Announcement texts come from the command (`Message number N from <author> with R reactions: <url>!`); to check *which*
message was revealed use `expectEntryPosted` (the forwarded original).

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
* The features used by the tests: `HALL_OF_FAME`, `SET_HALL_OF_FAME` and, for `approveBacklogViaCommand`, `HALL_OF_FAME_OLDEST`.

## Exclude Channel

The command works on the channel it is typed in and needs the `EXCLUDE_CHANNEL` feature. Mind the names: the text
`/shogun-sama beg-remove-decree` (`ExcludeChannelCommand.COMMAND_ADD_TO_EXCLUDE`) **excludes** the channel and
`/shogun-sama beg-add-decree` (`COMMAND_REMOVE_FROM_EXCLUDE`) makes it watched again. The DSL is named after what
the command does:

```kotlin
setup {
  excludeChannel.addViaCommand("test-guild", "general")                                    // /shogun-sama beg-remove-decree
  excludeChannel.addViaCommand("test-guild", "general", expectReply = ExcludeChannelDsl.ALREADY_EXCLUDED_REPLY)
  excludeChannel.removeViaCommand("test-guild", "general", userId = "alice", expectReply = ExcludeChannelDsl.ADMINS_ONLY_REPLY)
}
scenario {
  excludeChannel.expectExcluded("test-guild", "general")
}
```

The bot reacts to commands only once it has started. The scanners that read the exclusion while starting
(`UploadPicturesCommand`, `RevengePicturesCommand`) therefore get it from `duplicates.excludeChannel(...)`, which
writes `GuildInfoConnector` directly: this is seeding of state that has to exist before the bot starts, not
configuration. Features that read the exclusion on every message (`OnlinePictureCompare`) are tested with the
real commands.

## Emoji Store

`OnlineEmojiesStoreCommand` and `LongTermEmojiesStoreCommand` have no admin command: they are switched on by the
feature configuration (`enableFeature(key, params)` / `featureParams()`) and tuned by `OnlineEmojiesStoreCommandConfig`
/ `LongTermEmojiesStoreCommandConfig`, so there is nothing to send a command for. A test seeds messages and reactions
through the fixture or the environment (`createMessageWithReactions`, `reactions.add`), lets the bot collect them
and verifies with `reactions.expectCount` / `expectPersisted`. Writing the collected emojis into
`EmojiDataConnector` / `MessageEmojiDataConnector` by hand is seeding of the history another feature works on
(Hall of Fame, Advent); `hallOfFame.seedMessageToCount(...)` does exactly that.

## Scenario ordering

Inside `scenario { }` the DSL calls that only *queue* steps (`sendMessage`, `expect`, `expectQueue`,
`configureViaCommand`, `addViaCommand`, …) run in order after the block has been built, while direct `suspend` calls
(`advent.advanceToNextReveal()`, `hallOfFame.recheckGuild(...)`, `approveBacklogViaCommand(...)`) run immediately while
it is being built. Check intermediate state directly (e.g. through the connector from `koin`), not with a queued `expect`.
Failures logged as WARN/ERROR fail the test unless declared with `expectLogs { }`.
