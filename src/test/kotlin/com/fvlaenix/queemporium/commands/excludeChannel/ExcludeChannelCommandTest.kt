package com.fvlaenix.queemporium.commands.excludeChannel

import com.fvlaenix.queemporium.commands.ExcludeChannelCommand
import com.fvlaenix.queemporium.database.GuildInfoConnector
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.testing.dsl.BotTestContext
import com.fvlaenix.queemporium.testing.dsl.ExcludeChannelDsl
import com.fvlaenix.queemporium.testing.dsl.testBot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `/shogun-sama beg-remove-decree` (excludes the channel) and `/shogun-sama beg-add-decree` (watches it again),
 * driven by [ExcludeChannelDsl]: the commands are sent for real, the state is read back from `GuildInfoConnector`.
 */
class ExcludeChannelCommandTest : BaseKoinTest() {

  private fun BotTestContext.fixture() {
    before {
      enableFeature(FeatureKeys.EXCLUDE_CHANNEL)

      user("admin")
      user("alice")
      guild("test-guild") {
        member("admin", isAdmin = true)
        member("alice")
        channel("general")
        channel("other")
      }
      guild("second-guild") {
        member("admin", isAdmin = true)
        channel("general")
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `admin excludes the channel the command is typed in`() = testBot {
    fixture()

    setup {
      val result = excludeChannel.addViaCommand("test-guild", "general")

      assertEquals(1, result.replies.size, "replies: ${result.replies}")
      assertTrue(result.replies.single().contains("All right, if you beg me"))
      assertTrue(result.excludedAfter)
      val connector = org.koin.core.context.GlobalContext.get().get<GuildInfoConnector>()
      assertTrue(runBlocking { connector.isChannelExcluded(guild("test-guild").id, channel("test-guild", "general").id) })
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `admin makes an excluded channel watched again`() = testBot {
    fixture()

    setup {
      excludeChannel.addViaCommand("test-guild", "general")
      val result = excludeChannel.removeViaCommand("test-guild", "general")

      assertEquals(1, result.replies.size, "replies: ${result.replies}")
      assertTrue(result.replies.single().contains("I'm eyeing this channel now"))
      assertFalse(result.excludedAfter)
      excludeChannel.expectNotExcluded("test-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `excluding twice is a no-op with a reply of its own`() = testBot {
    fixture()

    setup {
      excludeChannel.addViaCommand("test-guild", "general")
      val result = excludeChannel.addViaCommand("test-guild", "general", expectReply = ExcludeChannelDsl.ALREADY_EXCLUDED_REPLY)

      assertTrue(result.excludedAfter)
      excludeChannel.expectExcluded("test-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `watching a channel that is not excluded is a no-op with a reply of its own`() = testBot {
    fixture()

    setup {
      val result = excludeChannel.removeViaCommand("test-guild", "general", expectReply = ExcludeChannelDsl.NOT_EXCLUDED_REPLY)

      assertFalse(result.excludedAfter)
      excludeChannel.expectNotExcluded("test-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `only admins may exclude a channel`() = testBot {
    fixture()

    setup {
      val result = excludeChannel.addViaCommand("test-guild", "general", userId = "alice", expectReply = ExcludeChannelDsl.ADMINS_ONLY_REPLY)

      assertEquals(1, result.replies.size, "replies: ${result.replies}")
      assertFalse(result.excludedAfter, "a rejected command must not exclude the channel")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `only admins may make a channel watched again`() = testBot {
    fixture()

    setup {
      excludeChannel.addViaCommand("test-guild", "general")
      val result = excludeChannel.removeViaCommand("test-guild", "general", userId = "alice", expectReply = ExcludeChannelDsl.ADMINS_ONLY_REPLY)

      assertTrue(result.excludedAfter, "a rejected command must leave the channel excluded")
      excludeChannel.expectExcluded("test-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `exclusion is per channel and per guild`() = testBot {
    fixture()

    setup {
      excludeChannel.addViaCommand("test-guild", "general")
    }

    scenario {
      excludeChannel.expectExcluded("test-guild", "general")
      excludeChannel.expectNotExcluded("test-guild", "other")
      excludeChannel.expectNotExcluded("second-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the state follows a sequence of commands in a scenario`() = testBot {
    fixture()

    scenario {
      val first = excludeChannel.addViaCommand("test-guild", "general")
      excludeChannel.expectExcluded("test-guild", "general")
      excludeChannel.removeViaCommand("test-guild", "general")
      excludeChannel.expectNotExcluded("test-guild", "general")
      excludeChannel.addViaCommand("test-guild", "other")
      excludeChannel.expectExcluded("test-guild", "other")
      excludeChannel.expectNotExcluded("test-guild", "general")
      expect("three commands, three replies") {
        messageSentCount(3)
        lastMessageContains("if you beg me")
      }
      expect("the first result was filled when its step ran") {
        assertTrue(first.excludedAfter)
      }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the command in a direct message is answered and changes nothing`() = testBot {
    fixture()

    setup {
      val environment = envWithTime.environment
      environment.sendDirectMessage(resolveUser("admin"), ExcludeChannelCommand.COMMAND_ADD_TO_EXCLUDE)
      environment.awaitAll()

      val replies = answerService!!.answers.map { it.text }
      assertEquals(1, replies.size, "replies: $replies")
      assertTrue(replies.single().contains("only applies to servers"))
      excludeChannel.expectNotExcluded("test-guild", "general")
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `the DSL fails when the reply or the state is not what was expected`() = testBot {
    fixture()

    setup {
      assertFailsWith<AssertionError> {
        excludeChannel.addViaCommand("test-guild", "general", expectReply = "no such reply")
      }
      // the rejected-command check: alice is refused, so a "success" expectation on her command has to fail
      assertFailsWith<AssertionError> { excludeChannel.removeViaCommand("test-guild", "general", userId = "alice") }
      assertFailsWith<AssertionError> { excludeChannel.expectNotExcluded("test-guild", "general") }
    }
  }

  @Test
  @Timeout(value = 30, unit = TimeUnit.SECONDS)
  fun `unrelated commands and commands with extra text are ignored`() = testBot {
    fixture()

    scenario {
      sendMessage("test-guild", "general", "admin", "/shogun-sama unrelated-command")
      sendMessage("test-guild", "general", "admin", "${ExcludeChannelCommand.COMMAND_ADD_TO_EXCLUDE} please")
      awaitAll()
      excludeChannel.expectNotExcluded("test-guild", "general")
      expect("the bot stays silent") { noMessagesSent() }
    }
  }
}
