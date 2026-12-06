package com.fvlaenix.queemporium.testing.dsl

import com.fvlaenix.queemporium.testing.fixture.ChannelFixtureBuilder
import com.fvlaenix.queemporium.testing.fixture.FixtureBuilder
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Fixture helpers for tests that drive `/shogun-sama start-advent` (see [AdventDsl.configureViaCommand]).
 *
 * The command does not take message ids: it ranks the messages of a year by reactions. A test therefore seeds
 * messages with *distinct* numbers of reactions: the message with the fewest reactions is revealed first.
 */

/**
 * A moment inside the 01-12-2023 .. 01-12-2024 window, which is the default `year` window while the virtual
 * clock is somewhere in December 2024. (Without an explicit creation time fixture messages get the real "now".)
 */
val ADVENT_FIXTURE_MESSAGE_TIME: OffsetDateTime = OffsetDateTime.of(2024, 6, 15, 12, 0, 0, 0, ZoneOffset.UTC)

/** Creates [count] users `voter-1`..`voter-N` that can put reactions on [adventMessage]s. */
fun FixtureBuilder.adventVoters(count: Int) {
  repeat(count) { user("voter-${it + 1}") }
}

/**
 * A message with exactly [reactions] reactions from `voter-1..voter-reactions` (declare them with [adventVoters]).
 * Messages of one channel must have distinct counts, otherwise their order in the top is undefined.
 */
fun ChannelFixtureBuilder.adventMessage(
  author: String,
  text: String,
  reactions: Int,
  createdAt: OffsetDateTime = ADVENT_FIXTURE_MESSAGE_TIME
) {
  message(author = author, text = text) {
    timeCreated(createdAt)
    reaction("👍") { repeat(reactions) { user("voter-${it + 1}") } }
  }
}
