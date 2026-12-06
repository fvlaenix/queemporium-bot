package com.fvlaenix.queemporium.grpc

import kotlinx.coroutines.runBlocking
import com.fvlaenix.duplicate.protobuf.CheckImageResponseImagesInfoKt.checkImageResponseImageInfo
import com.fvlaenix.duplicate.protobuf.GetCompressionSizeResponse
import com.fvlaenix.duplicate.protobuf.addImageResponse
import com.fvlaenix.duplicate.protobuf.addImageResponseOk
import com.fvlaenix.duplicate.protobuf.checkImageResponseImagesInfo
import com.fvlaenix.queemporium.builder.createEnvironment
import com.fvlaenix.queemporium.database.AdditionalImageInfo
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.mock.createTestAttachment
import com.fvlaenix.queemporium.testing.dsl.ChannelResolver
import com.fvlaenix.queemporium.testing.dsl.GuildResolver
import com.fvlaenix.queemporium.testing.log.expectLogs
import com.fvlaenix.queemporium.verification.verify
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

/**
 * Test for verifying the bot correctly handles excluded channels.
 *
 * NOTE: This test uses the legacy `createEnvironment` builder because gRPC tests
 * require special Koin setup handled by BaseGrpcTest. However, attachment support
 * is now available in the modern `testBot` DSL for non-gRPC tests (see AttachmentSupportTest).
 */
class DuplicateServiceExcludedChannelsTest : BaseGrpcTest() {

  override fun getFeaturesForTest(): Array<String> {
    return arrayOf(FeatureKeys.ONLINE_COMPARE, FeatureKeys.MESSAGES_STORE)
  }

  @Test
  fun `test bot ignores excluded channels`() {
    // The stubbed duplicate points to an original message that is not stored, so the report callback fails once
    expectLogs {
      error("com.fvlaenix.queemporium.service.DuplicateImageServiceImpl", count = 1, messageContains = "Error in callback function")
    }

    // Configure the compression size response
    duplicateService.compressionSizeResponse = GetCompressionSizeResponse.newBuilder()
      .setX(800)
      .build()

    // Create test environment with channels
    val env = createEnvironment {
      createGuild("Test Guild") {
        withChannel("general")
        withChannel("duplicate-channel")
        withChannel("excluded-channel")
      }
    }

    // Configure test environment
    val guildInfoConnector = getGuildInfoConnector()
    val testGuild = GuildResolver.resolve(env.jda, "Test Guild")
    val duplicateChannel = ChannelResolver.resolve(testGuild, "duplicate-channel")
    val excludedChannel = ChannelResolver.resolve(testGuild, "excluded-channel")

    // Set duplicate channel
    runBlocking { guildInfoConnector.setDuplicateInfo(testGuild.id, duplicateChannel.id) }

    // Add excluded channel
    runBlocking { guildInfoConnector.addExcludingChannel(testGuild.id, excludedChannel.id) }

    // Create a user
    val user = env.createUser("Test User", false)

    // Configure duplicate response that would trigger if the message was processed
    val additionalInfo = AdditionalImageInfo(
      fileName = "test.jpg",
      isSpoiler = false,
      originalSizeWidth = 100,
      originalSizeHeight = 100
    )

    duplicateService.addImageResponse = addImageResponse {
      this.responseOk = addImageResponseOk {
        this.isAdded = true
        this.imageInfo = checkImageResponseImagesInfo {
          this.images.add(
            checkImageResponseImageInfo {
              this.messageId = "some_original_id"
              this.numberInMessage = 0
              this.additionalInfo = Json.encodeToString(additionalInfo)
              this.level = 95
            }
          )
        }
      }
    }

    // Send a message to the excluded channel
    env.sendMessage(
      "Test Guild",
      "excluded-channel",
      user,
      "Message in excluded channel",
      listOf(createTestAttachment("test_image.jpg"))
    )

    // Wait for processing
    env.awaitAll()

    // Verify that no duplicate detection message was sent
    answerService.verify {
      // Should have no messages, as excluded channels are ignored
      messageCount(0)
    }

    // Verify that no service requests were made
    val initialRequestsCount = duplicateService.requests.size

    // For comparison, send a message to a normal channel
    env.sendMessage(
      "Test Guild",
      "general",
      user,
      "Message in normal channel",
      listOf(createTestAttachment("test_image2.jpg"))
    )

    // Wait for processing
    env.awaitAll()

    // There should be new requests for the message in the normal channel
    assert(duplicateService.requests.size > initialRequestsCount) {
      "Should process messages in normal channels but not in excluded channels"
    }
  }
}
