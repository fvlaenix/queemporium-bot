package com.fvlaenix.queemporium.database

import com.fvlaenix.queemporium.koin.BaseKoinTest
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class EmojiDataConnectorReplaceTest : BaseKoinTest() {
  private val emojis: EmojiDataConnector
  private val messageEmojis: MessageEmojiDataConnector

  init {
    setupBotKoin {}
    val koin = org.koin.core.context.GlobalContext.get()
    emojis = koin.get()
    messageEmojis = koin.get()
  }

  private fun rows(messageId: String): Set<Triple<String, String, String>> = transaction(emojis.database) {
    EmojiDataTable.selectAll().where { EmojiDataTable.messageId eq messageId }
      .map { Triple(it[EmojiDataTable.messageId], it[EmojiDataTable.emojiId], it[EmojiDataTable.authorId]) }
      .toSet()
  }

  @Test
  fun `replace stores the emojis and the count together`() = runBlocking {
    emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "👍", "a"), EmojiData("m1", "❤️", "b")), 2)

    assertEquals(setOf(Triple("m1", "👍", "a"), Triple("m1", "❤️", "b")), rows("m1"))
    assertEquals(2, messageEmojis.get("m1")?.count)
  }

  @Test
  fun `replace drops the previous rows of the message and keeps other messages`() = runBlocking {
    emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "👍", "a"), EmojiData("m1", "👍", "b")), 2)
    emojis.replaceMessageEmojis("m2", listOf(EmojiData("m2", "👍", "a")), 1)

    emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "🎉", "c")), 1)

    assertEquals(setOf(Triple("m1", "🎉", "c")), rows("m1"))
    assertEquals(1, messageEmojis.get("m1")?.count)
    assertEquals(setOf(Triple("m2", "👍", "a")), rows("m2"))
  }

  @Test
  fun `replace tolerates duplicates and an empty list`() = runBlocking {
    emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "👍", "a"), EmojiData("m1", "👍", "a")), 2)
    assertEquals(setOf(Triple("m1", "👍", "a")), rows("m1"))

    emojis.replaceMessageEmojis("m1", emptyList(), 0)
    assertEquals(emptySet(), rows("m1"))
    assertEquals(0, messageEmojis.get("m1")?.count)
  }

  @Test
  fun `a failed replace leaves the previous state untouched`() = runBlocking {
    emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "👍", "a")), 1)

    // An author id longer than the column fails the insert after the delete has already run in the transaction.
    assertFailsWith<Exception> {
      emojis.replaceMessageEmojis("m1", listOf(EmojiData("m1", "👍", "x".repeat(500))), 9)
    }

    assertEquals(setOf(Triple("m1", "👍", "a")), rows("m1"))
    assertEquals(1, messageEmojis.get("m1")?.count)
  }

  @Test
  fun `message emoji count is replaced, not duplicated`() = runBlocking {
    messageEmojis.insert(MessageEmojiData("m1", 1))
    messageEmojis.insert(MessageEmojiData("m1", 5))

    assertEquals(5, messageEmojis.get("m1")?.count)
    assertNull(messageEmojis.get("other"))
  }

  @Test
  fun `inserting the same emoji twice keeps one row`() = runBlocking {
    emojis.insert(EmojiData("m1", "👍", "a"))
    emojis.insert(listOf(EmojiData("m1", "👍", "a"), EmojiData("m1", "👍", "b")))

    assertEquals(setOf(Triple("m1", "👍", "a"), Triple("m1", "👍", "b")), rows("m1"))
  }
}
