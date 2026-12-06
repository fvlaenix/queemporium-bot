package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.commands.duplicate.BaseDuplicateCommandTest
import com.fvlaenix.queemporium.features.FeatureKeys
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class MessageToMessageDataTest : BaseDuplicateCommandTest() {
  override fun getFeaturesForTest(): Array<String> = arrayOf(FeatureKeys.MESSAGES_STORE)

  @Test
  fun `toMessageData copies every field of the message`() {
    val message = sendMessageWithImage(messageText = "Hello https://example.com", fileName = "mapped.jpg")

    val data = message.toMessageData()

    assertEquals(
      MessageData(
        messageId = message.id,
        guildId = message.guildId,
        channelId = message.channelId,
        text = "Hello https://example.com",
        url = message.jumpUrl,
        authorId = message.author.id,
        epoch = message.timeCreated.toEpochSecond(),
      ),
      data
    )
    assertEquals(testGuild.id, data.guildId)
    assertEquals(generalChannel.id, data.channelId)
  }
}
